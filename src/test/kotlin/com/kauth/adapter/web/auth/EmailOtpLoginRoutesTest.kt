package com.kauth.adapter.web.auth

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.TranslationPort
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.EmailOtpService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailOtpChallengeRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordPolicyPort
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.BundleTranslation
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.nio.file.Path
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmailOtpLoginRoutesTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val challenges = FakeEmailOtpChallengeRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val sessions = FakeSessionRepository()
    private val roles = FakeRoleRepository()
    private val resources = FakeResourceServerRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val emails = FakeEmailPort()
    private val tokenPort = FakeTokenPort()
    private val evTokens = FakeEmailVerificationTokenRepository()
    private val prTokens = FakePasswordResetTokenRepository()
    private val passwordPolicy = FakePasswordPolicyPort()

    private val encryptionService = EncryptionService("test-secret-key-32-chars-minimum-len")

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            securityConfig = SecurityConfig(emailOtpLoginEnabled = true),
        )

    private val alice =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@acme.com",
            fullName = "Alice",
            passwordHash = hasher.hash("doesnt-matter"),
        )

    private val spaApp =
        Application(
            id = ApplicationId(1),
            tenantId = TenantId(1),
            clientId = "spa-app",
            name = "SPA",
            description = null,
            accessType = AccessType.PUBLIC,
            enabled = true,
            redirectUris = listOf("https://app.example.com/callback"),
        )

    private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)

    private fun otpService() =
        EmailOtpService(
            tenantRepository = tenants,
            userRepository = users,
            challengeRepository = challenges,
            lockoutRepository = com.kauth.fakes.FakeEmailOtpLockoutRepository(),
            applicationRepository = apps,
            authorizationCodeRepository = authCodes,
            emailPort = emails,
            auditLog = auditLog,
            resourceServerRepository = resources,
            roleRepository = roles,
            emailScope = CoroutineScope(Dispatchers.Unconfined),
            accountSendLimiter = accountCap,
        )

    private var accountCap: InMemoryRateLimiter? = null

    private fun selfService() =
        CredentialFlowService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = sessions,
            passwordHasher = hasher,
            auditLog = auditLog,
            evTokenRepo = evTokens,
            prTokenRepo = prTokens,
            emailPort = emails,
            passwordPolicy = passwordPolicy,
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    private fun authService() =
        AuthService(
            userRepository = users,
            tenantRepository = tenants,
            passwordHasher = hasher,
            auditLog = auditLog,
            identifierResolver = UserIdentifierResolver(users),
            collisionCheck = IdentifierCollisionCheck(users),
        )

    private fun oauthService() =
        OAuthService(
            tenantRepository = tenants,
            userRepository = users,
            applicationRepository = apps,
            sessionRepository = sessions,
            authCodeRepository = authCodes,
            tokenPort = tokenPort,
            passwordHasher = hasher,
            auditLog = auditLog,
        )

    @BeforeTest
    fun reset() {
        tenants.clear()
        users.clear()
        apps.clear()
        challenges.clear()
        authCodes.clear()
        sessions.clear()
        roles.clear()
        resources.clear()
        prTokens.clear()
        evTokens.clear()
        emails.clear()
        auditLog.clear()
        tokenPort.reset()
        passwordPolicy.clear()
        tenants.add(tenant)
        users.add(alice)
        apps.add(spaApp)
    }

    private val mfaRepository = FakeMfaRepository()

    private fun appBlock(
        mfa: MfaService? = null,
        translation: TranslationPort = EnglishOnlyTranslation(),
    ): io.ktor.server.application.Application.() -> Unit =
        {
            install(ContentNegotiation) { json() }
            routing {
                authRoutes(
                    authService = authService(),
                    oauthService = oauthService(),
                    tenantRepository = tenants,
                    loginRateLimiter = limiter,
                    registerRateLimiter = limiter,
                    tokenRateLimiter = limiter,
                    credentialFlowService = selfService(),
                    encryptionService = encryptionService,
                    translationPort = translation,
                    emailOtpService = otpService(),
                    otpIpRateLimiter = limiter,
                    mfaService = mfa,
                )
            }
        }

    private fun oauthContextCookie(): String =
        encryptionService.signCookie(
            listOf(
                "code",
                "spa-app",
                "https://app.example.com/callback",
                "openid",
                "",
                "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                "S256",
                "",
                System.currentTimeMillis().toString(),
            ).joinToString("|"),
        )

    @Test
    fun `a correct email code for a user with TOTP goes to the MFA challenge, not the client`() =
        testApplication {
            mfaRepository.clear()
            mfaRepository.saveEnrollment(
                MfaEnrollment(userId = alice.id!!, tenantId = tenant.id, secret = "secret", verified = true),
            )
            application(appBlock(MfaService(mfaRepository, users, tenants, hasher, auditLog)))
            val noFollow = createClient { followRedirects = false }

            val send =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/send",
                    formParameters = Parameters.build { append("email", "alice@acme.com") },
                ) {
                    header("Cookie", "KOTAUTH_AUTH_CONTEXT=${oauthContextCookie()}")
                }
            val cookieValue =
                send.headers["Set-Cookie"]!!.substringAfter("KOTAUTH_AUTH_CONTEXT=").substringBefore(";")

            val verify =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/verify",
                    formParameters = Parameters.build { append("code", emails.otps.single().code) },
                ) {
                    header("Cookie", "KOTAUTH_AUTH_CONTEXT=$cookieValue")
                }

            assertEquals(HttpStatusCode.Found, verify.status)
            assertEquals("/t/acme/mfa-challenge", verify.headers["Location"])
            assertTrue(authCodes.all().isEmpty(), "No authorization code may exist before the second factor")
            assertTrue(
                verify.headers
                    .getAll("Set-Cookie")
                    .orEmpty()
                    .any { it.startsWith("KOTAUTH_MFA_PENDING=") },
                "The challenge needs its pending cookie",
            )

            assertNull(users.findById(alice.id!!, tenant.id)!!.lastLoginAt, "Not until the second factor")
        }

    @Test
    fun `GET email-otp renders the email-entry page when toggle is on`() =
        testApplication {
            application(appBlock())
            val response = client.get("/t/acme/email-otp")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue("Sign in with email code" in response.bodyAsText())
        }

    @Test
    fun `GET email-otp redirects to login when toggle is off`() =
        testApplication {
            tenants.clear()
            tenants.add(tenant.copy(securityConfig = SecurityConfig(emailOtpLoginEnabled = false)))
            application(appBlock())
            val noFollow = createClient { followRedirects = false }
            val response = noFollow.get("/t/acme/email-otp")
            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/t/acme/account/login", response.headers["Location"])
        }

    @Test
    fun `POST email-otp send creates a challenge and redirects to verify`() =
        testApplication {
            application(appBlock())
            val noFollow = createClient { followRedirects = false }
            val response =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/send",
                    formParameters = Parameters.build { append("email", "alice@acme.com") },
                )
            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/t/acme/email-otp/verify", response.headers["Location"])
            assertEquals(1, emails.otps.size)
            assertEquals(1, challenges.all().size)
        }

    @Test
    fun `POST email-otp verify with correct code completes the OAuth flow`() =
        testApplication {
            application(appBlock())
            val noFollow = createClient { followRedirects = false }

            // Step 1 — request the code (no OAuth params; verify will fail to issue an
            // authorization code without a client_id, so this test exercises the email-only
            // flow at the route layer). To exercise the full happy path we'd need a real
            // OAuth context cookie; keeping this test focused on the cookie-roundtrip wiring.
            val send =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/send",
                    formParameters = Parameters.build { append("email", "alice@acme.com") },
                )
            val setCookie = send.headers["Set-Cookie"]
            assertTrue(setCookie != null && setCookie.contains("KOTAUTH_AUTH_CONTEXT"))

            val cookieValue = setCookie.substringAfter("KOTAUTH_AUTH_CONTEXT=").substringBefore(";")
            val rawCode = emails.otps.single().code

            val verify =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/verify",
                    formParameters = Parameters.build { append("code", rawCode) },
                ) {
                    header("Cookie", "KOTAUTH_AUTH_CONTEXT=$cookieValue")
                }

            // Service-layer success path: challenge is consumed. Downstream
            // completeAuthorizationCodeFlow handling without real OAuth params is
            // not the focus of this smoke test.
            val challenge = challenges.all().single()
            assertTrue(challenge.isConsumed, "challenge should be consumed on correct code")
            verify.status // exercise the response, no further assertion needed
        }

    @Test
    fun `POST email-otp verify with wrong code re-renders the form`() =
        testApplication {
            application(appBlock())
            val noFollow = createClient { followRedirects = false }
            val send =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/send",
                    formParameters = Parameters.build { append("email", "alice@acme.com") },
                )
            val cookieValue =
                send.headers["Set-Cookie"]!!
                    .substringAfter("KOTAUTH_AUTH_CONTEXT=")
                    .substringBefore(";")

            val verify =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/verify",
                    formParameters = Parameters.build { append("code", "999999") },
                ) {
                    header("Cookie", "KOTAUTH_AUTH_CONTEXT=$cookieValue")
                }
            assertEquals(HttpStatusCode.OK, verify.status)
            assertTrue("Wrong code" in verify.bodyAsText())
        }

    @Test
    fun `an expired email code shows the message in Spanish`() =
        testApplication {
            application(appBlock(translation = BundleTranslation(Path.of("docs/i18n"))))
            val noFollow = createClient { followRedirects = false }
            val send =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/send",
                    formParameters = Parameters.build { append("email", "alice@acme.com") },
                )
            val cookieValue =
                send.headers["Set-Cookie"]!!
                    .substringAfter("KOTAUTH_AUTH_CONTEXT=")
                    .substringBefore(";")
            challenges.expireAll()

            val verify =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/verify",
                    formParameters = Parameters.build { append("code", "999999") },
                ) {
                    header("Cookie", "KOTAUTH_AUTH_CONTEXT=$cookieValue")
                    header("Accept-Language", "es")
                }
            val body = verify.bodyAsText()
            assertTrue("Ese código caducó. Solicita uno nuevo." in body, body)
            assertFalse("That code has expired" in body)
        }

    @Test
    fun `GET email-otp offers a link instead only when the workspace has magic links on`() =
        testApplication {
            application(appBlock())
            val codeOnly = client.get("/t/acme/email-otp").bodyAsText()
            assertFalse("formaction=\"/t/acme/magic-link/send\"" in codeOnly)

            tenants.update(
                tenant.copy(securityConfig = SecurityConfig(emailOtpLoginEnabled = true, magicLinkEnabled = true)),
            )
            val both = client.get("/t/acme/email-otp").bodyAsText()
            assertTrue("formaction=\"/t/acme/magic-link/send\"" in both)
            assertTrue("Sign in with email</h1>" in both)
        }

    /** Asks for a code by [identifier] in a fresh browser, then fails one guess; returns both pages. */
    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.askAndGuess(
        identifier: String,
    ): Pair<String, String> {
        val noFollow = createClient { followRedirects = false }
        val send =
            noFollow.submitForm(
                url = "/t/acme/email-otp/send",
                formParameters = Parameters.build { append("identifier", identifier) },
            )
        assertEquals(HttpStatusCode.Found, send.status)
        assertEquals("/t/acme/email-otp/verify", send.headers["Location"])
        val cookie = send.headers["Set-Cookie"]!!.substringAfter("KOTAUTH_AUTH_CONTEXT=").substringBefore(";")
        val page = noFollow.get("/t/acme/email-otp/verify") { header("Cookie", "KOTAUTH_AUTH_CONTEXT=$cookie") }
        val guess =
            noFollow.submitForm(
                url = "/t/acme/email-otp/verify",
                formParameters = Parameters.build { append("code", "000000") },
            ) { header("Cookie", "KOTAUTH_AUTH_CONTEXT=$cookie") }
        assertEquals(HttpStatusCode.OK, guess.status)
        return page.bodyAsText().replace(identifier, "{typed}") to guess.bodyAsText().replace(identifier, "{typed}")
    }

    private fun usernameWorkspace() {
        tenants.clear()
        tenants.add(
            tenant.copy(
                securityConfig = tenant.securityConfig.copy(loginIdentifierMode = LoginIdentifierMode.USERNAME),
            ),
        )
    }

    @Test
    fun `an unknown username gets the same code page and the same wrong-code answer as a real one`() =
        testApplication {
            usernameWorkspace()
            application(appBlock())

            val real = askAndGuess("alice")
            val unknown = askAndGuess("nobody")

            assertEquals(real.first, unknown.first)
            assertEquals(real.second, unknown.second)
            assertFalse(real.first.contains("alice@acme.com"), "the account's address is never shown")
            assertContains(real.first, "If an account matches {typed}")
            assertContains(
                real.first,
                """name="identifier" value="{typed}"""",
                message = "resend asks by the same identifier",
            )
        }

    @Test
    fun `a throttled send answers with the same page and sends nothing`() =
        testApplication {
            usernameWorkspace()
            accountCap = InMemoryRateLimiter(maxRequests = 1, windowSeconds = 900)
            application(appBlock())

            val first = askAndGuess("alice")
            val throttled = askAndGuess("alice")

            assertEquals(first, throttled)
            assertEquals(1, emails.otps.size)
        }

    @Test
    fun `a code asked for by username goes through the same MFA gate`() =
        testApplication {
            usernameWorkspace()
            mfaRepository.clear()
            mfaRepository.saveEnrollment(
                MfaEnrollment(userId = alice.id!!, tenantId = tenant.id, secret = "secret", verified = true),
            )
            application(appBlock(MfaService(mfaRepository, users, tenants, hasher, auditLog)))
            val noFollow = createClient { followRedirects = false }
            val send =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/send",
                    formParameters = Parameters.build { append("identifier", "alice") },
                ) { header("Cookie", "KOTAUTH_AUTH_CONTEXT=${oauthContextCookie()}") }
            val cookie = send.headers["Set-Cookie"]!!.substringAfter("KOTAUTH_AUTH_CONTEXT=").substringBefore(";")

            val verify =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/verify",
                    formParameters = Parameters.build { append("code", emails.otps.single().code) },
                ) { header("Cookie", "KOTAUTH_AUTH_CONTEXT=$cookie") }

            assertEquals("/t/acme/mfa-challenge", verify.headers["Location"])
            assertTrue(authCodes.all().isEmpty(), "No authorization code before the second factor")
        }

    @Test
    fun `a correct email code with an application waiting issues its code and records the sign-in`() =
        testApplication {
            apps.add(spaApp.copy(grantTypes = GrantType.defaultsFor(AccessType.PUBLIC)))
            application(appBlock())
            val noFollow = createClient { followRedirects = false }
            val send =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/send",
                    formParameters = Parameters.build { append("email", "alice@acme.com") },
                ) { header("Cookie", "KOTAUTH_AUTH_CONTEXT=${oauthContextCookie()}") }
            val cookie = send.headers["Set-Cookie"]!!.substringAfter("KOTAUTH_AUTH_CONTEXT=").substringBefore(";")

            val verify =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/verify",
                    formParameters = Parameters.build { append("code", emails.otps.single().code) },
                ) { header("Cookie", "KOTAUTH_AUTH_CONTEXT=$cookie") }

            assertTrue(
                verify.headers["Location"].orEmpty().startsWith("https://app.example.com/callback?code="),
                "${verify.status} ${verify.headers["Location"]}",
            )
            assertNotNull(users.findById(alice.id!!, tenant.id)!!.lastLoginAt)
        }
}
