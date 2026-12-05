package com.kauth.adapter.web.auth

import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.UserId
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.AuthenticationFinishRequest
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.WebAuthnResult
import com.kauth.domain.service.WebAuthnService
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.Base64

private const val SECOND_FACTOR_COOKIE = "KOTAUTH_MFA_PASSKEY"

// `userId|slug|issuedAtMillis|base64url(assertionRequestJson)`
private const val SECOND_FACTOR_FIELD_COUNT = 4

private class SecondFactorChallenge(
    val issuedAt: Instant,
    val assertionRequestJson: String,
)

/**
 * A passkey as the second factor of a sign-in waiting in the MFA-pending cookie (ADR-34). The
 * challenge allows only the pending user's own credentials, requires user verification, and lives
 * as long as the pending sign-in. Answers share the authenticator code's rate limit.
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
        val slug = ctx.slug
        val tenant = ctx.tenant ?: return@post call.respond(HttpStatusCode.NotFound)
        val pending =
            call.mfaPending(encryptionService, slug)?.takeUnless { it.isExpired() }
                ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "NoPendingSignIn"))

        when (val result = webAuthnService.startSecondFactor(pending.userId, tenant)) {
            is WebAuthnResult.Success -> {
                val optionsJson = result.value.publicKeyOptionsJson
                call.storeSecondFactorChallenge(pending.userId, slug, optionsJson, secure, encryptionService)
                call.respondText(optionsJson, ContentType.Application.Json)
            }
            is WebAuthnResult.Failure ->
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to result.error::class.simpleName))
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
                ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "NoPendingSignIn"))
        // One answer per challenge: a failed or cancelled attempt starts again.
        val challenge = call.secondFactorChallenge(pending.userId, slug, encryptionService)
        call.clearSecondFactorChallenge(slug, secure)
        if (challenge == null) {
            return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "InvalidChallenge"))
        }

        val credential =
            call.receive<JsonObject>()["credential"]
                ?: return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "MissingCredential"))

        val result =
            webAuthnService.finishSecondFactor(
                userId = pending.userId,
                tenant = tenant,
                assertionRequestJson = challenge.assertionRequestJson,
                request = AuthenticationFinishRequest(credential.toString()),
                challengeIssuedAt = challenge.issuedAt,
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

private fun ApplicationCall.storeSecondFactorChallenge(
    userId: UserId,
    slug: String,
    assertionRequestJson: String,
    secure: Boolean,
    encryptionService: EncryptionService,
) {
    val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(assertionRequestJson.toByteArray())
    writeSecondFactorCookie(
        value = encryptionService.signCookie("${userId.value}|$slug|${System.currentTimeMillis()}|$encoded"),
        maxAge = MFA_PENDING_TTL_SECONDS.toInt(),
        slug = slug,
        secure = secure,
    )
}

/** The challenge started for [userId] in this workspace and not yet past the pending sign-in's lifetime. */
private fun ApplicationCall.secondFactorChallenge(
    userId: UserId,
    slug: String,
    encryptionService: EncryptionService,
): SecondFactorChallenge? {
    val raw = request.cookies[SECOND_FACTOR_COOKIE]?.takeIf { it.isNotBlank() } ?: return null
    val parts = encryptionService.verifyCookie(raw)?.split("|") ?: return null
    if (parts.size != SECOND_FACTOR_FIELD_COUNT || parts[0] != userId.value.toString() || parts[1] != slug) {
        return null
    }
    val issuedAtMillis = parts[2].toLongOrNull() ?: return null
    if (System.currentTimeMillis() - issuedAtMillis > MFA_PENDING_TTL_SECONDS * 1000) return null
    val json = runCatching { String(Base64.getUrlDecoder().decode(parts[3])) }.getOrNull() ?: return null
    return SecondFactorChallenge(Instant.ofEpochMilli(issuedAtMillis), json)
}

private fun ApplicationCall.clearSecondFactorChallenge(
    slug: String,
    secure: Boolean,
) = writeSecondFactorCookie(value = "", maxAge = 0, slug = slug, secure = secure)

private fun ApplicationCall.writeSecondFactorCookie(
    value: String,
    maxAge: Int,
    slug: String,
    secure: Boolean,
) {
    response.cookies.append(
        Cookie(
            name = SECOND_FACTOR_COOKIE,
            value = value,
            maxAge = maxAge,
            path = "/t/$slug",
            secure = secure,
            httpOnly = true,
            extensions = mapOf("SameSite" to "Strict"),
        ),
    )
}
