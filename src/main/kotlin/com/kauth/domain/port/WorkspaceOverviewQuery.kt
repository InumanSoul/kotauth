package com.kauth.domain.port

import com.kauth.domain.model.AuditEventSets
import com.kauth.domain.model.TenantId
import java.time.Duration
import java.time.Instant

/** Sign-ins since a time, by [AuditEventSets.SIGN_IN_COMPLETED] and [AuditEventSets.SIGN_IN_FAILURE]. */
data class SignInCounts(
    val completed: Long,
    val failed: Long,
)

/** [count] sign-in failures for one user, or one IP address when [isIp], within a window ending at [endedAt]. */
data class FailureBurst(
    val who: String,
    val isIp: Boolean,
    val count: Int,
    val endedAt: Instant,
)

/** The figures the workspace Overview shows, each one tenant-scoped statement. */
interface WorkspaceOverviewQuery {
    fun signInCounts(
        tenantId: TenantId,
        since: Instant,
    ): SignInCounts

    /**
     * The largest number of sign-in failures since [since] for one user (or, when the failure has no user, one
     * IP address) within any [window] ending at a failure, when it is at least [min]. A window includes both
     * ends. On a tie, the burst that ended later wins. Null when no burst reaches [min].
     */
    fun worstFailureBurst(
        tenantId: TenantId,
        since: Instant,
        window: Duration,
        min: Int,
    ): FailureBurst?

    /** Distinct users with a session that is neither revoked nor expired at [now]; machine sessions have none. */
    fun activeSessionUsers(
        tenantId: TenantId,
        now: Instant,
    ): Int
}
