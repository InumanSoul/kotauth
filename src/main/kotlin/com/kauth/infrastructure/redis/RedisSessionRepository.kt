package com.kauth.infrastructure.redis

import com.kauth.domain.model.ActiveSessionRow
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Session
import com.kauth.domain.model.SessionId
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.UserRepository
import io.lettuce.core.api.sync.RedisCommands
import java.time.Instant

/**
 * Redis-backed session storage. Used when `KAUTH_REDIS_URL` is set;
 * [com.kauth.adapter.persistence.PostgresSessionRepository] is used otherwise.
 *
 * Per-record TTL is `max(expiresAt, refreshExpiresAt) + retentionDays`, so
 * Redis evicts expired records automatically and [deleteExpired] is a no-op.
 *
 * The active-by-user and active-by-tenant ZSETs are kept in sync on save and
 * revoke. They are also opportunistically reconciled on read — when a record
 * has TTL'd out but the ZSET member remains, [liveSessions] drops it via
 * `ZREM` so the indexes don't accumulate orphans over time.
 *
 * @see RedisKeys for the keyspace layout.
 */
class RedisSessionRepository(
    private val commands: RedisCommands<String, String>,
    private val retentionDays: Int = 7,
    private val userRepository: UserRepository? = null,
    private val applicationRepository: ApplicationRepository? = null,
) : SessionRepository {
    override fun save(session: Session): Session {
        val id = SessionId(commands.incr(RedisKeys.ID_COUNTER).toInt())
        val saved = session.copy(id = id)
        val nowEpoch = Instant.now().epochSecond

        commands.setex(RedisKeys.record(id), recordTtlSeconds(saved, nowEpoch), SessionCodec.encode(saved))
        commands.setex(
            RedisKeys.accessTokenIndex(saved.accessTokenHash),
            ttlSeconds(saved.expiresAt, nowEpoch),
            id.value.toString(),
        )
        if (saved.refreshTokenHash != null && saved.refreshExpiresAt != null) {
            commands.setex(
                RedisKeys.refreshTokenIndex(saved.refreshTokenHash),
                ttlSeconds(saved.refreshExpiresAt, nowEpoch),
                id.value.toString(),
            )
        }

        val score = saved.createdAt.toEpochMilli().toDouble()
        saved.userId?.let { uid ->
            commands.zadd(RedisKeys.activeUserSet(saved.tenantId, uid), score, id.value.toString())
        }
        commands.zadd(RedisKeys.activeTenantSet(saved.tenantId), score, id.value.toString())
        saved.impersonatorSessionId?.let { parentId ->
            commands.zadd(RedisKeys.impersonatorSet(parentId), score, id.value.toString())
        }

        return saved
    }

    override fun findActiveByAccessTokenHash(hash: String): Session? {
        val id = commands.get(RedisKeys.accessTokenIndex(hash))?.toIntOrNull() ?: return null
        return findById(SessionId(id))?.takeIf { it.isActive }
    }

    override fun findActiveByRefreshTokenHash(hash: String): Session? {
        val id = commands.get(RedisKeys.refreshTokenIndex(hash))?.toIntOrNull() ?: return null
        val session = findById(SessionId(id)) ?: return null
        if (session.isRevoked) return null
        val refreshExpires = session.refreshExpiresAt ?: return null
        return session.takeIf { Instant.now().isBefore(refreshExpires) }
    }

    override fun findByRefreshTokenHash(hash: String): Session? {
        // The refresh index lives until refresh expiry, so rotated-token replay
        // is detectable for the token's full lifetime; afterwards it fails closed.
        val id = commands.get(RedisKeys.refreshTokenIndex(hash))?.toIntOrNull() ?: return null
        return findById(SessionId(id))
    }

    override fun revoke(
        sessionId: SessionId,
        revokedAt: Instant,
        reason: String?,
    ) {
        revokeAndReport(sessionId, revokedAt, reason)
        revokeAllByImpersonator(sessionId, revokedAt)
    }

    override fun revokeAllForUser(
        tenantId: TenantId,
        userId: UserId,
        revokedAt: Instant,
    ) {
        commands.zrange(RedisKeys.activeUserSet(tenantId, userId), 0, -1).forEach {
            it.toIntOrNull()?.let { id ->
                revokeAndReport(SessionId(id), revokedAt)
                revokeAllByImpersonator(SessionId(id), revokedAt)
            }
        }
    }

    override fun revokeAllForTenant(
        tenantId: TenantId,
        revokedAt: Instant,
        exceptSessionId: SessionId?,
    ): Int =
        commands
            .zrange(RedisKeys.activeTenantSet(tenantId), 0, -1)
            .mapNotNull { it.toIntOrNull() }
            .filter { it != exceptSessionId?.value }
            .count {
                val id = SessionId(it)
                revokeAndReport(id, revokedAt, skipExpired = true).also { revoked ->
                    if (revoked) revokeAllByImpersonator(id, revokedAt)
                }
            }

    /**
     * Returns true when a live session was revoked, false when the id either
     * has no record (orphan ZSET member), is already revoked, or with [skipExpired] has expired. Callers that
     * report a count to the UI / audit log must use this instead of the raw
     * ZSET cardinality.
     */
    private fun revokeAndReport(
        sessionId: SessionId,
        revokedAt: Instant,
        reason: String? = null,
        skipExpired: Boolean = false,
    ): Boolean {
        val current = findById(sessionId) ?: return false
        if (current.isRevoked || (skipExpired && current.isExpired)) return false
        val updated = current.copy(revokedAt = revokedAt, revocationReason = reason)
        val nowEpoch = Instant.now().epochSecond
        commands.setex(
            RedisKeys.record(sessionId),
            recordTtlSeconds(updated, nowEpoch),
            SessionCodec.encode(updated),
        )
        updated.userId?.let { uid ->
            commands.zrem(RedisKeys.activeUserSet(updated.tenantId, uid), sessionId.value.toString())
        }
        commands.zrem(RedisKeys.activeTenantSet(updated.tenantId), sessionId.value.toString())
        return true
    }

    override fun findActiveByUser(
        tenantId: TenantId,
        userId: UserId,
    ): List<Session> = liveSessions(RedisKeys.activeUserSet(tenantId, userId), newestFirst = true)

    override fun findById(id: SessionId): Session? = commands.get(RedisKeys.record(id))?.let(SessionCodec::decode)

    override fun findActiveByTenant(
        tenantId: TenantId,
        userId: UserId?,
        applicationId: ApplicationId?,
        limit: Int,
        offset: Int,
    ): List<Session> =
        activeTenantSessions(tenantId, userId, newestFirst = true)
            .filter { applicationId == null || it.clientId == applicationId }
            .drop(offset)
            .take(limit)

    override fun countActiveByTenant(
        tenantId: TenantId,
        userId: UserId?,
        applicationId: ApplicationId?,
    ): Int =
        activeTenantSessions(tenantId, userId, newestFirst = false)
            .count { applicationId == null || it.clientId == applicationId }

    /**
     * Users and applications live in Postgres, so the rows are matched in memory: the tenant's
     * active sessions, then one batched user lookup and one application lookup.
     */
    override fun searchActive(
        tenantId: TenantId,
        query: String?,
        limit: Int,
        offset: Int,
    ): List<ActiveSessionRow> = activeRows(tenantId, query).drop(offset).take(limit)

    override fun countActive(
        tenantId: TenantId,
        query: String?,
    ): Int = activeRows(tenantId, query).size

    private fun activeRows(
        tenantId: TenantId,
        query: String?,
    ): List<ActiveSessionRow> {
        val active = activeTenantSessions(tenantId, userId = null, newestFirst = true)
        if (active.isEmpty()) return emptyList()
        val userIds = active.mapNotNull { it.userId }.distinct()
        val users =
            if (userIds.isEmpty()) {
                emptyMap()
            } else {
                userRepository
                    ?.findByIds(
                        userIds,
                        tenantId,
                    ).orEmpty()
                    .associateBy { it.id }
            }
        val apps =
            if (active.none { it.clientId != null }) {
                emptyMap()
            } else {
                applicationRepository?.findByTenantId(tenantId).orEmpty().associateBy { it.id }
            }
        val term = query?.trim().orEmpty()
        return active
            .map { s ->
                val user = s.userId?.let { users[it] }
                ActiveSessionRow(s, user?.username, user?.email, s.clientId?.let { apps[it] }?.name)
            }.filter { term.isEmpty() || it.matches(term) }
    }

    /**
     * Active sessions for [tenantId], scoped to [userId]'s per-user ZSET when provided
     * (there is no per-application index, so `applicationId` filtering happens in-memory
     * by the caller after this returns).
     */
    private fun activeTenantSessions(
        tenantId: TenantId,
        userId: UserId?,
        newestFirst: Boolean,
    ): List<Session> =
        if (userId != null) {
            liveSessions(RedisKeys.activeUserSet(tenantId, userId), newestFirst)
        } else {
            liveSessions(RedisKeys.activeTenantSet(tenantId), newestFirst)
        }

    override fun activeSessionUsers(
        tenantId: TenantId,
        now: Instant,
    ): Int =
        indexedSessions(RedisKeys.activeTenantSet(tenantId), newestFirst = false)
            .filter { it.revokedAt == null && it.expiresAt.isAfter(now) }
            .mapNotNull { it.userId }
            .distinct()
            .size

    override fun findUsableByUserAndClient(
        tenantId: TenantId,
        userId: UserId,
        clientId: ApplicationId,
    ): List<Session> =
        indexedSessions(RedisKeys.activeUserSet(tenantId, userId), newestFirst = false)
            .filter { it.clientId == clientId }

    /**
     * Redis TTL handles physical expiry; this is a no-op kept on the interface
     * so the background sweeper in `Application.kt` stays storage-agnostic.
     */
    override fun deleteExpired(retentionDays: Int): Int = 0

    override fun findActiveByImpersonator(parentSessionId: SessionId): List<Session> =
        liveSessions(RedisKeys.impersonatorSet(parentSessionId), newestFirst = true)

    override fun revokeAllByImpersonator(
        parentSessionId: SessionId,
        revokedAt: Instant,
    ): Int =
        commands
            .zrange(RedisKeys.impersonatorSet(parentSessionId), 0, -1)
            .mapNotNull { it.toIntOrNull() }
            .count { revokeAndReport(SessionId(it), revokedAt) }

    /**
     * Reads members of an active-set, batch-MGETs the records, and returns the
     * sessions that are still live (record present, not revoked, not expired).
     * Members that can no longer be used (record gone, revoked, or both tokens
     * expired) are opportunistically removed so the set doesn't accumulate orphans.
     *
     * Round trips: 1 ZRANGE + 1 MGET (+ 1 ZREM only if orphans were found).
     */
    private fun liveSessions(
        setKey: String,
        newestFirst: Boolean,
    ): List<Session> = indexedSessions(setKey, newestFirst).filter { it.isActive }

    /** The sessions in an index that can still be used, pruning the ones that can't. */
    private fun indexedSessions(
        setKey: String,
        newestFirst: Boolean,
    ): List<Session> {
        val members =
            if (newestFirst) commands.zrevrange(setKey, 0, -1) else commands.zrange(setKey, 0, -1)
        if (members.isEmpty()) return emptyList()

        val keyed = members.map { member -> member to member.toIntOrNull() }
        val recordKeys = keyed.mapNotNull { (_, id) -> id?.let { RedisKeys.record(SessionId(it)) } }

        val records: Map<String, Session> =
            if (recordKeys.isEmpty()) {
                emptyMap()
            } else {
                commands
                    .mget(*recordKeys.toTypedArray())
                    .filter { it.hasValue() }
                    .associate { it.key to SessionCodec.decode(it.value) }
            }

        val live = mutableListOf<Session>()
        val toPrune = mutableListOf<String>()
        for ((member, id) in keyed) {
            if (id == null) {
                toPrune += member
                continue
            }
            val session = records[RedisKeys.record(SessionId(id))]
            // Only a session that can no longer be used leaves the index. One whose access token
            // expired but which can still refresh stays, so revoking all of a user's sessions
            // reaches it.
            when {
                session == null -> toPrune += member
                !session.isUsable -> toPrune += member
                else -> live += session
            }
        }
        if (toPrune.isNotEmpty()) {
            commands.zrem(setKey, *toPrune.toTypedArray())
        }
        return live
    }

    private fun recordTtlSeconds(
        session: Session,
        nowEpoch: Long,
    ): Long {
        val maxExpiry = listOfNotNull(session.expiresAt, session.refreshExpiresAt).max()
        return ttlSeconds(maxExpiry, nowEpoch) + retentionDays.toLong() * 86_400L
    }

    private fun ttlSeconds(
        target: Instant,
        nowEpoch: Long,
    ): Long = (target.epochSecond - nowEpoch).coerceAtLeast(1L)
}
