package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.domain.port.EmailOtpLockoutRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

object EmailOtpLockoutsTable : Table("email_otp_lockouts") {
    val tenantId = integer("tenant_id") references TenantsTable.id
    val lockoutKey = varchar("lockout_key", 64)
    val ipAddress = varchar("ip_address", 64)
    val failedChallenges = integer("failed_challenges").default(0)
    val lockedUntil = timestampWithTimeZone("locked_until").nullable()
    val updatedAt = timestampWithTimeZone("updated_at")

    override val primaryKey = PrimaryKey(tenantId, lockoutKey, ipAddress)
}

class PostgresEmailOtpLockoutRepository : EmailOtpLockoutRepository {
    override fun lockedUntil(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
    ): Instant? =
        transaction {
            EmailOtpLockoutsTable
                .selectAll()
                .where { pair(tenantId, lockoutKey, ipAddress) }
                .singleOrNull()
                ?.get(EmailOtpLockoutsTable.lockedUntil)
                ?.toInstant()
        }

    override fun recordFailedChallenge(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
        threshold: Int,
        lockUntil: Instant,
    ): Boolean =
        transaction {
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val current =
                EmailOtpLockoutsTable
                    .selectAll()
                    .where { pair(tenantId, lockoutKey, ipAddress) }
                    .forUpdate()
                    .singleOrNull()
                    ?.get(EmailOtpLockoutsTable.failedChallenges) ?: 0
            val count = current + 1
            val locks = count >= threshold
            val newCount = if (locks) 0 else count
            val newLock = if (locks) OffsetDateTime.ofInstant(lockUntil, ZoneOffset.UTC) else null
            EmailOtpLockoutsTable.upsert {
                it[EmailOtpLockoutsTable.tenantId] = tenantId.value
                it[EmailOtpLockoutsTable.lockoutKey] = lockoutKey
                it[EmailOtpLockoutsTable.ipAddress] = ipAddress
                it[failedChallenges] = newCount
                if (newLock != null) it[lockedUntil] = newLock
                it[updatedAt] = now
            }
            locks
        }

    override fun clear(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
    ) {
        transaction {
            EmailOtpLockoutsTable.deleteWhere { pair(tenantId, lockoutKey, ipAddress) }
        }
    }

    override fun purgeStale(before: Instant): Int =
        transaction {
            val cutoff = OffsetDateTime.ofInstant(before, ZoneOffset.UTC)
            EmailOtpLockoutsTable.deleteWhere {
                (EmailOtpLockoutsTable.updatedAt less cutoff) and
                    (EmailOtpLockoutsTable.lockedUntil.isNull() or (EmailOtpLockoutsTable.lockedUntil less cutoff))
            }
        }

    private fun pair(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
    ): Op<Boolean> =
        (EmailOtpLockoutsTable.tenantId eq tenantId.value) and
            (EmailOtpLockoutsTable.lockoutKey eq lockoutKey) and
            (EmailOtpLockoutsTable.ipAddress eq ipAddress)
}
