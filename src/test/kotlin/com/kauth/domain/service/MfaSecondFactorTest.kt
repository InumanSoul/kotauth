package com.kauth.domain.service

import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.SecondFactor
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MfaSecondFactorTest {
    private val mfaRepo = FakeMfaRepository()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val svc =
        MfaService(
            mfaRepository = mfaRepo,
            userRepository = FakeUserRepository(),
            tenantRepository = FakeTenantRepository(),
            passwordHasher = FakePasswordHasher(),
            auditLog = FakeAuditLogPort(),
            passkeys = passkeys,
        )

    private val alice = UserId(10)
    private val workspace = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme", issuerUrl = null)
    private val passkeysOff = workspace.copy(passkeysEnabled = false)

    @BeforeTest
    fun reset() {
        mfaRepo.clear()
        passkeys.clear()
    }

    private fun enrollTotp(
        verified: Boolean = true,
        enabled: Boolean = true,
        tenantId: TenantId = workspace.id,
    ) {
        mfaRepo.saveEnrollment(
            MfaEnrollment(userId = alice, tenantId = tenantId, secret = "s", verified = verified, enabled = enabled),
        )
    }

    private fun addPasskey(tenantId: TenantId = workspace.id) {
        passkeys.save(
            WebAuthnCredential(
                userId = alice,
                tenantId = tenantId,
                credentialId = "cred-${tenantId.value}",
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

    @Test
    fun `a user with nothing has no second factor`() {
        assertEquals(SecondFactor.NONE, svc.secondFactorFor(alice, workspace))
    }

    @Test
    fun `a verified authenticator app is the authenticator factor`() {
        enrollTotp()
        assertEquals(SecondFactor.AUTHENTICATOR, svc.secondFactorFor(alice, workspace))
    }

    @Test
    fun `an unverified or disabled authenticator app does not count`() {
        enrollTotp(verified = false)
        assertEquals(SecondFactor.NONE, svc.secondFactorFor(alice, workspace))
        mfaRepo.clear()
        enrollTotp(enabled = false)
        assertEquals(SecondFactor.NONE, svc.secondFactorFor(alice, workspace))
    }

    @Test
    fun `an authenticator enrolled in another workspace does not count`() {
        enrollTotp(tenantId = TenantId(2))
        assertEquals(SecondFactor.NONE, svc.secondFactorFor(alice, workspace))
    }

    @Test
    fun `a passkey is the passkey factor while the workspace has passkeys on`() {
        addPasskey()
        assertEquals(SecondFactor.PASSKEY, svc.secondFactorFor(alice, workspace))
    }

    @Test
    fun `a passkey counts for nothing while the workspace has passkeys off`() {
        addPasskey()
        assertEquals(SecondFactor.NONE, svc.secondFactorFor(alice, passkeysOff))
    }

    @Test
    fun `a passkey in another workspace does not count`() {
        addPasskey(tenantId = TenantId(2))
        assertEquals(SecondFactor.NONE, svc.secondFactorFor(alice, workspace))
    }

    @Test
    fun `both factors are both`() {
        enrollTotp()
        addPasskey()
        assertEquals(SecondFactor.BOTH, svc.secondFactorFor(alice, workspace))
    }

    @Test
    fun `with passkeys off a user with both has the authenticator only`() {
        enrollTotp()
        addPasskey()
        assertEquals(SecondFactor.AUTHENTICATOR, svc.secondFactorFor(alice, passkeysOff))
    }

    @Test
    fun `without the passkey port only the authenticator is seen`() {
        val totpOnly =
            MfaService(mfaRepo, FakeUserRepository(), FakeTenantRepository(), FakePasswordHasher(), FakeAuditLogPort())
        addPasskey()
        assertEquals(SecondFactor.NONE, totpOnly.secondFactorFor(alice, workspace))
    }
}
