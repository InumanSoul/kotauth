package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeMfaOverviewQuery
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository

/** [MfaOverviewContract] against the in-memory fakes used by every unit test. */
class FakeMfaOverviewContractTest : MfaOverviewContract() {
    override val users = FakeUserRepository()
    override val mfa = FakeMfaRepository()
    override val passkeys = FakeWebAuthnCredentialRepository()
    override val groups = FakeGroupRepository()
    override val roles = FakeRoleRepository(groups)
    override val query = FakeMfaOverviewQuery(users, mfa, passkeys, roles)

    private var nextTenant = 1

    override fun newTenant(slug: String): TenantId = TenantId(nextTenant++)
}
