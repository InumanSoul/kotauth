package com.kauth.adapter.web.auth

import com.kauth.domain.model.AcceptedInvite
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.InviteeName
import com.kauth.domain.service.SelfServiceError
import com.kauth.domain.service.SelfServiceResult
import com.kauth.domain.util.isHttpUrl
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Instant

private const val INVITE_CSRF_COOKIE = "KOTAUTH_INVITE_CSRF"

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
            csrf = call.issueFormCsrf(INVITE_CSRF_COOKIE, ctx.slug, encryptionService, secure),
            askName = ctx.tenant?.let { credentialFlowService.inviteNeedsName(token, it.id) } == true,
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
    val name = NamePrefill(params["fullName"].orEmpty(), params["givenName"].orEmpty(), params["familyName"].orEmpty())
    // Asked again on every render, so a refused form keeps the name fields it was posted with.
    val askName = ctx.tenant?.let { credentialFlowService.inviteNeedsName(token, it.id) } == true

    // Accepting signs the browser in, so the form must come from a page this browser loaded.
    val csrf = params["csrf"].orEmpty()
    if (!hasFormCsrf(INVITE_CSRF_COOKIE, csrf, encryptionService)) {
        return respondInvitePage(
            HttpStatusCode.Forbidden,
            ctx,
            token,
            policy,
            csrf = issueFormCsrf(INVITE_CSRF_COOKIE, ctx.slug, encryptionService, secure),
            error = ctx.viewContext.t("INVITE_ACCEPT_FORM_EXPIRED"),
            askName = askName,
            namePrefill = name,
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
            askName = askName,
            namePrefill = name,
        )
    }

    val result =
        ctx.tenant?.let { tenant ->
            credentialFlowService.confirmAcceptInvite(
                token,
                newPassword,
                ipAddress = ipAddress,
                userAgent = request.headers["User-Agent"],
                tenantId = tenant.id,
                name = InviteeName(name.fullName, name.givenName, name.familyName),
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
                askName = askName,
                namePrefill = name,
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
    askName: Boolean = false,
    namePrefill: NamePrefill = NamePrefill(),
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
        askName = askName,
        nameFormat = ctx.tenant?.nameFormat ?: NameFormat.FULL_NAME,
        namePrefill = namePrefill,
    ),
)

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
