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

    private fun service(
        linkMax: Int = 1,
        noticeMax: Int = 3,
    ) = EmailConfirmationService(
        userRepository = users,
        credentialFlowService = credentialFlow,
        emailPort = email,
        auditLog = auditLog,
        linkLimiter = InMemoryRateLimiter(maxRequests = linkMax, windowSeconds = 300),
        noticeLimiter = InMemoryRateLimiter(maxRequests = noticeMax, windowSeconds = 3600),
        baseUrl = "https://auth.example.com",
        emailScope = inline,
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
    fun `a carried code sign-in is no proof of the address the account has now`() {
        // An SSO session from a magic link, reused after the email changed, passes amr=["otp"].
        val held = service().holdFor(alice.id!!, tenant, listOf(AuthMethods.ONE_TIME_CODE))

        assertNotNull(held)
        assertFalse(users.findById(alice.id!!, tenant.id)!!.emailVerified)
        assertFalse(auditLog.events.any { it.eventType == AuditEventType.EMAIL_VERIFIED })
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

    @Test
    fun `a sign-up with a taken email tells the owner, with sign-in and reset links`() {
        service().noticeTakenSignUp(tenant, "  Alice@ACME.com ")

        val notice = email.sent.single()
        assertEquals("signup_existing", notice.type)
        assertEquals("alice@acme.com", notice.to)
        assertEquals("https://auth.example.com/t/acme/account/login", notice.url)
        assertTrue(auditLog.events.any { it.eventType == AuditEventType.REGISTER_FAILED })
    }

    @Test
    fun `a sign-up with a taken username tells the typed address to choose another`() {
        service().noticeTakenSignUp(tenant, "newcomer@example.com")

        val notice = email.sent.single()
        assertEquals("signup_username_taken", notice.type)
        assertEquals("newcomer@example.com", notice.to)
        assertEquals("https://auth.example.com/t/acme/register", notice.url)
    }

    @Test
    fun `sign-up notices are rate limited per address`() {
        val svc = service(noticeMax = 2)

        repeat(5) { svc.noticeTakenSignUp(tenant, "alice@acme.com") }
        svc.noticeTakenSignUp(tenant, "someone-else@example.com")

        assertEquals(2, email.sent.count { it.to == "alice@acme.com" })
        assertEquals(1, email.sent.count { it.to == "someone-else@example.com" })
    }

    @Test
    fun `no sign-up notice goes out without SMTP`() {
        service().noticeTakenSignUp(tenant.copy(smtpEnabled = false), "alice@acme.com")

        assertTrue(email.sent.isEmpty())
    }
}
