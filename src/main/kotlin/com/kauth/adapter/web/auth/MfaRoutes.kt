package com.kauth.adapter.web.auth

import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.SecondFactor
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.MfaError
import com.kauth.domain.service.MfaResult
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

private const val TOTP_CODE_LENGTH = 6

internal fun Route.mfaRoutes(
    oauthService: OAuthService,
    mfaService: MfaService?,
    mfaGate: MfaGate,
    encryptionService: EncryptionService,
    mfaRateLimiter: RateLimiterPort,
    ssoTtlSeconds: Long,
    secure: Boolean,
) {
    val challenge =
        MfaCodeChallenge(oauthService, mfaService, mfaGate, encryptionService, mfaRateLimiter, ssoTtlSeconds, secure)
    get("/mfa-challenge") { challenge.show(call) }
    post("/mfa-challenge") { challenge.answer(call) }
}

/** One limit for every answer to the MFA challenge, whichever factor it uses. */
internal fun mfaRateLimitKey(
    ipAddress: String,
    slug: String,
): String = "mfa:$ipAddress:$slug"

/** The challenge page, and its answer with an authenticator code or a recovery code. */
private class MfaCodeChallenge(
    private val oauthService: OAuthService,
    private val mfaService: MfaService?,
    private val mfaGate: MfaGate,
    private val encryptionService: EncryptionService,
    private val mfaRateLimiter: RateLimiterPort,
    private val ssoTtlSeconds: Long,
    private val secure: Boolean,
) {
    suspend fun show(call: ApplicationCall) {
        val ctx = call.attributes[AuthTenantAttr]
        val pending =
            call.mfaPending(encryptionService, ctx.slug) ?: return call.respondRedirect("/t/${ctx.slug}/authorize")
        call.respondHtml(
            HttpStatusCode.OK,
            AuthView.mfaChallengePage(ctx.slug, ctx.viewContext, factor = pageFactor(pending, ctx)),
        )
    }

    suspend fun answer(call: ApplicationCall) {
        val ctx = call.attributes[AuthTenantAttr]
        val slug = ctx.slug
        val code = call.receiveParameters()["code"]?.trim() ?: ""
        val pending = call.mfaPending(encryptionService, slug)
        val factor by lazy { pageFactor(pending, ctx) }
        val refuse: suspend (HttpStatusCode, String) -> Unit = { status, message ->
            call.respondHtml(status, AuthView.mfaChallengePage(slug, ctx.viewContext, error = message, factor = factor))
        }

        if (!mfaRateLimiter.isAllowed(mfaRateLimitKey(call.request.origin.remoteAddress, slug))) {
            // No lookups while limited. The passkey shares this budget, so only the code form is shown.
            val message = "Too many attempts. Please wait a few minutes and try again."
            return call.respondHtml(
                HttpStatusCode.TooManyRequests,
                AuthView.mfaChallengePage(slug, ctx.viewContext, error = message, factor = SecondFactor.AUTHENTICATOR),
            )
        }
        if (pending == null || mfaService == null) return call.respondRedirect("/t/$slug/authorize")
        if (pending.isExpired()) {
            return refuse(HttpStatusCode.Unauthorized, "MFA challenge expired. Please log in again.")
        }

        val result =
            if (code.length == TOTP_CODE_LENGTH && code.all { it.isDigit() }) {
                mfaService.verifyTotp(pending.userId, code)
            } else {
                mfaService.verifyRecoveryCode(pending.userId, code)
            }
        when (result) {
            is MfaResult.Failure ->
                refuse(
                    HttpStatusCode.Unauthorized,
                    if (result.error is MfaError.TotpLocked) {
                        "Too many failed attempts. MFA is temporarily locked. Try again later or use a recovery code."
                    } else {
                        "Invalid code. Please try again."
                    },
                )
            is MfaResult.Success -> complete(call, pending) { message -> refuse(HttpStatusCode.BadRequest, message) }
        }
    }

    private suspend fun complete(
        call: ApplicationCall,
        pending: MfaPending,
        renderError: suspend (String) -> Unit,
    ) {
        val ctx = call.attributes[AuthTenantAttr]
        call.clearMfaPending(ctx.slug, secure)
        // OAuth context is read from the signed auth context cookie, not from form fields.
        val oauthParams = call.getAuthContext(encryptionService) ?: AuthView.OAuthParams()
        if (!oauthParams.isOAuthFlow) {
            return call.respond(mapOf("message" to "MFA verification successful", "user_id" to pending.userId.value))
        }
        val tenant = ctx.tenant ?: return call.respond(HttpStatusCode.NotFound)
        call.completeAuthorizationCodeFlow(
            slug = ctx.slug,
            userId = pending.userId,
            tenantId = tenant.id,
            oauthParams = oauthParams,
            ipAddress = call.request.origin.remoteAddress,
            // Keycloak convention: auth_time tracks the moment MFA was completed,
            // not the original first-factor (password) check.
            authTime = java.time.Instant.now(),
            amr = AuthMethods.withSecondFactor(pending.firstFactor),
            ssoTtlSeconds = ssoTtlSeconds,
            secure = secure,
            oauthService = oauthService,
            encryptionService = encryptionService,
            renderError = renderError,
        )
    }

    // What the page offers. A user who lost every factor since the gate still sees the code form.
    private fun pageFactor(
        pending: MfaPending?,
        ctx: AuthTenantContext,
    ): SecondFactor {
        val tenant = ctx.tenant ?: return SecondFactor.AUTHENTICATOR
        val factor = pending?.let { mfaGate.secondFactorFor(it.userId, tenant) } ?: SecondFactor.NONE
        return if (factor.isEnrolled) factor else SecondFactor.AUTHENTICATOR
    }
}
