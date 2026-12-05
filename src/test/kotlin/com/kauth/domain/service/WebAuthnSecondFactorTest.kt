package com.kauth.domain.service

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WebAuthnSecondFactorTest {
    private val tenant = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme", issuerUrl = null)
    private val alice = UserId(10)
    private val bob = UserId(11)
    private val now = Instant.parse("2026-12-04T12:00:00Z")
    private val issuedAt = now.minusSeconds(30)

    private val credentials = FakeWebAuthnCredentialRepository()
    private val users = FakeUserRepository()
    private val relyingParty = FakeRelyingPartyAdapter()
    private val audit = FakeAuditLogPort()
    private val service =
        WebAuthnService(
            credentialRepository = credentials,
            relyingParty = relyingParty,
            secretKey = "test-secret-key-32-chars-minimum!!",
            auditLog = audit,
            userRepository = users,
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

    private fun user(id: UserId) =
        User(
            id = id,
            tenantId = tenant.id,
            username = "u${id.value}",
            email = "u${id.value}@acme.dev",
            fullName = "U",
            passwordHash = "!",
            enabled = true,
        )

    private fun credential(
        owner: UserId,
        credentialId: String,
        lastUsedAt: Instant? = null,
    ) = credentials.save(
        WebAuthnCredential(
            userId = owner,
            tenantId = tenant.id,
            credentialId = credentialId,
            publicKeyCose = ByteArray(4),
            signCounter = 0,
            aaguid = null,
            transports = emptyList(),
            name = "Key",
            backupEligible = true,
            backupState = true,
            createdAt = now.minusSeconds(3600),
            lastUsedAt = lastUsedAt,
        ),
    )

    @BeforeTest
    fun setup() {
        credentials.clear()
        users.clear()
        audit.clear()
        users.add(user(alice))
        users.add(user(bob))
    }

    private fun finish(userId: UserId = alice) =
        service.finishSecondFactor(
            userId = userId,
            tenant = tenant,
            assertionRequestJson = FakeRelyingPartyAdapter.CANNED_ASSERTION_REQUEST_JSON,
            request = AuthenticationFinishRequest("{}"),
            challengeIssuedAt = issuedAt,
        )

    @Test
    fun `the challenge allows only the user's own credentials and requires user verification`() {
        credential(alice, "alice-phone")
        credential(alice, "alice-laptop")
        credential(bob, "bob-phone")

        val result = service.startSecondFactor(alice, tenant)

        assertIs<WebAuthnResult.Success<AuthenticationOptions>>(result)
        assertEquals(listOf(listOf("alice-phone", "alice-laptop")), relyingParty.secondFactorAllowLists)
    }

    @Test
    fun `no challenge for a user without a passkey`() {
        assertEquals(
            WebAuthnResult.Failure(WebAuthnError.CredentialNotFound),
            service.startSecondFactor(alice, tenant),
        )
    }

    @Test
    fun `no challenge while the workspace has passkeys off`() {
        credential(alice, FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)
        assertEquals(
            WebAuthnResult.Failure(WebAuthnError.PasskeysDisabledForTenant),
            service.startSecondFactor(alice, tenant.copy(passkeysEnabled = false)),
        )
    }

    @Test
    fun `the user's own verified passkey passes and is recorded as an MFA success`() {
        credential(alice, FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)

        val result = finish()

        assertIs<WebAuthnResult.Success<AuthenticationOutcome>>(result)
        assertEquals(alice, result.value.userId)
        val event = audit.events.single()
        assertEquals(AuditEventType.MFA_CHALLENGE_SUCCESS, event.eventType)
        assertEquals("passkey", event.details["method"])
        assertEquals(now, credentials.findByCredentialId(FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)!!.lastUsedAt)
    }

    @Test
    fun `another user's credential is refused and nothing is updated`() {
        credential(bob, FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)

        val result = finish(userId = alice)

        assertEquals(WebAuthnResult.Failure(WebAuthnError.CredentialNotFound), result)
        assertEquals(null, credentials.findByCredentialId(FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)!!.lastUsedAt)
        val event = audit.events.single()
        assertEquals(AuditEventType.MFA_CHALLENGE_FAILED, event.eventType)
        assertEquals(alice, event.userId)
    }

    @Test
    fun `an assertion without user verification is refused`() {
        credential(alice, FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)
        relyingParty.queueAssertion(FakeRelyingPartyAdapter.DEFAULT_ASSERTION_RESULT.copy(userVerified = false))

        val result = finish()

        assertEquals(WebAuthnResult.Failure(WebAuthnError.UserVerificationRequired), result)
        assertEquals(AuditEventType.MFA_CHALLENGE_FAILED, audit.events.single().eventType)
    }

    @Test
    fun `a failed verification is recorded as an MFA failure`() {
        credential(alice, FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)
        relyingParty.throwOnFinishAssertion = "bad signature"

        val result = finish()

        assertIs<WebAuthnResult.Failure>(result)
        assertIs<WebAuthnError.VerificationFailed>(result.error)
        val event = audit.events.single()
        assertEquals(AuditEventType.MFA_CHALLENGE_FAILED, event.eventType)
        assertEquals(alice, event.userId)
    }

    @Test
    fun `a challenge answered once cannot be answered again`() {
        credential(alice, FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)
        assertIs<WebAuthnResult.Success<AuthenticationOutcome>>(finish())

        assertEquals(WebAuthnResult.Failure(WebAuthnError.InvalidChallenge), finish())
        assertTrue(audit.events.last().eventType == AuditEventType.MFA_CHALLENGE_FAILED)
    }

    @Test
    fun `a credential used after the challenge was issued cannot answer it`() {
        credential(alice, FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID, lastUsedAt = issuedAt.plusSeconds(1))
        assertEquals(WebAuthnResult.Failure(WebAuthnError.InvalidChallenge), finish())
    }

    @Test
    fun `a disabled user is refused`() {
        credential(alice, FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)
        users.update(user(alice).copy(enabled = false))
        assertEquals(WebAuthnResult.Failure(WebAuthnError.UserDisabled), finish())
    }

    @Test
    fun `passkeys turned off between start and finish refuse the assertion`() {
        credential(alice, FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)
        val result =
            service.finishSecondFactor(
                userId = alice,
                tenant = tenant.copy(passkeysEnabled = false),
                assertionRequestJson = FakeRelyingPartyAdapter.CANNED_ASSERTION_REQUEST_JSON,
                request = AuthenticationFinishRequest("{}"),
                challengeIssuedAt = issuedAt,
            )
        assertEquals(WebAuthnResult.Failure(WebAuthnError.PasskeysDisabledForTenant), result)
    }
}
