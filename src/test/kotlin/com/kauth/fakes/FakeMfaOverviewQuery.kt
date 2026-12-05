package com.kauth.fakes

import com.kauth.domain.model.TenantId
import com.kauth.domain.port.MfaCounts
import com.kauth.domain.port.MfaOverviewQuery
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.MfaUserFilter
import com.kauth.domain.port.MfaUserRow
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WebAuthnCredentialRepository
import com.kauth.domain.service.MfaPolicyImpact

/** [MfaOverviewQuery] over the other fakes, worked out by the in-memory [MfaPolicyImpact]. */
class FakeMfaOverviewQuery(
    private val users: UserRepository,
    private val mfa: MfaRepository,
    private val passkeys: WebAuthnCredentialRepository,
    private val roles: RoleRepository,
) : MfaOverviewQuery {
    var countsCalls = 0
        private set
    var pageCalls = 0
        private set

    override fun counts(
        tenantId: TenantId,
        passkeysCount: Boolean,
    ): MfaCounts {
        countsCalls++
        return impact(tenantId, passkeysCount).counts
    }

    override fun page(
        tenantId: TenantId,
        filter: MfaUserFilter,
        passkeysCount: Boolean,
        limit: Int,
        offset: Int,
    ): List<MfaUserRow> {
        pageCalls++
        return impact(tenantId, passkeysCount).rows(filter).drop(offset).take(limit)
    }

    private fun impact(
        tenantId: TenantId,
        passkeysCount: Boolean,
    ) = MfaPolicyImpact.of(tenantId, passkeysCount, users, mfa, passkeys, roles)
}
