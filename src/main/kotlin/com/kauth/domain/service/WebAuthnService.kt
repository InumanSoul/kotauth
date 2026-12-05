package com.kauth.domain.service

import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.FactorChange
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnChallenge
import com.kauth.domain.model.WebAuthnChallengePurpose
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.model.by
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.RelyingPartyAdapter
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WebAuthnChallengeRepository
import com.kauth.domain.port.WebAuthnCredentialRepository
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant

class WebAuthnService(
    private val credentialRepository: WebAuthnCredentialRepository,
    private val relyingParty: RelyingPartyAdapter,
    private val challenges: WebAuthnChallengeRepository,
    /** Per-IP limit on starting a sign-in challenge, so a caller can't store challenges without a bound. */
    private val startLimiter: RateLimiterPort,
    /** Per pending user limit on starting a second-factor challenge, keyed `{slug}:{userId}`. */
    private val secondFactorStartLimiter: RateLimiterPort,
    private val secretKey: String,
    private val auditLog: AuditLogPort,
    private val userRepository: UserRepository,
    private val tenantRepository: TenantRepository? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val factorChangeNotifier: FactorChangeNotifier? = null,
    private val recoveryCodes: RecoveryCodeLifecycle? = null,
) {
    /**
     * Derives a stable 32-byte user handle for WebAuthn from the tenant + user + secret key.
     * The handle is deterministic and opaque — it does not reveal the user's database ID.
     */
    fun deriveUserHandle(
        tenantId: TenantId,
        userId: UserId,
    ): ByteArray {
        val input = "${tenantId.value}:${userId.value}:$secretKey".toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(input)
    }

    fun startRegistration(
        user: User,
        tenant: Tenant,
    ): WebAuthnResult<RegistrationOptions> {
        if (!tenant.passkeysEnabled) return WebAuthnResult.Failure(WebAuthnError.PasskeysDisabledForTenant)
        val userId = requireNotNull(user.id) { "user must be persisted before passkey operations" }
        val existing = credentialRepository.findByUserId(userId, tenant.id)
        val excludeIds = existing.map { it.credentialId }
        val userHandle = deriveUserHandle(tenant.id, userId)
        val (optionsJson, challenge) =
            relyingParty.startRegistration(
                userHandle = userHandle,
                username = user.username,
                displayName = user.fullName.ifBlank { user.username },
                excludeCredentialIds = excludeIds,
            )
        return WebAuthnResult.Success(RegistrationOptions(optionsJson, challenge))
    }

    fun finishRegistration(
        user: User,
        tenant: Tenant,
        creationOptionsJson: String,
        request: RegistrationFinishRequest,
    ): WebAuthnResult<WebAuthnCredential> {
        if (!tenant.passkeysEnabled) return WebAuthnResult.Failure(WebAuthnError.PasskeysDisabledForTenant)
        val userId = requireNotNull(user.id) { "user must be persisted before passkey operations" }
        val parsed =
            try {
                relyingParty.finishRegistration(creationOptionsJson, request.credentialJson, tenant.publicBaseUrl)
            } catch (e: Exception) {
                return WebAuthnResult.Failure(WebAuthnError.VerificationFailed(e.message ?: "verification failed"))
            }
        val credential =
            WebAuthnCredential(
                userId = userId,
                tenantId = tenant.id,
                credentialId = parsed.credentialId,
                publicKeyCose = parsed.publicKeyCose,
                signCounter = parsed.signCounter,
                aaguid = parsed.aaguid,
                transports = parsed.transports,
                name = request.name.trim().take(64),
                backupEligible = parsed.backupEligible,
                backupState = parsed.backupState,
                createdAt = Instant.now(clock),
                lastUsedAt = null,
            )
        val saved = credentialRepository.save(credential)
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.PASSKEY_ENROLLED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("credentialId" to saved.id.toString()),
            ),
        )
        factorChangeNotifier?.notify(userId, tenant.id, FactorChange.PASSKEY_ADDED)
        return WebAuthnResult.Success(saved)
    }

    fun startAuthentication(
        tenant: Tenant,
        ipAddress: String,
    ): WebAuthnResult<AuthenticationOptions> {
        if (!tenant.passkeysEnabled) return WebAuthnResult.Failure(WebAuthnError.PasskeysDisabledForTenant)
        if (!startLimiter.isAllowed(ipAddress)) return limited(startLimiter)
        val (optionsJson, challenge) = relyingParty.startAssertion()
        hold(challenge, tenant, WebAuthnChallengePurpose.SIGN_IN, userId = null, binding = null, optionsJson)
        return WebAuthnResult.Success(AuthenticationOptions(optionsJson, challenge))
    }

    /**
     * Verifies a passkey assertion. Yubico's [finishAssertion] internally calls the
     * injected CredentialRepository bridge (Task 6) to fetch the stored credential
     * during cryptographic verification — no pre-fetch needed here.
     * After verification, the credential is looked up by credentialId for tenant
     * match enforcement, user resolution, and sign-counter update.
     *
     * [challenge] is the one [startAuthentication] issued. It is consumed before verification, so
     * it answers at most one finish, whatever the outcome.
     */
    fun finishAuthentication(
        tenant: Tenant,
        challenge: String,
        request: AuthenticationFinishRequest,
    ): WebAuthnResult<AuthenticationOutcome> {
        if (!tenant.passkeysEnabled) return WebAuthnResult.Failure(WebAuthnError.PasskeysDisabledForTenant)
        val held =
            consume(challenge, tenant, WebAuthnChallengePurpose.SIGN_IN, userId = null, binding = null)
                ?: run {
                    auditLog.record(
                        AuditEvent(
                            tenantId = tenant.id,
                            userId = null,
                            clientId = null,
                            eventType = AuditEventType.PASSKEY_AUTH_FAILED,
                            ipAddress = null,
                            userAgent = null,
                            details = mapOf("reason" to UNKNOWN_CHALLENGE),
                        ),
                    )
                    return WebAuthnResult.Failure(WebAuthnError.InvalidChallenge)
                }

        val assertion =
            try {
                relyingParty.finishAssertion(held.requestJson, request.credentialJson, tenant.publicBaseUrl)
            } catch (e: Exception) {
                auditLog.record(
                    AuditEvent(
                        tenantId = tenant.id,
                        userId = null,
                        clientId = null,
                        eventType = AuditEventType.PASSKEY_AUTH_FAILED,
                        ipAddress = null,
                        userAgent = null,
                        details = mapOf("reason" to (e.message ?: "verification failed")),
                    ),
                )
                return WebAuthnResult.Failure(WebAuthnError.VerificationFailed(e.message ?: "verification failed"))
            }

        val stored =
            credentialRepository.findByCredentialId(assertion.credentialId)
                ?: return WebAuthnResult.Failure(WebAuthnError.CredentialNotFound)

        if (stored.tenantId != tenant.id) return WebAuthnResult.Failure(WebAuthnError.TenantMismatch)

        counterReplay(stored, assertion.newSignCounter, tenant.id)?.let { return it }

        val user =
            userRepository.findById(stored.userId, tenant.id)
                ?: return WebAuthnResult.Failure(WebAuthnError.CredentialNotFound)

        if (!user.enabled) return WebAuthnResult.Failure(WebAuthnError.UserDisabled)

        credentialRepository.updateCounter(stored.id!!, assertion.newSignCounter, Instant.now(clock))
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = stored.userId,
                clientId = null,
                eventType = AuditEventType.PASSKEY_AUTH_SUCCESS,
                ipAddress = null,
                userAgent = null,
                details =
                    mapOf(
                        "credentialId" to stored.id.toString(),
                        "userVerified" to assertion.userVerified.toString(),
                    ),
            ),
        )

        return WebAuthnResult.Success(AuthenticationOutcome(stored.userId, stored, assertion.userVerified))
    }

    /**
     * A passkey asked for as the second factor of [userId]'s sign-in: only their own credentials
     * are allowed and user verification is required (ADR-34).
     */
    fun startSecondFactor(
        userId: UserId,
        tenant: Tenant,
        pendingSignIn: String,
    ): WebAuthnResult<AuthenticationOptions> {
        if (!tenant.passkeysEnabled) return WebAuthnResult.Failure(WebAuthnError.PasskeysDisabledForTenant)
        // A pending sign-in lasts 300 s and could otherwise start any number of challenges.
        if (!secondFactorStartLimiter.isAllowed("${tenant.slug}:${userId.value}")) {
            return limited(secondFactorStartLimiter)
        }
        val own = credentialRepository.findByUserId(userId, tenant.id)
        if (own.isEmpty()) return WebAuthnResult.Failure(WebAuthnError.CredentialNotFound)
        val (optionsJson, challenge) = relyingParty.startSecondFactorAssertion(own.map { it.credentialId })
        hold(challenge, tenant, WebAuthnChallengePurpose.SECOND_FACTOR, userId, pendingSignIn, optionsJson)
        return WebAuthnResult.Success(AuthenticationOptions(optionsJson, challenge))
    }

    /**
     * Verifies the answer to a [startSecondFactor] challenge. [challenge] must have been issued for
     * [userId]'s [pendingSignIn] and is consumed before verification, so it answers at most once.
     * It passes only for one of [userId]'s own credentials, with user verification.
     */
    fun finishSecondFactor(
        userId: UserId,
        tenant: Tenant,
        pendingSignIn: String,
        challenge: String,
        request: AuthenticationFinishRequest,
        purpose: String? = null,
    ): WebAuthnResult<AuthenticationOutcome> {
        if (!tenant.passkeysEnabled) return WebAuthnResult.Failure(WebAuthnError.PasskeysDisabledForTenant)
        val failed = { error: WebAuthnError, reason: String ->
            recordSecondFactorFailure(tenant.id, userId, reason)
            WebAuthnResult.Failure(error)
        }
        val held =
            consume(challenge, tenant, WebAuthnChallengePurpose.SECOND_FACTOR, userId, pendingSignIn)
                ?: return failed(WebAuthnError.InvalidChallenge, UNKNOWN_CHALLENGE)
        val assertion =
            try {
                relyingParty.finishAssertion(held.requestJson, request.credentialJson, tenant.publicBaseUrl)
            } catch (e: Exception) {
                val reason = e.message ?: "verification failed"
                return failed(WebAuthnError.VerificationFailed(reason), reason)
            }
        val stored = credentialRepository.findByCredentialId(assertion.credentialId)
        if (stored == null || stored.tenantId != tenant.id || stored.userId != userId) {
            return failed(WebAuthnError.CredentialNotFound, "not the user's credential")
        }
        if (!assertion.userVerified) return failed(WebAuthnError.UserVerificationRequired, "no user verification")
        counterReplay(stored, assertion.newSignCounter, tenant.id)?.let { return it }
        val user = userRepository.findById(userId, tenant.id)
        if (user == null || !user.enabled) return failed(WebAuthnError.UserDisabled, "user disabled")

        credentialRepository.updateCounter(stored.id!!, assertion.newSignCounter, Instant.now(clock))
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.MFA_CHALLENGE_SUCCESS,
                ipAddress = null,
                userAgent = null,
                details =
                    mapOf("method" to "passkey", "credentialId" to stored.id.toString()) +
                        listOfNotNull(purpose?.let { "purpose" to it }),
            ),
        )
        return WebAuthnResult.Success(AuthenticationOutcome(userId, stored, assertion.userVerified))
    }

    private fun limited(limiter: RateLimiterPort) =
        WebAuthnResult.Failure(WebAuthnError.RateLimited(Duration.ofSeconds(limiter.windowSeconds)))

    /** Removes challenges past their lifetime; run by the periodic cleanup. */
    fun purgeExpiredChallenges(): Int = challenges.deleteExpired(Instant.now(clock))

    private fun hold(
        challenge: String,
        tenant: Tenant,
        purpose: WebAuthnChallengePurpose,
        userId: UserId?,
        binding: String?,
        requestJson: String,
    ) {
        challenges.save(
            WebAuthnChallenge(
                challengeHash = challengeHash(challenge),
                tenantId = tenant.id,
                purpose = purpose,
                userId = userId,
                binding = binding,
                requestJson = requestJson,
                expiresAt = Instant.now(clock).plus(WEBAUTHN_CHALLENGE_TTL),
            ),
        )
    }

    private fun consume(
        challenge: String,
        tenant: Tenant,
        purpose: WebAuthnChallengePurpose,
        userId: UserId?,
        binding: String?,
    ): WebAuthnChallenge? =
        challenges.consume(challengeHash(challenge), tenant.id, purpose, userId, binding, Instant.now(clock))

    private fun recordSecondFactorFailure(
        tenantId: TenantId,
        userId: UserId,
        reason: String,
    ) {
        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.MFA_CHALLENGE_FAILED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("method" to "passkey", "reason" to reason),
            ),
        )
    }

    /** A sign counter that went backwards: the credential is removed as cloned (WebAuthn §6.1.1). */
    private fun counterReplay(
        stored: WebAuthnCredential,
        newSignCounter: Long,
        tenantId: TenantId,
    ): WebAuthnResult.Failure? {
        if (newSignCounter > stored.signCounter || stored.signCounter == 0L) return null
        val removed = credentialRepository.delete(stored.id!!, stored.userId)
        val codesRevoked = if (removed) recoveryCodes?.drop(stored.userId, tenantId) ?: 0 else 0
        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = stored.userId,
                clientId = null,
                eventType = AuditEventType.PASSKEY_REPLAY_REJECTED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("credentialId" to stored.id.toString(), "recoveryCodesRevoked" to "$codesRevoked"),
            ),
        )
        return WebAuthnResult.Failure(WebAuthnError.CounterReplayDetected)
    }

    fun listForUser(
        userId: UserId,
        tenantId: TenantId,
    ): List<WebAuthnCredential> = credentialRepository.findByUserId(userId, tenantId)

    /** Every user of [tenantId] with at least one passkey, in one query. */
    fun usersWithPasskey(tenantId: TenantId): Set<UserId> = credentialRepository.findUserIdsWithCredential(tenantId)

    fun rename(
        userId: UserId,
        credentialPk: Long,
        newName: String,
    ): WebAuthnResult<Unit> {
        val trimmed = newName.trim().take(64)
        if (trimmed.isBlank()) return WebAuthnResult.Failure(WebAuthnError.VerificationFailed("name required"))
        return if (credentialRepository.rename(credentialPk, userId, trimmed)) {
            WebAuthnResult.Success(Unit)
        } else {
            WebAuthnResult.Failure(WebAuthnError.CredentialNotFound)
        }
    }

    /**
     * Removes one passkey of [userId] in [tenantId], and with it every recovery code of theirs.
     * Succeeds with how many unused codes stopped working. [byAdmin] marks a removal by an
     * administrator in the email to the user.
     */
    fun revoke(
        userId: UserId,
        credentialPk: Long,
        tenantId: TenantId,
        byAdmin: Boolean = false,
        actor: AuditActor? = null,
    ): WebAuthnResult<Int> {
        if (credentialRepository.findById(credentialPk)?.tenantId != tenantId) {
            return WebAuthnResult.Failure(WebAuthnError.CredentialNotFound)
        }
        val tenant = tenantRepository?.findById(tenantId)
        if (tenant != null && !tenant.securityConfig.passwordLoginEnabled) {
            val remaining = credentialRepository.findByUserId(userId, tenantId)
            if (remaining.size == 1 && remaining.first().id == credentialPk) {
                return WebAuthnResult.Failure(WebAuthnError.CannotRevokeLast)
            }
        }
        return if (credentialRepository.delete(credentialPk, userId)) {
            val codesRevoked = recoveryCodes?.drop(userId, tenantId) ?: 0
            auditLog.record(
                AuditEvent(
                    tenantId = tenantId,
                    userId = userId,
                    clientId = null,
                    eventType = AuditEventType.PASSKEY_REVOKED,
                    ipAddress = null,
                    userAgent = null,
                    details = mapOf("credentialId" to "$credentialPk", "recoveryCodesRevoked" to "$codesRevoked"),
                ),
            )
            if (actor != null) {
                auditLog.record(
                    AuditEvent(
                        tenantId = tenantId,
                        userId = userId,
                        clientId = null,
                        eventType = AuditEventType.PASSKEY_ADMIN_REVOKED,
                        ipAddress = null,
                        userAgent = null,
                        details =
                            mapOf(
                                "targetUser" to userId.value.toString(),
                                "credentialId" to credentialPk.toString(),
                            ),
                    ).by(actor),
                )
            }
            val change = if (byAdmin) FactorChange.PASSKEY_REMOVED_BY_ADMIN else FactorChange.PASSKEY_REMOVED
            factorChangeNotifier?.notify(userId, tenantId, change)
            WebAuthnResult.Success(codesRevoked)
        } else {
            WebAuthnResult.Failure(WebAuthnError.CredentialNotFound)
        }
    }

    fun adminResetAll(
        tenantId: TenantId,
        userId: UserId,
        actor: AuditActor? = null,
    ): WebAuthnResult<Int> {
        val count = credentialRepository.deleteAllByUserId(userId, tenantId)
        val codesRevoked = if (count > 0) recoveryCodes?.drop(userId, tenantId) ?: 0 else 0
        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.PASSKEY_ADMIN_RESET_ALL,
                ipAddress = null,
                userAgent = null,
                details =
                    mapOf(
                        "targetUser" to userId.value.toString(),
                        "count" to count.toString(),
                        "recoveryCodesRevoked" to codesRevoked.toString(),
                    ),
            ).by(actor),
        )
        if (count > 0) factorChangeNotifier?.notify(userId, tenantId, FactorChange.PASSKEYS_RESET_BY_ADMIN)
        return WebAuthnResult.Success(count)
    }
}

/**
 * Passkey sign-in challenges one IP may start per minute. Autofill starts one on every sign-in
 * page load, hence well above the sign-in attempt limits.
 */
const val PASSKEY_START_LIMIT_PER_MINUTE = 30

/** Second-factor passkey challenges one pending user may start in the window below. */
const val PASSKEY_SECOND_FACTOR_START_LIMIT = 10

const val PASSKEY_SECOND_FACTOR_START_WINDOW_SECONDS = 300L

/** How long an assertion challenge can be answered: the ceremony's timeout and the MFA step's lifetime. */
val WEBAUTHN_CHALLENGE_TTL: Duration = Duration.ofSeconds(300)

private const val UNKNOWN_CHALLENGE = "unknown, expired or already used challenge"

/** The stored key of a challenge: SHA-256 of its base64url form, without padding. */
internal fun challengeHash(challenge: String): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(challenge.trimEnd('=').toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

sealed class WebAuthnResult<out T> {
    data class Success<T>(
        val value: T,
    ) : WebAuthnResult<T>()

    data class Failure(
        val error: WebAuthnError,
    ) : WebAuthnResult<Nothing>()
}

sealed class WebAuthnError {
    data object InvalidChallenge : WebAuthnError()

    data object CredentialNotFound : WebAuthnError()

    data object CounterReplayDetected : WebAuthnError()

    data object UserDisabled : WebAuthnError()

    data object TenantDisabled : WebAuthnError()

    data object TenantMismatch : WebAuthnError()

    data object PasskeysDisabledForTenant : WebAuthnError()

    data object UserVerificationRequired : WebAuthnError()

    data class VerificationFailed(
        val reason: String,
    ) : WebAuthnError()

    data class RateLimited(
        val retryAfter: java.time.Duration,
    ) : WebAuthnError()

    data object CannotRevokeLast : WebAuthnError()
}

/**
 * Outcome of a successful passkey authentication.
 * [userId] and [credential] identify who authenticated with which device.
 * [userVerified] reflects whether the authenticator performed user verification (PIN/biometric).
 */
data class AuthenticationOutcome(
    val userId: UserId,
    val credential: WebAuthnCredential,
    val userVerified: Boolean,
)

data class RegistrationOptions(
    val publicKeyOptionsJson: String,
    val challenge: String,
)

data class AuthenticationOptions(
    val publicKeyOptionsJson: String,
    val challenge: String,
)

data class RegistrationFinishRequest(
    val credentialJson: String,
    val name: String,
)

data class AuthenticationFinishRequest(
    val credentialJson: String,
)
