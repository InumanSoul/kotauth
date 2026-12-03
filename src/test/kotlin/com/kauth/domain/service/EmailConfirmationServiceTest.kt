package com.kauth.domain.service

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.InMemoryRateLimiter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmailConfirmationServiceTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val auditLog = FakeAuditLogPort()
    private val email = FakeEmailPort()
    private val evTokens = FakeEmailVerificationTokenRepository()
    private val inline = CoroutineScope(Dispatchers.Unconfined)

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            emailVerificationRequired = true,
            smtpEnabled = true,
            smtpHost = "smtp.example.com",
            smtpPort = 587,
            smtpUsername = "noreply@acme.com",
            smtpPassword = "secret",
            smtpFromAddress = "noreply@acme.com",
            smtpFromName = "Acme",
        )

    private val credentialFlow =
        CredentialFlowService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = FakeSessionRepository(),
            passwordHasher = FakePasswordHasher(),
            auditLog = auditLog,
            evTokenRepo = evTokens,
            prTokenRepo = FakePasswordResetTokenRepository(),
            emailPort = email,
            emailScope = inline,
        )

    private fun service(linkMax: Int = 1) =
        EmailConfirmationService(
            userRepository = users,
            credentialFlowService = credentialFlow,
            auditLog = auditLog,
            linkLimiter = InMemoryRateLimiter(maxRequests = linkMax, windowSeconds = 300),
            baseUrl = "https://auth.example.com",
        )

    private lateinit var alice: User

    @BeforeTest
    fun setUp() {
        tenants.add(tenant)
        alice =
            users.add(
                User(
                    id = UserId(10),
                    tenantId = tenant.id,
                    username = "alice",
                    email = "alice@acme.com",
                    fullName = "Alice",
                    passwordHash = "x",
                    emailVerified = false,
                ),
            )
    }

    @Test
    fun `an unconfirmed password sign-in is held and a confirmation link goes out`() {
        val held = service().holdFor(alice.id!!, tenant, listOf(AuthMethods.PASSWORD))

        assertNotNull(held)
        assertEquals("verification", email.sent.single().type)
        assertEquals("alice@acme.com", email.sent.single().to)
        assertTrue(
            email.sent
                .single()
                .url
                .startsWith("https://auth.example.com/t/acme/verify-email?token="),
        )
        assertTrue(auditLog.events.any { it.eventType == AuditEventType.LOGIN_REJECTED_POLICY })
        assertFalse(service().hasConfirmed(alice.id!!, tenant))
    }

    @Test
    fun `a sign-in with a code sent to the address confirms it instead of holding`() {
        val held = service().holdFor(alice.id!!, tenant, listOf(AuthMethods.ONE_TIME_CODE))

        assertNull(held)
        assertTrue(users.findById(alice.id!!, tenant.id)!!.emailVerified)
        assertTrue(email.sent.isEmpty())
        assertTrue(auditLog.events.any { it.eventType == AuditEventType.EMAIL_VERIFIED })
    }

    @Test
    fun `nobody is held when the workspace does not require confirmation`() {
        val relaxed = tenant.copy(emailVerificationRequired = false)

        assertNull(service().holdFor(alice.id!!, relaxed, listOf(AuthMethods.PASSWORD)))
        assertTrue(service().hasConfirmed(alice.id!!, relaxed))
        assertTrue(email.sent.isEmpty())
    }

    @Test
    fun `nobody is held when the workspace cannot send email`() {
        val noSmtp = tenant.copy(smtpEnabled = false)

        assertFalse(service().isRequired(noSmtp))
        assertNull(service().holdFor(alice.id!!, noSmtp, listOf(AuthMethods.PASSWORD)))
    }

    @Test
    fun `a confirmed user is not held`() {
        users.update(alice.copy(emailVerified = true))

        assertNull(service().holdFor(alice.id!!, tenant, listOf(AuthMethods.PASSWORD)))
        assertTrue(email.sent.isEmpty())
    }

    @Test
    fun `repeated holds and resends send one link per window`() {
        val svc = service(linkMax = 1)

        svc.holdFor(alice.id!!, tenant, listOf(AuthMethods.PASSWORD))
        svc.holdFor(alice.id!!, tenant, listOf(AuthMethods.PASSWORD))
        svc.resend(alice.id!!, tenant)

        assertEquals(1, email.sent.count { it.type == "verification" })
    }
}
