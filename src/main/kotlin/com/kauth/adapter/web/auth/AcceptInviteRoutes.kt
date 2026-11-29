package com.kauth.adapter.web.auth

import com.kauth.domain.model.AcceptedInvite
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.CredentialFlowService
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
        call.respondHtml(
            HttpStatusCode.OK,
            AuthView.acceptInvitePage(
                ctx.slug,
                ctx.viewContext,
                token = token,
                passwordPolicy = policy,
            ),
        )
    }

    post("/accept-invite") {
        val ctx = call.attributes[AuthTenantAttr]
        val policy = ctx.tenant?.securityConfig ?: SecurityConfig()
        val ipAddress = call.request.origin.remoteAddress
        val params = call.receiveParameters()
        val token = params["token"] ?: ""
        val newPassword = params["new_password"] ?: ""
        val confirmPassword = params["confirm_password"] ?: ""

        val rateLimitKey = "invite:$ipAddress:${ctx.slug}"
        if (!rateLimiter.isAllowed(rateLimitKey)) {
            return@post call.respondHtml(
                HttpStatusCode.TooManyRequests,
                AuthView.acceptInvitePage(
                    ctx.slug,
                    ctx.viewContext,
                    token = token,
                    error = "Too many attempts. Please wait a few minutes.",
                    passwordPolicy = policy,
                ),
            )
        }

        val result =
            credentialFlowService.confirmAcceptInvite(
                token,
                newPassword,
                confirmPassword,
                ipAddress = ipAddress,
                userAgent = call.request.headers["User-Agent"],
            )
        when (result) {
            is SelfServiceResult.Success -> {
                call.signInInvitee(result.value, ctx.slug, encryptionService, ssoTtlSeconds, secure)
                val app = result.value.application
                val launcherUrl = app?.launcherUrl?.takeIf(::isHttpUrl)
                call.respondHtml(
                    HttpStatusCode.OK,
                    AuthView.acceptInvitePage(
                        ctx.slug,
                        ctx.viewContext,
                        token = token,
                        success = true,
                        passwordPolicy = policy,
                        continueUrl = launcherUrl ?: "/t/${ctx.slug}/account/login",
                        continueAppName = app?.name?.takeIf { launcherUrl != null },
                    ),
                )
            }
            is SelfServiceResult.Failure ->
                call.respondHtml(
                    HttpStatusCode.UnprocessableEntity,
                    AuthView.acceptInvitePage(
                        ctx.slug,
                        ctx.viewContext,
                        token = token,
                        error = result.error.message,
                        passwordPolicy = policy,
                    ),
                )
        }
    }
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
