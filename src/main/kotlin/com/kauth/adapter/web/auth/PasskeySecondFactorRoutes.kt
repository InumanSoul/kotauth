package com.kauth.adapter.web.auth

import com.kauth.domain.model.AuthMethods
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.AuthenticationFinishRequest
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.WebAuthnError
import com.kauth.domain.service.WebAuthnResult
import com.kauth.domain.service.WebAuthnService
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.origin
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.json.JsonObject
import java.time.Instant

/**
 * A passkey as the second factor of a sign-in waiting in the MFA-pending cookie (ADR-34). The
 * challenge allows only the pending user's own credentials, requires user verification, and is
 * held on the server bound to that pending sign-in until its one answer. Answers share the
 * authenticator code's rate limit.
 */
internal fun Route.passkeySecondFactorRoutes(
    webAuthnService: WebAuthnService,
    oauthService: OAuthService,
    encryptionService: EncryptionService,
    mfaRateLimiter: RateLimiterPort,
    ssoTtlSeconds: Long,
    secure: Boolean,
) {
    post("/mfa-challenge/passkey/start") {
        val ctx = call.attributes[AuthTenantAttr]
        val tenant = ctx.tenant ?: return@post call.respond(HttpStatusCode.NotFound)
        val pending =
            call.mfaPending(encryptionService, ctx.slug)?.takeUnless { it.isExpired() }
                ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to NO_PENDING_SIGN_IN))
        val ipAddress = call.request.origin.remoteAddress
        when (val result = webAuthnService.startSecondFactor(pending.userId, tenant, pending.binding, ipAddress)) {
            is WebAuthnResult.Success ->
                call.respondText(
                    result.value.publicKeyOptionsJson,
                    ContentType.Application.Json,
                )
            is WebAuthnResult.Failure -> call.respondStartFailure(result.error)
        }
    }

    post("/mfa-challenge/passkey/finish") {
        val ctx = call.attributes[AuthTenantAttr]
        val slug = ctx.slug
        val tenant = ctx.tenant ?: return@post call.respond(HttpStatusCode.NotFound)
        val ipAddress = call.request.origin.remoteAddress

        if (!mfaRateLimiter.isAllowed(mfaRateLimitKey(ipAddress, slug))) {
            call.response.headers.append("Retry-After", "60")
            return@post call.respond(HttpStatusCode.TooManyRequests, mapOf("error" to "RateLimited"))
        }
        val pending =
            call.mfaPending(encryptionService, slug)?.takeUnless { it.isExpired() }
                ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to NO_PENDING_SIGN_IN))

        val credential =
            call.receive<JsonObject>()["credential"]
                ?: return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "MissingCredential"))
        val challenge =
            signedChallengeOf(credential)
                ?: return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "InvalidChallenge"))

        val result =
            webAuthnService.finishSecondFactor(
                userId = pending.userId,
                tenant = tenant,
                pendingSignIn = pending.binding,
                challenge = challenge,
                request = AuthenticationFinishRequest(credential.toString()),
            )
        if (result is WebAuthnResult.Failure) {
            return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to result.error::class.simpleName))
        }
        val outcome = (result as WebAuthnResult.Success).value

        call.clearMfaPending(slug, secure)
        val oauthParams = call.getAuthContext(encryptionService) ?: AuthView.OAuthParams()
        if (!oauthParams.isOAuthFlow) {
            return@post call.respond(
                mapOf("message" to "MFA verification successful", "user_id" to pending.userId.value.toString()),
            )
        }
        val redirectUrl =
            call.buildAuthorizationCodeRedirectUrl(
                slug = slug,
                userId = pending.userId,
                tenantId = tenant.id,
                oauthParams = oauthParams,
                ipAddress = ipAddress,
                // As with the authenticator code, auth_time is when the second factor completed.
                authTime = Instant.now(),
                amr = AuthMethods.withPasskeySecondFactor(pending.firstFactor, outcome.credential.backupEligible),
                ssoTtlSeconds = ssoTtlSeconds,
                secure = secure,
                oauthService = oauthService,
                encryptionService = encryptionService,
                renderError = { message -> call.respond(HttpStatusCode.BadRequest, mapOf("error" to message)) },
            ) ?: return@post
        call.respond(HttpStatusCode.OK, mapOf("redirect_url" to redirectUrl))
    }
}

/** A refused passkey start. Past the per-IP start limit it is a 429, and nothing was stored. */
internal suspend fun io.ktor.server.application.ApplicationCall.respondStartFailure(error: WebAuthnError) {
    if (error is WebAuthnError.RateLimited) {
        response.headers.append("Retry-After", error.retryAfter.seconds.toString())
        return respond(HttpStatusCode.TooManyRequests, mapOf("error" to "RateLimited"))
    }
    respond(HttpStatusCode.BadRequest, mapOf("error" to error::class.simpleName))
}

/** The pending sign-in is missing or expired: the browser goes back to sign in again. */
private const val NO_PENDING_SIGN_IN = "NoPendingSignIn"
