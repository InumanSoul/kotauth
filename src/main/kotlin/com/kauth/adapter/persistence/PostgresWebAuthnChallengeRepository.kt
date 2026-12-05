package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnChallenge
import com.kauth.domain.model.WebAuthnChallengePurpose
import com.kauth.domain.port.WebAuthnChallengeRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import java.time.ZoneOffset

object WebAuthnChallengesTable : Table("webauthn_challenges") {
    val challengeHash = char("challenge_hash", 64)
    val tenantId = integer("tenant_id") references TenantsTable.id
    val purpose = varchar("purpose", 16)
    val userId = (integer("user_id") references UsersTable.id).nullable()
    val binding = varchar("binding", 64).nullable()
    val requestJson = text("request_json")
    val expiresAt = timestampWithTimeZone("expires_at")

    override val primaryKey = PrimaryKey(challengeHash)
}

class PostgresWebAuthnChallengeRepository : WebAuthnChallengeRepository {
    override fun save(challenge: WebAuthnChallenge) {
        transaction {
            WebAuthnChallengesTable.insert {
                it[challengeHash] = challenge.challengeHash
                it[tenantId] = challenge.tenantId.value
                it[purpose] = challenge.purpose.name
                it[userId] = challenge.userId?.value
                it[binding] = challenge.binding
                it[requestJson] = challenge.requestJson
                it[expiresAt] = challenge.expiresAt.atOffset(ZoneOffset.UTC)
            }
        }
    }

    // One DELETE ... RETURNING is the single use: under concurrent consumes the row lock lets exactly
    // one of them delete and return the row, and every other deletes nothing.
    override fun consume(
        challengeHash: String,
        tenantId: TenantId,
        purpose: WebAuthnChallengePurpose,
        userId: UserId?,
        binding: String?,
        now: Instant,
    ): WebAuthnChallenge? =
        transaction {
            val t = WebAuthnChallengesTable
            t
                .deleteReturning {
                    (t.challengeHash eq challengeHash) and
                        (t.tenantId eq tenantId.value) and
                        (t.purpose eq purpose.name) and
                        (if (userId == null) t.userId.isNull() else t.userId eq userId.value) and
                        (if (binding == null) t.binding.isNull() else t.binding eq binding) and
                        (t.expiresAt greater now.atOffset(ZoneOffset.UTC))
                }.singleOrNull()
                ?.let { row ->
                    WebAuthnChallenge(
                        challengeHash = row[t.challengeHash],
                        tenantId = TenantId(row[t.tenantId]),
                        purpose = WebAuthnChallengePurpose.valueOf(row[t.purpose]),
                        userId = row[t.userId]?.let(::UserId),
                        binding = row[t.binding],
                        requestJson = row[t.requestJson],
                        expiresAt = row[t.expiresAt].toInstant(),
                    )
                }
        }

    override fun deleteExpired(now: Instant): Int =
        transaction {
            WebAuthnChallengesTable.deleteWhere { expiresAt lessEq now.atOffset(ZoneOffset.UTC) }
        }
}
