package com.kauth.fakes

import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaMethod
import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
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
    }

    /** How many times each lookup ran, for a page that must ask once for the workspace, not per user. */
    var findEnrollmentByUserIdCalls = 0
        private set
    var findActiveEnrollmentsCalls = 0
        private set

    override fun findEnrollmentByUserId(
        userId: UserId,
        method: String,
    ): MfaEnrollment? {
        findEnrollmentByUserIdCalls++
        return enrollments[userId.value]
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

    override fun updateEnrollment(enrollment: MfaEnrollment): MfaEnrollment {
        enrollments[enrollment.userId.value] = enrollment
        return enrollment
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
