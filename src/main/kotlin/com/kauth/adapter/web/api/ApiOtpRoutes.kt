package com.kauth.adapter.web.api

import com.kauth.adapter.web.auth.MfaGate
import com.kauth.adapter.web.auth.MfaStep
import com.kauth.adapter.web.auth.signedChallengeOf
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.SecondFactor
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.service.AuthenticationFinishRequest
import com.kauth.domain.service.EmailOtpService
import com.kauth.domain.service.MfaError
import com.kauth.domain.service.MfaResult
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OtpCodeResult
import com.kauth.domain.service.OtpError
import com.kauth.domain.service.OtpSendResult
import com.kauth.domain.service.OtpVerifyResult
import com.kauth.domain.service.WebAuthnError
import com.kauth.domain.service.WebAuthnResult
import com.kauth.domain.service.WebAuthnService
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.format.DateTimeFormatter

private const val CONSTANT_TIME_TARGET_MS = 800L
private const val PER_EMAIL_RATE_PREFIX = "otp_email"
private const val PER_IP_RATE_PREFIX = "otp_ip"
private const val MFA_TOKEN_PURPOSE = "otp-mfa"
private const val MFA_TOKEN_FIELDS = 5
private const val MFA_TOKEN_TTL_SECONDS = 300L
private const val TOTP_LENGTH = 6
private const val MFA_REQUIRED_DETAIL = "Send a TOTP or recovery code with this mfaToken to verify-mfa."
private const val MFA_REQUIRED_PASSKEY_DETAIL =
    "Answer with this mfaToken: a passkey at mfa/passkey/start and finish, or a code at verify-mfa."

/**
 * What the email-code API needs to ask for the second factor. Without [encryptionService] it
 * cannot hand out an MFA token, so a user who owes the second factor is refused, never let through.
 * Without [webAuthnService] it cannot run the passkey step, and [gate] must not offer one.
 */
internal class OtpApiMfa(
    val gate: MfaGate,
    val mfaService: MfaService,
    val tenantRepository: TenantRepository,
    val encryptionService: EncryptionService?,
    val limiter: RateLimiterPort,
    val webAuthnService: WebAuthnService? = null,
)

internal fun Route.apiOtpRoutes(
    emailOtpService: EmailOtpService,
    perEmailLimiter: RateLimiterPort,
    perIpLimiter: RateLimiterPort,
    mfa: OtpApiMfa,
) {
    route("/auth") {
        post("/send-otp") {
            requireScope(call, ApiScope.AUTH_SEND_OTP) ?: return@post
            val tenantSlug = call.tenantSlugOrRespond() ?: return@post
            val body = call.receive<SendOtpRequest>()
            val normalizedEmail = body.email.trim().lowercase()
            if (normalizedEmail.isBlank() || "@" !in normalizedEmail) {
                return@post call.respondProblem(
                    HttpStatusCode.BadRequest,
                    "Invalid email",
                    "A non-empty email address is required.",
                )
            }
            val ip = call.request.origin.remoteAddress

            if (!perEmailLimiter.isAllowed("$PER_EMAIL_RATE_PREFIX:$tenantSlug:$normalizedEmail") ||
                !perIpLimiter.isAllowed("$PER_IP_RATE_PREFIX:$ip")
            ) {
                return@post call.respondProblem(
                    HttpStatusCode.TooManyRequests,
                    "Rate limit exceeded",
                    "Too many OTP requests. Wait a few minutes before retrying.",
                )
            }

            constantTimePadded {
                when (
                    val result =
                        emailOtpService.sendOtp(
                            tenantSlug = tenantSlug,
                            email = normalizedEmail,
                            originatingClientId = body.originatingClientId,
                            resources = body.resources,
                            ipAddress = ip,
                            scope = body.scope,
                        )
                ) {
                    is OtpSendResult.Success ->
                        call.respond(
                            HttpStatusCode.Accepted,
                            SendOtpResponse(
                                challengeId = result.challengeId,
                                expiresAt = DateTimeFormatter.ISO_INSTANT.format(result.expiresAt),
                            ),
                        )
                    is OtpSendResult.Failure -> call.respondOtpError(result.error)
                }
            }
        }

        post("/verify-otp") {
            requireScope(call, ApiScope.AUTH_VERIFY_OTP) ?: return@post
            val tenantSlug = call.tenantSlugOrRespond() ?: return@post
            val body = call.receive<VerifyOtpRequest>()
            val ip = call.request.origin.remoteAddress

            when (
                val result =
                    emailOtpService.verifyOtp(
                        tenantSlug = tenantSlug,
                        challengeId = body.challengeId,
                        code = body.otp,
                        ipAddress = ip,
                    )
            ) {
                is OtpVerifyResult.Success -> call.continueAfterEmailCode(tenantSlug, result, emailOtpService, mfa)
                is OtpVerifyResult.Failure -> call.respondOtpError(result.error)
            }
        }

        post("/verify-mfa") {
            requireScope(call, ApiScope.AUTH_VERIFY_OTP) ?: return@post
            val tenantSlug = call.tenantSlugOrRespond() ?: return@post
            call.verifySecondFactor(tenantSlug, call.receive<VerifyMfaRequest>(), emailOtpService, mfa)
        }

        passkeyStepRoutes(emailOtpService, mfa)
    }
}

/** A passkey as the second factor after the email code, carried by the `mfaToken` (ADR-34). */
private fun Route.passkeyStepRoutes(
    emailOtpService: EmailOtpService,
    mfa: OtpApiMfa,
) {
    post("/mfa/passkey/start") {
        requireScope(call, ApiScope.AUTH_VERIFY_OTP) ?: return@post
        val tenantSlug = call.tenantSlugOrRespond() ?: return@post
        call.startPasskeyStep(tenantSlug, call.receive<PasskeyStartRequest>(), emailOtpService, mfa)
    }

    post("/mfa/passkey/finish") {
        requireScope(call, ApiScope.AUTH_VERIFY_OTP) ?: return@post
        val tenantSlug = call.tenantSlugOrRespond() ?: return@post
        call.finishPasskeyStep(tenantSlug, call.receive<PasskeyFinishRequest>(), emailOtpService, mfa)
    }
}

private suspend fun ApplicationCall.tenantSlugOrRespond(): String? =
    parameters["tenantSlug"] ?: run {
        respondProblem(HttpStatusCode.BadRequest, "Missing tenant slug", "tenantSlug path parameter is required.")
        null
    }

/**
 * The workspace and the sign-in an `mfaToken` names, or null once a refusal has been sent. A
 * sign-in already exchanged or too old is refused here, before any second factor is spent on it.
 */
private suspend fun ApplicationCall.pendingSignIn(
    tenantSlug: String,
    mfaToken: String,
    emailOtpService: EmailOtpService,
    mfa: OtpApiMfa,
): Pair<Tenant, MfaTokenClaims>? {
    val tenant = mfa.tenantRepository.findBySlug(tenantSlug)
    val token = tenant?.let { mfa.readToken(mfaToken, it.id) }
    val refused = token?.let { emailOtpService.exchangeable(tenantSlug, it.challengeId, it.userId) }
    if (token == null || refused == OtpError.InvalidOtp) {
        respondInvalidMfaToken()
        return null
    }
    if (refused != null) {
        respondOtpError(refused)
        return null
    }
    return tenant to token
}

private suspend fun ApplicationCall.respondInvalidMfaToken() =
    respondProblem(
        HttpStatusCode.Unauthorized,
        "Invalid MFA token",
        "invalid_mfa_token: the token is unknown, expired, spent or for another workspace.",
    )

/** Counts an answer against the user's MFA budget, or sends a 429 and returns false. */
private suspend fun ApplicationCall.withinMfaBudget(
    tenant: Tenant,
    token: MfaTokenClaims,
    mfa: OtpApiMfa,
): Boolean {
    if (mfa.limiter.isAllowed("mfa:api:${tenant.id.value}:${token.userId.value}")) return true
    respondProblem(
        HttpStatusCode.TooManyRequests,
        "Rate limit exceeded",
        "Too many MFA attempts. Wait a few minutes before retrying.",
    )
    return false
}

/** The passkey step for a user who can answer with one, or null once a 403 has been sent. */
private suspend fun ApplicationCall.passkeyStep(
    tenant: Tenant,
    token: MfaTokenClaims,
    mfa: OtpApiMfa,
): WebAuthnService? {
    val service = mfa.webAuthnService?.takeIf { mfa.gate.secondFactorFor(token.userId, tenant).acceptsPasskey }
    if (service == null) respondPasskeyNotAllowed()
    return service
}

private suspend fun ApplicationCall.respondPasskeyNotAllowed() =
    respondProblem(
        HttpStatusCode.Forbidden,
        "Passkey not allowed",
        "passkey_not_allowed: passkeys are off in this workspace or the user has none.",
    )

private suspend fun ApplicationCall.startPasskeyStep(
    tenantSlug: String,
    body: PasskeyStartRequest,
    emailOtpService: EmailOtpService,
    mfa: OtpApiMfa,
) {
    val (tenant, token) = pendingSignIn(tenantSlug, body.mfaToken, emailOtpService, mfa) ?: return
    val webAuthn = passkeyStep(tenant, token, mfa) ?: return
    // Starts are limited per user by the service, as on the hosted challenge page (ADR-34).
    when (val result = webAuthn.startSecondFactor(token.userId, tenant, token.passkeyBinding)) {
        is WebAuthnResult.Success -> respondText(result.value.publicKeyOptionsJson, ContentType.Application.Json)
        is WebAuthnResult.Failure -> respondPasskeyFailure(result.error)
    }
}

private suspend fun ApplicationCall.finishPasskeyStep(
    tenantSlug: String,
    body: PasskeyFinishRequest,
    emailOtpService: EmailOtpService,
    mfa: OtpApiMfa,
) {
    val (tenant, token) = pendingSignIn(tenantSlug, body.mfaToken, emailOtpService, mfa) ?: return
    if (!withinMfaBudget(tenant, token, mfa)) return
    val webAuthn = passkeyStep(tenant, token, mfa) ?: return
    val challenge =
        signedChallengeOf(body.credential)
            ?: return respondProblem(HttpStatusCode.BadRequest, "Invalid credential", "invalid_credential")
    val result =
        webAuthn.finishSecondFactor(
            userId = token.userId,
            tenant = tenant,
            pendingSignIn = token.passkeyBinding,
            challenge = challenge,
            request = AuthenticationFinishRequest(body.credential.toString()),
        )
    when (result) {
        is WebAuthnResult.Failure -> respondPasskeyFailure(result.error)
        is WebAuthnResult.Success ->
            respondExchange(
                emailOtpService.issueAuthorizationCode(tenantSlug, token.challengeId, token.userId) {
                    AuthMethods.withPasskeySecondFactor(it, result.value.credential.backupEligible)
                },
            )
    }
}

private suspend fun ApplicationCall.respondPasskeyFailure(error: WebAuthnError) {
    when (error) {
        is WebAuthnError.RateLimited -> {
            response.headers.append(HttpHeaders.RetryAfter, error.retryAfter.seconds.toString())
            respondProblem(
                HttpStatusCode.TooManyRequests,
                "Rate limit exceeded",
                "Too many passkey starts. Wait a few minutes before retrying.",
            )
        }
        WebAuthnError.PasskeysDisabledForTenant -> respondPasskeyNotAllowed()
        else ->
            respondProblem(
                HttpStatusCode.UnprocessableEntity,
                "Invalid passkey",
                "invalid_passkey: the passkey answer was refused. Start the passkey step again.",
            )
    }
}

private suspend fun ApplicationCall.verifySecondFactor(
    tenantSlug: String,
    body: VerifyMfaRequest,
    emailOtpService: EmailOtpService,
    mfa: OtpApiMfa,
) {
    val (tenant, token) = pendingSignIn(tenantSlug, body.mfaToken, emailOtpService, mfa) ?: return
    if (!withinMfaBudget(tenant, token, mfa)) return
    val code = body.code.trim()
    val verified =
        if (code.length == TOTP_LENGTH && code.all { it.isDigit() }) {
            mfa.mfaService.verifyTotp(token.userId, code)
        } else {
            mfa.mfaService.verifyRecoveryCode(token.userId, code)
        }
    when (verified) {
        is MfaResult.Failure ->
            if (verified.error is MfaError.TotpLocked) {
                respondProblem(
                    HttpStatusCode.TooManyRequests,
                    "MFA locked",
                    "mfa_locked: too many failed codes. Try later or use a recovery code.",
                )
            } else {
                respondProblem(HttpStatusCode.UnprocessableEntity, "Invalid code", "invalid_mfa_code")
            }
        is MfaResult.Success ->
            respondExchange(
                emailOtpService.issueAuthorizationCode(
                    tenantSlug,
                    token.challengeId,
                    token.userId,
                    AuthMethods::withSecondFactor,
                ),
            )
    }
}

private suspend fun ApplicationCall.continueAfterEmailCode(
    tenantSlug: String,
    verified: OtpVerifyResult.Success,
    emailOtpService: EmailOtpService,
    mfa: OtpApiMfa,
) {
    val tenant = mfa.tenantRepository.findBySlug(tenantSlug) ?: return respondOtpError(OtpError.TenantNotFound)
    when (mfa.gate.stepFor(verified.userId, tenant, verified.originatingClientId)) {
        MfaStep.PROCEED ->
            respondCode(emailOtpService.issueAuthorizationCode(tenantSlug, verified.challengeId, verified.userId))
        MfaStep.ENROLLMENT_REQUIRED ->
            respondProblem(
                HttpStatusCode.Forbidden,
                "MFA enrollment required",
                "mfa_enrollment_required: this workspace requires MFA and the user has not enrolled.",
            )
        MfaStep.CHALLENGE -> {
            val factor = mfa.gate.secondFactorFor(verified.userId, tenant)
            val expiresAt = Instant.now().plusSeconds(MFA_TOKEN_TTL_SECONDS)
            val token =
                mfa.issueToken(tenant.id, verified.userId, verified.challengeId, expiresAt)
                    ?: return respondProblem(
                        HttpStatusCode.ServiceUnavailable,
                        "MFA unavailable",
                        "This server cannot complete the second factor over the API.",
                    )
            response.headers.append(HttpHeaders.ContentType, "application/problem+json")
            respond(
                HttpStatusCode.Forbidden,
                MfaRequiredProblem(
                    type = "https://kotauth.dev/errors/403",
                    title = "MFA required",
                    status = HttpStatusCode.Forbidden.value,
                    detail = if (factor.acceptsPasskey) MFA_REQUIRED_PASSKEY_DETAIL else MFA_REQUIRED_DETAIL,
                    error = "mfa_required",
                    mfaToken = token,
                    mfaRequirements = mfa.requirementsFor(factor, verified.userId, tenant),
                    expiresAt = DateTimeFormatter.ISO_INSTANT.format(expiresAt),
                ),
            )
        }
    }
}

/**
 * What the user can answer the second factor with. An authenticator app always lists the recovery
 * code, as before; a passkey alone lists it only while the user holds unused codes.
 */
private fun OtpApiMfa.requirementsFor(
    factor: SecondFactor,
    userId: UserId,
    tenant: Tenant,
): List<String> =
    listOfNotNull(
        "otp".takeIf { factor.acceptsCode },
        "passkey".takeIf { factor.acceptsPasskey },
        "recovery-code".takeIf { factor.acceptsCode || mfaService.recoveryCodesLeft(userId, tenant.id) > 0 },
    )

/** The code for a second factor that passed; a concurrent exchange that lost finds the token spent. */
private suspend fun ApplicationCall.respondExchange(result: OtpCodeResult) {
    if (result is OtpCodeResult.Failure && result.error == OtpError.InvalidOtp) return respondInvalidMfaToken()
    respondCode(result)
}

private suspend fun ApplicationCall.respondCode(result: OtpCodeResult) {
    when (result) {
        is OtpCodeResult.Success ->
            respond(
                HttpStatusCode.OK,
                VerifyOtpResponse(
                    authorizationCode = result.authorizationCode,
                    expiresAt = DateTimeFormatter.ISO_INSTANT.format(result.codeExpiresAt),
                    redirectUri = result.redirectUri,
                ),
            )
        is OtpCodeResult.Failure -> respondOtpError(result.error)
    }
}

private class MfaTokenClaims(
    val userId: UserId,
    val challengeId: String,
) {
    /** Ties a passkey challenge to this one sign-in. */
    val passkeyBinding: String get() = "api:$challengeId"
}

private fun OtpApiMfa.issueToken(
    tenantId: TenantId,
    userId: UserId,
    challengeId: String,
    expiresAt: Instant,
): String? =
    encryptionService?.signCookie(
        listOf(MFA_TOKEN_PURPOSE, tenantId.value, userId.value, challengeId, expiresAt.epochSecond).joinToString("|"),
    )

private fun OtpApiMfa.readToken(
    token: String,
    tenantId: TenantId,
): MfaTokenClaims? {
    val parts = encryptionService?.verifyCookie(token)?.split("|") ?: return null
    if (parts.size != MFA_TOKEN_FIELDS || parts[0] != MFA_TOKEN_PURPOSE) return null
    if (parts[1].toIntOrNull() != tenantId.value) return null
    val expiresAt = parts[4].toLongOrNull() ?: return null
    if (Instant.now().epochSecond > expiresAt) return null
    val userId = parts[2].toIntOrNull() ?: return null
    return MfaTokenClaims(UserId(userId), parts[3])
}

private suspend fun constantTimePadded(block: suspend () -> Unit) {
    val start = System.nanoTime()
    block()
    val elapsed = (System.nanoTime() - start) / 1_000_000
    val remaining = CONSTANT_TIME_TARGET_MS - elapsed
    if (remaining > 0) delay(remaining)
}

private suspend fun ApplicationCall.respondOtpError(error: OtpError) {
    when (error) {
        OtpError.TenantNotFound ->
            respondProblem(HttpStatusCode.NotFound, "Tenant not found", "No workspace with that slug exists.")
        OtpError.ChallengeExpired ->
            respondProblem(HttpStatusCode.Gone, "Challenge expired", "Request a new code.")
        OtpError.InvalidOtp ->
            respondProblem(HttpStatusCode.UnprocessableEntity, "Invalid code", error.code)
        OtpError.TooManyAttempts ->
            respondProblem(HttpStatusCode.UnprocessableEntity, "Too many attempts", error.code)
        OtpError.InvalidClient ->
            respondProblem(
                HttpStatusCode.UnprocessableEntity,
                "Invalid client",
                "The originating client is unknown, disabled, or has no redirect URI registered.",
            )
        OtpError.InvalidScope ->
            respondProblem(
                HttpStatusCode.UnprocessableEntity,
                "Invalid scope",
                "The requested scope is not one the originating client may receive for the requested resources.",
            )
    }
}

@Serializable
data class SendOtpRequest(
    val email: String,
    val originatingClientId: String? = null,
    val resources: List<String> = emptyList(),
    val scope: String? = null,
)

@Serializable
data class SendOtpResponse(
    val challengeId: String,
    val expiresAt: String,
)

@Serializable
data class VerifyOtpRequest(
    val challengeId: String,
    val otp: String,
)

@Serializable
data class VerifyMfaRequest(
    val mfaToken: String,
    val code: String,
)

@Serializable
data class PasskeyStartRequest(
    val mfaToken: String,
)

@Serializable
data class PasskeyFinishRequest(
    val mfaToken: String,
    val credential: JsonObject,
)

@Serializable
data class MfaRequiredProblem(
    val type: String,
    val title: String,
    val status: Int,
    val detail: String,
    val error: String,
    val mfaToken: String,
    val mfaRequirements: List<String>,
    val expiresAt: String,
)

@Serializable
data class VerifyOtpResponse(
    val authorizationCode: String,
    val expiresAt: String,
    val redirectUri: String,
)
