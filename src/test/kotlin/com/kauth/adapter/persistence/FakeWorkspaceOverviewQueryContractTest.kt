package com.kauth.adapter.persistence

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWorkspaceOverviewQuery

/** [WorkspaceOverviewQueryContract] against the in-memory fakes used by every unit test. */
class FakeWorkspaceOverviewQueryContractTest : WorkspaceOverviewQueryContract() {
    override val users = FakeUserRepository()
    override val sessions = FakeSessionRepository()
    private val fake = FakeWorkspaceOverviewQuery(users, sessions)
    override val query = fake

    private var nextTenant = 1

    override fun newTenant(slug: String): TenantId = TenantId(nextTenant++)

    override fun seed(event: AuditEvent) = fake.add(event)
}
