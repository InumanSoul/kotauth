package com.kauth.domain.service

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.Role
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.util.sha256Hex
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailOtpChallengeRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Executor
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmailOtpServiceTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val challenges = FakeEmailOtpChallengeRepository()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val resources = FakeResourceServerRepository()
    private val roles = FakeRoleRepository()
    private val email = FakeEmailPort()
    private val audit = FakeAuditLogPort()

    private val fixedClock = Clock.fixed(Instant.parse("2026-05-25T12:00:00Z"), ZoneOffset.UTC)

    private lateinit var tenant: Tenant
    private lateinit var clientApp: Application

    private fun newService() =
        EmailOtpService(
            tenantRepository = tenants,
            userRepository = users,
            challengeRepository = challenges,
            lockoutRepository = com.kauth.fakes.FakeEmailOtpLockoutRepository(),
            applicationRepository = apps,
            authorizationCodeRepository = authCodes,
            emailPort = email,
            auditLog = audit,
            resourceServerRepository = resources,
            roleRepository = roles,
            clock = fixedClock,
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    @BeforeTest
    fun setUp() {
        tenants.clear()
        users.clear()
        challenges.clear()
        apps.clear()
        authCodes.clear()
        resources.clear()
        roles.clear()
        email.clear()
        audit.clear()

        tenant =
            tenants.add(
                Tenant(
                    id = TenantId(0),
                    slug = "acme",
                    displayName = "Acme",
                    issuerUrl = "https://acme.example.com/t/acme",
                    securityConfig = SecurityConfig(emailOtpSignupEnabled = true),
                ),
            )
        clientApp =
            apps.add(
                Application(
                    id = ApplicationId(0),
                    tenantId = tenant.id,
                    clientId = "acme-bff",
                    name = "Acme BFF",
                    description = null,
                    accessType = AccessType.CONFIDENTIAL,
                    enabled = true,
                    redirectUris = listOf("https://bff.acme.example.com/auth/callback"),
                ),
            )
        resources.registerClient(clientApp.id, clientApp.tenantId)
    }

    // ----- sendOtp -----

    @Test
    fun `sendOtp creates a challenge with hashed code for an existing user`() {
        users.add(
            User(
                tenantId = tenant.id,
                username = "alice",
                email = "alice@acme.test",
                fullName = "Alice",
                passwordHash = "x",
            ),
        )

        val result = newService().sendOtp(tenant.slug, "alice@acme.test", clientApp.clientId)

        assertTrue(result is OtpSendResult.Success)
        val saved = challenges.findByChallengeId(result.challengeId)!!
        val sentCode = email.otps.single().code
        assertEquals(sha256Hex(sentCode), saved.codeHash)
        assertEquals(clientApp.clientId, saved.originatingClientId)
        assertEquals(AuditEventType.EMAIL_OTP_SENT, audit.events.single().eventType)
    }

    @Test
    fun `sendOtp stores normalized requested resources`() {
        users.add(
            User(
                tenantId = tenant.id,
                username = "alice",
                email = "alice@acme.test",
                fullName = "Alice",
                passwordHash = "x",
            ),
        )

        val result =
            newService().sendOtp(
                tenant.slug,
                "alice@acme.test",
                clientApp.clientId,
                resources = listOf(" orders-api ", "", "orders-api"),
            )

        assertTrue(result is OtpSendResult.Success)
        val saved = challenges.findByChallengeId(result.challengeId)!!
        assertEquals(listOf("orders-api"), saved.resources)
        assertEquals("[\"orders-api\"]", audit.events.single().details["resources"])
    }

    @Test
    fun `sendOtp find-or-create when signup enabled creates a passwordless user`() {
        val result = newService().sendOtp(tenant.slug, "newcomer@acme.test", clientApp.clientId)

        assertTrue(result is OtpSendResult.Success)
        val created = users.findByEmail(tenant.id, "newcomer@acme.test")!!
        assertEquals(User.SENTINEL_PASSWORD_HASH, created.passwordHash)
        assertFalse(created.emailVerified)
        assertEquals(1, email.otps.size)
        // The username goes out as preferred_username, so it must not carry the address.
        assertTrue(Regex("user\\.[a-z2-9]{12}").matches(created.username), created.username)
        assertFalse(created.username.contains("newcomer"))
    }

    @Test
    fun `sendOtp signs up an address that is not username-shaped under a generated username`() {
        listOf("mary.o'brien@acme.test", "josé@acme.test").forEach { address ->
            val result = newService().sendOtp(tenant.slug, address, clientApp.clientId)

            assertTrue(result is OtpSendResult.Success)
            val created = assertNotNull(users.findByEmail(tenant.id, address), address)
            assertNotEquals(address, created.username)
            assertTrue(UsernamePolicy.isValid(created.username), created.username)
            assertNotNull(challenges.findByChallengeId(result.challengeId), address)
        }
        assertEquals(2, email.otps.size)
    }

    @Test
    fun `sendOtp returns before the code is mailed`() {
        val queued = mutableListOf<Runnable>()
        val deferred = CoroutineScope(Executor { queued.add(it) }.asCoroutineDispatcher())
        val service =
            EmailOtpService(
                tenantRepository = tenants,
                userRepository = users,
                challengeRepository = challenges,
                lockoutRepository = com.kauth.fakes.FakeEmailOtpLockoutRepository(),
                applicationRepository = apps,
                authorizationCodeRepository = authCodes,
                emailPort = email,
                auditLog = audit,
                resourceServerRepository = resources,
                roleRepository = roles,
                clock = fixedClock,
                emailScope = deferred,
            )

        val result = service.sendOtp(tenant.slug, "newcomer@acme.test", clientApp.clientId)

        assertTrue(result is OtpSendResult.Success)
        assertEquals(0, email.otps.size)
        queued.toList().forEach { it.run() }
        assertEquals(1, email.otps.size)
    }

    @Test
    fun `sendOtp returns uniform success without creating user when signup disabled`() {
        val locked =
            tenants.update(tenant.copy(securityConfig = tenant.securityConfig.copy(emailOtpSignupEnabled = false)))
        val result = newService().sendOtp(locked.slug, "ghost@acme.test", clientApp.clientId)

        assertTrue(result is OtpSendResult.Success)
        assertNull(users.findByEmail(locked.id, "ghost@acme.test"))
        assertNull(challenges.all().single().userId, "a decoy, so the code page behaves as for an account")
        assertEquals(0, email.otps.size)
        assertTrue(audit.events.isEmpty(), "no audit event when nothing actually happened")
    }

    @Test
    fun `sendOtp returns uniform success without creating a user when the email is already someone's username`() {
        // Cross-namespace collision: a DIFFERENT user's username happens to be this exact address.
        // Without a guard, `save` would violate users_username_per_tenant and 500 — an oracle
        // against the endpoint's uniform response. Mirrors JitProvisioningService's USERNAME_CONFLICT
        // handling.
        users.add(
            User(
                tenantId = tenant.id,
                username = "claimed@acme.test",
                email = "someone-else@acme.test",
                fullName = "Someone Else",
                passwordHash = User.SENTINEL_PASSWORD_HASH,
            ),
        )

        val result = newService().sendOtp(tenant.slug, "claimed@acme.test", clientApp.clientId)

        assertTrue(result is OtpSendResult.Success)
        assertNull(challenges.all().single().userId)
        assertEquals(0, email.otps.size)
        assertTrue(audit.events.isEmpty(), "no audit event when nothing actually happened")
    }

    @Test
    fun `a resend replaces the code the asking browser held`() {
        users.add(
            User(
                tenantId = tenant.id,
                username = "alice",
                email = "alice@acme.test",
                fullName = "Alice",
                passwordHash = "x",
            ),
        )
        val service = newService()
        val first = service.sendOtp(tenant.slug, "alice@acme.test") as OtpSendResult.Success
        val second =
            service.sendOtp(tenant.slug, "alice@acme.test", replacing = first.challengeId) as OtpSendResult.Success

        assertNotEquals(first.challengeId, second.challengeId)
        assertNull(challenges.findByChallengeId(first.challengeId))
        val active = challenges.findByChallengeId(second.challengeId)!!
        assertEquals(1, active.resendCount)
    }

    @Test
    fun `sendOtp swallows SMTP failure but still records the audit event`() {
        users.add(
            User(
                tenantId = tenant.id,
                username = "alice",
                email = "alice@acme.test",
                fullName = "Alice",
                passwordHash = "x",
            ),
        )
        email.shouldFail = true

        val result = newService().sendOtp(tenant.slug, "alice@acme.test")

        assertTrue(result is OtpSendResult.Success)
        assertEquals(AuditEventType.EMAIL_OTP_SENT, audit.events.single().eventType)
    }

    @Test
    fun `a failed OTP send logs the user id, never the address`() {
        val alice =
            users.add(
                User(
                    tenantId = tenant.id,
                    username = "alice",
                    email = "alice@acme.test",
                    fullName = "Alice",
                    passwordHash = "x",
                ),
            )
        email.shouldFail = true
        val logger = LoggerFactory.getLogger(EmailOtpService::class.java) as ch.qos.logback.classic.Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            newService().sendOtp(tenant.slug, "alice@acme.test")
        } finally {
            logger.detachAppender(appender)
        }

        val line = appender.list.single { it.formattedMessage.startsWith("OTP email delivery failed") }.formattedMessage
        assertFalse(line.contains("alice@acme.test"), line)
        assertTrue(line.contains("userId=${alice.id!!.value}"), line)
    }

    @Test
    fun `verifyOtp on the stale handle after resend returns InvalidOtp`() {
        users.add(
            User(
                tenantId = tenant.id,
                username = "alice",
                email = "alice@acme.test",
                fullName = "Alice",
                passwordHash = "x",
            ),
        )
        val service = newService()
        val first = service.sendOtp(tenant.slug, "alice@acme.test") as OtpSendResult.Success
        service.sendOtp(tenant.slug, "alice@acme.test", replacing = first.challengeId)

        val result = service.verifyOtp(tenant.slug, first.challengeId, "123456")

        assertTrue(result is OtpVerifyResult.Failure)
        assertEquals(OtpError.InvalidOtp, result.error)
    }

    @Test
    fun `sendOtp returns TenantNotFound for unknown slug`() {
        val result = newService().sendOtp("nope", "x@y.test")
        assertTrue(result is OtpSendResult.Failure)
        assertEquals(OtpError.TenantNotFound, result.error)
    }

    // ----- verifyOtp -----

    private fun seedChallenge(
        codeRaw: String = "123456",
        clientId: String? = null,
        resources: List<String> = emptyList(),
        scope: String? = null,
    ): Pair<User, com.kauth.domain.model.EmailOtpChallenge> {
        val user =
            users.add(
                User(
                    tenantId = tenant.id,
                    username = "alice",
                    email = "alice@acme.test",
                    fullName = "Alice",
                    passwordHash = "x",
                ),
            )
        val ch =
            challenges.create(
                com.kauth.domain.model.EmailOtpChallenge(
                    userId = user.id!!,
                    tenantId = tenant.id,
                    challengeId = "handle-1",
                    codeHash = sha256Hex(codeRaw),
                    originatingClientId = clientId,
                    resources = resources,
                    scope = scope,
                    expiresAt = fixedClock.instant().plusSeconds(600),
                ),
            )
        return user to ch
    }

    @Test
    fun `verifyOtp stamps email_verified and consumes the challenge, but issues no code`() {
        seedChallenge(clientId = clientApp.clientId)
        val result = newService().verifyOtp(tenant.slug, "handle-1", "123456")

        assertTrue(result is OtpVerifyResult.Success)
        assertTrue(authCodes.all().isEmpty(), "The code waits until the caller has settled the second factor")
        val consumed = challenges.findByChallengeId("handle-1")!!
        assertNotNull(consumed.consumedAt)
        assertTrue(users.findByEmail(tenant.id, "alice@acme.test")!!.emailVerified)
        assertEquals(AuditEventType.EMAIL_OTP_VERIFIED, audit.events.last().eventType)
    }

    @Test
    fun `issueAuthorizationCode issues the code for a verified challenge`() {
        val (user, _) = seedChallenge(clientId = clientApp.clientId)
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val result = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)

        assertTrue(result is OtpCodeResult.Success)
        val stored = authCodes.findByCode(result.authorizationCode)!!
        assertEquals(clientApp.id, stored.clientId)
        assertEquals(clientApp.redirectUris.first(), stored.redirectUri)
    }

    @Test
    fun `a verified challenge is exchanged for one code only`() {
        val (user, _) = seedChallenge(clientId = clientApp.clientId)
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val first = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)
        val second = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id)

        assertTrue(first is OtpCodeResult.Success)
        assertEquals(OtpCodeResult.Failure(OtpError.InvalidOtp), second)
        assertEquals(1, authCodes.all().size)
    }

    @Test
    fun `exchangeable answers as issuance would, without spending anything`() {
        val (user, _) = seedChallenge(clientId = clientApp.clientId)
        val service = newService()
        assertEquals(OtpError.InvalidOtp, service.exchangeable(tenant.slug, "handle-1", user.id!!))

        service.verifyOtp(tenant.slug, "handle-1", "123456")
        assertNull(service.exchangeable(tenant.slug, "handle-1", user.id))
        assertNull(service.exchangeable(tenant.slug, "handle-1", user.id))
        assertEquals(OtpError.InvalidOtp, service.exchangeable(tenant.slug, "handle-1", UserId(9999)))

        service.issueAuthorizationCode(tenant.slug, "handle-1", user.id)
        assertEquals(OtpError.InvalidOtp, service.exchangeable(tenant.slug, "handle-1", user.id))
    }

    @Test
    fun `the code's amr carries the second factor the caller verified`() {
        val (user, _) = seedChallenge(clientId = clientApp.clientId)
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!) {
            AuthMethods.withPasskeySecondFactor(it, synced = false)
        }

        assertEquals(listOf("otp", "hwk", "mfa"), authCodes.all().single().amr)
    }

    @Test
    fun `issueAuthorizationCode refuses a challenge whose email code was never verified`() {
        val (user, _) = seedChallenge(clientId = clientApp.clientId)

        val result = newService().issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)

        assertTrue(result is OtpCodeResult.Failure)
        assertTrue(authCodes.all().isEmpty())
    }

    @Test
    fun `issueAuthorizationCode refuses another user's challenge`() {
        seedChallenge(clientId = clientApp.clientId)
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val result = service.issueAuthorizationCode(tenant.slug, "handle-1", UserId(9999))

        assertTrue(result is OtpCodeResult.Failure)
        assertTrue(authCodes.all().isEmpty())
    }

    @Test
    fun `verifyOtp copies authorized OTP resources to the issued auth code`() {
        val resource =
            resources.seed(
                ResourceServer(
                    id = null,
                    tenantId = tenant.id,
                    identifier = "orders-api",
                    name = "Orders API",
                    description = null,
                ),
            )
        resources.setAuthorizedResources(clientApp.id, listOf(resource.id!!))
        val (user, _) = seedChallenge(clientId = clientApp.clientId, resources = listOf("orders-api"))
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val result = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)

        assertTrue(result is OtpCodeResult.Success)
        val stored = authCodes.findByCode(result.authorizationCode)!!
        assertEquals(listOf("orders-api"), stored.resources)
    }

    @Test
    fun `issueAuthorizationCode rejects unauthorized OTP resources`() {
        val (user, _) = seedChallenge(clientId = clientApp.clientId, resources = listOf("orders-api"))
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val result = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)

        assertTrue(result is OtpCodeResult.Failure)
        assertEquals(OtpError.InvalidClient, result.error)
        assertTrue(authCodes.all().isEmpty())
    }

    @Test
    fun `sendOtp stores the requested scope normalized, and none as null`() {
        users.add(
            User(
                tenantId = tenant.id,
                username = "alice",
                email = "alice@acme.test",
                fullName = "Alice",
                passwordHash = "x",
            ),
        )
        val service = newService()

        val scoped =
            service.sendOtp(
                tenant.slug,
                "alice@acme.test",
                clientApp.clientId,
                scope = "  openid read:orders  openid ",
            )
        val scopedChallenge = challenges.findByChallengeId((scoped as OtpSendResult.Success).challengeId)!!
        val blank = service.sendOtp(tenant.slug, "alice@acme.test", clientApp.clientId, scope = "   ")
        val blankChallenge = challenges.findByChallengeId((blank as OtpSendResult.Success).challengeId)!!

        assertEquals("openid read:orders", scopedChallenge.scope)
        assertEquals(null, blankChallenge.scope)
    }

    @Test
    fun `a challenge with no scope issues the code for openid email profile`() {
        val (user, _) = seedChallenge(clientId = clientApp.clientId)
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val result = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)

        assertTrue(result is OtpCodeResult.Success)
        assertEquals("openid email profile", authCodes.findByCode(result.authorizationCode)!!.scopes)
    }

    @Test
    fun `the code carries the requested API scope the client was granted`() {
        val user = scopedOrdersChallenge(scope = "openid read:orders")
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val result = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)

        assertTrue(result is OtpCodeResult.Success)
        val stored = authCodes.findByCode(result.authorizationCode)!!
        assertEquals("openid read:orders", stored.scopes)
        assertEquals(listOf("orders-api"), stored.resources)
    }

    @Test
    fun `a scope the API declares but the client was not granted issues no code`() {
        val user = scopedOrdersChallenge(scope = "openid write:orders")
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val result = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)

        assertTrue(result is OtpCodeResult.Failure)
        assertEquals(OtpError.InvalidScope, result.error)
        assertTrue(authCodes.all().isEmpty())
    }

    @Test
    fun `a challenge with no scope still issues a code for a resource that declares scopes`() {
        val user = scopedOrdersChallenge(scope = null)
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val result = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)

        assertTrue(result is OtpCodeResult.Success)
        assertEquals("openid email profile", authCodes.findByCode(result.authorizationCode)!!.scopes)
    }

    /** `orders-api` declares read and write; the client is authorized for it and granted read only. */
    private fun scopedOrdersChallenge(scope: String?): User {
        val resource =
            resources.seed(
                ResourceServer(
                    id = null,
                    tenantId = tenant.id,
                    identifier = "orders-api",
                    name = "Orders API",
                    description = null,
                    scopes = listOf("read:orders", "write:orders"),
                ),
            )
        resources.setAuthorizedResources(clientApp.id, listOf(resource.id!!))
        resources.setAllowedScopes(clientApp.id, resource.id!!, setOf("read:orders"))
        return seedChallenge(clientId = clientApp.clientId, resources = listOf("orders-api"), scope = scope).first
    }

    @Test
    fun `verifyOtp grants client default roles on success`() {
        seedChallenge(clientId = clientApp.clientId)
        val viewerRole =
            roles.add(Role(id = null, tenantId = tenant.id, name = "viewer"))
        roles.setDefaultRolesForClient(clientApp.id, listOf(viewerRole.id!!))

        val result = newService().verifyOtp(tenant.slug, "handle-1", "123456")
        assertTrue(result is OtpVerifyResult.Success)
        val user = users.findByEmail(tenant.id, "alice@acme.test")!!
        assertTrue(roles.findRolesForUser(user.id!!).any { it.id == viewerRole.id })
    }

    @Test
    fun `verifyOtp wrong code increments attempts and returns invalid_otp`() {
        seedChallenge()
        val result = newService().verifyOtp(tenant.slug, "handle-1", "999999")

        assertTrue(result is OtpVerifyResult.Failure)
        assertEquals(OtpError.InvalidOtp, result.error)
        assertEquals(1, challenges.findByChallengeId("handle-1")!!.attemptCount)
    }

    @Test
    fun `verifyOtp returns too_many_attempts once attempts reach the cap`() {
        val (_, ch) = seedChallenge(clientId = clientApp.clientId)
        repeat(EmailOtpService.MAX_ATTEMPTS_PER_CHALLENGE - 1) { challenges.incrementAttempts(ch.id!!) }
        // 4 attempts already recorded; the fifth wrong code crosses the cap.
        val service = newService()
        val result = service.verifyOtp(tenant.slug, "handle-1", "999999")
        assertTrue(result is OtpVerifyResult.Failure)
        assertEquals(OtpError.TooManyAttempts, result.error)
    }

    @Test
    fun `verifyOtp returns ChallengeExpired when past TTL`() {
        val expiredClock = Clock.fixed(Instant.parse("2026-05-25T13:00:00Z"), ZoneOffset.UTC)
        seedChallenge()
        val late =
            EmailOtpService(
                tenantRepository = tenants,
                userRepository = users,
                challengeRepository = challenges,
                lockoutRepository = com.kauth.fakes.FakeEmailOtpLockoutRepository(),
                applicationRepository = apps,
                authorizationCodeRepository = authCodes,
                emailPort = email,
                auditLog = audit,
                resourceServerRepository = resources,
                roleRepository = roles,
                clock = expiredClock,
                emailScope = CoroutineScope(Dispatchers.Unconfined),
            )

        val result = late.verifyOtp(tenant.slug, "handle-1", "123456")
        assertTrue(result is OtpVerifyResult.Failure)
        assertEquals(OtpError.ChallengeExpired, result.error)
    }

    @Test
    fun `issueAuthorizationCode returns invalid_client when originating client has no redirect URI`() {
        val app2 =
            apps.add(
                Application(
                    id = ApplicationId(0),
                    tenantId = tenant.id,
                    clientId = "no-redirect-client",
                    name = "Bare",
                    description = null,
                    accessType = AccessType.CONFIDENTIAL,
                    enabled = true,
                    redirectUris = emptyList(),
                ),
            )
        val (user, _) = seedChallenge(clientId = app2.clientId)
        val service = newService()
        service.verifyOtp(tenant.slug, "handle-1", "123456")

        val result = service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)
        assertTrue(result is OtpCodeResult.Failure)
        assertEquals(OtpError.InvalidClient, result.error)
    }

    // ----- defensive lockout -----

    @Test
    fun `a stranger's send leaves a code another browser holds working`() {
        users.add(
            User(
                tenantId = tenant.id,
                username = "alice",
                email = "alice@acme.test",
                fullName = "Alice",
                passwordHash = "x",
            ),
        )
        val service = newService()
        val owners = service.sendOtp(tenant.slug, "alice@acme.test") as OtpSendResult.Success
        val ownersCode = email.otps.last().code
        service.sendOtp(tenant.slug, "alice@acme.test", ipAddress = "203.0.113.9")

        val result = service.verifyOtp(tenant.slug, owners.challengeId, ownersCode)

        assertTrue(result is OtpVerifyResult.Success, "got $result")
    }

    @Test
    fun `an issued code records the user's last sign-in, and an unverified challenge does not`() {
        val (user, _) = seedChallenge(clientId = clientApp.clientId)
        val service = newService()

        service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)
        assertNull(users.findById(user.id!!, tenant.id)!!.lastLoginAt)

        service.verifyOtp(tenant.slug, "handle-1", "123456")
        service.issueAuthorizationCode(tenant.slug, "handle-1", user.id!!)
        assertNotNull(users.findById(user.id!!, tenant.id)!!.lastLoginAt)
    }
}
