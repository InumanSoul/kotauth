package com.kauth.domain.service

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.port.AssertionResultData
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnChallengeRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.infrastructure.InMemoryRateLimiter
import com.kauth.infrastructure.TotpUtil
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Recovery codes never outlive the second factors they stand in for. */
class PasskeyRecoveryCodesLifecycleTest {
    private val mfaRepo = FakeMfaRepository()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val users = FakeUserRepository()
    private val tenants = FakeTenantRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val relyingParty = FakeRelyingPartyAdapter()
    private val mfa = MfaService(mfaRepo, users, tenants, hasher, auditLog, passkeys = passkeys)
    private val webAuthn =
        WebAuthnService(
            credentialRepository = passkeys,
            relyingParty = relyingParty,
            challenges = FakeWebAuthnChallengeRepository(),
            startLimiter = InMemoryRateLimiter(1000, 60),
            secondFactorStartLimiter = InMemoryRateLimiter(1000, 60),
            secretKey = "test-secret-key-32chars-long-xxxx",
            auditLog = auditLog,
            userRepository = users,
            tenantRepository = tenants,
            recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(mfaRepo, passkeys),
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

    private fun addPasskey(
        credentialId: String,
        userId: UserId = alice,
        tenantId: TenantId = workspace,
        signCounter: Long = 0,
    ): Long =
        passkeys
            .save(
                WebAuthnCredential(
                    userId = userId,
                    tenantId = tenantId,
                    credentialId = credentialId,
                    publicKeyCose = ByteArray(4),
                    signCounter = signCounter,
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

    private fun enrollAuthenticator(): List<String> {
        val begun = mfa.beginEnrollment(alice, workspace, "Acme") as MfaResult.Success<EnrollmentResponse>
        mfa.verifyEnrollment(alice, TotpUtil.generateCode(begun.value.enrollment.secret))
        return begun.value.recoveryCodes
    }

    private fun addAuthenticator() =
        mfaRepo.saveEnrollment(MfaEnrollment(userId = alice, tenantId = workspace, secret = "s", verified = true))

    private fun revokedDetail(type: AuditEventType) = auditLog.events.single { it.eventType == type }.details

    @Test
    fun `revoking one of two passkeys deletes the codes`() {
        val first = addPasskey("cred-1")
        val old = assertNotNull(mfa.recoveryCodesForFirstPasskey(alice, workspace))
        addPasskey("cred-2")

        webAuthn.revoke(alice, first, workspace, byAdmin = true)

        assertEquals(0, mfa.recoveryCodesLeft(alice, workspace))
        old.forEach { assertIs<MfaResult.Failure>(mfa.verifyRecoveryCode(alice, it)) }
    }

    @Test
    fun `revoking a passkey deletes the codes of a user who keeps an authenticator app`() {
        val first = addPasskey("cred-1")
        val old = assertNotNull(mfa.recoveryCodesForFirstPasskey(alice, workspace))
        addAuthenticator()

        assertIs<WebAuthnResult.Success<Int>>(webAuthn.revoke(alice, first, workspace))

        assertEquals(0, mfa.recoveryCodesLeft(alice, workspace))
        old.forEach { assertIs<MfaResult.Failure>(mfa.verifyRecoveryCode(alice, it)) }
        assertEquals("8", revokedDetail(AuditEventType.PASSKEY_REVOKED)["recoveryCodesRevoked"])
    }

    @Test
    fun `codes an attacker got with a passkey stop working once the victim revokes it`() {
        val attackerPasskey = addPasskey("attacker")
        val attackerCodes = assertNotNull(mfa.recoveryCodesForFirstPasskey(alice, workspace))
        assertTrue(enrollAuthenticator().isEmpty(), "Unused codes are kept and none are shown")
        assertEquals(MfaService.RECOVERY_CODE_COUNT, mfa.recoveryCodesLeft(alice, workspace))

        webAuthn.revoke(alice, attackerPasskey, workspace)

        attackerCodes.forEach { assertIs<MfaResult.Failure>(mfa.verifyRecoveryCode(alice, it)) }
        assertTrue(mfa.secondFactorFor(alice, tenants.findById(workspace)!!).isEnrolled)
    }

    @Test
    fun `revoking a credential that is not the user's deletes no codes`() {
        val bob = UserId(11)
        val bobsPasskey = addPasskey("bob", userId = bob)
        val otherWorkspacePasskey = addPasskey("elsewhere", tenantId = TenantId(2))
        addPasskey("cred-1")
        mfa.recoveryCodesForFirstPasskey(alice, workspace)

        listOf(bobsPasskey, otherWorkspacePasskey, 999_999L).forEach {
            assertEquals(
                WebAuthnResult.Failure(WebAuthnError.CredentialNotFound),
                webAuthn.revoke(alice, it, workspace),
            )
        }

        assertEquals(MfaService.RECOVERY_CODE_COUNT, mfa.recoveryCodesLeft(alice, workspace))
        assertTrue(passkeys.findById(otherWorkspacePasskey) != null, "Another workspace's passkey stays")
    }

    @Test
    fun `an admin reset deletes the codes of a user who keeps an authenticator app`() {
        addPasskey("cred-1")
        mfa.recoveryCodesForFirstPasskey(alice, workspace)
        addAuthenticator()

        webAuthn.adminResetAll(workspace, alice)

        assertEquals(0, mfa.recoveryCodesLeft(alice, workspace))
        assertEquals("8", revokedDetail(AuditEventType.PASSKEY_ADMIN_RESET_ALL)["recoveryCodesRevoked"])
    }

    @Test
    fun `an admin reset of a user with no passkey deletes no codes`() {
        addAuthenticator()
        val codes = assertNotNull(mfa.issueRecoveryCodes(alice, workspace) as? MfaResult.Success).value

        webAuthn.adminResetAll(workspace, alice)

        assertEquals(MfaService.RECOVERY_CODE_COUNT, mfa.recoveryCodesLeft(alice, workspace))
        assertIs<MfaResult.Success<Boolean>>(mfa.verifyRecoveryCode(alice, codes.first()))
    }

    @Test
    fun `removing a cloned passkey deletes the codes of a user who keeps an authenticator app`() {
        addPasskey(FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID, signCounter = 5)
        mfa.recoveryCodesForFirstPasskey(alice, workspace)
        addAuthenticator()
        relyingParty.queueAssertion(
            AssertionResultData(
                credentialId = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID,
                userHandle = ByteArray(32),
                newSignCounter = 3,
                userVerified = true,
            ),
        )
        val tenant = tenants.findById(workspace)!!
        val challenge = (webAuthn.startAuthentication(tenant, "203.0.113.7") as WebAuthnResult.Success).value.challenge

        val result =
            webAuthn.finishAuthentication(
                tenant,
                challenge,
                AuthenticationFinishRequest(credentialJson = "{}"),
            )

        assertEquals(WebAuthnResult.Failure(WebAuthnError.CounterReplayDetected), result)
        assertEquals(0, mfa.recoveryCodesLeft(alice, workspace))
        assertEquals("8", revokedDetail(AuditEventType.PASSKEY_REPLAY_REJECTED)["recoveryCodesRevoked"])
    }

    @Test
    fun `an admin reset of every passkey deletes the codes, and re-adding one shows a new set`() {
        addPasskey("cred-1")
        addPasskey("cred-2")
        val old = assertNotNull(mfa.issueRecoveryCodes(alice, workspace) as? MfaResult.Success).value

        webAuthn.adminResetAll(workspace, alice)
        assertEquals(0, mfa.recoveryCodesLeft(alice, workspace))

        addPasskey("cred-3")
        assertNotNull(mfa.recoveryCodesForFirstPasskey(alice, workspace))
        old.forEach { assertIs<MfaResult.Failure>(mfa.verifyRecoveryCode(alice, it)) }
    }
}
