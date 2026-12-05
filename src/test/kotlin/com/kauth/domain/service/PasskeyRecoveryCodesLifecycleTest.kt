package com.kauth.domain.service

import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnChallengeRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.infrastructure.InMemoryRateLimiter
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** Recovery codes never outlive the second factors they stand in for. */
class PasskeyRecoveryCodesLifecycleTest {
    private val mfaRepo = FakeMfaRepository()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val users = FakeUserRepository()
    private val tenants = FakeTenantRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val mfa = MfaService(mfaRepo, users, tenants, hasher, auditLog, passkeys = passkeys)
    private val webAuthn =
        WebAuthnService(
            credentialRepository = passkeys,
            relyingParty = FakeRelyingPartyAdapter(),
            challenges = FakeWebAuthnChallengeRepository(),
            startLimiter = InMemoryRateLimiter(1000, 60),
            secondFactorStartLimiter = InMemoryRateLimiter(1000, 60),
            secretKey = "test-secret-key-32chars-long-xxxx",
            auditLog = auditLog,
            userRepository = users,
            tenantRepository = tenants,
            mfaService = mfa,
        )

    private val alice = UserId(10)
    private val workspace = TenantId(1)

    @BeforeTest
    fun reset() {
        listOf(mfaRepo::clear, passkeys::clear, users::clear, tenants::clear, auditLog::clear).forEach { it() }
        tenants.add(
            Tenant(id = workspace, slug = "acme", displayName = "Acme", issuerUrl = null, passkeysEnabled = true),
        )
        users.add(
            User(
                id = alice,
                tenantId = workspace,
                username = "alice",
                email = "alice@example.com",
                fullName = "Alice",
                passwordHash = "hashed:pw",
            ),
        )
    }

    private fun addPasskey(credentialId: String): Long =
        passkeys
            .save(
                WebAuthnCredential(
                    userId = alice,
                    tenantId = workspace,
                    credentialId = credentialId,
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
            ).id!!

    @Test
    fun `revoking the last passkey deletes the codes, and the next passkey shows a new set`() {
        val first = addPasskey("cred-1")
        val old = assertNotNull(mfa.recoveryCodesForFirstPasskey(alice, workspace))

        webAuthn.revoke(alice, first, workspace)
        assertEquals(0, mfa.recoveryCodesLeft(alice, workspace))

        addPasskey("cred-2")
        val fresh = assertNotNull(mfa.recoveryCodesForFirstPasskey(alice, workspace))
        assertEquals(MfaService.RECOVERY_CODE_COUNT, fresh.size)
        old.forEach { assertIs<MfaResult.Failure>(mfa.verifyRecoveryCode(alice, it)) }
    }

    @Test
    fun `revoking one of two passkeys keeps the codes`() {
        val first = addPasskey("cred-1")
        mfa.recoveryCodesForFirstPasskey(alice, workspace)
        addPasskey("cred-2")

        webAuthn.revoke(alice, first, workspace, byAdmin = true)

        assertEquals(MfaService.RECOVERY_CODE_COUNT, mfa.recoveryCodesLeft(alice, workspace))
    }

    @Test
    fun `revoking the last passkey keeps the codes of a user with an authenticator app`() {
        val first = addPasskey("cred-1")
        mfa.recoveryCodesForFirstPasskey(alice, workspace)
        mfaRepo.saveEnrollment(MfaEnrollment(userId = alice, tenantId = workspace, secret = "s", verified = true))

        webAuthn.revoke(alice, first, workspace)

        assertEquals(MfaService.RECOVERY_CODE_COUNT, mfa.recoveryCodesLeft(alice, workspace))
    }

    @Test
    fun `an admin reset of every passkey deletes the codes, and re-adding one shows a new set`() {
        addPasskey("cred-1")
        addPasskey("cred-2")
        val old = assertNotNull(mfa.issueRecoveryCodes(alice, workspace) as? MfaResult.Success).value

        webAuthn.adminResetAll(workspace, alice, actorId = UserId(1))
        assertEquals(0, mfa.recoveryCodesLeft(alice, workspace))

        addPasskey("cred-3")
        assertNotNull(mfa.recoveryCodesForFirstPasskey(alice, workspace))
        old.forEach { assertIs<MfaResult.Failure>(mfa.verifyRecoveryCode(alice, it)) }
    }
}
