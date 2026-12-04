package com.kauth.domain.service

import com.kauth.domain.model.AcceptedInvite
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.EmailOtpChallenge
import com.kauth.domain.model.EmailVerificationToken
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.PasswordResetToken
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Session
import com.kauth.domain.model.SessionId
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TokenPurpose
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeEmailOtpChallengeRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordPolicyPort
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.security.MessageDigest
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountSelfServiceTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val sessions = FakeSessionRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val evTokenRepo = FakeEmailVerificationTokenRepository()
    private val prTokenRepo = FakePasswordResetTokenRepository()
    private val otpChallenges = FakeEmailOtpChallengeRepository()
    private val emailPort = FakeEmailPort()
    private val passwordPolicy = FakePasswordPolicyPort()
    private val apps = FakeApplicationRepository()

    private val testEmailScope = CoroutineScope(Dispatchers.Unconfined)

    private val credSvc =
        CredentialFlowService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = sessions,
            passwordHasher = hasher,
            auditLog = auditLog,
            evTokenRepo = evTokenRepo,
            prTokenRepo = prTokenRepo,
            emailPort = emailPort,
            passwordPolicy = passwordPolicy,
            emailScope = testEmailScope,
            applicationRepository = apps,
        )

    private val credSvcNoPolicy =
        CredentialFlowService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = sessions,
            passwordHasher = hasher,
            auditLog = auditLog,
            evTokenRepo = evTokenRepo,
            prTokenRepo = prTokenRepo,
            emailPort = emailPort,
            passwordPolicy = null,
            emailScope = testEmailScope,
        )

    private val accountSvc =
        AccountSelfService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = sessions,
            passwordHasher = hasher,
            auditLog = auditLog,
            emailPort = emailPort,
            passwordPolicy = passwordPolicy,
            emailScope = testEmailScope,
            prTokenRepo = prTokenRepo,
            evTokenRepo = evTokenRepo,
            otpChallengeRepo = otpChallenges,
        )

    private val accountSvcNoPolicy =
        AccountSelfService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = sessions,
            passwordHasher = hasher,
            auditLog = auditLog,
            emailPort = emailPort,
            passwordPolicy = null,
            emailScope = testEmailScope,
        )

    private val smtpTenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            smtpHost = "smtp.example.com",
            smtpFromAddress = "no-reply@acme.com",
            smtpEnabled = true,
            securityConfig = SecurityConfig(passwordMinLength = 8, passwordHistoryCount = 3),
        )

    private val noSmtpTenant =
        Tenant(
            id = TenantId(2),
            slug = "no-smtp",
            displayName = "No SMTP",
            issuerUrl = null,
        )

    private val alice
        get() =
            User(
                id = UserId(10),
                tenantId = TenantId(1),
                username = "alice",
                email = "alice@example.com",
                fullName = "Alice Test",
                passwordHash = hasher.hash("current-pass"),
                emailVerified = false,
            )

    private val verifiedAlice
        get() =
            User(
                id = UserId(11),
                tenantId = TenantId(1),
                username = "verified-alice",
                email = "verified@example.com",
                fullName = "Verified Alice",
                passwordHash = hasher.hash("current-pass"),
                emailVerified = true,
            )

    private val disabledUser
        get() =
            User(
                id = UserId(12),
                tenantId = TenantId(1),
                username = "disabled",
                email = "disabled@example.com",
                fullName = "Disabled User",
                passwordHash = hasher.hash("pass"),
                enabled = false,
            )

    @BeforeTest
    fun setup() {
        tenants.clear()
        users.clear()
        sessions.clear()
        auditLog.clear()
        evTokenRepo.clear()
        prTokenRepo.clear()
        emailPort.clear()
        passwordPolicy.clear()
        apps.clear()
        tenants.add(smtpTenant)
        tenants.add(noSmtpTenant)
        users.add(alice)
        users.add(verifiedAlice)
        users.add(disabledUser)
    }

    @Test
    fun `initiateEmailVerification - tenant not found`() {
        val result =
            credSvc.initiateEmailVerification(
                userId = UserId(10),
                tenantId = TenantId(999),
                baseUrl = "http://localhost",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.NotFound>(result.error)
    }

    @Test
    fun `initiateEmailVerification - user not found`() {
        val result =
            credSvc.initiateEmailVerification(
                userId = UserId(999),
                tenantId = TenantId(1),
                baseUrl = "http://localhost",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.NotFound>(result.error)
    }

    @Test
    fun `initiateEmailVerification - smtp not configured`() {
        val userInNoSmtp =
            users.add(
                User(
                    tenantId = TenantId(2),
                    username = "bob",
                    email = "bob@example.com",
                    fullName = "Bob",
                    passwordHash = hasher.hash("pass"),
                ),
            )
        val result =
            credSvc.initiateEmailVerification(
                userId = userInNoSmtp.id!!,
                tenantId = TenantId(2),
                baseUrl = "http://localhost",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.SmtpNotConfigured>(result.error)
    }

    @Test
    fun `initiateEmailVerification - already verified returns success noop`() {
        val result =
            credSvc.initiateEmailVerification(
                userId = UserId(11),
                tenantId = TenantId(1),
                baseUrl = "http://localhost",
            )
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertTrue(
            emailPort.sent.isEmpty(),
            "No email should be sent for already-verified user",
        )
    }

    @Test
    fun `initiateEmailVerification - sends verification email and creates token`() {
        val result =
            credSvc.initiateEmailVerification(
                userId = UserId(10),
                tenantId = TenantId(1),
                baseUrl = "http://localhost",
            )
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertEquals(1, emailPort.sent.size)
        assertEquals("verification", emailPort.sent[0].type)
        assertEquals("alice@example.com", emailPort.sent[0].to)
        assertTrue(emailPort.sent[0].url.contains("/t/acme/verify-email?token="))
        assertEquals(1, evTokenRepo.all().size)
        assertTrue(auditLog.hasEvent(AuditEventType.EMAIL_VERIFICATION_SENT))
    }

    @Test
    fun `initiateEmailVerification - deletes unused tokens before creating new one`() {
        credSvc.initiateEmailVerification(
            userId = UserId(10),
            tenantId = TenantId(1),
            baseUrl = "http://localhost",
        )
        assertEquals(1, evTokenRepo.all().size)
        credSvc.initiateEmailVerification(
            userId = UserId(10),
            tenantId = TenantId(1),
            baseUrl = "http://localhost",
        )
        // Old unused token should be deleted, new one created
        assertEquals(1, evTokenRepo.all().size)
    }

    @Test
    fun `initiateEmailVerification - smtp failure still returns success`() {
        emailPort.shouldFail = true
        val result =
            credSvc.initiateEmailVerification(
                userId = UserId(10),
                tenantId = TenantId(1),
                baseUrl = "http://localhost",
            )
        assertIs<SelfServiceResult.Success<Unit>>(result)
    }

    @Test
    fun `confirmEmailVerification - invalid token hash`() {
        val result = credSvc.confirmEmailVerification("nonexistent-raw-token")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenInvalid>(result.error)
    }

    @Test
    fun `confirmEmailVerification - expired token`() {
        val hash = sha256("raw-token")
        evTokenRepo.create(
            EmailVerificationToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().minusSeconds(3600),
            ),
        )
        val result = credSvc.confirmEmailVerification("raw-token")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenExpired>(result.error)
    }

    @Test
    fun `confirmEmailVerification - already used token`() {
        val hash = sha256("raw-token")
        evTokenRepo.create(
            EmailVerificationToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().plusSeconds(86400),
                usedAt = Instant.now().minusSeconds(100),
            ),
        )
        val result = credSvc.confirmEmailVerification("raw-token")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenExpired>(result.error)
    }

    @Test
    fun `confirmEmailVerification - success marks user verified and token used`() {
        val hash = sha256("raw-token")
        evTokenRepo.create(
            EmailVerificationToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().plusSeconds(86400),
            ),
        )
        val result = credSvc.confirmEmailVerification("raw-token")
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertTrue(
            users.findById(UserId(10), TenantId(1))!!.emailVerified,
            "User should be marked as email-verified",
        )
        assertNotNull(evTokenRepo.all().first().usedAt, "Token should be marked as used")
        assertTrue(auditLog.hasEvent(AuditEventType.EMAIL_VERIFIED))
    }

    @Test
    fun `initiateForgotPassword - unknown tenant returns success silently`() {
        val result = credSvc.initiateForgotPassword("alice@example.com", "unknown-slug", "http://localhost", null)
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertTrue(emailPort.sent.isEmpty(), "No email for unknown tenant")
    }

    @Test
    fun `initiateForgotPassword - smtp not configured returns success silently`() {
        val result = credSvc.initiateForgotPassword("alice@example.com", "no-smtp", "http://localhost", null)
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertTrue(emailPort.sent.isEmpty())
    }

    @Test
    fun `initiateForgotPassword - unknown email returns success to prevent enumeration`() {
        val result = credSvc.initiateForgotPassword("nobody@example.com", "acme", "http://localhost", null)
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertTrue(emailPort.sent.isEmpty(), "No email for unknown address")
    }

    @Test
    fun `initiateForgotPassword - disabled user returns success silently`() {
        val result = credSvc.initiateForgotPassword("disabled@example.com", "acme", "http://localhost", null)
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertTrue(emailPort.sent.isEmpty(), "No email for disabled user")
    }

    @Test
    fun `initiateForgotPassword - success sends reset email`() {
        val result = credSvc.initiateForgotPassword("alice@example.com", "acme", "http://localhost", "1.2.3.4")
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertEquals(1, emailPort.sent.size)
        assertEquals("password_reset", emailPort.sent[0].type)
        assertTrue(emailPort.sent[0].url.contains("/t/acme/reset-password?token="))
        assertEquals(1, prTokenRepo.all().size)
        assertTrue(auditLog.hasEvent(AuditEventType.PASSWORD_RESET_REQUESTED))
    }

    @Test
    fun `the reset link is on the workspace's public domain when it has one`() {
        tenants.update(tenants.findBySlug("acme")!!.copy(publicBaseUrl = "https://auth.acme.test"))

        credSvc.initiateForgotPassword("alice@example.com", "acme", "http://localhost", null)

        assertTrue(
            emailPort.sent
                .single()
                .url
                .startsWith("https://auth.acme.test/t/acme/reset-password?token="),
        )
    }

    @Test
    fun `initiateForgotPassword - smtp failure still returns success`() {
        emailPort.shouldFail = true
        val result = credSvc.initiateForgotPassword("alice@example.com", "acme", "http://localhost", null)
        assertIs<SelfServiceResult.Success<Unit>>(result)
    }

    @Test
    fun `confirmPasswordReset - invalid token`() {
        val result = credSvc.confirmPasswordReset("bad-token", "newpass123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenInvalid>(result.error)
    }

    @Test
    fun `confirmPasswordReset - expired token`() {
        val hash = sha256("raw-reset")
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().minusSeconds(3600),
            ),
        )
        val result = credSvc.confirmPasswordReset("raw-reset", "newpass123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenExpired>(result.error)
    }

    @Test
    fun `confirmPasswordReset - already used token`() {
        val hash = sha256("raw-reset")
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().plusSeconds(3600),
                usedAt = Instant.now().minusSeconds(60),
            ),
        )
        val result = credSvc.confirmPasswordReset("raw-reset", "newpass123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenExpired>(result.error)
    }

    @Test
    fun `confirmPasswordReset - blank password`() {
        val hash = sha256("raw-reset")
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        val result = credSvc.confirmPasswordReset("raw-reset", "  ")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
    }

    @Test
    fun `confirmPasswordReset - password policy violation`() {
        passwordPolicy.validationError = "Too weak"
        val hash = sha256("raw-reset")
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        val result = credSvc.confirmPasswordReset("raw-reset", "weak")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
        assertEquals("Too weak", result.error.message)
    }

    @Test
    fun `confirmPasswordReset - password in history`() {
        passwordPolicy.recordPasswordHistory(
            UserId(10),
            TenantId(1),
            hasher.hash("old-pass"),
        )
        val hash = sha256("raw-reset")
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        val result = credSvc.confirmPasswordReset("raw-reset", "old-pass")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
        assertTrue(result.error.message.contains("recently"))
    }

    @Test
    fun `confirmPasswordReset - success updates password and revokes sessions`() {
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = null,
                accessTokenHash = "hash1",
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        val hash = sha256("raw-reset")
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        val result =
            credSvc.confirmPasswordReset(
                "raw-reset",
                "new-secure-password",
            )
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertEquals(
            "hashed:new-secure-password",
            users.findById(UserId(10), TenantId(1))!!.passwordHash,
        )
        assertTrue(
            sessions.findActiveByUser(TenantId(1), UserId(10)).isEmpty(),
            "All sessions should be revoked",
        )
        assertNotNull(prTokenRepo.all().first().usedAt)
        assertTrue(auditLog.hasEvent(AuditEventType.PASSWORD_RESET_COMPLETED))
    }

    @Test
    fun `confirmPasswordReset - an invited user who resets instead of accepting can sign in`() {
        users.update(
            alice.copy(
                emailVerified = false,
                requiredActions = setOf(RequiredAction.SET_PASSWORD, RequiredAction.CHANGE_PASSWORD),
            ),
        )
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = sha256("raw-invite"),
                expiresAt = Instant.now().plusSeconds(3600),
                purpose = TokenPurpose.INVITE,
            ),
        )
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = sha256("raw-reset"),
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )

        val result = credSvc.confirmPasswordReset("raw-reset", "new-secure-password")

        assertIs<SelfServiceResult.Success<Unit>>(result)
        val user = users.findById(UserId(10), TenantId(1))!!
        assertTrue(user.requiredActions.isEmpty(), "Got ${user.requiredActions}")
        assertTrue(user.emailVerified)
        assertTrue(
            prTokenRepo.all().none { it.purpose == TokenPurpose.INVITE },
            "The invite link must not outlive a completed reset",
        )
    }

    @Test
    fun `confirmPasswordReset - no policy port falls back to minLength check`() {
        val hash = sha256("raw-reset")
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        val result = credSvcNoPolicy.confirmPasswordReset("raw-reset", "short")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
        assertTrue(result.error.message.contains("at least"))
    }

    @Test
    fun `updateProfile - user not found`() {
        val result =
            accountSvc.updateProfile(
                userId = UserId(999),
                tenantId = TenantId(1),
                email = "x@x.com",
                fullName = "X",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.NotFound>(result.error)
    }

    @Test
    fun `updateProfile - tenant mismatch`() {
        val result =
            accountSvc.updateProfile(
                userId = UserId(10),
                tenantId = TenantId(99),
                email = "x@x.com",
                fullName = "X",
            )
        assertIs<SelfServiceResult.Failure>(result)
        // findById now enforces tenant scope at the DB level, so a cross-tenant request
        // returns NotFound rather than Unauthorized — same security outcome, no info leakage.
        assertIs<SelfServiceError.NotFound>(result.error)
    }

    @Test
    fun `updateProfile - invalid email`() {
        val result =
            accountSvc.updateProfile(
                userId = UserId(10),
                tenantId = TenantId(1),
                email = "not-an-email",
                fullName = "Alice",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
    }

    @Test
    fun `updateProfile - blank full name`() {
        val result =
            accountSvc.updateProfile(
                userId = UserId(10),
                tenantId = TenantId(1),
                email = "alice@example.com",
                fullName = "  ",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
    }

    @Test
    fun `updateProfile - duplicate email`() {
        val result =
            accountSvc.updateProfile(
                userId = UserId(10),
                tenantId = TenantId(1),
                email = "verified@example.com",
                fullName = "Alice",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
        assertTrue(result.error.message.contains("already in use"))
    }

    @Test
    fun `updateProfile - an email that is another user's username is refused`() {
        users.add(
            User(
                tenantId = TenantId(1),
                username = "taken@example.com",
                email = "someone-else@example.com",
                fullName = "Someone",
                passwordHash = "x",
            ),
        )

        val result =
            accountSvc.updateProfile(
                userId = UserId(10),
                tenantId = TenantId(1),
                email = "taken@example.com",
                fullName = "Alice",
            )

        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
        assertTrue(result.error.message.contains("another user's username"))
    }

    @Test
    fun `updateProfile - email change resets emailVerified`() {
        // Start with verified user
        val result =
            accountSvc.updateProfile(
                userId = UserId(11),
                tenantId = TenantId(1),
                email = "newemail@example.com",
                fullName = "Verified Alice",
            )
        assertIs<SelfServiceResult.Success<User>>(result)
        assertEquals(
            false,
            result.value.emailVerified,
            "Email change should reset verification",
        )
        assertEquals("newemail@example.com", result.value.email)
    }

    @Test
    fun `updateProfile - email change revokes links and codes sent to the old address`() {
        val soon = Instant.now().plusSeconds(600)
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(11),
                tenantId = TenantId(1),
                tokenHash = "ml",
                expiresAt = soon,
                purpose = TokenPurpose.MAGIC_LINK,
            ),
        )
        prTokenRepo.create(
            PasswordResetToken(userId = UserId(11), tenantId = TenantId(1), tokenHash = "pr", expiresAt = soon),
        )
        evTokenRepo.create(
            EmailVerificationToken(userId = UserId(11), tenantId = TenantId(1), tokenHash = "ev", expiresAt = soon),
        )
        otpChallenges.create(
            EmailOtpChallenge(
                userId = UserId(11),
                tenantId = TenantId(1),
                challengeId = "c1",
                codeHash = "h",
                expiresAt = soon,
            ),
        )

        accountSvc.updateProfile(UserId(11), TenantId(1), "newemail@example.com", "Verified Alice")

        assertNull(
            prTokenRepo.findByTokenHash("ml"),
            "a magic link sent to the old address must not confirm the new one",
        )
        assertNull(evTokenRepo.findByTokenHash("ev"), "nor may a verification link")
        assertNull(otpChallenges.findByChallengeId("c1"), "nor an email code")
        assertNotNull(prTokenRepo.findByTokenHash("pr"), "a password reset is not about the address")
    }

    @Test
    fun `updateProfile - keeping the email keeps outstanding links`() {
        val soon = Instant.now().plusSeconds(600)
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(11),
                tenantId = TenantId(1),
                tokenHash = "ml",
                expiresAt = soon,
                purpose = TokenPurpose.MAGIC_LINK,
            ),
        )

        accountSvc.updateProfile(UserId(11), TenantId(1), "verified@example.com", "New Name")

        assertNotNull(prTokenRepo.findByTokenHash("ml"))
    }

    @Test
    fun `updateProfile - same email does not reset emailVerified`() {
        val result =
            accountSvc.updateProfile(
                userId = UserId(11),
                tenantId = TenantId(1),
                email = "verified@example.com",
                fullName = "New Name",
            )
        assertIs<SelfServiceResult.Success<User>>(result)
        assertEquals(
            true,
            result.value.emailVerified,
            "Same email should keep verification",
        )
        assertEquals("New Name", result.value.fullName)
    }

    @Test
    fun `updateProfile - success records audit event`() {
        accountSvc.updateProfile(
            userId = UserId(10),
            tenantId = TenantId(1),
            email = "alice@example.com",
            fullName = "Alice Updated",
        )
        assertTrue(auditLog.hasEvent(AuditEventType.USER_PROFILE_UPDATED))
    }

    @Test
    fun `changePassword - tenant not found`() {
        val result =
            accountSvc.changePassword(
                userId = UserId(10),
                tenantId = TenantId(999),
                currentPassword = "current-pass",
                newPassword = "new-pass-123",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.NotFound>(result.error)
    }

    @Test
    fun `changePassword - user not found`() {
        val result =
            accountSvc.changePassword(
                userId = UserId(999),
                tenantId = TenantId(1),
                currentPassword = "x",
                newPassword = "y",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.NotFound>(result.error)
    }

    @Test
    fun `changePassword - tenant mismatch`() {
        val result =
            accountSvc.changePassword(
                userId = UserId(10),
                tenantId = TenantId(2),
                currentPassword = "current-pass",
                newPassword = "new-pass-123",
            )
        assertIs<SelfServiceResult.Failure>(result)
        // findById now enforces tenant scope at the DB level, so a cross-tenant request
        // returns NotFound rather than Unauthorized — same security outcome, no info leakage.
        assertIs<SelfServiceError.NotFound>(result.error)
    }

    @Test
    fun `changePassword - wrong current password`() {
        val result =
            accountSvc.changePassword(
                userId = UserId(10),
                tenantId = TenantId(1),
                currentPassword = "wrong",
                newPassword = "new-pass-123",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
        assertTrue(result.error.message.contains("incorrect"))
    }

    @Test
    fun `changePassword - blank new password`() {
        val result =
            accountSvc.changePassword(
                userId = UserId(10),
                tenantId = TenantId(1),
                currentPassword = "current-pass",
                newPassword = "  ",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
    }

    @Test
    fun `changePassword - policy violation`() {
        passwordPolicy.validationError = "Must include special char"
        val result =
            accountSvc.changePassword(
                userId = UserId(10),
                tenantId = TenantId(1),
                currentPassword = "current-pass",
                newPassword = "newpassword",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
    }

    @Test
    fun `changePassword - password in history`() {
        passwordPolicy.recordPasswordHistory(
            UserId(10),
            TenantId(1),
            hasher.hash("reused-pass"),
        )
        val result =
            accountSvc.changePassword(
                userId = UserId(10),
                tenantId = TenantId(1),
                currentPassword = "current-pass",
                newPassword = "reused-pass",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
        assertTrue(result.error.message.contains("recently"))
    }

    @Test
    fun `changePassword - no policy port falls back to minLength`() {
        val result =
            accountSvcNoPolicy.changePassword(
                userId = UserId(10),
                tenantId = TenantId(1),
                currentPassword = "current-pass",
                newPassword = "short",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
        assertTrue(result.error.message.contains("at least"))
    }

    @Test
    fun `changePassword - success updates password and revokes sessions`() {
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = null,
                accessTokenHash = "hash1",
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        val result =
            accountSvc.changePassword(
                userId = UserId(10),
                tenantId = TenantId(1),
                currentPassword = "current-pass",
                newPassword = "brand-new-pass",
            )
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertEquals(
            "hashed:brand-new-pass",
            users.findById(UserId(10), TenantId(1))!!.passwordHash,
        )
        assertTrue(
            sessions.findActiveByUser(TenantId(1), UserId(10)).isEmpty(),
            "All sessions should be revoked",
        )
        assertTrue(auditLog.hasEvent(AuditEventType.USER_PASSWORD_CHANGED))
    }

    @Test
    fun `getActiveSessions - returns active sessions for user`() {
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = null,
                accessTokenHash = "h1",
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = null,
                accessTokenHash = "h2",
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(11),
                clientId = null,
                accessTokenHash = "h3",
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        val result = accountSvc.getActiveSessions(userId = UserId(10), tenantId = TenantId(1))
        assertEquals(2, result.size)
    }

    @Test
    fun `revokeSession - session not found`() {
        val result =
            accountSvc.revokeSession(
                userId = UserId(10),
                tenantId = TenantId(1),
                sessionId = SessionId(999),
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.NotFound>(result.error)
    }

    @Test
    fun `revokeSession - cannot revoke another users session`() {
        val session =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(11),
                    clientId = null,
                    accessTokenHash = "h1",
                    refreshTokenHash = null,
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
        val result =
            accountSvc.revokeSession(
                userId = UserId(10),
                tenantId = TenantId(1),
                sessionId = session.id!!,
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Unauthorized>(result.error)
    }

    @Test
    fun `revokeSession - cannot revoke session from different tenant`() {
        val session =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = null,
                    accessTokenHash = "h1",
                    refreshTokenHash = null,
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
        val result =
            accountSvc.revokeSession(
                userId = UserId(10),
                tenantId = TenantId(2),
                sessionId = session.id!!,
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Unauthorized>(result.error)
    }

    @Test
    fun `revokeSession - success revokes and records audit`() {
        val session =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = null,
                    accessTokenHash = "h1",
                    refreshTokenHash = null,
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
        val result =
            accountSvc.revokeSession(
                userId = UserId(10),
                tenantId = TenantId(1),
                sessionId = session.id!!,
            )
        assertIs<SelfServiceResult.Success<Unit>>(result)
        assertTrue(sessions.findActiveByUser(TenantId(1), UserId(10)).isEmpty())
        assertTrue(auditLog.hasEvent(AuditEventType.USER_SESSION_REVOKED_SELF))
    }

    @Test
    fun `revokeOtherSessions - revokes every active session except the kept one and emits one audit event`() {
        val keep =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = null,
                    accessTokenHash = "ath-rth-keep",
                    refreshTokenHash = "rth-keep",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
        repeat(3) { i ->
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = null,
                    accessTokenHash = "ath-rth-$i",
                    refreshTokenHash = "rth-$i",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
        }

        val result =
            accountSvc.revokeOtherSessions(
                userId = UserId(10),
                tenantId = TenantId(1),
                keepSessionId = keep.id!!,
            )

        assertIs<SelfServiceResult.Success<Int>>(result)
        assertEquals(3, result.value)
        val remaining = sessions.findActiveByUser(TenantId(1), UserId(10))
        assertEquals(1, remaining.size)
        assertEquals(keep.id, remaining.single().id)
        val revokedEvents = auditLog.events.filter { it.eventType == AuditEventType.USER_SESSION_REVOKED_SELF }
        assertEquals(1, revokedEvents.size)
        assertEquals("revoke_others", revokedEvents.single().details["action"])
        assertEquals("3", revokedEvents.single().details["count"])
    }

    @Test
    fun `revokeOtherSessions - no-op when only the kept session is active emits no audit event`() {
        val keep =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = null,
                    accessTokenHash = "ath-rth-keep",
                    refreshTokenHash = "rth-keep",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )

        val result =
            accountSvc.revokeOtherSessions(
                userId = UserId(10),
                tenantId = TenantId(1),
                keepSessionId = keep.id!!,
            )

        assertIs<SelfServiceResult.Success<Int>>(result)
        assertEquals(0, result.value)
        assertEquals(1, sessions.findActiveByUser(TenantId(1), UserId(10)).size)
        assertTrue(auditLog.events.none { it.eventType == AuditEventType.USER_SESSION_REVOKED_SELF })
    }

    @Test
    fun `revokeOtherSessions - does not touch sessions belonging to other users in the same tenant`() {
        val aliceKeep =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = null,
                    accessTokenHash = "ath-rth-alice-keep",
                    refreshTokenHash = "rth-alice-keep",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
        val bobSession =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(11),
                    clientId = null,
                    accessTokenHash = "ath-rth-bob",
                    refreshTokenHash = "rth-bob",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )

        val result =
            accountSvc.revokeOtherSessions(
                userId = UserId(10),
                tenantId = TenantId(1),
                keepSessionId = aliceKeep.id!!,
            )

        assertIs<SelfServiceResult.Success<Int>>(result)
        assertEquals(0, result.value)
        assertNotNull(sessions.findById(bobSession.id!!))
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `initiateInvite returns SmtpNotConfigured when tenant has no SMTP`() {
        val user = users.add(alice.copy(id = null, tenantId = TenantId(2)))
        val result = credSvc.initiateInvite(user, noSmtpTenant, "http://localhost:8080")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.SmtpNotConfigured>(result.error)
    }

    @Test
    fun `initiateInvite creates token with purpose INVITE`() {
        val user = users.add(alice)
        credSvc.initiateInvite(user, smtpTenant, "http://localhost:8080")
        val tokens = prTokenRepo.all().filter { it.purpose == TokenPurpose.INVITE }
        assertEquals(1, tokens.size)
    }

    @Test
    fun `initiateInvite sends invite email`() {
        val user = users.add(alice)
        credSvc.initiateInvite(user, smtpTenant, "http://localhost:8080")
        assertEquals(1, emailPort.sent.size)
        assertEquals("invite", emailPort.sent[0].type)
        assertTrue(emailPort.sent[0].url.contains("/t/acme/accept-invite?token="))
    }

    @Test
    fun `initiateInvite does not delete PASSWORD_RESET tokens`() {
        val user = users.add(alice)
        prTokenRepo.create(
            PasswordResetToken(
                userId = user.id!!,
                tenantId = TenantId(1),
                tokenHash = "existing-reset-hash",
                expiresAt = Instant.now().plusSeconds(3600),
                purpose = TokenPurpose.PASSWORD_RESET,
            ),
        )
        credSvc.initiateInvite(user, smtpTenant, "http://localhost:8080")
        val resetTokens = prTokenRepo.all().filter { it.purpose == TokenPurpose.PASSWORD_RESET }
        assertEquals(1, resetTokens.size, "PASSWORD_RESET tokens should not be deleted by initiateInvite")
    }

    private fun seedInviteToken(
        userId: UserId = UserId(10),
        expired: Boolean = false,
        used: Boolean = false,
        applicationId: ApplicationId? = null,
    ): String {
        val rawToken = "test-invite-token"
        val hash = sha256(rawToken)
        prTokenRepo.create(
            PasswordResetToken(
                userId = userId,
                tenantId = TenantId(1),
                tokenHash = hash,
                expiresAt = if (expired) Instant.now().minusSeconds(3600) else Instant.now().plusSeconds(72 * 3600),
                purpose = TokenPurpose.INVITE,
                usedAt = if (used) Instant.now().minusSeconds(60) else null,
                applicationId = applicationId,
            ),
        )
        return rawToken
    }

    @Test
    fun `confirmAcceptInvite returns TokenInvalid for unknown token`() {
        val result = credSvc.confirmAcceptInvite("bogus", "pass123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenInvalid>(result.error)
    }

    @Test
    fun `confirmAcceptInvite rejects PASSWORD_RESET token (cross-purpose guard)`() {
        val rawToken = "cross-purpose-token"
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = sha256(rawToken),
                expiresAt = Instant.now().plusSeconds(3600),
                purpose = TokenPurpose.PASSWORD_RESET,
            ),
        )
        users.add(alice)
        val result = credSvc.confirmAcceptInvite(rawToken, "pass123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenInvalid>(result.error)
    }

    @Test
    fun `confirmAcceptInvite returns TokenExpired for expired invite`() {
        users.add(alice)
        val rawToken = seedInviteToken(expired = true)
        val result = credSvc.confirmAcceptInvite(rawToken, "pass123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenExpired>(result.error)
    }

    @Test
    fun `confirmAcceptInvite returns TokenExpired for already-used invite`() {
        users.add(alice)
        val rawToken = seedInviteToken(used = true)
        val result = credSvc.confirmAcceptInvite(rawToken, "pass123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenExpired>(result.error)
    }

    @Test
    fun `confirmAcceptInvite returns Validation for blank password`() {
        users.add(alice)
        val rawToken = seedInviteToken()
        val result = credSvc.confirmAcceptInvite(rawToken, "")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.Validation>(result.error)
    }

    @Test
    fun `confirmAcceptInvite success sets password and clears requiredActions`() {
        val invitedAlice =
            alice.copy(
                passwordHash = User.SENTINEL_PASSWORD_HASH,
                requiredActions = setOf(RequiredAction.SET_PASSWORD),
            )
        users.add(invitedAlice)
        val rawToken = seedInviteToken()
        val result = credSvc.confirmAcceptInvite(rawToken, "new-pass-123")
        assertIs<SelfServiceResult.Success<AcceptedInvite>>(result)
        val updated = users.findById(UserId(10), TenantId(1))!!
        assertTrue(updated.passwordHash != User.SENTINEL_PASSWORD_HASH, "Password should be set")
        assertTrue(updated.requiredActions.isEmpty(), "SET_PASSWORD should be cleared")
        assertTrue(updated.emailVerified, "Email should be verified on invite acceptance")
    }

    @Test
    fun `confirmAcceptInvite marks token as used`() {
        users.add(
            alice.copy(
                passwordHash = User.SENTINEL_PASSWORD_HASH,
                requiredActions = setOf(RequiredAction.SET_PASSWORD),
            ),
        )
        val rawToken = seedInviteToken()
        credSvc.confirmAcceptInvite(rawToken, "new-pass-123")
        val token = prTokenRepo.all().first()
        assertNotNull(token.usedAt, "Token should be marked as used")
    }

    @Test
    fun `confirmAcceptInvite emits USER_INVITE_ACCEPTED audit event`() {
        users.add(
            alice.copy(
                passwordHash = User.SENTINEL_PASSWORD_HASH,
                requiredActions = setOf(RequiredAction.SET_PASSWORD),
            ),
        )
        val rawToken = seedInviteToken()
        credSvc.confirmAcceptInvite(rawToken, "new-pass-123")
        assertTrue(auditLog.hasEvent(AuditEventType.USER_INVITE_ACCEPTED))
    }

    private fun inviteApp(
        tenantId: TenantId = TenantId(1),
        enabled: Boolean = true,
    ): Application =
        apps.add(
            Application(
                id = ApplicationId(0),
                tenantId = tenantId,
                clientId = "acme-web",
                name = "Acme Web",
                description = null,
                accessType = AccessType.PUBLIC,
                enabled = enabled,
                launcherUrl = "https://app.acme.example/start",
            ),
        )

    private fun addInvitedAlice(
        enabled: Boolean = true,
        lockedUntil: Instant? = null,
        requiredActions: Set<RequiredAction> = setOf(RequiredAction.SET_PASSWORD),
    ) = users.add(
        alice.copy(
            passwordHash = User.SENTINEL_PASSWORD_HASH,
            requiredActions = requiredActions,
            enabled = enabled,
            lockedUntil = lockedUntil,
        ),
    )

    @Test
    fun `confirmAcceptInvite returns the invite's enabled application`() {
        addInvitedAlice()
        val app = inviteApp()
        val rawToken = seedInviteToken(applicationId = app.id)

        val result = credSvc.confirmAcceptInvite(rawToken, "new-pass-123")

        assertIs<SelfServiceResult.Success<AcceptedInvite>>(result)
        assertEquals("acme-web", result.value.application?.clientId)
        assertEquals(UserId(10), result.value.user.id)
    }

    @Test
    fun `confirmAcceptInvite returns null application when the app is disabled`() {
        addInvitedAlice()
        val rawToken = seedInviteToken(applicationId = inviteApp(enabled = false).id)

        val result = credSvc.confirmAcceptInvite(rawToken, "new-pass-123")

        assertIs<SelfServiceResult.Success<AcceptedInvite>>(result)
        assertNull(result.value.application)
    }

    @Test
    fun `confirmAcceptInvite ignores an application from another workspace`() {
        addInvitedAlice()
        val rawToken = seedInviteToken(applicationId = inviteApp(tenantId = TenantId(2)).id)

        val result = credSvc.confirmAcceptInvite(rawToken, "new-pass-123")

        assertIs<SelfServiceResult.Success<AcceptedInvite>>(result)
        assertNull(result.value.application)
    }

    @Test
    fun `confirmAcceptInvite refuses a disabled user without setting the password`() {
        addInvitedAlice(enabled = false)
        val rawToken = seedInviteToken()

        val result = credSvc.confirmAcceptInvite(rawToken, "new-pass-123")

        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.AccountUnavailable>(result.error)
        assertEquals(User.SENTINEL_PASSWORD_HASH, users.findById(UserId(10), TenantId(1))!!.passwordHash)
        assertNull(prTokenRepo.all().single().usedAt, "the invite stays usable once the account is re-enabled")
    }

    @Test
    fun `confirmAcceptInvite refuses a locked user`() {
        addInvitedAlice(lockedUntil = Instant.now().plusSeconds(600))
        val rawToken = seedInviteToken()

        val result = credSvc.confirmAcceptInvite(rawToken, "new-pass-123")

        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.AccountUnavailable>(result.error)
        assertEquals(User.SENTINEL_PASSWORD_HASH, users.findById(UserId(10), TenantId(1))!!.passwordHash)
        assertNull(prTokenRepo.all().single().usedAt)
    }

    @Test
    fun `confirmAcceptInvite clears CHANGE_PASSWORD along with SET_PASSWORD`() {
        addInvitedAlice(requiredActions = setOf(RequiredAction.SET_PASSWORD, RequiredAction.CHANGE_PASSWORD))
        val rawToken = seedInviteToken()

        credSvc.confirmAcceptInvite(rawToken, "new-pass-123")

        assertTrue(users.findById(UserId(10), TenantId(1))!!.requiredActions.isEmpty())
    }

    @Test
    fun `initiateInvite stores the application on the token`() {
        val app = inviteApp()
        credSvc.initiateInvite(users.findById(UserId(10), TenantId(1))!!, smtpTenant, "http://localhost:8080", app.id)

        assertEquals(app.id, prTokenRepo.all().single().applicationId)
    }

    @Test
    fun `confirmPasswordReset rejects INVITE token (cross-purpose guard)`() {
        val rawToken = "invite-for-reset"
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = sha256(rawToken),
                expiresAt = Instant.now().plusSeconds(3600),
                purpose = TokenPurpose.INVITE,
            ),
        )
        users.add(alice)
        val result = credSvc.confirmPasswordReset(rawToken, "new-pass")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.TokenInvalid>(result.error)
    }

    private fun disablePasswordLoginOnSmtpTenant() {
        tenants.clear()
        tenants.add(
            smtpTenant.copy(
                securityConfig = smtpTenant.securityConfig.copy(passwordLoginEnabled = false),
            ),
        )
    }

    @Test
    fun `confirmPasswordReset returns PasswordLoginDisabled when toggle is off`() {
        disablePasswordLoginOnSmtpTenant()
        val rawToken = "valid-reset"
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = sha256(rawToken),
                expiresAt = Instant.now().plusSeconds(3600),
                purpose = TokenPurpose.PASSWORD_RESET,
            ),
        )
        val result = credSvc.confirmPasswordReset(rawToken, "new-pass-123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.PasswordLoginDisabled>(result.error)
    }

    @Test
    fun `changePassword returns PasswordLoginDisabled when toggle is off`() {
        disablePasswordLoginOnSmtpTenant()
        val result =
            accountSvc.changePassword(
                userId = UserId(10),
                tenantId = TenantId(1),
                currentPassword = "current-pass",
                newPassword = "new-pass-123",
            )
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.PasswordLoginDisabled>(result.error)
    }

    @Test
    fun `confirmAcceptInvite returns PasswordLoginDisabled when toggle is off`() {
        disablePasswordLoginOnSmtpTenant()
        val rawToken = seedInviteToken()
        val result = credSvc.confirmAcceptInvite(rawToken, "new-pass-123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.PasswordLoginDisabled>(result.error)
    }

    @Test
    fun `confirmForcedPasswordChange returns PasswordLoginDisabled when toggle is off`() {
        disablePasswordLoginOnSmtpTenant()
        val rawToken = "forced-change"
        prTokenRepo.create(
            PasswordResetToken(
                userId = UserId(10),
                tenantId = TenantId(1),
                tokenHash = sha256(rawToken),
                expiresAt = Instant.now().plusSeconds(3600),
                purpose = TokenPurpose.TEMP_PASSWORD,
            ),
        )
        val result = credSvc.confirmForcedPasswordChange(rawToken, "new-pass-123")
        assertIs<SelfServiceResult.Failure>(result)
        assertIs<SelfServiceError.PasswordLoginDisabled>(result.error)
    }

    // =========================================================================
    // Names: invites without one, and the GIVEN_FAMILY profile
    // =========================================================================

    private fun invitedWithoutName() {
        users.add(
            alice.copy(
                fullName = "",
                passwordHash = User.SENTINEL_PASSWORD_HASH,
                requiredActions = setOf(RequiredAction.SET_PASSWORD),
            ),
        )
    }

    @Test
    fun `an invite with no name asks for one and refuses acceptance without it`() {
        tenants.add(smtpTenant)
        invitedWithoutName()
        val rawToken = seedInviteToken()

        assertTrue(credSvc.inviteNeedsName(rawToken, TenantId(1)))
        assertFalse(credSvc.inviteNeedsName(rawToken, TenantId(2)), "never for another workspace's page")
        val refused = credSvc.confirmAcceptInvite(rawToken, "new-pass-123", tenantId = TenantId(1))
        assertIs<SelfServiceError.Validation>(assertIs<SelfServiceResult.Failure>(refused).error)
        assertEquals(User.SENTINEL_PASSWORD_HASH, users.findById(UserId(10), TenantId(1))!!.passwordHash)
    }

    @Test
    fun `an invite with no name stores the one given, in the workspace's format`() {
        tenants.add(smtpTenant.copy(nameFormat = NameFormat.GIVEN_FAMILY))
        invitedWithoutName()
        val rawToken = seedInviteToken()

        val result =
            credSvc.confirmAcceptInvite(
                rawToken,
                "new-pass-123",
                tenantId = TenantId(1),
                name = InviteeName(givenName = "Alice", familyName = "Liddell"),
            )

        assertIs<SelfServiceResult.Success<AcceptedInvite>>(result)
        val stored = users.findById(UserId(10), TenantId(1))!!
        assertEquals("Alice Liddell", stored.fullName)
        assertEquals("Alice", stored.givenName)
        assertEquals("Liddell", stored.familyName)
    }

    @Test
    fun `an invite the admin named asks for nothing and keeps that name`() {
        tenants.add(smtpTenant)
        users.add(alice.copy(passwordHash = User.SENTINEL_PASSWORD_HASH))
        val rawToken = seedInviteToken()

        assertFalse(credSvc.inviteNeedsName(rawToken, TenantId(1)))
        val result =
            credSvc.confirmAcceptInvite(
                rawToken,
                "new-pass-123",
                tenantId = TenantId(1),
                name = InviteeName(fullName = "Someone Else"),
            )
        assertIs<SelfServiceResult.Success<AcceptedInvite>>(result)
        assertEquals(alice.fullName, users.findById(UserId(10), TenantId(1))!!.fullName)
    }

    @Test
    fun `a GIVEN_FAMILY profile save needs both parts and rebuilds the full name`() {
        tenants.add(smtpTenant.copy(nameFormat = NameFormat.GIVEN_FAMILY))
        users.add(alice)

        val missing = accountSvc.updateProfile(UserId(10), TenantId(1), alice.email, "", "Alice", "")
        assertIs<SelfServiceError.Validation>(assertIs<SelfServiceResult.Failure>(missing).error)

        val saved = accountSvc.updateProfile(UserId(10), TenantId(1), alice.email, "", "Alice", "Liddell")
        val user = assertIs<SelfServiceResult.Success<User>>(saved).value
        assertEquals("Alice Liddell", user.fullName)
        assertEquals("Liddell", user.familyName)
    }

    @Test
    fun `a FULL_NAME profile save leaves parts an administrator set`() {
        tenants.add(smtpTenant)
        users.add(alice.copy(givenName = "Alice", familyName = "Liddell"))

        val saved = accountSvc.updateProfile(UserId(10), TenantId(1), alice.email, "Ally L")
        val user = assertIs<SelfServiceResult.Success<User>>(saved).value
        assertEquals("Ally L", user.fullName)
        assertEquals("Alice", user.givenName)
    }

    @Test
    fun `accepting an invite signs the user in, so it records their last sign-in`() {
        users.add(
            alice.copy(
                passwordHash = User.SENTINEL_PASSWORD_HASH,
                requiredActions = setOf(RequiredAction.SET_PASSWORD),
            ),
        )
        val rawToken = seedInviteToken()

        credSvc.confirmAcceptInvite(rawToken, "new-pass-123")

        assertNotNull(users.findById(UserId(10), TenantId(1))!!.lastLoginAt)
    }

    @Test
    fun `a refused invite acceptance records no sign-in`() {
        users.add(alice)
        val rawToken = seedInviteToken(expired = true)

        credSvc.confirmAcceptInvite(rawToken, "new-pass-123")

        assertNull(users.findById(UserId(10), TenantId(1))!!.lastLoginAt)
    }
}
