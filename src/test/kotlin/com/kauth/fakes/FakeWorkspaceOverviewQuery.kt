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
 * [WorkspaceOverviewQuery] over events recorded elsewhere or added by hand and the user fake, with the database's window semantics:
 * a burst ends at a failure and reaches back [Duration] inclusive, peers at the same instant included. Each
 * failure counts for its workspace user and for its IP; on a tie the user wins.
 */
class FakeWorkspaceOverviewQuery(
    private val users: UserRepository,
    private val recorded: () -> List<AuditEvent> = { emptyList() },
) : WorkspaceOverviewQuery {
    private val added = mutableListOf<AuditEvent>()

    /** The events [recorded] elsewhere, then those added by hand. */
    private val store: List<AuditEvent> get() = recorded() + added

    fun add(event: AuditEvent) {
        added += event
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
                }.flatMap { (index, e) ->
                    val user = e.userId?.let { users.findById(it, tenantId) }
                    listOfNotNull(
                        user?.let { Failure(index, e.createdAt, "user:${it.id?.value}", it.username, false) },
                        e.ipAddress?.let { Failure(index, e.createdAt, "ip:$it", it, true) },
                    )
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
            .maxWithOrNull(compareBy({ it.second }, { it.first.at }, { it.first.index }, { !it.first.isIp }))
            ?.let { (end, count) -> FailureBurst(end.who, end.isIp, count, end.at) }
    }

    private class Failure(
        val index: Int,
        val at: Instant,
        val partition: String,
        val who: String,
        val isIp: Boolean,
    )
}
