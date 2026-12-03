package com.kauth.adapter.web.auth

import com.kauth.domain.model.UserId
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.EmailConfirmationService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.SelfServiceError
import com.kauth.domain.service.SelfServiceResult
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Instant
import java.util.Base64

internal const val CONFIRM_PENDING_COOKIE = "KOTAUTH_CONFIRM_PENDING"

/** How long a held sign-in can be picked up again by the confirmation link in the same browser. */
private const val CONFIRM_PENDING_TTL_SECONDS = 3600L
private const val CONFIRM_PENDING_FIELDS = 7

// The user id is written at a fixed width (zeros when nothing was created): encryption keeps the
// length, so a variable-width id would tell a taken email from a new one.
private const val USER_ID_WIDTH = 10

/** Where the person came from to the "check your email" page, and where "use another email" sends them. */
internal enum class ConfirmOrigin { SIGN_IN, REGISTER }

/**
 * A sign-in or sign-up waiting for the person to confirm their email. [userId] is null when
 * nothing was created because the email or username was taken; the cookie is encrypted, so the
 * browser can't tell the two apart. [oauthParams] is the application's sign-in to resume.
 */
internal data class ConfirmPending(
    val userId: UserId?,
    val email: String,
    val origin: ConfirmOrigin,
    val firstFactor: List<String>,
    val oauthParams: AuthView.OAuthParams,
    val issuedAt: Instant = Instant.now(),
)

private fun b64(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())

private fun unb64(value: String) = String(Base64.getUrlDecoder().decode(value))

/** Starts the wait for the person's email: remembers it in this browser, and returns where to send them. */
internal fun ApplicationCall.holdForEmailConfirmation(
    slug: String,
    pending: ConfirmPending,
    encryptionService: EncryptionService,
    secure: Boolean,
): String {
    val payload =
        listOf(
            "v1",
            (pending.userId?.value ?: 0).toString().padStart(USER_ID_WIDTH, '0'),
            b64(pending.email),
            pending.origin.name,
            pending.firstFactor.joinToString(","),
            pending.issuedAt.toEpochMilli().toString(),
            b64(pending.oauthParams.toQueryString()),
        ).joinToString("|")
    response.cookies.append(
        name = CONFIRM_PENDING_COOKIE,
        value = encryptionService.encrypt(payload),
        maxAge = CONFIRM_PENDING_TTL_SECONDS,
        httpOnly = true,
        secure = secure,
        path = "/t/$slug",
        // Lax keeps it off another site's form posts, so only this site's pages can resend or cancel.
        extensions = mapOf("SameSite" to "Lax"),
    )
    return "/t/$slug/verify-email/pending"
}

internal fun ApplicationCall.confirmPending(encryptionService: EncryptionService): ConfirmPending? {
    val raw = request.cookies[CONFIRM_PENDING_COOKIE] ?: return null
    val parts = encryptionService.decrypt(raw)?.split("|") ?: return null
    if (parts.size != CONFIRM_PENDING_FIELDS || parts[0] != "v1") return null
    val issuedAt = parts[5].toLongOrNull() ?: return null
    if (System.currentTimeMillis() - issuedAt > CONFIRM_PENDING_TTL_SECONDS * 1000) return null
    return runCatching {
        ConfirmPending(
            userId = parts[1].toIntOrNull()?.takeIf { it > 0 }?.let(::UserId),
            email = unb64(parts[2]),
            origin = ConfirmOrigin.valueOf(parts[3]),
            firstFactor = parts[4].split(",").filter { it.isNotBlank() },
            oauthParams = parseQueryStringToOAuthParams(unb64(parts[6])),
            issuedAt = Instant.ofEpochMilli(issuedAt),
        )
    }.getOrNull()
}

internal fun ApplicationCall.clearConfirmPending(slug: String) {
    response.cookies.append(name = CONFIRM_PENDING_COOKIE, value = "", maxAge = 0L, path = "/t/$slug")
}

/**
 * The "check your email" page: the address the link went to, with "send it again" and "use
 * another email". It looks the same whether an account was created, a sign-in is held, or the
 * sign-up hit a taken email or username.
 */
internal fun Route.checkEmailRoutes(
    emailConfirmationService: EmailConfirmationService?,
    resendIpLimiter: RateLimiterPort,
    encryptionService: EncryptionService,
    secure: Boolean,
) {
    get("/verify-email/pending") {
        val ctx = call.attributes[AuthTenantAttr]
        val pending =
            call.confirmPending(encryptionService)
                ?: return@get call.respondRedirect(signInHref(ctx.slug))
        call.respondHtml(
            HttpStatusCode.OK,
            AuthView.checkEmailPage(
                ctx.slug,
                ctx.viewContext,
                email = pending.email,
                resent = call.request.queryParameters["resent"] == "true",
            ),
        )
    }

    post("/verify-email/resend") {
        val ctx = call.attributes[AuthTenantAttr]
        val pending =
            call.confirmPending(encryptionService)
                ?: return@post call.respondRedirect(signInHref(ctx.slug))
        val tenant = ctx.tenant
        val ipAllowed = resendIpLimiter.isAllowed("confirm-resend:${call.request.origin.remoteAddress}:${ctx.slug}")
        if (tenant != null && ipAllowed && emailConfirmationService != null) {
            val userId = pending.userId
            if (userId != null) {
                emailConfirmationService.resend(userId, tenant)
            } else {
                emailConfirmationService.noticeTakenSignUp(tenant, pending.email)
            }
        }
        call.respondRedirect("/t/${ctx.slug}/verify-email/pending?resent=true")
    }

    post("/verify-email/change") {
        val slug = call.attributes[AuthTenantAttr].slug
        val pending = call.confirmPending(encryptionService)
        call.clearConfirmPending(slug)
        pending?.oauthParams?.takeIf { it.isOAuthFlow }?.let {
            call.setAuthContextCookie(it.copy(loginIdentifier = null), slug, encryptionService, secure)
        }
        call.respondRedirect(
            if (pending?.origin == ConfirmOrigin.REGISTER) "/t/$slug/register" else signInHref(slug),
        )
    }
}

/**
 * The confirmation link. It confirms the address and, when the held sign-in for that very user
 * is still in this browser, finishes it, so the person lands in the application already signed
 * in. Otherwise it says the email is confirmed and offers to sign in.
 */
internal fun Route.verifyEmailLinkRoute(
    credentialFlowService: CredentialFlowService,
    mfaGate: MfaGate,
    oauthService: OAuthService,
    encryptionService: EncryptionService,
    ssoTtlSeconds: Long,
    secure: Boolean,
    emailConfirmationService: EmailConfirmationService?,
) {
    get("/verify-email") {
        val ctx = call.attributes[AuthTenantAttr]
        val slug = ctx.slug
        val token = call.request.queryParameters["token"].orEmpty()
        val result =
            if (token.isBlank()) {
                SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Verification link is missing."))
            } else {
                credentialFlowService.confirmEmailVerification(token)
            }
        if (result is SelfServiceResult.Failure) {
            val expired = result.error is SelfServiceError.TokenExpired
            val key = if (expired) "VERIFY_EMAIL_LINK_EXPIRED" else "VERIFY_EMAIL_LINK_INVALID"
            return@get call.respondHtml(
                HttpStatusCode.BadRequest,
                AuthView.verifyEmailPage(slug, ctx.viewContext, success = false, message = ctx.viewContext.t(key)),
            )
        }
        val confirmed = (result as SelfServiceResult.Success).value
        val pending = call.confirmPending(encryptionService)?.takeIf { it.userId == confirmed }
        if (pending != null) call.clearConfirmPending(slug)
        val tenant = ctx.tenant
        // Only the browser that held this very user's sign-in picks it back up, and only if nothing
        // about the account changed since that would have stopped the sign-in.
        val resumes =
            tenant != null &&
                pending != null &&
                pending.oauthParams.isOAuthFlow &&
                emailConfirmationService?.mayResume(confirmed, tenant, pending.issuedAt) == true
        if (resumes && tenant != null && pending != null) {
            return@get call.finishSignIn(
                gate = mfaGate,
                slug = slug,
                userId = confirmed,
                tenant = tenant,
                oauthParams = pending.oauthParams,
                ipAddress = call.request.origin.remoteAddress,
                ssoTtlSeconds = ssoTtlSeconds,
                secure = secure,
                oauthService = oauthService,
                encryptionService = encryptionService,
                renderError = { message ->
                    call.respondHtml(
                        HttpStatusCode.BadRequest,
                        AuthView.verifyEmailPage(slug, ctx.viewContext, success = false, message = message),
                    )
                },
                firstFactor = pending.firstFactor,
            )
        }
        call.respondHtml(
            HttpStatusCode.OK,
            AuthView.verifyEmailPage(
                slug,
                ctx.viewContext,
                success = true,
                message = ctx.viewContext.t("VERIFY_EMAIL_CONFIRMED"),
            ),
        )
    }
}
