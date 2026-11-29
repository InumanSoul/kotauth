package com.kauth.adapter.persistence

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.PasswordResetToken
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TokenPurpose
import com.kauth.domain.model.UserId
import com.kauth.domain.port.PasswordResetTokenRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Persistence adapter for password reset tokens.
 * Tokens are keyed by SHA-256 hash — the raw token is never stored.
 */
class PostgresPasswordResetTokenRepository : PasswordResetTokenRepository {
    override fun create(token: PasswordResetToken): PasswordResetToken =
        transaction {
            val insertedId =
                PasswordResetTokensTable.insert {
                    it[userId] = token.userId.value
                    it[tenantId] = token.tenantId.value
                    it[tokenHash] = token.tokenHash
                    it[expiresAt] = token.expiresAt.toOffsetDateTime()
                    it[ipAddress] = token.ipAddress
                    it[purpose] = token.purpose.name
                    it[createdAt] = token.createdAt.toOffsetDateTime()
                    it[applicationId] = token.applicationId?.value
                } get PasswordResetTokensTable.id

            token.copy(id = insertedId)
        }

    override fun findByTokenHash(hash: String): PasswordResetToken? =
        transaction {
            PasswordResetTokensTable
                .selectAll()
                .where { PasswordResetTokensTable.tokenHash eq hash }
                .map { it.toToken() }
                .singleOrNull()
        }

    override fun findActiveByUserAndPurpose(
        userId: UserId,
        purpose: TokenPurpose,
    ): PasswordResetToken? =
        transaction {
            PasswordResetTokensTable
                .selectAll()
                .where {
                    (PasswordResetTokensTable.userId eq userId.value) and
                        (PasswordResetTokensTable.purpose eq purpose.name) and
                        PasswordResetTokensTable.usedAt.isNull() and
                        (PasswordResetTokensTable.expiresAt greater Instant.now().toOffsetDateTime())
                }.orderBy(PasswordResetTokensTable.createdAt, SortOrder.DESC)
                .limit(1)
                .map { it.toToken() }
                .firstOrNull()
        }

    override fun markUsed(
        tokenId: Int,
        usedAt: Instant,
    ) = transaction {
        PasswordResetTokensTable.update({ PasswordResetTokensTable.id eq tokenId }) {
            it[PasswordResetTokensTable.usedAt] = usedAt.toOffsetDateTime()
        }
        Unit
    }

    override fun deleteByUser(userId: UserId) =
        transaction {
            PasswordResetTokensTable.deleteWhere {
                PasswordResetTokensTable.userId eq userId.value
            }
            Unit
        }

    override fun deleteByUserAndPurpose(
        userId: UserId,
        purpose: TokenPurpose,
    ) = transaction {
        PasswordResetTokensTable.deleteWhere {
            (PasswordResetTokensTable.userId eq userId.value) and
                (PasswordResetTokensTable.purpose eq purpose.name)
        }
        Unit
    }

    private fun ResultRow.toToken() =
        PasswordResetToken(
            id = this[PasswordResetTokensTable.id],
            userId = UserId(this[PasswordResetTokensTable.userId]),
            tenantId = TenantId(this[PasswordResetTokensTable.tenantId]),
            tokenHash = this[PasswordResetTokensTable.tokenHash],
            expiresAt = this[PasswordResetTokensTable.expiresAt].toInstant(),
            purpose =
                runCatching { TokenPurpose.valueOf(this[PasswordResetTokensTable.purpose]) }
                    .getOrDefault(TokenPurpose.PASSWORD_RESET),
            usedAt = this[PasswordResetTokensTable.usedAt]?.toInstant(),
            ipAddress = this[PasswordResetTokensTable.ipAddress],
            createdAt = this[PasswordResetTokensTable.createdAt].toInstant(),
            applicationId = this[PasswordResetTokensTable.applicationId]?.let(::ApplicationId),
        )

    private fun Instant.toOffsetDateTime(): OffsetDateTime = OffsetDateTime.ofInstant(this, ZoneOffset.UTC)
}
