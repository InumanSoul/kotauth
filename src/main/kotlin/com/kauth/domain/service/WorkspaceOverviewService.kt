package com.kauth.domain.service

import com.kauth.domain.model.Application
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.UserStatusFilter
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogEntry
import com.kauth.domain.port.AuditLogFilter
import com.kauth.domain.port.AuditLogSearch
import com.kauth.domain.port.MfaOverviewQuery
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.SignInCounts
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WebhookDeliveryRepository
import com.kauth.domain.port.WebhookEndpointRepository
import com.kauth.domain.port.WorkspaceOverviewQuery
import java.time.Duration
import java.time.Instant

/** A workspace's users by status; every user is one or the other. */
data class UserTotals(
    val active: Long,
    val disabled: Long,
) {
    val total: Long get() = active + disabled
}

/** Everything the workspace Overview page shows, gathered at one instant. */
data class WorkspaceOverview(
    val attention: List<AttentionItem>,
    val users: UserTotals,
    val applications: List<Application>,
    val activeSessions: Long,
    val signedInUsers: Int,
    val signIns: SignInCounts,
    val recent: List<AuditLogEntry>,
)

/**
 * Gathers the workspace Overview at [overview]'s `now`. Each call runs a fixed number of tenant-scoped queries,
 * whatever the number of users, events or webhook endpoints: the enabled endpoints' recent deliveries are one
 * query for all of them, and none when there are no enabled endpoints.
 */
class WorkspaceOverviewService(
    private val users: UserRepository,
    private val applications: ApplicationRepository,
    private val sessions: SessionRepository,
    private val overviewQuery: WorkspaceOverviewQuery,
    private val mfaOverview: MfaOverviewQuery,
    private val webhookEndpoints: WebhookEndpointRepository,
    private val webhookDeliveries: WebhookDeliveryRepository,
    private val auditLog: AuditLogSearch,
) {
    fun overview(
        tenant: Tenant,
        now: Instant,
    ): WorkspaceOverview {
        val since = now.minus(WorkspaceAttention.BURST_LOOKBACK)
        val endpoints = webhookEndpoints.findByTenantId(tenant.id)
        val enabledIds = endpoints.filter { it.enabled }.mapNotNull { it.id }
        val recentDeliveries =
            if (enabledIds.isEmpty()) {
                emptyMap()
            } else {
                webhookDeliveries.recentForEndpoints(tenant.id, enabledIds, WorkspaceAttention.RECENT_DELIVERIES)
            }
        val attention =
            WorkspaceAttention.evaluate(
                AttentionInput(
                    webhooks = endpoints,
                    recentDeliveries = recentDeliveries,
                    registrationEnabled = tenant.registrationEnabled,
                    emailVerificationRequired = tenant.emailVerificationRequired,
                    mfaPolicy = tenant.mfaPolicy,
                    mfa = mfaOverview.counts(tenant.id, passkeysCount = tenant.passkeysEnabled),
                    failureBurst =
                        overviewQuery.worstFailureBurst(
                            tenant.id,
                            since,
                            WorkspaceAttention.BURST_WINDOW,
                            WorkspaceAttention.BURST_MIN_FAILURES,
                        ),
                ),
            )
        return WorkspaceOverview(
            attention = attention,
            users =
                UserTotals(
                    active = users.countByTenantId(tenant.id, status = UserStatusFilter.ACTIVE),
                    disabled = users.countByTenantId(tenant.id, status = UserStatusFilter.DISABLED),
                ),
            applications = applications.findByTenantId(tenant.id),
            activeSessions = sessions.countActiveByTenant(tenant.id).toLong(),
            signedInUsers = sessions.activeSessionUsers(tenant.id, now),
            signIns = overviewQuery.signInCounts(tenant.id, since),
            recent = auditLog.search(tenant.id, AuditLogFilter(since = now.minus(RECENT_WINDOW)), RECENT_EVENTS, 0),
        )
    }

    private companion object {
        const val RECENT_EVENTS = 6
        val RECENT_WINDOW: Duration = Duration.ofDays(30)
    }
}
