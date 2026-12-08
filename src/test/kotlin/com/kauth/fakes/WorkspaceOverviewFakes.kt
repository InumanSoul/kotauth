package com.kauth.fakes

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.service.WorkspaceOverviewService

/**
 * A [WorkspaceOverviewService] over the given fakes, with empty ones for every port a test does not seed. Its
 * audit figures read the events [recorded] returns.
 */
fun fakeWorkspaceOverviewService(
    users: UserRepository,
    applications: ApplicationRepository,
    sessions: SessionRepository,
    roles: RoleRepository = FakeRoleRepository(FakeGroupRepository()),
    recorded: () -> List<AuditEvent> = { emptyList() },
): WorkspaceOverviewService {
    val endpoints = FakeWebhookEndpointRepository()
    return WorkspaceOverviewService(
        users = users,
        applications = applications,
        sessions = sessions,
        overviewQuery = FakeWorkspaceOverviewQuery(users, recorded),
        mfaOverview = FakeMfaOverviewQuery(users, FakeMfaRepository(), FakeWebAuthnCredentialRepository(), roles),
        webhookEndpoints = endpoints,
        webhookDeliveries = FakeWebhookDeliveryRepository(endpoints),
        auditLog = FakeAuditLogSearch(users, applications, recorded),
    )
}
