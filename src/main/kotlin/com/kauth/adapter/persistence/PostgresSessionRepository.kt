package com.kauth.adapter.persistence

import com.kauth.domain.model.ActiveSessionRow
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Session
import com.kauth.domain.model.SessionId
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.SessionRepository
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Persistence adapter for user sessions.
 */
class PostgresSessionRepository : SessionRepository {
    override fun save(session: Session): Session =
        transaction {
            val insertedId =
                SessionsTable.insert {
                    it[tenantId] = session.tenantId.value
                    it[userId] = session.userId?.value
                    it[clientId] = session.clientId?.value
                    it[accessTokenHash] = session.accessTokenHash
                    it[refreshTokenHash] = session.refreshTokenHash
                    it[scopes] = session.scopes
                    it[ipAddress] = session.ipAddress
                    it[userAgent] = session.userAgent
                    it[createdAt] = session.createdAt.toOffsetDateTime()
                    it[expiresAt] = session.expiresAt.toOffsetDateTime()
                    it[refreshExpiresAt] = session.refreshExpiresAt?.toOffsetDateTime()
                    it[lastActivityAt] = session.lastActivityAt.toOffsetDateTime()
                    it[revokedAt] = session.revokedAt?.toOffsetDateTime()
                    it[revocationReason] = session.revocationReason
                    it[impersonatorSessionId] = session.impersonatorSessionId?.value
                    it[resources] = Json.encodeToString(session.resources)
                    it[authTime] = session.authTime?.toOffsetDateTime()
                    it[amr] = Json.encodeToString(session.amr)
                } get SessionsTable.id

            session.copy(id = SessionId(insertedId))
        }

    override fun findActiveByAccessTokenHash(hash: String): Session? =
        transaction {
            val now = OffsetDateTime.now()
            SessionsTable
                .selectAll()
                .where {
                    (SessionsTable.accessTokenHash eq hash) and
                        (SessionsTable.revokedAt.isNull()) and
                        (SessionsTable.expiresAt greater now)
                }.map { it.toSession() }
                .singleOrNull()
        }

    override fun findActiveByRefreshTokenHash(hash: String): Session? =
        transaction {
            val now = OffsetDateTime.now()
            SessionsTable
                .selectAll()
                .where {
                    (SessionsTable.refreshTokenHash eq hash) and
                        (SessionsTable.revokedAt.isNull()) and
                        (SessionsTable.refreshExpiresAt.isNotNull()) and
                        (SessionsTable.refreshExpiresAt greater now)
                }.map { it.toSession() }
                .singleOrNull()
        }

    override fun findByRefreshTokenHash(hash: String): Session? =
        transaction {
            SessionsTable
                .selectAll()
                .where { SessionsTable.refreshTokenHash eq hash }
                .map { it.toSession() }
                .singleOrNull()
        }

    override fun revoke(
        sessionId: SessionId,
        revokedAt: Instant,
        reason: String?,
    ) = transaction {
        SessionsTable.update({ SessionsTable.id eq sessionId.value }) {
            it[SessionsTable.revokedAt] = revokedAt.toOffsetDateTime()
            it[SessionsTable.revocationReason] = reason
        }
        revokeAllByImpersonator(sessionId, revokedAt)
        Unit
    }

    override fun revokeAllForUser(
        tenantId: TenantId,
        userId: UserId,
        revokedAt: Instant,
    ) = transaction {
        val ts = revokedAt.toOffsetDateTime()
        val usersLive = {
            (SessionsTable.tenantId eq tenantId.value) and
                (SessionsTable.userId eq userId.value) and
                (SessionsTable.revokedAt.isNull())
        }
        revokeImpersonationsOf(SessionsTable.select(SessionsTable.id).where { usersLive() }, ts)
        SessionsTable.update({ usersLive() }) {
            it[SessionsTable.revokedAt] = ts
        }
        Unit
    }

    override fun revokeAllForTenant(
        tenantId: TenantId,
        revokedAt: Instant,
        exceptSessionId: SessionId?,
    ): Int =
        transaction {
            val ts = revokedAt.toOffsetDateTime()
            val inTenant = {
                val live =
                    (SessionsTable.tenantId eq tenantId.value) and
                        (SessionsTable.revokedAt.isNull()) and
                        (SessionsTable.expiresAt greater ts)
                if (exceptSessionId == null) live else live and (SessionsTable.id neq exceptSessionId.value)
            }
            // Impersonation sessions live in other workspaces; ending the admin ends them, but they are not counted.
            revokeImpersonationsOf(SessionsTable.select(SessionsTable.id).where { inTenant() }, ts)
            SessionsTable.update({ inTenant() }) { it[SessionsTable.revokedAt] = ts }
        }

    // One query: sessions joined to their user and application, both pinned to the same tenant.
    override fun searchActive(
        tenantId: TenantId,
        query: String?,
        limit: Int,
        offset: Int,
    ): List<ActiveSessionRow> =
        transaction {
            activeSearchQuery(tenantId, query)
                .orderBy(SessionsTable.createdAt to SortOrder.DESC, SessionsTable.id to SortOrder.DESC)
                .limit(limit)
                .offset(offset.toLong())
                .map {
                    ActiveSessionRow(
                        session = it.toSession(),
                        username = it.getOrNull(UsersTable.username),
                        email = it.getOrNull(UsersTable.email),
                        applicationName = it.getOrNull(ClientsTable.name),
                    )
                }
        }

    override fun countActive(
        tenantId: TenantId,
        query: String?,
    ): Int = transaction { activeSearchQuery(tenantId, query).count().toInt() }

    private fun activeSearchQuery(
        tenantId: TenantId,
        query: String?,
    ): Query {
        val joined =
            SessionsTable
                .join(
                    UsersTable,
                    JoinType.LEFT,
                    additionalConstraint = {
                        (UsersTable.id eq SessionsTable.userId) and (UsersTable.tenantId eq SessionsTable.tenantId)
                    },
                ).join(
                    ClientsTable,
                    JoinType.LEFT,
                    additionalConstraint = {
                        (ClientsTable.id eq SessionsTable.clientId) and
                            (ClientsTable.tenantId eq SessionsTable.tenantId)
                    },
                )
        val select =
            joined
                .selectAll()
                .where {
                    (SessionsTable.tenantId eq tenantId.value) and
                        (SessionsTable.revokedAt.isNull()) and
                        (SessionsTable.expiresAt greater OffsetDateTime.now())
                }
        val term = query?.trim()?.lowercase()
        if (!term.isNullOrEmpty()) {
            val pattern = LikePattern("%" + term.escapeLike() + "%", LIKE_ESCAPE)
            select.andWhere {
                (UsersTable.username.lowerCase() like pattern) or
                    (UsersTable.email.lowerCase() like pattern) or
                    (ClientsTable.name.lowerCase() like pattern) or
                    (SessionsTable.ipAddress.lowerCase() like pattern)
            }
        }
        return select
    }

    private fun String.escapeLike(): String =
        replace("$LIKE_ESCAPE", "$LIKE_ESCAPE$LIKE_ESCAPE")
            .replace("%", "$LIKE_ESCAPE%")
            .replace("_", "${LIKE_ESCAPE}_")

    override fun findActiveByUser(
        tenantId: TenantId,
        userId: UserId,
    ): List<Session> =
        transaction {
            val now = OffsetDateTime.now()
            SessionsTable
                .selectAll()
                .where {
                    (SessionsTable.tenantId eq tenantId.value) and
                        (SessionsTable.userId eq userId.value) and
                        (SessionsTable.revokedAt.isNull()) and
                        (SessionsTable.expiresAt greater now)
                }.orderBy(SessionsTable.createdAt, SortOrder.DESC)
                .map { it.toSession() }
        }

    override fun findById(id: SessionId): Session? =
        transaction {
            SessionsTable
                .selectAll()
                .where { SessionsTable.id eq id.value }
                .map { it.toSession() }
                .singleOrNull()
        }

    override fun findActiveByTenant(
        tenantId: TenantId,
        userId: UserId?,
        applicationId: ApplicationId?,
        limit: Int,
        offset: Int,
    ): List<Session> =
        transaction {
            val now = OffsetDateTime.now()
            val query =
                SessionsTable
                    .selectAll()
                    .where {
                        (SessionsTable.tenantId eq tenantId.value) and
                            (SessionsTable.revokedAt.isNull()) and
                            (SessionsTable.expiresAt greater now)
                    }
            if (userId != null) query.andWhere { SessionsTable.userId eq userId.value }
            if (applicationId != null) query.andWhere { SessionsTable.clientId eq applicationId.value }
            query
                .orderBy(SessionsTable.createdAt, SortOrder.DESC)
                .limit(limit)
                .offset(offset.toLong())
                .map { it.toSession() }
        }

    override fun countActiveByTenant(
        tenantId: TenantId,
        userId: UserId?,
        applicationId: ApplicationId?,
    ): Int =
        transaction {
            val now = OffsetDateTime.now()
            val query =
                SessionsTable
                    .selectAll()
                    .where {
                        (SessionsTable.tenantId eq tenantId.value) and
                            (SessionsTable.revokedAt.isNull()) and
                            (SessionsTable.expiresAt greater now)
                    }
            if (userId != null) query.andWhere { SessionsTable.userId eq userId.value }
            if (applicationId != null) query.andWhere { SessionsTable.clientId eq applicationId.value }
            query.count().toInt()
        }

    override fun activeSessionUsers(
        tenantId: TenantId,
        now: Instant,
    ): Int =
        transaction {
            val users = SessionsTable.userId.countDistinct()
            SessionsTable
                .select(users)
                .where {
                    (SessionsTable.tenantId eq tenantId.value) and
                        SessionsTable.userId.isNotNull() and
                        SessionsTable.revokedAt.isNull() and
                        (SessionsTable.expiresAt greater now.toOffsetDateTime())
                }.single()[users]
                .toInt()
        }

    override fun findUsableByUserAndClient(
        tenantId: TenantId,
        userId: UserId,
        clientId: ApplicationId,
    ): List<Session> =
        transaction {
            val now = OffsetDateTime.now()
            SessionsTable
                .selectAll()
                .where {
                    (SessionsTable.tenantId eq tenantId.value) and
                        (SessionsTable.userId eq userId.value) and
                        (SessionsTable.clientId eq clientId.value) and
                        (SessionsTable.revokedAt.isNull()) and
                        (
                            (SessionsTable.expiresAt greater now) or
                                (
                                    SessionsTable.refreshTokenHash.isNotNull() and
                                        (SessionsTable.refreshExpiresAt greater now)
                                )
                        )
                }.orderBy(SessionsTable.createdAt, SortOrder.ASC)
                .map { it.toSession() }
        }

    override fun findActiveByImpersonator(parentSessionId: SessionId): List<Session> =
        transaction {
            val now = OffsetDateTime.now()
            SessionsTable
                .selectAll()
                .where {
                    (SessionsTable.impersonatorSessionId eq parentSessionId.value) and
                        (SessionsTable.revokedAt.isNull()) and
                        (SessionsTable.expiresAt greater now)
                }.map { it.toSession() }
        }

    // One UPDATE for every impersonation started from [parents], run before the parents themselves are revoked.
    private fun revokeImpersonationsOf(
        parents: Query,
        ts: OffsetDateTime,
    ) {
        SessionsTable.update({
            (SessionsTable.impersonatorSessionId inSubQuery parents) and (SessionsTable.revokedAt.isNull())
        }) {
            it[SessionsTable.revokedAt] = ts
        }
    }

    override fun revokeAllByImpersonator(
        parentSessionId: SessionId,
        revokedAt: Instant,
    ): Int =
        transaction {
            val ts = revokedAt.toOffsetDateTime()
            SessionsTable.update({
                (SessionsTable.impersonatorSessionId eq parentSessionId.value) and
                    (SessionsTable.revokedAt.isNull())
            }) {
                it[SessionsTable.revokedAt] = ts
            }
        }

    override fun deleteExpired(retentionDays: Int): Int =
        transaction {
            val cutoff = OffsetDateTime.now().minusDays(retentionDays.toLong())
            val expiredIds =
                SessionsTable
                    .select(SessionsTable.id)
                    .where {
                        (SessionsTable.expiresAt less cutoff) or
                            ((SessionsTable.revokedAt.isNotNull()) and (SessionsTable.revokedAt less cutoff))
                    }.map { it[SessionsTable.id] }
            if (expiredIds.isEmpty()) return@transaction 0
            expiredIds.chunked(500).sumOf { batch ->
                SessionsTable.deleteWhere { SessionsTable.id inList batch }
            }
        }

    // -------------------------------------------------------------------------
    // Mappers
    // -------------------------------------------------------------------------

    private fun ResultRow.toSession() =
        Session(
            id = SessionId(this[SessionsTable.id]),
            tenantId = TenantId(this[SessionsTable.tenantId]),
            userId = this[SessionsTable.userId]?.let { UserId(it) },
            clientId = this[SessionsTable.clientId]?.let { ApplicationId(it) },
            accessTokenHash = this[SessionsTable.accessTokenHash],
            refreshTokenHash = this[SessionsTable.refreshTokenHash],
            scopes = this[SessionsTable.scopes],
            ipAddress = this[SessionsTable.ipAddress],
            userAgent = this[SessionsTable.userAgent],
            createdAt = this[SessionsTable.createdAt].toInstant(),
            expiresAt = this[SessionsTable.expiresAt].toInstant(),
            refreshExpiresAt = this[SessionsTable.refreshExpiresAt]?.toInstant(),
            lastActivityAt = this[SessionsTable.lastActivityAt].toInstant(),
            revokedAt = this[SessionsTable.revokedAt]?.toInstant(),
            revocationReason = this[SessionsTable.revocationReason],
            impersonatorSessionId = this[SessionsTable.impersonatorSessionId]?.let { SessionId(it) },
            resources = Json.decodeFromString(this[SessionsTable.resources].ifBlank { "[]" }),
            authTime = this[SessionsTable.authTime]?.toInstant(),
            amr = Json.decodeFromString(this[SessionsTable.amr].ifBlank { "[]" }),
        )

    private fun Instant.toOffsetDateTime(): OffsetDateTime = OffsetDateTime.ofInstant(this, ZoneOffset.UTC)

    private companion object {
        const val LIKE_ESCAPE = '\\'
    }
}
