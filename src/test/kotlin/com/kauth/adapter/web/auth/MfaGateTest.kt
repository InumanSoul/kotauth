package com.kauth.adapter.web.auth

import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.Role
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.MfaService
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.infrastructure.PortalClientProvisioning
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MfaGateTest {
    private val mfaRepository = FakeMfaRepository()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val roles = FakeRoleRepository()
    private val mfaService =
        MfaService(
            mfaRepository,
            FakeUserRepository(),
            FakeTenantRepository(),
            FakePasswordHasher(),
            FakeAuditLogPort(),
            passkeys = passkeys,
        )
    private val gate = MfaGate(mfaService, roles, passkeyStepAvailable = true)

    /** The headless email-code API, which cannot run a WebAuthn ceremony. */
    private val apiGate = MfaGate(mfaService, roles)
    private val alice = UserId(10)

    private fun workspace(policy: String) =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            securityConfig = SecurityConfig(mfaPolicy = policy),
        )

    private fun enrollAlice() {
        mfaRepository.saveEnrollment(
            MfaEnrollment(userId = alice, tenantId = TenantId(1), secret = "secret", verified = true),
        )
    }

    private fun makeAliceAdmin() {
        val admin = roles.add(Role(tenantId = TenantId(1), name = "admin"))
        roles.assignRoleToUser(alice, admin.id!!)
    }

    private fun givePasskeyToAlice() {
        passkeys.save(
            WebAuthnCredential(
                userId = alice,
                tenantId = TenantId(1),
                credentialId = "alice-phone",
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

    @BeforeTest
    fun reset() {
        mfaRepository.clear()
        passkeys.clear()
        roles.clear()
    }

    @Test
    fun `a passkey-only user is asked for the passkey only when a second factor is required`() {
        givePasskeyToAlice()
        assertEquals(MfaStep.CHALLENGE, gate.stepFor(alice, workspace("required"), "spa-app"))
        assertEquals(MfaStep.PROCEED, gate.stepFor(alice, workspace("optional"), "spa-app"))
        assertEquals(MfaStep.CHALLENGE, gate.stepFor(alice, workspace("optional"), "spa-app", true))
        assertEquals(MfaStep.PROCEED, gate.stepFor(alice, workspace("required_admins"), "spa-app"))
        makeAliceAdmin()
        assertEquals(MfaStep.CHALLENGE, gate.stepFor(alice, workspace("required_admins"), "spa-app"))
    }

    @Test
    fun `a user with both is challenged under every policy, like an authenticator user`() {
        givePasskeyToAlice()
        enrollAlice()
        listOf("optional", "required", "required_admins").forEach { policy ->
            assertEquals(MfaStep.CHALLENGE, gate.stepFor(alice, workspace(policy), "spa-app"), policy)
        }
    }

    @Test
    fun `with passkeys off a passkey-only user is treated as having no second factor`() {
        givePasskeyToAlice()
        val off = { policy: String -> workspace(policy).copy(passkeysEnabled = false) }
        assertEquals(MfaStep.ENROLLMENT_REQUIRED, gate.stepFor(alice, off("required"), "spa-app"))
        assertEquals(MfaStep.PROCEED, gate.stepFor(alice, off("optional"), "spa-app"))
    }

    @Test
    fun `where no passkey step can run a passkey-only user is treated as having no second factor`() {
        givePasskeyToAlice()
        assertEquals(MfaStep.ENROLLMENT_REQUIRED, apiGate.stepFor(alice, workspace("required"), "spa-app"))
        assertEquals(MfaStep.PROCEED, apiGate.stepFor(alice, workspace("optional"), "spa-app"))
        enrollAlice()
        assertEquals(MfaStep.CHALLENGE, apiGate.stepFor(alice, workspace("optional"), "spa-app"))
    }

    @Test
    fun `an enrolled user is challenged under every policy`() {
        enrollAlice()
        listOf("optional", "required", "required_admins").forEach { policy ->
            assertEquals(MfaStep.CHALLENGE, gate.stepFor(alice, workspace(policy), "spa-app"), policy)
        }
    }

    @Test
    fun `an enrolled user is challenged on the portal too`() {
        enrollAlice()
        assertEquals(
            MfaStep.CHALLENGE,
            gate.stepFor(alice, workspace("optional"), PortalClientProvisioning.PORTAL_CLIENT_ID),
        )
    }

    @Test
    fun `an unverified enrollment does not count`() {
        mfaRepository.saveEnrollment(
            MfaEnrollment(userId = alice, tenantId = TenantId(1), secret = "secret", verified = false),
        )
        assertEquals(MfaStep.PROCEED, gate.stepFor(alice, workspace("optional"), "spa-app"))
        assertEquals(MfaStep.ENROLLMENT_REQUIRED, gate.stepFor(alice, workspace("required"), "spa-app"))
    }

    @Test
    fun `an unenrolled user proceeds when MFA is optional`() {
        assertEquals(MfaStep.PROCEED, gate.stepFor(alice, workspace("optional"), "spa-app"))
    }

    @Test
    fun `an unenrolled user is refused when MFA is required`() {
        assertEquals(MfaStep.ENROLLMENT_REQUIRED, gate.stepFor(alice, workspace("required"), "spa-app"))
    }

    @Test
    fun `the portal asks for enrollment like any other application`() {
        assertEquals(
            MfaStep.ENROLLMENT_REQUIRED,
            gate.stepFor(alice, workspace("required"), PortalClientProvisioning.PORTAL_CLIENT_ID),
        )
    }

    @Test
    fun `required_admins refuses an unenrolled admin and lets anyone else through`() {
        assertEquals(MfaStep.PROCEED, gate.stepFor(alice, workspace("required_admins"), "spa-app"))
        makeAliceAdmin()
        assertEquals(MfaStep.ENROLLMENT_REQUIRED, gate.stepFor(alice, workspace("required_admins"), "spa-app"))
    }

    @Test
    fun `without an MFA service nothing is asked`() {
        assertEquals(MfaStep.PROCEED, MfaGate(null, null).stepFor(alice, workspace("required"), "spa-app"))
    }
}
