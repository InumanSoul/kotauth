package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeUserRepository

/** [SessionSearchContract] against the in-memory fakes used by every unit test. */
class FakeSessionSearchContractTest : SessionSearchContract() {
    override val users = FakeUserRepository()
    override val apps = FakeApplicationRepository()
    override val sessions = FakeSessionRepository(users, apps)

    private var nextTenant = 1

    override fun newTenant(slug: String): TenantId = TenantId(nextTenant++)
}
