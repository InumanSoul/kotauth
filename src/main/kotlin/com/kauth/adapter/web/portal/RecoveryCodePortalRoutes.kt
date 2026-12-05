package com.kauth.adapter.web.portal

import com.kauth.adapter.web.auth.mfaRateLimitKey
import com.kauth.adapter.web.auth.respondStartFailure
import com.kauth.adapter.web.auth.signedChallengeOf
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.service.AuthenticationFinishRequest
import com.kauth.domain.service.MfaResult
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.WebAuthnResult
import com.kauth.domain.service.WebAuthnService
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.receive
import io.ktor.server.request.userAgent
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.putJsonArray

/**
 * New recovery codes from the account portal. Each request proves a second factor again: an
 * authenticator code, or a passkey assertion to a challenge bound to this portal session (ADR-34's
 * second-factor ceremony). Without that proof nothing changes.
 */
fun Route.recoveryCodePortalRoutes(
    mfaService: MfaService,
    webAuthnService: WebAuthnService,
    tenantRepository: TenantRepository,
    sessionRepository: SessionRepository?,
    mfaRateLimiter: RateLimiterPort,
) {
    route("/t/{slug}/account/recovery-codes") {
        post("/passkey/start") {
            val portal = call.reauthContext(tenantRepository, sessionRepository) ?: return@post call.notSignedIn()
            if (portal.impersonation) return@post call.impersonating()
            when (val result = webAuthnService.startSecondFactor(portal.userId, portal.tenant, portal.binding)) {
                is WebAuthnResult.Success ->
                    call.respondText(result.value.publicKeyOptionsJson, ContentType.Application.Json)
                is WebAuthnResult.Failure -> call.respondStartFailure(result.error)
            }
        }

        post("/regenerate") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val ipAddress = call.request.origin.remoteAddress
            if (!mfaRateLimiter.isAllowed(mfaRateLimitKey(ipAddress, slug))) {
                call.response.headers.append("Retry-After", "60")
                return@post call.respond(HttpStatusCode.TooManyRequests, mapOf("error" to "RateLimited"))
            }
            val portal = call.reauthContext(tenantRepository, sessionRepository) ?: return@post call.notSignedIn()
            if (portal.impersonation) return@post call.impersonating()
            // Per user too, so switching IP doesn't buy more guesses at this user's factor.
            if (!mfaRateLimiter.isAllowed("mfa-regen:${portal.tenant.slug}:${portal.userId.value}")) {
                call.response.headers.append("Retry-After", "60")
                return@post call.respond(HttpStatusCode.TooManyRequests, mapOf("error" to "RateLimited"))
            }
            val body = runCatching { call.receive<JsonObject>() }.getOrNull() ?: JsonObject(emptyMap())
            if (!proven(body, portal, mfaService, webAuthnService, ipAddress, call.request.userAgent())) {
                return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "ReauthenticationFailed"))
            }
            when (
                val result =
                    mfaService.regenerateRecoveryCodes(
                        portal.userId,
                        portal.tenant.id,
                        ipAddress,
                        call.request.userAgent(),
                    )
            ) {
                is MfaResult.Success ->
                    call.respond(
                        buildJsonObject { putJsonArray("recovery_codes") { result.value.forEach { add(it) } } },
                    )
                is MfaResult.Failure -> call.respond(HttpStatusCode.Conflict, mapOf("error" to "NoSecondFactor"))
            }
        }
    }
}

private const val NOT_AUTHENTICATED = "not_authenticated"
private const val PROOF_PURPOSE = "recovery_codes"

/** The signed-in user, their workspace, and the binding that ties a challenge to this portal session. */
private class ReauthContext(
    val userId: UserId,
    val tenant: Tenant,
    val binding: String,
    val impersonation: Boolean,
)

private suspend fun ApplicationCall.notSignedIn() =
    respond(
        HttpStatusCode.Unauthorized,
        mapOf(
            "error" to NOT_AUTHENTICATED,
        ),
    )

/** An impersonating admin may not see or replace the user's recovery codes. */
private suspend fun ApplicationCall.impersonating() =
    respond(HttpStatusCode.Forbidden, mapOf("error" to "Impersonation"))

private fun ApplicationCall.reauthContext(
    tenantRepository: TenantRepository,
    sessionRepository: SessionRepository?,
): ReauthContext? {
    val slug = parameters["slug"] ?: return null
    val session = activePortalSession(slug, sessionRepository) ?: return null
    // Without the server-side session there is nothing to bind a challenge to.
    val portalSessionId = session.portalSessionId ?: return null
    val tenant = tenantRepository.findBySlug(slug)?.takeIf { it.id == TenantId(session.tenantId) } ?: return null
    return ReauthContext(UserId(session.userId), tenant, "portal:$portalSessionId", session.isImpersonation)
}

/** True once [body] carries a fresh authenticator code or passkey assertion of the user's own. */
private fun proven(
    body: JsonObject,
    portal: ReauthContext,
    mfaService: MfaService,
    webAuthnService: WebAuthnService,
    ipAddress: String,
    userAgent: String?,
): Boolean {
    val code = (body["code"] as? JsonPrimitive)?.contentOrNull?.trim()
    val credential = body["credential"]
    return when {
        !code.isNullOrEmpty() ->
            mfaService.verifyTotp(
                portal.userId,
                code,
                ipAddress,
                userAgent,
                PROOF_PURPOSE,
            ) is MfaResult.Success
        credential != null -> {
            val challenge = signedChallengeOf(credential) ?: return false
            webAuthnService.finishSecondFactor(
                userId = portal.userId,
                tenant = portal.tenant,
                pendingSignIn = portal.binding,
                challenge = challenge,
                request = AuthenticationFinishRequest(credential.toString()),
                purpose = PROOF_PURPOSE,
            ) is WebAuthnResult.Success
        }
        else -> false
    }
}
