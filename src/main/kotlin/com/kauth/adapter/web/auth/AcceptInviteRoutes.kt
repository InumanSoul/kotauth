package com.kauth.adapter.web.auth

import com.kauth.domain.model.AcceptedInvite
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.SelfServiceError
import com.kauth.domain.service.SelfServiceResult
import com.kauth.domain.util.SecureTokens
import com.kauth.domain.util.isHttpUrl
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.security.MessageDigest
import java.time.Instant

private const val INVITE_CSRF_COOKIE = "KOTAUTH_INVITE_CSRF"
private const val INVITE_CSRF_TTL_SECONDS = 3600L

internal fun Route.acceptInviteRoutes(
    credentialFlowService: CredentialFlowService,
    rateLimiter: RateLimiterPort,
    encryptionService: EncryptionService,
    ssoTtlSeconds: Long,
    secure: Boolean,
) {
    get("/accept-invite") {
        val ctx = call.attributes[AuthTenantAttr]
        val token = call.request.queryParameters["token"] ?: ""

        if (token.isBlank()) {
            return@get call.respondRedirect("/t/${ctx.slug}/account/login")
        }

        val policy = ctx.tenant?.securityConfig ?: SecurityConfig()
        call.respondInvitePage(
            HttpStatusCode.OK,
            ctx,
            token,
            policy,
            csrf = call.issueInviteCsrf(ctx.slug, encryptionService, secure),
        )
    }

    post("/accept-invite") {
        call.acceptInvite(credentialFlowService, rateLimiter, encryptionService, ssoTtlSeconds, secure)
    }
}

private suspend fun ApplicationCall.acceptInvite(
    credentialFlowService: CredentialFlowService,
    rateLimiter: RateLimiterPort,
    encryptionService: EncryptionService,
    ssoTtlSeconds: Long,
    secure: Boolean,
) {
    val ctx = attributes[AuthTenantAttr]
    val policy = ctx.tenant?.securityConfig ?: SecurityConfig()
    val ipAddress = request.origin.remoteAddress
    val params = receiveParameters()
    val token = params["token"] ?: ""
    val newPassword = params["new_password"] ?: ""
    val confirmPassword = params["confirm_password"] ?: ""

    // Accepting signs the browser in, so the form must come from a page this browser loaded.
    val csrf = params["csrf"].orEmpty()
    if (!hasInviteCsrf(csrf, encryptionService)) {
        return respondInvitePage(
            HttpStatusCode.Forbidden,
            ctx,
            token,
            policy,
            csrf = issueInviteCsrf(ctx.slug, encryptionService, secure),
            error = ctx.viewContext.t("INVITE_ACCEPT_FORM_EXPIRED"),
        )
    }

    val rateLimitKey = "invite:$ipAddress:${ctx.slug}"
    if (!rateLimiter.isAllowed(rateLimitKey)) {
        return respondInvitePage(
            HttpStatusCode.TooManyRequests,
            ctx,
            token,
            policy,
            csrf = csrf,
            error = "Too many attempts. Please wait a few minutes.",
        )
    }

    val result =
        ctx.tenant?.let { tenant ->
            credentialFlowService.confirmAcceptInvite(
                token,
                newPassword,
                confirmPassword,
                ipAddress = ipAddress,
                userAgent = request.headers["User-Agent"],
                tenantId = tenant.id,
            )
        } ?: SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Invite link is invalid."))
    when (result) {
        is SelfServiceResult.Success -> {
            signInInvitee(result.value, ctx.slug, encryptionService, ssoTtlSeconds, secure)
            val app = result.value.application
            val launcherUrl = app?.launcherUrl?.takeIf(::isHttpUrl)
            respondInvitePage(
                HttpStatusCode.OK,
                ctx,
                token,
                policy,
                csrf = csrf,
                success = true,
                continueUrl = launcherUrl ?: "/t/${ctx.slug}/account/login",
                continueAppName = app?.name?.takeIf { launcherUrl != null },
            )
        }
        is SelfServiceResult.Failure ->
            respondInvitePage(
                HttpStatusCode.UnprocessableEntity,
                ctx,
                token,
                policy,
                csrf = csrf,
                error = result.error.message,
            )
    }
}

private suspend fun ApplicationCall.respondInvitePage(
    status: HttpStatusCode,
    ctx: AuthTenantContext,
    token: String,
    policy: SecurityConfig,
    csrf: String,
    error: String? = null,
    success: Boolean = false,
    continueUrl: String = "/t/${ctx.slug}/account/login",
    continueAppName: String? = null,
) = respondHtml(
    status,
    AuthView.acceptInvitePage(
        ctx.slug,
        ctx.viewContext,
        token = token,
        csrf = csrf,
        error = error,
        success = success,
        passwordPolicy = policy,
        continueUrl = continueUrl,
        continueAppName = continueAppName,
    ),
)

private fun ApplicationCall.issueInviteCsrf(
    slug: String,
    encryptionService: EncryptionService,
    secure: Boolean,
): String {
    val nonce = SecureTokens.randomBase64Url()
    response.cookies.append(
        Cookie(
            name = INVITE_CSRF_COOKIE,
            value = encryptionService.signCookie(nonce),
            maxAge = INVITE_CSRF_TTL_SECONDS.toInt(),
            path = "/t/$slug",
            httpOnly = true,
            secure = secure,
            extensions = mapOf("SameSite" to "Strict"),
        ),
    )
    return nonce
}

private fun ApplicationCall.hasInviteCsrf(
    submitted: String,
    encryptionService: EncryptionService,
): Boolean {
    val expected = request.cookies[INVITE_CSRF_COOKIE]?.let(encryptionService::verifyCookie) ?: return false
    return submitted.isNotEmpty() &&
        MessageDigest.isEqual(expected.toByteArray(), submitted.toByteArray())
}

// The app's own /authorize completes the sign-in from this session, so the MFA gate still applies there.
private fun ApplicationCall.signInInvitee(
    accepted: AcceptedInvite,
    slug: String,
    encryptionService: EncryptionService,
    ssoTtlSeconds: Long,
    secure: Boolean,
) {
    val now = Instant.now()
    setSsoCookie(
        SsoCookieData(
            userId = accepted.user.id!!.value,
            tenantId = accepted.user.tenantId.value,
            authTime = now,
            amr = listOf(AuthMethods.PASSWORD),
            expiresAt = now.plusSeconds(ssoTtlSeconds),
        ),
        slug,
        encryptionService,
        secure,
    )
}
