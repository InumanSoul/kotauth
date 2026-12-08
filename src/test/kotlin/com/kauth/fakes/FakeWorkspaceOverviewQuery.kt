package com.kauth.fakes

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventSets
import com.kauth.domain.model.TenantId
import com.kauth.domain.port.FailureBurst
import com.kauth.domain.port.SignInCounts
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WorkspaceOverviewQuery
import java.time.Duration
import java.time.Instant

/**
 * [WorkspaceOverviewQuery] over events added by hand, the user fake and the session fake, with the database's
 * window semantics: a burst ends at a failure and reaches back [Duration] inclusive, peers at the same instant
 * included.
 */
class FakeWorkspaceOverviewQuery(
    private val users: UserRepository,
    private val sessions: FakeSessionRepository,
) : WorkspaceOverviewQuery {
    private val store = mutableListOf<AuditEvent>()

    fun add(event: AuditEvent) {
        store += event
    }

    override fun signInCounts(
        tenantId: TenantId,
        since: Instant,
    ): SignInCounts {
        val recent = store.filter { it.tenantId == tenantId && it.createdAt >= since }
        return SignInCounts(
            completed = recent.count { it.eventType in AuditEventSets.SIGN_IN_COMPLETED }.toLong(),
            failed = recent.count { it.eventType in AuditEventSets.SIGN_IN_FAILURE }.toLong(),
        )
    }

    override fun worstFailureBurst(
        tenantId: TenantId,
        since: Instant,
        window: Duration,
        min: Int,
    ): FailureBurst? {
        val failures =
            store
                .withIndex()
                .filter { (_, e) ->
                    e.tenantId == tenantId && e.createdAt >= since && e.eventType in AuditEventSets.SIGN_IN_FAILURE
                }.mapNotNull { (index, e) ->
                    val user = e.userId?.let { users.findById(it, tenantId) }
                    when {
                        user != null -> Failure(index, e.createdAt, "user:${user.id?.value}", user.username, false)
                        e.ipAddress != null -> Failure(index, e.createdAt, "ip:${e.ipAddress}", e.ipAddress, true)
                        else -> null
                    }
                }
        return failures
            .groupBy { it.partition }
            .values
            .flatMap { group ->
                group.map { end ->
                    val count = group.count { it.at <= end.at && !it.at.isBefore(end.at.minus(window)) }
                    end to count
                }
            }.filter { (_, count) -> count >= min }
            .maxWithOrNull(compareBy({ it.second }, { it.first.at }, { it.first.index }))
            ?.let { (end, count) -> FailureBurst(end.who, end.isIp, count, end.at) }
    }

    override fun activeSessionUsers(
        tenantId: TenantId,
        now: Instant,
    ): Int =
        sessions
            .all()
            .filter { it.tenantId == tenantId && it.revokedAt == null && it.expiresAt.isAfter(now) }
            .mapNotNull { it.userId }
            .distinct()
            .size

    private class Failure(
        val index: Int,
        val at: Instant,
        val partition: String,
        val who: String,
        val isIp: Boolean,
    )
}
