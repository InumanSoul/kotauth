package com.kauth.domain.service

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.infrastructure.TotpUtil
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Recovery codes held by a passkey user as well as by an authenticator-app user. */
class MfaRecoveryCodesTest {
    private val mfaRepo = FakeMfaRepository()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val users = FakeUserRepository()
    private val tenants = FakeTenantRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val svc =
        MfaService(
            mfaRepository = mfaRepo,
            userRepository = users,
            tenantRepository = tenants,
            passwordHasher = hasher,
            auditLog = auditLog,
            passkeys = passkeys,
        )

    private val alice = UserId(10)
    private val workspace = TenantId(1)

    @BeforeTest
    fun reset() {
        mfaRepo.clear()
        passkeys.clear()
        users.clear()
        tenants.clear()
        auditLog.clear()
        tenants.add(Tenant(id = workspace, slug = "acme", displayName = "Acme", issuerUrl = null))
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
        credentialId: String = "cred-1",
        tenantId: TenantId = workspace,
    ) {
        passkeys.save(
            WebAuthnCredential(
                userId = alice,
                tenantId = tenantId,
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
        )
    }

    private fun enrollAuthenticator(): List<String> {
        val begun = svc.beginEnrollment(alice, workspace, "Acme") as MfaResult.Success<EnrollmentResponse>
        svc.verifyEnrollment(alice, TotpUtil.generateCode(begun.value.enrollment.secret))
        return begun.value.recoveryCodes
    }

    private fun stillWork(codes: List<String>): Boolean {
        val stored = mfaRepo.findUnusedRecoveryCodes(alice)
        return codes.all { code -> stored.any { hasher.verify(code, it.codeHash) } }
    }

    @Test
    fun `the first passkey issues 8 codes and the second issues none`() {
        addPasskey("cred-1")
        val first = svc.recoveryCodesForFirstPasskey(alice, workspace)
        addPasskey("cred-2")
        val second = svc.recoveryCodesForFirstPasskey(alice, workspace)

        assertEquals(MfaService.RECOVERY_CODE_COUNT, assertNotNull(first).size)
        assertNull(second)
        assertEquals(MfaService.RECOVERY_CODE_COUNT, svc.recoveryCodesLeft(alice, workspace))
        assertTrue(stillWork(first))
    }

    @Test
    fun `a user with codes from an authenticator keeps them when adding a passkey`() {
        val fromAuthenticator = enrollAuthenticator()
        addPasskey()

        assertNull(svc.recoveryCodesForFirstPasskey(alice, workspace))
        assertEquals(MfaService.RECOVERY_CODE_COUNT, svc.recoveryCodesLeft(alice, workspace))
        assertTrue(stillWork(fromAuthenticator))
    }

    @Test
    fun `a first passkey replaces codes left from before and the old ones stop working`() {
        mfaRepo.replaceRecoveryCodes(
            alice,
            listOf(MfaRecoveryCode(userId = alice, tenantId = workspace, codeHash = hasher.hash("leftover"))),
        )
        addPasskey()

        val fresh = assertNotNull(svc.recoveryCodesForFirstPasskey(alice, workspace))

        assertEquals(MfaService.RECOVERY_CODE_COUNT, svc.recoveryCodesLeft(alice, workspace))
        assertTrue(stillWork(fresh))
        assertIs<MfaResult.Failure>(svc.verifyRecoveryCode(alice, "leftover"))
    }

    @Test
    fun `removing the authenticator deletes the codes of a user with no passkey`() {
        val codes = enrollAuthenticator()

        svc.disableMfa(alice, workspace)

        assertEquals(0, svc.recoveryCodesLeft(alice, workspace))
        codes.forEach { assertIs<MfaResult.Failure>(svc.verifyRecoveryCode(alice, it)) }
    }

    @Test
    fun `issueRecoveryCodes accepts a passkey holder and replaces the old codes`() {
        addPasskey()
        val old = assertNotNull(svc.recoveryCodesForFirstPasskey(alice, workspace))

        val issued = svc.issueRecoveryCodes(alice, workspace) as MfaResult.Success<List<String>>

        assertEquals(MfaService.RECOVERY_CODE_COUNT, svc.recoveryCodesLeft(alice, workspace))
        assertTrue(stillWork(issued.value))
        assertTrue(old.none { code -> mfaRepo.findUnusedRecoveryCodes(alice).any { hasher.verify(code, it.codeHash) } })
    }

    @Test
    fun `issueRecoveryCodes refuses a user with no second factor in the workspace`() {
        assertIs<MfaResult.Failure>(svc.issueRecoveryCodes(alice, workspace))
        addPasskey(tenantId = TenantId(2))
        assertIs<MfaResult.Failure>(svc.issueRecoveryCodes(alice, workspace), "A passkey elsewhere doesn't count")
        assertEquals(0, svc.recoveryCodesLeft(alice, workspace))
    }

    @Test
    fun `regenerateRecoveryCodes records the event without any code`() {
        addPasskey()

        val issued = svc.regenerateRecoveryCodes(alice, workspace, "203.0.113.9", "UA") as MfaResult.Success

        val event = auditLog.events.single { it.eventType == AuditEventType.MFA_RECOVERY_CODES_REGENERATED }
        assertEquals(mapOf("remaining" to "8"), event.details)
        assertEquals(alice, event.userId)
        val recorded = auditLog.events.joinToString { it.details.values.joinToString() }
        assertTrue(issued.value.none { recorded.contains(it) })
    }

    @Test
    fun `regenerateRecoveryCodes records nothing for a user who cannot hold codes`() {
        assertIs<MfaResult.Failure>(svc.regenerateRecoveryCodes(alice, workspace, null, null))
        assertTrue(auditLog.events.none { it.eventType == AuditEventType.MFA_RECOVERY_CODES_REGENERATED })
    }

    @Test
    fun `removing the authenticator deletes the codes even while a passkey remains`() {
        val codes = enrollAuthenticator()
        addPasskey()

        svc.disableMfa(alice, workspace)

        assertEquals(0, svc.recoveryCodesLeft(alice, workspace))
        codes.forEach { assertIs<MfaResult.Failure>(svc.verifyRecoveryCode(alice, it)) }
    }

    @Test
    fun `codes an attacker got with an authenticator app stop working once the victim removes it`() {
        addPasskey()
        assertNotNull(svc.recoveryCodesForFirstPasskey(alice, workspace))
        assertTrue(enrollAuthenticator().isEmpty(), "The passkey user's codes are kept and none are shown")
        val attackerCodes =
            assertIs<MfaResult.Success<List<String>>>(svc.regenerateRecoveryCodes(alice, workspace, null, null)).value

        svc.disableMfa(alice, workspace)

        attackerCodes.forEach { assertIs<MfaResult.Failure>(svc.verifyRecoveryCode(alice, it)) }
        assertEquals(1, passkeys.findByUserId(alice, workspace).size, "The victim keeps their passkey")
    }

    @Test
    fun `starting an authenticator keeps a passkey user's codes and shows none`() {
        addPasskey()
        val codes = assertNotNull(svc.recoveryCodesForFirstPasskey(alice, workspace))

        val begun = svc.beginEnrollment(alice, workspace, "Acme") as MfaResult.Success<EnrollmentResponse>
        val again = svc.beginEnrollment(alice, workspace, "Acme") as MfaResult.Success<EnrollmentResponse>

        assertTrue(begun.value.recoveryCodes.isEmpty())
        assertTrue(again.value.recoveryCodes.isEmpty())
        assertEquals(MfaService.RECOVERY_CODE_COUNT, svc.recoveryCodesLeft(alice, workspace))
        assertTrue(stillWork(codes))
    }

    @Test
    fun `a first passkey issues codes when the authenticator app is verified but turned off`() {
        enrollAuthenticator()
        val enrollment = mfaRepo.findEnrollmentByUserId(alice)!!
        mfaRepo.updateEnrollment(enrollment.copy(enabled = false))
        addPasskey()

        val codes = svc.recoveryCodesForFirstPasskey(alice, workspace)

        assertEquals(MfaService.RECOVERY_CODE_COUNT, codes?.size)
    }

    @Test
    fun `a passkey holder with no unused codes gets codes when starting an authenticator`() {
        // A passkey added before passkeys issued codes left the user with none.
        addPasskey()

        val begun = svc.beginEnrollment(alice, workspace, "Acme") as MfaResult.Success<EnrollmentResponse>

        assertEquals(MfaService.RECOVERY_CODE_COUNT, begun.value.recoveryCodes.size)
        assertEquals(MfaService.RECOVERY_CODE_COUNT, svc.recoveryCodesLeft(alice, workspace))
        assertTrue(stillWork(begun.value.recoveryCodes))
    }

    @Test
    fun `a passkey-only user signs in with a recovery code`() {
        addPasskey()
        val codes = assertNotNull(svc.recoveryCodesForFirstPasskey(alice, workspace))

        assertIs<MfaResult.Success<Boolean>>(svc.verifyRecoveryCode(alice, codes.first()))
        assertIs<MfaResult.Failure>(svc.verifyRecoveryCode(alice, codes.first()), "A code works once")
        assertEquals(MfaService.RECOVERY_CODE_COUNT - 1, svc.recoveryCodesLeft(alice, workspace))
    }
}
