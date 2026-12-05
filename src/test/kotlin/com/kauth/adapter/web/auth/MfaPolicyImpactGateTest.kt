package com.kauth.adapter.web.auth

import com.kauth.domain.model.Group
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.MFA_POLICIES
import com.kauth.domain.service.MfaPolicyImpact
import com.kauth.domain.service.MfaService
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeMfaOverviewQuery
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The impact count on the MFA page must name exactly the users the sign-in gate would send to
 * set up a second factor, so both run here over the same fakes. [MfaPolicyImpact] names them; the
 * page's query is held to it by MfaOverviewContract.
 */
class MfaPolicyImpactGateTest {
    private val tenantId = TenantId(1)
    private val otherTenant = TenantId(2)
    private val users = FakeUserRepository()
    private val mfa = FakeMfaRepository()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val groups = FakeGroupRepository()
    private val roles = FakeRoleRepository(groups)

    // This fake stands in for the SQL; PostgresMfaOverviewContractTest holds the real query to the same rule.
    private val overview = FakeMfaOverviewQuery(users, mfa, passkeys, roles)
    private val service =
        MfaService(
            mfa,
            users,
            FakeTenantRepository(),
            FakePasswordHasher(),
            FakeAuditLogPort(),
            passkeys = passkeys,
            overview = overview,
        )
    private val gate = MfaGate(service, roles, passkeyStepAvailable = true)

    private val totpOnly = UserId(1)
    private val passkeyOnly = UserId(2)
    private val both = UserId(3)
    private val none = UserId(4)
    private val adminDirect = UserId(5)
    private val adminByGroup = UserId(6)
    private val adminByComposite = UserId(7)
    private val adminBySubgroup = UserId(8)
    private val disabledAdmin = UserId(9)
    private val passkeyAdmin = UserId(10)
    private val unverifiedTotp = UserId(11)
    private val switchedOffTotp = UserId(12)
    private val otherWorkspaceAdmin = UserId(13)

    private fun seed() {
        (1..12).forEach { users.add(user(UserId(it), enabled = it != 9)) }
        users.add(user(otherWorkspaceAdmin, tenant = otherTenant))

        enroll(totpOnly)
        enroll(both)
        enroll(unverifiedTotp, verified = false)
        enroll(switchedOffTotp, enabled = false)
        passkey(passkeyOnly)
        passkey(both)
        passkey(passkeyAdmin)

        val admin = roles.add(Role(tenantId = tenantId, name = "admin", scope = RoleScope.TENANT)).id!!
        val ops = roles.add(Role(tenantId = tenantId, name = "ops", scope = RoleScope.TENANT)).id!!
        roles.addChildRole(ops, admin)
        listOf(adminDirect, disabledAdmin, passkeyAdmin).forEach { roles.assignRoleToUser(it, admin) }
        roles.assignRoleToUser(adminByComposite, ops)

        val staff = groups.add(Group(tenantId = tenantId, name = "staff")).id!!
        val oncall = groups.add(Group(tenantId = tenantId, name = "oncall", parentGroupId = staff)).id!!
        groups.assignRoleToGroup(staff, admin)
        groups.addUserToGroup(adminByGroup, staff)
        groups.addUserToGroup(adminBySubgroup, oncall)

        // An "admin" role of another workspace makes nobody here an admin.
        val foreignAdmin = roles.add(Role(tenantId = otherTenant, name = "admin", scope = RoleScope.TENANT)).id!!
        roles.assignRoleToUser(none, foreignAdmin)
        roles.assignRoleToUser(otherWorkspaceAdmin, foreignAdmin)
    }

    @Test
    fun `the users counted are exactly those the gate sends to setup, for every policy`() {
        seed()
        listOf(true, false).forEach { passkeysOn ->
            MFA_POLICIES.forEach { policy ->
                val tenant = workspace(policy, passkeysOn)
                val gated =
                    users
                        .findByTenantId(tenantId, null)
                        .filter { it.enabled }
                        .filter { gate.stepFor(it.id!!, tenant, "app") == MfaStep.ENROLLMENT_REQUIRED }
                        .map { it.id }
                        .toSet()

                val named = oracle(passkeysOn).affected(policy).map { it.id }.toSet()

                assertEquals(gated, named, "policy $policy, passkeys on: $passkeysOn")
                assertEquals(gated.size, service.policyImpact(tenant).affected(policy), "policy $policy")
            }
        }
    }

    @Test
    fun `the passkey-off count is what turning passkeys off adds to the gate, recovery codes or not`() {
        seed()
        // A passkey-only user holding recovery codes is still sent to setup: codes are not a factor.
        mfa.replaceRecoveryCodes(
            passkeyOnly,
            listOf(MfaRecoveryCode(userId = passkeyOnly, tenantId = tenantId, codeHash = "h")),
        )
        MFA_POLICIES.forEach { policy ->
            val on = workspace(policy, passkeysOn = true)
            val off = workspace(policy, passkeysOn = false)

            fun gated(tenant: Tenant) =
                users
                    .findByTenantId(tenantId, null)
                    .filter { it.enabled }
                    .filter { gate.stepFor(it.id!!, tenant, "app") == MfaStep.ENROLLMENT_REQUIRED }
                    .toSet()

            assertEquals((gated(off) - gated(on)).size, service.passkeyOffImpact(on), "policy $policy")
            assertEquals(0, service.passkeyOffImpact(off), "already off, policy $policy")
        }
        assertEquals(2, service.passkeyOffImpact(workspace("required", passkeysOn = true)))
        assertEquals(1, service.passkeyOffImpact(workspace("required_admins", passkeysOn = true)))
        assertEquals(0, service.passkeyOffImpact(workspace("optional", passkeysOn = true)))
    }

    @Test
    fun `the counts per policy, with passkeys on and off`() {
        seed()
        val unprotected = setOf(none, unverifiedTotp, switchedOffTotp)
        val admins = setOf(adminDirect, adminByGroup, adminByComposite, adminBySubgroup)

        val on = service.policyImpact(workspace("optional", passkeysOn = true))
        assertEquals(
            mapOf("optional" to 0, "required_admins" to admins.size, "required" to (unprotected + admins).size),
            on.affected,
        )
        assertEquals(admins, oracle(passkeysOn = true).affected("required_admins").map { it.id }.toSet())

        // With passkeys off a passkey alone protects nobody, so both passkey-only users count.
        val off = service.policyImpact(workspace("optional", passkeysOn = false))
        assertEquals(
            mapOf(
                "optional" to 0,
                "required_admins" to admins.size + 1,
                "required" to (unprotected + admins + setOf(passkeyOnly, passkeyAdmin)).size,
            ),
            off.affected,
        )
    }

    @Test
    fun `the impact is one count of the workspace, never a lookup per user`() {
        seed()

        service.policyImpact(workspace("required", passkeysOn = true))

        assertEquals(1, overview.countsCalls)
        assertEquals(0, mfa.findEnrollmentByUserIdCalls)
        assertEquals(0, passkeys.findByUserIdCalls)
    }

    private fun oracle(passkeysOn: Boolean) = MfaPolicyImpact.of(tenantId, passkeysOn, users, mfa, passkeys, roles)

    private fun workspace(
        policy: String,
        passkeysOn: Boolean,
    ) = Tenant(
        id = tenantId,
        slug = "acme",
        displayName = "Acme",
        issuerUrl = null,
        securityConfig = SecurityConfig(mfaPolicy = policy),
        passkeysEnabled = passkeysOn,
    )

    private fun user(
        id: UserId,
        enabled: Boolean = true,
        tenant: TenantId = tenantId,
    ) = User(
        id = id,
        tenantId = tenant,
        username = "user${id.value}",
        email = "user${id.value}@acme.test",
        fullName = "User ${id.value}",
        passwordHash = "x",
        enabled = enabled,
    )

    private fun enroll(
        userId: UserId,
        verified: Boolean = true,
        enabled: Boolean = true,
    ) {
        mfa.saveEnrollment(
            MfaEnrollment(userId = userId, tenantId = tenantId, secret = "s", verified = verified, enabled = enabled),
        )
    }

    private fun passkey(userId: UserId) {
        passkeys.save(
            WebAuthnCredential(
                userId = userId,
                tenantId = tenantId,
                credentialId = "cred-${userId.value}",
                publicKeyCose = ByteArray(4),
                signCounter = 0,
                aaguid = null,
                transports = emptyList(),
                name = "Phone",
                backupEligible = true,
                backupState = true,
                createdAt = Instant.now(),
                lastUsedAt = null,
            ),
        )
    }
}
