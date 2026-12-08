package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakeUserRepository

/** [MfaRepositoryContract] against the in-memory fake used by every unit test. */
class FakeMfaRepositoryContractTest : MfaRepositoryContract() {
    override val mfa = FakeMfaRepository()
    override val users = FakeUserRepository()

    private var nextTenant = 1

    override fun newTenant(slug: String): TenantId = TenantId(nextTenant++)
}
