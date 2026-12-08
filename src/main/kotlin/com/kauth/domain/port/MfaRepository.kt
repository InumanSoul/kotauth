package com.kauth.domain.port

import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaEnrollmentId
import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import java.time.Instant

/**
 * Port for MFA persistence — enrollments and recovery codes.
 *
 * All methods are tenant-scoped by design (enforced via the enrollment/code
 * entities which carry tenantId). The adapter encrypts TOTP secrets at rest
 * using [EncryptionService].
 */
@Suppress("TooManyFunctions") // enrollments and recovery codes share one port, as they share one adapter
interface MfaRepository {
    // ---- Enrollments ----

    fun findEnrollmentByUserId(
        userId: UserId,
        method: String = "totp",
    ): MfaEnrollment?

    /** Everyone in [tenantId] with a verified, enabled authenticator app, and when they set it up. One query. */
    fun findActiveEnrollments(tenantId: TenantId): Map<UserId, Instant>

    fun saveEnrollment(enrollment: MfaEnrollment): MfaEnrollment

    /** Writes every field except [MfaEnrollment.lastUsedStep], which only [claimTotpStep] moves. */
    fun updateEnrollment(enrollment: MfaEnrollment): MfaEnrollment

    /**
     * Records [step] as the enrollment's last used TOTP step if it is newer than the one stored and no lock
     * is in force at [now], in one atomic write. True for exactly one caller per step; false for a step
     * already used or older, or while locked.
     */
    fun claimTotpStep(
        enrollmentId: MfaEnrollmentId,
        step: Long,
        now: Instant,
    ): Boolean

    /**
     * Counts one failed TOTP attempt in one atomic write. The attempt that reaches [maxAttempts] sets the lock
     * to [lockUntil] and restarts the count; while a lock is still on at [now], nothing changes.
     */
    fun recordFailedTotpAttempt(
        enrollmentId: MfaEnrollmentId,
        maxAttempts: Int,
        now: Instant,
        lockUntil: Instant,
    ): FailedTotpAttempt

    /** Clears the failed-attempt count and any lock, touching no other field. */
    fun resetFailedTotpAttempts(enrollmentId: MfaEnrollmentId)

    fun deleteEnrollmentsByUser(userId: UserId)

    // ---- Recovery Codes ----

    fun findUnusedRecoveryCodes(userId: UserId): List<MfaRecoveryCode>

    fun countUnusedRecoveryCodes(
        tenantId: TenantId,
        userId: UserId,
    ): Int

    /** Deletes [userId]'s codes and saves [codes] in one transaction, one replacement per user at a time. */
    fun replaceRecoveryCodes(
        userId: UserId,
        codes: List<MfaRecoveryCode>,
    )

    fun markRecoveryCodeUsed(codeId: Int)

    fun deleteRecoveryCodes(
        tenantId: TenantId,
        userId: UserId,
    )
}

/** What [MfaRepository.recordFailedTotpAttempt] did. ALREADY_LOCKED also covers an enrollment that is gone. */
enum class FailedTotpAttempt { COUNTED, LOCKED, ALREADY_LOCKED }
