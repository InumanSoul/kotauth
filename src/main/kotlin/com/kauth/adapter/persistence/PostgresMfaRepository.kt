package com.kauth.adapter.persistence

import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaEnrollmentId
import com.kauth.domain.model.MfaMethod
import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.EncryptionPort
import com.kauth.domain.port.FailedTotpAttempt
import com.kauth.domain.port.MfaRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * PostgreSQL adapter for MFA enrollments and recovery codes.
 *
 * TOTP secrets are encrypted at rest via [EncryptionService] (AES-256-GCM).
 * If encryption is unavailable, secrets are stored as plaintext — the
 * application warns about this at startup (see Application.kt).
 */
class PostgresMfaRepository(
    private val encryptionService: EncryptionPort,
) : MfaRepository {
    // -----------------------------------------------------------------------
    // Enrollments
    // -----------------------------------------------------------------------

    override fun findEnrollmentByUserId(
        userId: UserId,
        method: String,
    ): MfaEnrollment? =
        transaction {
            MfaEnrollmentsTable
                .selectAll()
                .where {
                    (MfaEnrollmentsTable.userId eq userId.value) and
                        (MfaEnrollmentsTable.method eq method)
                }.map { it.toEnrollment() }
                .singleOrNull()
        }

    override fun findActiveEnrollments(tenantId: TenantId): Map<UserId, Instant> =
        transaction {
            MfaEnrollmentsTable
                .select(MfaEnrollmentsTable.userId, MfaEnrollmentsTable.createdAt, MfaEnrollmentsTable.verifiedAt)
                .where {
                    (MfaEnrollmentsTable.tenantId eq tenantId.value) and
                        (MfaEnrollmentsTable.method eq MfaMethod.TOTP.value) and
                        (MfaEnrollmentsTable.verified eq true) and
                        (MfaEnrollmentsTable.enabled eq true)
                }.associate {
                    val since = it[MfaEnrollmentsTable.verifiedAt] ?: it[MfaEnrollmentsTable.createdAt]
                    UserId(it[MfaEnrollmentsTable.userId]) to since.toInstant()
                }
        }

    override fun saveEnrollment(enrollment: MfaEnrollment): MfaEnrollment =
        transaction {
            val encryptedSecret = encryptSecret(enrollment.secret)
            val now = OffsetDateTime.now(ZoneOffset.UTC)

            val insertedId =
                MfaEnrollmentsTable.insert {
                    it[userId] = enrollment.userId.value
                    it[tenantId] = enrollment.tenantId.value
                    it[method] = enrollment.method.value
                    it[secret] = encryptedSecret
                    it[verified] = enrollment.verified
                    it[enabled] = enrollment.enabled
                    it[createdAt] = now
                    it[verifiedAt] =
                        enrollment.verifiedAt?.let { ts ->
                            OffsetDateTime.ofInstant(ts, ZoneOffset.UTC)
                        }
                    it[lastUsedStep] = enrollment.lastUsedStep
                    it[failedMfaAttempts] = enrollment.failedMfaAttempts
                    it[mfaLockedUntil] =
                        enrollment.mfaLockedUntil?.let { ts ->
                            OffsetDateTime.ofInstant(ts, ZoneOffset.UTC)
                        }
                } get MfaEnrollmentsTable.id

            enrollment.copy(id = insertedId, createdAt = now.toInstant())
        }

    override fun updateEnrollment(enrollment: MfaEnrollment): MfaEnrollment =
        transaction {
            MfaEnrollmentsTable.update({ MfaEnrollmentsTable.id eq enrollment.id!! }) {
                it[verified] = enrollment.verified
                it[enabled] = enrollment.enabled
                it[verifiedAt] =
                    enrollment.verifiedAt?.let { ts ->
                        OffsetDateTime.ofInstant(ts, ZoneOffset.UTC)
                    }
                it[failedMfaAttempts] = enrollment.failedMfaAttempts
                it[mfaLockedUntil] =
                    enrollment.mfaLockedUntil?.let { ts ->
                        OffsetDateTime.ofInstant(ts, ZoneOffset.UTC)
                    }
            }
            // Re-read to return consistent state
            MfaEnrollmentsTable
                .selectAll()
                .where { MfaEnrollmentsTable.id eq enrollment.id!! }
                .single()
                .toEnrollment()
        }

    override fun claimTotpStep(
        enrollmentId: MfaEnrollmentId,
        step: Long,
        now: Instant,
    ): Boolean =
        transaction {
            val at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC)
            MfaEnrollmentsTable.update({
                (MfaEnrollmentsTable.id eq enrollmentId.value) and
                    (MfaEnrollmentsTable.lastUsedStep.isNull() or (MfaEnrollmentsTable.lastUsedStep less step)) and
                    (MfaEnrollmentsTable.mfaLockedUntil.isNull() or (MfaEnrollmentsTable.mfaLockedUntil lessEq at))
            }) {
                it[lastUsedStep] = step
            } == 1
        }

    override fun recordFailedTotpAttempt(
        enrollmentId: MfaEnrollmentId,
        maxAttempts: Int,
        now: Instant,
        lockUntil: Instant,
    ): FailedTotpAttempt =
        transaction {
            val args =
                listOf(
                    IntegerColumnType() to maxAttempts,
                    IntegerColumnType() to maxAttempts,
                    JavaOffsetDateTimeColumnType() to OffsetDateTime.ofInstant(lockUntil, ZoneOffset.UTC),
                    IntegerColumnType() to enrollmentId.value,
                    JavaOffsetDateTimeColumnType() to OffsetDateTime.ofInstant(now, ZoneOffset.UTC),
                )
            exec(RECORD_FAILED_TOTP_ATTEMPT, args, StatementType.SELECT) { rs ->
                when {
                    !rs.next() -> FailedTotpAttempt.ALREADY_LOCKED
                    rs.getBoolean(1) -> FailedTotpAttempt.LOCKED
                    else -> FailedTotpAttempt.COUNTED
                }
            } ?: FailedTotpAttempt.ALREADY_LOCKED
        }

    override fun resetFailedTotpAttempts(enrollmentId: MfaEnrollmentId): Unit =
        transaction {
            MfaEnrollmentsTable.update({ MfaEnrollmentsTable.id eq enrollmentId.value }) {
                it[failedMfaAttempts] = 0
                it[mfaLockedUntil] = null
            }
        }

    override fun deleteEnrollmentsByUser(userId: UserId): Unit =
        transaction {
            MfaEnrollmentsTable.deleteWhere { MfaEnrollmentsTable.userId eq userId.value }
        }

    // -----------------------------------------------------------------------
    // Recovery Codes
    // -----------------------------------------------------------------------

    override fun findUnusedRecoveryCodes(userId: UserId): List<MfaRecoveryCode> =
        transaction {
            MfaRecoveryCodesTable
                .selectAll()
                .where {
                    (MfaRecoveryCodesTable.userId eq userId.value) and
                        (MfaRecoveryCodesTable.usedAt.isNull())
                }.map { it.toRecoveryCode() }
        }

    override fun countUnusedRecoveryCodes(
        tenantId: TenantId,
        userId: UserId,
    ): Int =
        transaction {
            MfaRecoveryCodesTable
                .selectAll()
                .where {
                    (MfaRecoveryCodesTable.tenantId eq tenantId.value) and
                        (MfaRecoveryCodesTable.userId eq userId.value) and
                        (MfaRecoveryCodesTable.usedAt.isNull())
                }.count()
                .toInt()
        }

    override fun replaceRecoveryCodes(
        userId: UserId,
        codes: List<MfaRecoveryCode>,
    ): Unit =
        transaction {
            // The user's row lock queues concurrent replacements, so one set survives whole.
            UsersTable
                .select(UsersTable.id)
                .where { UsersTable.id eq userId.value }
                .forUpdate()
                .toList()
            MfaRecoveryCodesTable.deleteWhere { MfaRecoveryCodesTable.userId eq userId.value }
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            MfaRecoveryCodesTable.batchInsert(codes) { code ->
                this[MfaRecoveryCodesTable.userId] = code.userId.value
                this[MfaRecoveryCodesTable.tenantId] = code.tenantId.value
                this[MfaRecoveryCodesTable.codeHash] = code.codeHash
                this[MfaRecoveryCodesTable.usedAt] = null
                this[MfaRecoveryCodesTable.createdAt] = now
            }
        }

    override fun markRecoveryCodeUsed(codeId: Int): Unit =
        transaction {
            MfaRecoveryCodesTable.update({ MfaRecoveryCodesTable.id eq codeId }) {
                it[usedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }

    override fun deleteRecoveryCodes(
        tenantId: TenantId,
        userId: UserId,
    ): Unit =
        transaction {
            MfaRecoveryCodesTable.deleteWhere {
                (MfaRecoveryCodesTable.tenantId eq tenantId.value) and (MfaRecoveryCodesTable.userId eq userId.value)
            }
        }

    // -----------------------------------------------------------------------
    // Row mappers
    // -----------------------------------------------------------------------

    private fun ResultRow.toEnrollment(): MfaEnrollment {
        val encryptedSecret = this[MfaEnrollmentsTable.secret]
        val decryptedSecret = decryptSecret(encryptedSecret)

        return MfaEnrollment(
            id = this[MfaEnrollmentsTable.id],
            userId = UserId(this[MfaEnrollmentsTable.userId]),
            tenantId = TenantId(this[MfaEnrollmentsTable.tenantId]),
            method = MfaMethod.fromValue(this[MfaEnrollmentsTable.method]),
            secret = decryptedSecret,
            verified = this[MfaEnrollmentsTable.verified],
            enabled = this[MfaEnrollmentsTable.enabled],
            createdAt = this[MfaEnrollmentsTable.createdAt].toInstant(),
            verifiedAt = this[MfaEnrollmentsTable.verifiedAt]?.toInstant(),
            lastUsedStep = this[MfaEnrollmentsTable.lastUsedStep],
            failedMfaAttempts = this[MfaEnrollmentsTable.failedMfaAttempts],
            mfaLockedUntil = this[MfaEnrollmentsTable.mfaLockedUntil]?.toInstant(),
        )
    }

    private fun ResultRow.toRecoveryCode(): MfaRecoveryCode =
        MfaRecoveryCode(
            id = this[MfaRecoveryCodesTable.id],
            userId = UserId(this[MfaRecoveryCodesTable.userId]),
            tenantId = TenantId(this[MfaRecoveryCodesTable.tenantId]),
            codeHash = this[MfaRecoveryCodesTable.codeHash],
            usedAt = this[MfaRecoveryCodesTable.usedAt]?.toInstant(),
            createdAt = this[MfaRecoveryCodesTable.createdAt].toInstant(),
        )

    private fun encryptSecret(plaintext: String): String = encryptionService.encrypt(plaintext)

    private fun decryptSecret(stored: String): String = encryptionService.decrypt(stored) ?: stored

    private companion object {
        // SET reads the row's values from before the update, so both CASEs see the same count.
        const val RECORD_FAILED_TOTP_ATTEMPT = """
            UPDATE mfa_enrollments
            SET failed_mfa_attempts =
                    CASE WHEN failed_mfa_attempts + 1 >= ? THEN 0 ELSE failed_mfa_attempts + 1 END,
                mfa_locked_until = CASE WHEN failed_mfa_attempts + 1 >= ? THEN ? ELSE NULL END
            WHERE id = ? AND (mfa_locked_until IS NULL OR mfa_locked_until <= ?)
            RETURNING mfa_locked_until IS NOT NULL
        """
    }
}
