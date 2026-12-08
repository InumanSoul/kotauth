package com.kauth.adapter.persistence

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogSearch
import com.kauth.fakes.FakeUserRepository

/** [AuditLogSearchContract] against the in-memory fakes used by every unit test. */
class FakeAuditLogSearchContractTest : AuditLogSearchContract() {
    override val users = FakeUserRepository()
    override val apps = FakeApplicationRepository()
    private val fake = FakeAuditLogSearch(users, apps)
    override val search = fake

    private var nextTenant = 1

    override fun newTenant(slug: String): TenantId = TenantId(nextTenant++)

    override fun seed(event: AuditEvent) = fake.add(event)
}
