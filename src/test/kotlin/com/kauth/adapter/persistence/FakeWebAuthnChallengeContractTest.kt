package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnChallengeRepository

/** [WebAuthnChallengeContract] against the in-memory fake used by every unit test. */
class FakeWebAuthnChallengeContractTest : WebAuthnChallengeContract() {
    override val challenges = FakeWebAuthnChallengeRepository()
    override val users = FakeUserRepository()

    private var nextTenant = 1

    override fun newTenant(slug: String): TenantId = TenantId(nextTenant++)
}
