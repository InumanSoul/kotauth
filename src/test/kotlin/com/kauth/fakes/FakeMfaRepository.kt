package com.kauth.fakes

import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaEnrollmentId
import com.kauth.domain.model.MfaMethod
import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.FailedTotpAttempt
import com.kauth.domain.port.MfaRepository
import java.time.Instant

/**
 * In-memory MfaRepository for unit tests.
 * Stores one enrollment per userId + a list of recovery codes.
 */
class FakeMfaRepository : MfaRepository {
    private val enrollments = mutableMapOf<Int, MfaEnrollment>() // keyed by userId.value
    private val recoveryCodes = mutableListOf<MfaRecoveryCode>()
    private var nextEnrollmentId = 1
    private var nextCodeId = 1

    fun clear() {
        enrollments.clear()
        recoveryCodes.clear()
        nextEnrollmentId = 1
        nextCodeId = 1
        findEnrollmentByUserIdCalls = 0
        findActiveEnrollmentsCalls = 0
        afterFindEnrollment = {}
    }

    /** How many times each lookup ran, for a page that must ask once for the workspace, not per user. */
    var findEnrollmentByUserIdCalls = 0
        private set
    var findActiveEnrollmentsCalls = 0
        private set

    /** Runs after each enrollment read, so a test can slip a second sign-in in before the first one writes. */
    var afterFindEnrollment: () -> Unit = {}

    override fun findEnrollmentByUserId(
        userId: UserId,
        method: String,
    ): MfaEnrollment? {
        findEnrollmentByUserIdCalls++
        val found = enrollments[userId.value]
        afterFindEnrollment()
        return found
    }

    override fun findActiveEnrollments(tenantId: TenantId): Map<UserId, Instant> {
        findActiveEnrollmentsCalls++
        return enrollments.values
            .filter { it.tenantId == tenantId && it.method == MfaMethod.TOTP && it.verified && it.enabled }
            .associate { it.userId to (it.verifiedAt ?: it.createdAt) }
    }

    override fun saveEnrollment(enrollment: MfaEnrollment): MfaEnrollment {
        val saved = enrollment.copy(id = nextEnrollmentId++)
        enrollments[saved.userId.value] = saved
        return saved
    }

    @Synchronized
    override fun updateEnrollment(enrollment: MfaEnrollment): MfaEnrollment {
        val stored = enrollment.copy(lastUsedStep = enrollments[enrollment.userId.value]?.lastUsedStep)
        enrollments[enrollment.userId.value] = stored
        return stored
    }

    @Synchronized
    override fun claimTotpStep(
        enrollmentId: MfaEnrollmentId,
        step: Long,
        now: Instant,
    ): Boolean {
        val current = enrollments.values.firstOrNull { it.id == enrollmentId.value } ?: return false
        if (current.lastUsedStep != null && current.lastUsedStep >= step) return false
        if (current.mfaLockedUntil?.isAfter(now) == true) return false
        enrollments[current.userId.value] = current.copy(lastUsedStep = step)
        return true
    }

    @Synchronized
    override fun recordFailedTotpAttempt(
        enrollmentId: MfaEnrollmentId,
        maxAttempts: Int,
        now: Instant,
        lockUntil: Instant,
    ): FailedTotpAttempt {
        val current = enrollments.values.firstOrNull { it.id == enrollmentId.value }
        if (current == null || current.mfaLockedUntil?.isAfter(now) == true) return FailedTotpAttempt.ALREADY_LOCKED
        val locks = current.failedMfaAttempts + 1 >= maxAttempts
        enrollments[current.userId.value] =
            current.copy(
                failedMfaAttempts = if (locks) 0 else current.failedMfaAttempts + 1,
                mfaLockedUntil = if (locks) lockUntil else null,
            )
        return if (locks) FailedTotpAttempt.LOCKED else FailedTotpAttempt.COUNTED
    }

    @Synchronized
    override fun resetFailedTotpAttempts(enrollmentId: MfaEnrollmentId) {
        val current = enrollments.values.firstOrNull { it.id == enrollmentId.value } ?: return
        enrollments[current.userId.value] = current.copy(failedMfaAttempts = 0, mfaLockedUntil = null)
    }

    override fun deleteEnrollmentsByUser(userId: UserId) {
        enrollments.remove(userId.value)
    }

    override fun findUnusedRecoveryCodes(userId: UserId) =
        recoveryCodes.filter { it.userId == userId && it.usedAt == null }

    override fun countUnusedRecoveryCodes(
        tenantId: TenantId,
        userId: UserId,
    ) = recoveryCodes.count { it.tenantId == tenantId && it.userId == userId && it.usedAt == null }

    override fun replaceRecoveryCodes(
        userId: UserId,
        codes: List<MfaRecoveryCode>,
    ) {
        recoveryCodes.removeAll { it.userId == userId }
        codes.forEach { recoveryCodes.add(it.copy(id = nextCodeId++)) }
    }

    override fun markRecoveryCodeUsed(codeId: Int) {
        val idx = recoveryCodes.indexOfFirst { it.id == codeId }
        if (idx >= 0) recoveryCodes[idx] = recoveryCodes[idx].copy(usedAt = Instant.now())
    }

    override fun deleteRecoveryCodes(
        tenantId: TenantId,
        userId: UserId,
    ) {
        recoveryCodes.removeAll { it.tenantId == tenantId && it.userId == userId }
    }
}
