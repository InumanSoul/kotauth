package com.kauth.domain.service

import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.FactorChange
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaMethod
import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.Role
import com.kauth.domain.model.SecondFactor
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.model.by
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.MfaCounts
import com.kauth.domain.port.MfaOverviewQuery
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.MfaUserFilter
import com.kauth.domain.port.MfaUserRow
import com.kauth.domain.port.PasswordHasher
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WebAuthnCredentialRepository
import com.kauth.domain.util.SecureTokens
import com.kauth.infrastructure.TotpUtil
import java.time.Clock
import java.time.Instant

/**
 * Domain service for MFA operations — enrollment, verification, recovery.
 *
 * Workflow:
 *   1. [beginEnrollment] → generates TOTP secret + QR URI + recovery codes
 *   2. User scans QR in authenticator app
 *   3. [verifyEnrollment] → user submits code from app to prove they have it
 *   4. On login, [verifyTotp] or [verifyRecoveryCode] challenges the second factor
 *
 * Per-tenant MFA policy:
 *   - "optional"        → users can self-enroll via portal
 *   - "required"        → all users must enroll; login blocked until complete
 *   - "required_admins" → only users with admin roles must enroll (future)
 */
class MfaService(
    private val mfaRepository: MfaRepository,
    private val userRepository: UserRepository,
    private val tenantRepository: TenantRepository,
    private val passwordHasher: PasswordHasher,
    private val auditLog: AuditLogPort,
    private val clock: Clock = Clock.systemUTC(),
    private val factorChangeNotifier: FactorChangeNotifier? = null,
    private val passkeys: WebAuthnCredentialRepository? = null,
    private val overview: MfaOverviewQuery? = null,
) {
    companion object {
        /** Number of one-time recovery codes generated per enrollment. */
        const val RECOVERY_CODE_COUNT = 8

        /** Random bytes per recovery code — 8 bytes = 64-bit entropy, rendered as 16 hex chars. */
        const val RECOVERY_CODE_BYTES = 8

        /** Length of each plaintext recovery code (hex chars). */
        const val RECOVERY_CODE_LENGTH = RECOVERY_CODE_BYTES * 2

        /** Consecutive failed TOTP verifications before the enrollment is locked. */
        const val MAX_FAILED_TOTP_ATTEMPTS = 5

        /** Fallback lockout window when the tenant's SecurityConfig is unavailable. */
        const val DEFAULT_LOCKOUT_MINUTES = 15
    }

    // -----------------------------------------------------------------------
    // Enrollment
    // -----------------------------------------------------------------------

    /**
     * Begins TOTP enrollment for a user. Returns the enrollment plus:
     *   - The otpauth:// URI for QR code generation
     *   - Plaintext recovery codes (shown once, then discarded)
     *
     * If the user already has an unverified enrollment, it is replaced.
     * If the user already has a verified enrollment, this fails.
     *
     * With [withRecoveryCodes] false no codes are made yet; [issueRecoveryCodes] makes them once
     * the enrollment is verified, for a flow that shows them at the end.
     */
    fun beginEnrollment(
        userId: UserId,
        tenantId: TenantId,
        issuer: String,
        ipAddress: String? = null,
        userAgent: String? = null,
        withRecoveryCodes: Boolean = true,
    ): MfaResult<EnrollmentResponse> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return MfaResult.Failure(MfaError.UserNotFound)
        val tenant =
            tenantRepository.findById(tenantId)
                ?: return MfaResult.Failure(MfaError.TenantNotFound)

        // Check for existing enrollment
        val existing = mfaRepository.findEnrollmentByUserId(userId)
        if (existing != null && existing.verified) {
            return MfaResult.Failure(MfaError.AlreadyEnrolled)
        }

        // Replace any unverified enrollment
        if (existing != null) {
            mfaRepository.deleteEnrollmentsByUser(userId)
        }

        // Generate TOTP secret
        val secret = TotpUtil.generateSecret()
        val uri =
            TotpUtil.generateUri(
                secret = secret,
                accountName = user.email,
                issuer = issuer.ifBlank { tenant.displayName },
            )

        // Persist enrollment (unverified)
        val enrollment =
            mfaRepository.saveEnrollment(
                MfaEnrollment(
                    userId = userId,
                    tenantId = tenantId,
                    method = MfaMethod.TOTP,
                    secret = secret,
                ),
            )

        // A passkey holder's unused codes already cover this account, so they stay and none are shown.
        val keepsPasskeyCodes =
            hasPasskey(userId, tenantId) && mfaRepository.countUnusedRecoveryCodes(tenantId, userId) > 0
        val plaintextCodes =
            if (withRecoveryCodes && !keepsPasskeyCodes) {
                replaceRecoveryCodes(userId, tenantId)
            } else {
                emptyList()
            }

        record(tenantId, userId, AuditEventType.MFA_ENROLLMENT_STARTED, ipAddress, userAgent)

        return MfaResult.Success(
            EnrollmentResponse(
                enrollment = enrollment,
                totpUri = uri,
                recoveryCodes = plaintextCodes,
            ),
        )
    }

    /**
     * Completes enrollment by verifying that the user can produce a valid TOTP code.
     * After this, the enrollment is active and MFA is enforced for the user.
     */
    fun verifyEnrollment(
        userId: UserId,
        code: String,
        ipAddress: String? = null,
        userAgent: String? = null,
        enrollmentId: Int? = null,
    ): MfaResult<MfaEnrollment> {
        val enrollment =
            mfaRepository
                .findEnrollmentByUserId(userId)
                ?.takeIf { enrollmentId == null || it.id == enrollmentId }
                ?: return MfaResult.Failure(MfaError.NotEnrolled)

        if (enrollment.verified) {
            return MfaResult.Failure(MfaError.AlreadyEnrolled)
        }

        val totpResult = TotpUtil.verify(enrollment.secret, code, clock.millis())
        if (!totpResult.valid) {
            return MfaResult.Failure(MfaError.InvalidCode)
        }

        val verified =
            mfaRepository.updateEnrollment(
                enrollment.copy(
                    verified = true,
                    verifiedAt = Instant.now(clock),
                    lastUsedStep = totpResult.matchedStep,
                ),
            )

        // Update user's mfaEnabled flag
        val user = userRepository.findById(userId, enrollment.tenantId)
        if (user != null) {
            userRepository.update(user.copy(mfaEnabled = true))
        }

        record(enrollment.tenantId, userId, AuditEventType.MFA_ENROLLMENT_VERIFIED, ipAddress, userAgent)
        factorChangeNotifier?.notify(userId, enrollment.tenantId, FactorChange.TOTP_ADDED)

        return MfaResult.Success(verified)
    }

    /**
     * The otpauth:// URI of the user's enrollment [enrollmentId] while it is still unverified, so
     * a setup page can show it again. Null once verified, replaced, or not this user's.
     */
    fun pendingEnrollmentUri(
        userId: UserId,
        tenantId: TenantId,
        enrollmentId: Int,
        issuer: String,
    ): String? {
        val enrollment =
            mfaRepository
                .findEnrollmentByUserId(userId)
                ?.takeIf { it.id == enrollmentId && it.tenantId == tenantId && !it.verified }
                ?: return null
        val user = userRepository.findById(userId, tenantId) ?: return null
        return TotpUtil.generateUri(secret = enrollment.secret, accountName = user.email, issuer = issuer)
    }

    /**
     * Replaces the recovery codes of a user with a verified authenticator app or at least one
     * passkey in [tenantId], and returns the new plaintext codes.
     */
    fun issueRecoveryCodes(
        userId: UserId,
        tenantId: TenantId,
    ): MfaResult<List<String>> {
        if (!hasAuthenticator(userId, tenantId) && !hasPasskey(userId, tenantId)) {
            return MfaResult.Failure(MfaError.NotEnrolled)
        }
        return MfaResult.Success(replaceRecoveryCodes(userId, tenantId))
    }

    /**
     * [issueRecoveryCodes] at the user's own request, once they have proved a second factor again.
     * The event carries how many codes there are, never a code.
     */
    fun regenerateRecoveryCodes(
        userId: UserId,
        tenantId: TenantId,
        ipAddress: String?,
        userAgent: String?,
    ): MfaResult<List<String>> {
        val result = issueRecoveryCodes(userId, tenantId)
        if (result is MfaResult.Success) {
            record(
                tenantId,
                userId,
                AuditEventType.MFA_RECOVERY_CODES_REGENERATED,
                ipAddress,
                userAgent,
                mapOf("remaining" to result.value.size.toString()),
            )
        }
        return result
    }

    /**
     * A replacing set of plaintext codes when the passkey just added is the user's first second
     * factor in [tenantId]: their only passkey and no verified authenticator app. Null otherwise.
     * Called after the passkey is saved, so of two concurrent registrations at most one sees itself
     * alone and issues codes.
     */
    fun recoveryCodesForFirstPasskey(
        userId: UserId,
        tenantId: TenantId,
    ): List<String>? {
        val first = !hasAuthenticator(userId, tenantId) && passkeys?.findByUserId(userId, tenantId)?.size == 1
        return if (first) replaceRecoveryCodes(userId, tenantId) else null
    }

    /** Deletes the user's recovery codes once no second factor is left for them to stand in for. */
    fun dropRecoveryCodesIfUnprotected(
        userId: UserId,
        tenantId: TenantId,
    ) {
        if (!hasAuthenticator(userId, tenantId) && !hasPasskey(userId, tenantId)) {
            mfaRepository.deleteRecoveryCodesByUser(userId)
        }
    }

    /** How many of the user's recovery codes in [tenantId] are still unused. */
    fun recoveryCodesLeft(
        userId: UserId,
        tenantId: TenantId,
    ): Int = mfaRepository.countUnusedRecoveryCodes(tenantId, userId)

    // -----------------------------------------------------------------------
    // Login verification
    // -----------------------------------------------------------------------

    /**
     * Verifies a TOTP code during login. Returns Success(true) on a valid, non-replayed code;
     * Failure(TotpLocked) when the enrollment is in its lockout window; Failure(ReplayRejected)
     * when the code is structurally valid but its time step has already been consumed by an
     * earlier successful verification.
     */
    fun verifyTotp(
        userId: UserId,
        code: String,
        ipAddress: String? = null,
        userAgent: String? = null,
        purpose: String? = null,
    ): MfaResult<Boolean> {
        val enrollment =
            mfaRepository.findEnrollmentByUserId(userId)
                ?: return MfaResult.Failure(MfaError.NotEnrolled)

        if (!enrollment.verified || !enrollment.enabled) {
            return MfaResult.Failure(MfaError.NotEnrolled)
        }

        val now = Instant.now(clock)
        if (enrollment.mfaLockedUntil != null && enrollment.mfaLockedUntil.isAfter(now)) {
            record(
                enrollment.tenantId,
                userId,
                AuditEventType.MFA_CHALLENGE_FAILED,
                ipAddress,
                userAgent,
                mapOf("reason" to "locked"),
            )
            return MfaResult.Failure(MfaError.TotpLocked)
        }

        val totpResult = TotpUtil.verify(enrollment.secret, code, clock.millis())
        val replay =
            totpResult.valid &&
                enrollment.lastUsedStep != null &&
                totpResult.matchedStep!! <= enrollment.lastUsedStep

        if (!totpResult.valid || replay) {
            return recordFailedAttempt(enrollment, userId, ipAddress, userAgent, replay)
        }

        mfaRepository.updateEnrollment(
            enrollment.copy(
                lastUsedStep = totpResult.matchedStep,
                failedMfaAttempts = 0,
                mfaLockedUntil = null,
            ),
        )

        val details = purpose?.let { mapOf("purpose" to it) }.orEmpty()
        record(enrollment.tenantId, userId, AuditEventType.MFA_CHALLENGE_SUCCESS, ipAddress, userAgent, details)
        return MfaResult.Success(true)
    }

    private fun recordFailedAttempt(
        enrollment: MfaEnrollment,
        userId: UserId,
        ipAddress: String?,
        userAgent: String?,
        replay: Boolean,
    ): MfaResult<Boolean> {
        val nextCount = enrollment.failedMfaAttempts + 1
        val shouldLock = nextCount >= MAX_FAILED_TOTP_ATTEMPTS
        val tenant = tenantRepository.findById(enrollment.tenantId)
        val lockMinutes =
            (tenant?.securityConfig?.lockoutDurationMinutes ?: DEFAULT_LOCKOUT_MINUTES).coerceAtLeast(1)
        val lockedUntil = if (shouldLock) Instant.now(clock).plusSeconds(lockMinutes * 60L) else null

        mfaRepository.updateEnrollment(
            enrollment.copy(
                failedMfaAttempts = if (shouldLock) 0 else nextCount,
                mfaLockedUntil = lockedUntil,
            ),
        )

        record(
            enrollment.tenantId,
            userId,
            AuditEventType.MFA_CHALLENGE_FAILED,
            ipAddress,
            userAgent,
            mapOf("reason" to if (replay) "replay" else "invalid"),
        )

        if (shouldLock) {
            record(
                enrollment.tenantId,
                userId,
                AuditEventType.MFA_TOTP_LOCKOUT,
                ipAddress,
                userAgent,
                mapOf("lockout_minutes" to lockMinutes.toString()),
            )
            return MfaResult.Failure(MfaError.TotpLocked)
        }

        return MfaResult.Failure(if (replay) MfaError.ReplayRejected else MfaError.InvalidCode)
    }

    /**
     * Verifies a one-time recovery code during login (when user has lost their
     * authenticator device). The code is consumed and cannot be reused.
     */
    fun verifyRecoveryCode(
        userId: UserId,
        code: String,
        ipAddress: String? = null,
        userAgent: String? = null,
    ): MfaResult<Boolean> {
        val unusedCodes = mfaRepository.findUnusedRecoveryCodes(userId)
        if (unusedCodes.isEmpty()) {
            return MfaResult.Failure(MfaError.NoRecoveryCodesLeft)
        }

        val enrollment = mfaRepository.findEnrollmentByUserId(userId)

        for (stored in unusedCodes) {
            if (passwordHasher.verify(code, stored.codeHash)) {
                mfaRepository.markRecoveryCodeUsed(stored.id!!)

                record(
                    stored.tenantId,
                    userId,
                    AuditEventType.MFA_RECOVERY_CODE_USED,
                    ipAddress,
                    userAgent,
                    mapOf("remaining" to (unusedCodes.size - 1).toString()),
                )
                factorChangeNotifier?.notify(
                    userId,
                    stored.tenantId,
                    FactorChange.RECOVERY_CODE_USED,
                    remainingRecoveryCodes = unusedCodes.size - 1,
                )

                return MfaResult.Success(true)
            }
        }

        record(enrollment?.tenantId, userId, AuditEventType.MFA_CHALLENGE_FAILED, ipAddress, userAgent)

        return MfaResult.Failure(MfaError.InvalidCode)
    }

    // -----------------------------------------------------------------------
    // Disablement
    // -----------------------------------------------------------------------

    /**
     * Disables MFA for a user — removes the authenticator app, and the recovery codes unless a
     * passkey still uses them. [byAdmin] marks a reset by an administrator, which the user is told
     * about as such.
     */
    fun disableMfa(
        userId: UserId,
        tenantId: TenantId,
        ipAddress: String? = null,
        userAgent: String? = null,
        byAdmin: Boolean = false,
        actor: AuditActor? = null,
    ): MfaResult<Unit> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return MfaResult.Success(Unit) // cross-tenant / missing user — no-op, no audit
        val hadActiveFactor = shouldChallengeMfa(userId)

        mfaRepository.deleteEnrollmentsByUser(userId)
        dropRecoveryCodesIfUnprotected(userId, tenantId)
        userRepository.update(user.copy(mfaEnabled = false))

        record(tenantId, userId, AuditEventType.MFA_DISABLED, ipAddress, userAgent)
        if (actor != null && hadActiveFactor) {
            auditLog.record(
                AuditEvent(
                    tenantId = tenantId,
                    userId = userId,
                    clientId = null,
                    eventType = AuditEventType.MFA_ADMIN_RESET,
                    ipAddress = null,
                    userAgent = null,
                    details = mapOf("targetUser" to userId.value.toString()),
                ).by(actor),
            )
        }
        if (hadActiveFactor) {
            val change = if (byAdmin) FactorChange.TOTP_RESET_BY_ADMIN else FactorChange.TOTP_REMOVED
            factorChangeNotifier?.notify(userId, tenantId, change)
        }

        return MfaResult.Success(Unit)
    }

    // -----------------------------------------------------------------------
    // Policy check
    // -----------------------------------------------------------------------

    /**
     * Checks whether the tenant's policy requires MFA of a user holding [userRoles].
     * Returns true if the user must complete MFA enrollment before login can succeed.
     *
     * @param tenantMfaPolicy The tenant's configured MFA policy ("optional", "required",
     *                        "required_admins").
     * @param userRoles       The user's effective roles (direct + group-inherited). Only
     *                        consulted when policy is "required_admins". Pass an empty list
     *                        if roles are not available — the policy will not block login in
     *                        that case (conservative fail-open for the required_admins check).
     */
    fun isMfaRequired(
        tenantMfaPolicy: String,
        userRoles: List<Role> = emptyList(),
    ): Boolean =
        when (tenantMfaPolicy) {
            "required" -> true
            // Only users holding the built-in "admin" role are required to enroll MFA.
            // Effective roles (direct assignments + group inheritance + composite expansion)
            // must be passed by the caller.
            "required_admins" -> userRoles.any { it.name == MFA_ADMIN_ROLE_NAME }
            else -> false // "optional" — users may self-enroll via the portal
        }

    /**
     * Checks if a user needs to be challenged for MFA during login.
     * True if the user has an active, verified TOTP enrollment.
     */
    fun shouldChallengeMfa(userId: UserId): Boolean {
        val enrollment = mfaRepository.findEnrollmentByUserId(userId)
        return enrollment != null && enrollment.verified && enrollment.enabled
    }

    /**
     * The second factors [userId] can answer a sign-in with in [tenant]. A passkey counts only
     * while the workspace has passkeys on (ADR-34).
     */
    fun secondFactorFor(
        userId: UserId,
        tenant: Tenant,
    ): SecondFactor {
        val enrollment = mfaRepository.findEnrollmentByUserId(userId)
        val authenticator =
            enrollment != null && enrollment.verified && enrollment.enabled && enrollment.tenantId == tenant.id
        val passkey = tenant.passkeysEnabled && passkeys?.findByUserId(userId, tenant.id)?.isNotEmpty() == true
        return SecondFactor.of(code = authenticator, passkey = passkey)
    }

    /** Who in [tenant] has which second factor and whom each policy would affect, with passkeys counting or not. */
    fun policyImpact(
        tenant: Tenant,
        passkeysCount: Boolean = tenant.passkeysEnabled,
    ): MfaCounts = overview?.counts(tenant.id, passkeysCount) ?: MfaCounts.EMPTY

    /** One page of [tenant]'s users kept by [filter], those without a second factor first. */
    fun usersPage(
        tenant: Tenant,
        filter: MfaUserFilter,
        limit: Int,
        offset: Int,
    ): List<MfaUserRow> = overview?.page(tenant.id, filter, tenant.passkeysEnabled, limit, offset).orEmpty()

    /** How many enabled users the policy protects through a passkey alone, sent to setup with passkeys off. */
    fun passkeyOffImpact(tenant: Tenant): Int {
        if (!tenant.passkeysEnabled || tenant.mfaPolicy == "optional") return 0
        return policyImpact(tenant, passkeysCount = false).passkeyOnly(policyImpact(tenant), tenant.mfaPolicy)
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun record(
        tenantId: TenantId?,
        userId: UserId,
        type: AuditEventType,
        ipAddress: String?,
        userAgent: String?,
        details: Map<String, String> = emptyMap(),
    ) = auditLog.record(
        AuditEvent(
            tenantId = tenantId,
            userId = userId,
            clientId = null,
            eventType = type,
            ipAddress = ipAddress,
            userAgent = userAgent,
            details = details,
        ),
    )

    private fun hasAuthenticator(
        userId: UserId,
        tenantId: TenantId,
    ): Boolean =
        mfaRepository.findEnrollmentByUserId(userId).let {
            it != null && it.verified && it.enabled && it.tenantId == tenantId
        }

    private fun hasPasskey(
        userId: UserId,
        tenantId: TenantId,
    ): Boolean = passkeys?.findByUserId(userId, tenantId)?.isNotEmpty() == true

    private fun replaceRecoveryCodes(
        userId: UserId,
        tenantId: TenantId,
    ): List<String> {
        val plaintextCodes = (1..RECOVERY_CODE_COUNT).map { SecureTokens.randomHex(RECOVERY_CODE_BYTES) }
        mfaRepository.replaceRecoveryCodes(
            userId,
            plaintextCodes.map {
                MfaRecoveryCode(
                    userId = userId,
                    tenantId = tenantId,
                    codeHash = passwordHasher.hash(it),
                )
            },
        )
        return plaintextCodes
    }
}

// ---------------------------------------------------------------------------
// Response DTOs
// ---------------------------------------------------------------------------

/**
 * Returned from [MfaService.beginEnrollment] — contains everything the client
 * needs to show the QR code and recovery codes to the user.
 */
data class EnrollmentResponse(
    val enrollment: MfaEnrollment,
    val totpUri: String,
    val recoveryCodes: List<String>,
)

// ---------------------------------------------------------------------------
// Result types (same pattern as AuthResult / AdminResult)
// ---------------------------------------------------------------------------

sealed class MfaResult<out T> {
    data class Success<T>(
        val value: T,
    ) : MfaResult<T>()

    data class Failure(
        val error: MfaError,
    ) : MfaResult<Nothing>()
}

sealed class MfaError {
    object UserNotFound : MfaError()

    object TenantNotFound : MfaError()

    object AlreadyEnrolled : MfaError()

    object NotEnrolled : MfaError()

    object InvalidCode : MfaError()

    object ReplayRejected : MfaError()

    object TotpLocked : MfaError()

    object NoRecoveryCodesLeft : MfaError()
}
