package com.kauth.domain.service

import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailOtpChallengeRepository
import com.kauth.fakes.FakeEmailOtpLockoutRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.InMemoryRateLimiter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Email codes asked for by what the person typed at sign-in: a username, an email address, or either. */
class EmailOtpByIdentifierTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val challenges = FakeEmailOtpChallengeRepository()
    private val lockouts = FakeEmailOtpLockoutRepository()
    private val email = FakeEmailPort()
    private val audit = FakeAuditLogPort()
    private val sendCap = InMemoryRateLimiter(maxRequests = 3, windowSeconds = 900)

    private lateinit var tenant: Tenant
    private lateinit var alice: User

    private val owner = "198.51.100.7"
    private val stranger = "203.0.113.9"

    private fun service() =
        EmailOtpService(
            tenantRepository = tenants,
            userRepository = users,
            challengeRepository = challenges,
            lockoutRepository = lockouts,
            applicationRepository = FakeApplicationRepository(),
            authorizationCodeRepository = FakeAuthorizationCodeRepository(),
            emailPort = email,
            auditLog = audit,
            resourceServerRepository = FakeResourceServerRepository(),
            roleRepository = FakeRoleRepository(),
            emailScope = CoroutineScope(Dispatchers.Unconfined),
            accountSendLimiter = sendCap,
        )

    private fun workspace(
        mode: LoginIdentifierMode,
        signup: Boolean = false,
        threshold: Int = 3,
    ) {
        tenant =
            tenants.update(
                tenant.copy(
                    securityConfig =
                        SecurityConfig(
                            loginIdentifierMode = mode,
                            emailOtpLoginEnabled = true,
                            emailOtpSignupEnabled = signup,
                            emailOtpLockoutThreshold = threshold,
                        ),
                ),
            )
    }

    @BeforeTest
    fun setUp() {
        tenants.clear()
        users.clear()
        challenges.clear()
        lockouts.clear()
        email.clear()
        audit.clear()
        tenant = tenants.add(Tenant(id = TenantId(0), slug = "acme", displayName = "Acme", issuerUrl = null))
        workspace(LoginIdentifierMode.USERNAME)
        alice =
            users.add(
                User(
                    tenantId = tenant.id,
                    username = "alice",
                    email = "alice@acme.test",
                    fullName = "Alice",
                    passwordHash = "x",
                    emailVerified = true,
                ),
            )
    }

    private fun send(
        identifier: String,
        ip: String = owner,
    ) = assertIs<OtpSendResult.Success>(service().sendOtpForIdentifier("acme", identifier, ipAddress = ip))

    /** Spends one challenge on wrong codes from [ip]. */
    private fun burn(
        identifier: String,
        ip: String,
    ): OtpVerifyResult {
        val handle = send(identifier, ip).challengeId
        val wrong = "000000".takeIf { email.otps.lastOrNull()?.code != it } ?: "111111"
        return (1..EmailOtpService.MAX_ATTEMPTS_PER_CHALLENGE)
            .map { service().verifyOtp("acme", handle, wrong, ip) }
            .last()
    }

    @Test
    fun `a username sends the code to the account's address`() {
        send("Alice")

        assertEquals("alice@acme.test", email.otps.single().to)
    }

    @Test
    fun `the identifier is matched by the workspace's sign-in rules`() {
        // In a username workspace an address is not looked up as an address.
        send("alice@acme.test")
        assertTrue(email.otps.isEmpty())

        workspace(LoginIdentifierMode.EMAIL)
        send("alice")
        assertTrue(email.otps.isEmpty(), "an email workspace does not match usernames")
        send("alice@acme.test")
        assertEquals(1, email.otps.size)

        workspace(LoginIdentifierMode.EITHER)
        send("alice")
        send("alice@acme.test")
        assertEquals(3, email.otps.size)
    }

    @Test
    fun `an unknown username gets a decoy, sends nothing and opens no account`() {
        workspace(LoginIdentifierMode.USERNAME, signup = true)
        send("nobody")
        send("nobody@acme.test")

        assertTrue(email.otps.isEmpty())
        assertTrue(challenges.all().all { it.userId == null })
        assertNull(users.findByEmail(tenant.id, "nobody@acme.test"), "a username workspace never signs up here")
    }

    @Test
    fun `an unmatched address may still sign up where the workspace allows it`() {
        workspace(LoginIdentifierMode.EITHER, signup = true)
        send("new@acme.test")

        assertEquals("new@acme.test", email.otps.single().to)
    }

    @Test
    fun `a disabled account is answered like no account`() {
        users.update(alice.copy(enabled = false))
        send("alice")

        assertTrue(email.otps.isEmpty())
        assertNull(challenges.all().single().userId)
    }

    // Condition 2: an unknown username behaves exactly like a real one at the code step.
    @Test
    fun `a wrong code fails the same way for an unknown username and a real one`() {
        val real = send("alice").challengeId
        val unknown = send("nobody").challengeId

        for (attempt in 1 until EmailOtpService.MAX_ATTEMPTS_PER_CHALLENGE) {
            val a = service().verifyOtp("acme", real, "000000", owner)
            val b = service().verifyOtp("acme", unknown, "000000", owner)
            assertEquals(OtpError.InvalidOtp, assertIs<OtpVerifyResult.Failure>(a).error, "attempt $attempt")
            assertEquals(OtpError.InvalidOtp, assertIs<OtpVerifyResult.Failure>(b).error, "attempt $attempt")
        }
        val lastReal = service().verifyOtp("acme", real, "000000", owner)
        val lastUnknown = service().verifyOtp("acme", unknown, "000000", owner)
        assertEquals(OtpError.TooManyAttempts, assertIs<OtpVerifyResult.Failure>(lastReal).error)
        assertEquals(OtpError.TooManyAttempts, assertIs<OtpVerifyResult.Failure>(lastUnknown).error)
    }

    @Test
    fun `no guess opens a decoy`() {
        val unknown = send("nobody").challengeId
        val decoy = challenges.findByChallengeId(unknown)!!

        // Even the code a decoy was hashed from would not do; there is no account behind it.
        val result = service().verifyOtp("acme", unknown, decoy.codeHash.take(6), owner)
        assertIs<OtpVerifyResult.Failure>(result)
    }

    @Test
    fun `the code page is never told the account's address`() {
        val result = send("alice")

        assertFalse(result.toString().contains("alice@acme.test"))
    }

    // Condition 4: a cap per account across addresses, answered like any other send.
    @Test
    fun `sends for one account are capped across IP addresses, with the same answer`() {
        listOf("192.0.2.1", "192.0.2.2", "192.0.2.3").forEach { send("alice", it) }
        assertEquals(3, email.otps.size)

        val throttled = send("alice", "192.0.2.4")
        assertEquals(3, email.otps.size, "over the cap nothing is sent")
        assertNull(challenges.findByChallengeId(throttled.challengeId)!!.userId, "a decoy, like an unknown name")
        // Typing the address instead names the same account and the same cap.
        workspace(LoginIdentifierMode.EITHER)
        send("alice@acme.test", "192.0.2.5")
        assertEquals(3, email.otps.size)
    }

    // Condition 5: failed codes lock out the address that sent them, never the account.
    @Test
    fun `a stranger's failed codes lock out only the stranger`() {
        repeat(3) { burn("alice", stranger) }

        assertEquals(setOf(stranger), lockouts.lockedAddresses())
        assertNull(users.findById(alice.id!!, tenant.id)!!.lockedUntil, "password sign-in is never locked")

        sendCap.reset("otp-send:${tenant.id.value}:user:${alice.id!!.value}")
        val handle = send("alice", owner).challengeId
        val ok = service().verifyOtp("acme", handle, email.otps.last().code, owner)
        assertIs<OtpVerifyResult.Success>(ok)
    }

    @Test
    fun `a locked-out address is refused even the right code`() {
        repeat(3) { burn("alice", stranger) }
        sendCap.reset("otp-send:${tenant.id.value}:user:${alice.id!!.value}")

        val handle = send("alice", stranger).challengeId
        val refused = service().verifyOtp("acme", handle, email.otps.last().code, stranger)

        assertEquals(OtpError.TooManyAttempts, assertIs<OtpVerifyResult.Failure>(refused).error)
    }

    @Test
    fun `an unknown username locks out the same way, so the lockout tells nothing`() {
        repeat(3) { burn("nobody", stranger) }
        val handle = send("nobody", stranger).challengeId

        val refused = service().verifyOtp("acme", handle, "000000", stranger)
        assertEquals(OtpError.TooManyAttempts, assertIs<OtpVerifyResult.Failure>(refused).error)
    }

    @Test
    fun `a correct code clears the address's count`() {
        repeat(2) { burn("alice", owner) }
        val handle = send("alice", owner).challengeId
        assertIs<OtpVerifyResult.Success>(service().verifyOtp("acme", handle, email.otps.last().code, owner))

        sendCap.reset("otp-send:${tenant.id.value}:user:${alice.id!!.value}")
        burn("alice", owner)
        assertTrue(lockouts.lockedAddresses().isEmpty(), "the count started again after the success")
    }

    // Condition 6: an unverified address is handled as on the email path: sent to, then verified.
    @Test
    fun `an account with an unverified address gets the code and ends up verified`() {
        users.update(alice.copy(emailVerified = false))
        val handle = send("alice").challengeId

        assertEquals("alice@acme.test", email.otps.single().to)
        assertIs<OtpVerifyResult.Success>(service().verifyOtp("acme", handle, email.otps.last().code, owner))
        assertTrue(users.findById(alice.id!!, tenant.id)!!.emailVerified)
    }

    @Test
    fun `expired challenges and old counts are purged a day later`() {
        val clock = java.time.Clock.offset(java.time.Clock.systemUTC(), java.time.Duration.ofDays(2))
        send("nobody")
        burn("alice", stranger)
        val later =
            EmailOtpService(
                tenantRepository = tenants,
                userRepository = users,
                challengeRepository = challenges,
                lockoutRepository = lockouts,
                applicationRepository = FakeApplicationRepository(),
                authorizationCodeRepository = FakeAuthorizationCodeRepository(),
                emailPort = email,
                auditLog = audit,
                resourceServerRepository = FakeResourceServerRepository(),
                roleRepository = FakeRoleRepository(),
                clock = clock,
            )

        assertTrue(later.purgeExpired() > 0)
        assertTrue(challenges.all().isEmpty())
    }
}
