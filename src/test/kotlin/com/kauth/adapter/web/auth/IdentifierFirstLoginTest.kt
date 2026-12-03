package com.kauth.adapter.web.auth

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.SignInFlow
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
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
import com.kauth.fakes.FakeEmailOtpLockoutRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The identifier-first sign-in: the identifier on its own, then the password with the identifier
 * as a chip. Every identifier reaches the second step and fails the same way, and the identifier
 * travels in the signed auth-context cookie, never in a URL.
 */
class IdentifierFirstLoginTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val sessions = FakeSessionRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val tokenPort = FakeTokenPort()
    private val encryptionService = EncryptionService("test-secret-key-32-chars-minimum-len")

    private val identifierFirst =
        SecurityConfig(signInFlow = SignInFlow.IDENTIFIER_FIRST, loginIdentifierMode = LoginIdentifierMode.EITHER)

    private fun acme(security: SecurityConfig = identifierFirst) =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            securityConfig = security,
        )

    private val alice =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@acme.com",
            fullName = "Alice",
            passwordHash = hasher.hash("correct-horse"),
            enabled = true,
            emailVerified = true,
        )

    @BeforeTest
    fun reset() {
        tenants.clear()
        users.clear()
        apps.clear()
        authCodes.clear()
        sessions.clear()
        auditLog.clear()
        tokenPort.reset()
        challenges.clear()
        emails.clear()
        tenants.add(acme())
        users.add(alice)
        apps.add(
            Application(
                id = ApplicationId(1),
                tenantId = TenantId(1),
                clientId = "spa-app",
                name = "SPA",
                description = null,
                accessType = AccessType.PUBLIC,
                enabled = true,
                redirectUris = listOf("https://app.example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
            ),
        )
    }

    private val challenges = FakeEmailOtpChallengeRepository()
    private val emails = FakeEmailPort()

    private fun emailCodes() =
        EmailOtpService(
            tenantRepository = tenants,
            userRepository = users,
            challengeRepository = challenges,
            lockoutRepository = FakeEmailOtpLockoutRepository(),
            applicationRepository = apps,
            authorizationCodeRepository = authCodes,
            emailPort = emails,
            auditLog = auditLog,
            resourceServerRepository = FakeResourceServerRepository(),
            roleRepository = FakeRoleRepository(),
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    private fun ApplicationTestBuilder.setUp(loginLimiter: InMemoryRateLimiter = generous()) {
        application {
            install(ContentNegotiation) { json() }
            routing {
                authRoutes(
                    authService =
                        AuthService(
                            userRepository = users,
                            tenantRepository = tenants,
                            passwordHasher = hasher,
                            auditLog = auditLog,
                            identifierResolver = UserIdentifierResolver(users),
                            collisionCheck = IdentifierCollisionCheck(users),
                        ),
                    oauthService =
                        OAuthService(
                            tenantRepository = tenants,
                            userRepository = users,
                            applicationRepository = apps,
                            sessionRepository = sessions,
                            authCodeRepository = authCodes,
                            tokenPort = tokenPort,
                            passwordHasher = hasher,
                            auditLog = auditLog,
                        ),
                    tenantRepository = tenants,
                    credentialFlowService = mockk<CredentialFlowService>(relaxed = true),
                    loginRateLimiter = loginLimiter,
                    registerRateLimiter = generous(),
                    tokenRateLimiter = generous(),
                    encryptionService = encryptionService,
                    translationPort = EnglishOnlyTranslation(),
                    mfaService = MfaService(FakeMfaRepository(), users, tenants, hasher, auditLog),
                    emailOtpService = emailCodes(),
                    otpIpRateLimiter = generous(),
                )
            }
        }
    }

    private fun generous() = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)

    private class Browser(
        val client: HttpClient,
    ) {
        val cookies = mutableMapOf<String, String>()

        private fun header() = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

        private fun remember(response: HttpResponse) {
            response.headers.getAll("Set-Cookie").orEmpty().forEach { raw ->
                val (name, value) = raw.substringBefore(";").split("=", limit = 2)
                if (value.isEmpty() || raw.contains("Max-Age=0")) cookies.remove(name) else cookies[name] = value
            }
        }

        suspend fun get(path: String): HttpResponse = client.get(path) { header("Cookie", header()) }.also(::remember)

        suspend fun post(
            path: String,
            form: Map<String, String> = emptyMap(),
        ): HttpResponse =
            client
                .submitForm(path, Parameters.build { form.forEach { (k, v) -> append(k, v) } }) {
                    header("Cookie", header())
                }.also(::remember)
    }

    private suspend fun ApplicationTestBuilder.startFlow(): Browser =
        Browser(createClient { followRedirects = false }).also {
            assertEquals(HttpStatusCode.OK, it.get(AUTHORIZE_URL).status)
        }

    private suspend fun Browser.giveIdentifier(identifier: String): HttpResponse =
        post("/t/acme/authorize/identifier", mapOf("identifier" to identifier))

    @Test
    fun `a workspace without the setting keeps the single sign-in page`() =
        testApplication {
            tenants.update(acme(SecurityConfig()))
            setUp()
            val body = Browser(createClient { followRedirects = false }).get(AUTHORIZE_URL).bodyAsText()

            assertContains(body, """name="password"""")
            assertFalse(body.contains("/authorize/identifier"))
        }

    @Test
    fun `the first step asks only for the identifier`() =
        testApplication {
            setUp()
            val body = Browser(createClient { followRedirects = false }).get(AUTHORIZE_URL).bodyAsText()

            assertContains(body, """action="/t/acme/authorize/identifier"""")
            assertContains(body, """name="identifier"""")
            assertFalse(body.contains("""name="password""""), "no password field on the first step")
            assertContains(body, "/t/acme/register")
        }

    @Test
    fun `the identifier is kept in the auth context and never put in a URL`() =
        testApplication {
            setUp()
            val browser = startFlow()
            val response = browser.giveIdentifier("alice")

            assertEquals(HttpStatusCode.Found, response.status)
            val location = assertNotNull(response.headers["Location"])
            assertEquals("/t/acme/authorize", location)
            assertFalse(browser.cookies.values.any { it.contains("alice") }, "the cookie keeps it encoded and signed")

            val step2 = browser.get(location).bodyAsText()
            assertContains(step2, """<span class="identity-chip__value">alice</span>""")
            assertContains(step2, """href="/t/acme/authorize/change-identifier"""")
            assertContains(step2, """name="password"""")
            assertContains(step2, "/t/acme/forgot-password")
            assertFalse(step2.contains("/authorize/identifier"), "the first step's form is gone")
        }

    @Test
    fun `an identifier with no account reaches the same second step`() =
        testApplication {
            setUp()
            val known = startFlow()
            known.giveIdentifier("alice")
            val unknown = startFlow()
            val response = unknown.giveIdentifier("nobody-here")

            assertEquals(HttpStatusCode.Found, response.status)
            val knownPage = known.get("/t/acme/authorize").bodyAsText()
            val unknownPage = unknown.get("/t/acme/authorize").bodyAsText()
            assertEquals(knownPage.replace("alice", "X"), unknownPage.replace("nobody-here", "X"))
        }

    @Test
    fun `the password step signs in the identifier from the first step, not the form's`() =
        testApplication {
            setUp()
            val browser = startFlow()
            browser.giveIdentifier("alice")
            val response =
                browser.post("/t/acme/authorize", mapOf("username" to "mallory", "password" to "correct-horse"))

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(response.headers["Location"]!!.startsWith("https://app.example.com/callback?code="))
            assertEquals(alice.id, authCodes.all().single().userId)
        }

    @Test
    fun `a wrong password fails the same way for an account and for no account`() =
        testApplication {
            setUp()
            val known = startFlow()
            known.giveIdentifier("alice")
            val unknown = startFlow()
            unknown.giveIdentifier("nobody-here")

            val a = known.post("/t/acme/authorize", mapOf("password" to "wrong"))
            val b = unknown.post("/t/acme/authorize", mapOf("password" to "wrong"))

            assertEquals(HttpStatusCode.Unauthorized, a.status)
            assertEquals(HttpStatusCode.Unauthorized, b.status)
            val aBody = a.bodyAsText()
            assertContains(aBody, "Invalid sign-in details.")
            assertContains(aBody, "identity-chip", message = "the failed attempt stays on the second step")
            assertEquals(aBody.replace("alice", "X"), b.bodyAsText().replace("nobody-here", "X"))
        }

    @Test
    fun `change goes back to the first step`() =
        testApplication {
            setUp()
            val browser = startFlow()
            browser.giveIdentifier("alice")
            val change = browser.get("/t/acme/authorize/change-identifier")

            assertEquals("/t/acme/authorize", change.headers["Location"])
            val body = browser.get("/t/acme/authorize").bodyAsText()
            assertContains(body, """name="identifier"""")
            assertFalse(body.contains("identity-chip"))
        }

    @Test
    fun `an identifier holding the cookie's separator survives the round trip`() =
        testApplication {
            setUp()
            val browser = startFlow()
            browser.giveIdentifier("a|b@acme.com")

            assertContains(browser.get("/t/acme/authorize").bodyAsText(), "a|b@acme.com")
        }

    @Test
    fun `a blank identifier stays on the first step`() =
        testApplication {
            setUp()
            val response = startFlow().giveIdentifier("   ")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), "Fill in this field to continue.")
        }

    @Test
    fun `a refused first step forgets the identifier given before`() =
        testApplication {
            setUp()
            val browser = startFlow()
            browser.giveIdentifier("alice")

            assertEquals(HttpStatusCode.UnprocessableEntity, browser.giveIdentifier("   ").status)

            val page = browser.get("/t/acme/authorize").bodyAsText()
            assertContains(page, """action="/t/acme/authorize/identifier"""", message = "back on the first step")
            assertFalse(page.contains("alice"))
        }

    @Test
    fun `the sign-in flow cookie is kept off other sites' form posts`() =
        testApplication {
            setUp()
            val response = Browser(createClient { followRedirects = false }).get(AUTHORIZE_URL)
            val cookie =
                response.headers
                    .getAll(
                        "Set-Cookie",
                    ).orEmpty()
                    .single { it.startsWith("KOTAUTH_AUTH_CONTEXT=") }

            assertTrue(cookie.contains("SameSite=Lax", ignoreCase = true))
        }

    @Test
    fun `the first step is rate limited on its own bucket`() =
        testApplication {
            setUp(loginLimiter = InMemoryRateLimiter(maxRequests = 1, windowSeconds = 60))
            val browser = startFlow()
            assertEquals(HttpStatusCode.Found, browser.giveIdentifier("alice").status)

            val second = browser.giveIdentifier("alice")
            assertEquals(HttpStatusCode.TooManyRequests, second.status)
            assertEquals("60", second.headers["Retry-After"])
            // The password step's bucket is untouched by the first step: it answers, not 429. (The
            // refused first step dropped the identifier, so there is no one to sign in.)
            val signIn = browser.post("/t/acme/authorize", mapOf("password" to "correct-horse"))
            assertEquals(HttpStatusCode.Unauthorized, signIn.status)
        }

    @Test
    fun `without a flow the first step sends the browser back to start one`() =
        testApplication {
            setUp()
            val response =
                createClient { followRedirects = false }
                    .submitForm("/t/acme/authorize/identifier", Parameters.build { append("identifier", "alice") })

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/t/acme/authorize?error=session_expired", response.headers["Location"])
        }

    @Test
    fun `a passwordless workspace offers the email link and code it allows on the second step`() =
        testApplication {
            tenants.update(
                acme(
                    identifierFirst.copy(
                        passwordLoginEnabled = false,
                        magicLinkEnabled = true,
                        emailOtpLoginEnabled = true,
                    ),
                ),
            )
            setUp()
            val browser = startFlow()
            val step1 = browser.get("/t/acme/authorize").bodyAsText()
            assertContains(step1, """type="text" name="identifier"""", message = "the workspace's identifier")

            browser.giveIdentifier("alice@acme.com")
            val step2 = browser.get("/t/acme/authorize").bodyAsText()

            assertContains(step2, """action="/t/acme/magic-link/send"""")
            assertContains(step2, """action="/t/acme/email-otp/send"""")
            assertContains(step2, """<input type="hidden" name="identifier" value="alice@acme.com">""")
            assertFalse(step2.contains("""name="password""""))
        }

    @Test
    fun `a username given at the first step gets its email code and signs in`() =
        testApplication {
            tenants.update(acme(identifierFirst.copy(passwordLoginEnabled = false, emailOtpLoginEnabled = true)))
            setUp()
            val browser = startFlow()
            browser.giveIdentifier("alice")
            val step2 = browser.get("/t/acme/authorize").bodyAsText()
            assertContains(step2, """<input type="hidden" name="identifier" value="alice">""")

            // Step 2 posted the username as an address before, which matched nobody and sent nothing.
            val send = browser.post("/t/acme/email-otp/send", mapOf("identifier" to "alice"))
            assertEquals("/t/acme/email-otp/verify", send.headers["Location"])
            assertEquals("alice@acme.com", emails.otps.single().to)
            val page = browser.get("/t/acme/email-otp/verify").bodyAsText()
            assertFalse(page.contains("alice@acme.com"), "the account's address is never shown")

            val verify = browser.post("/t/acme/email-otp/verify", mapOf("code" to emails.otps.single().code))
            assertEquals(HttpStatusCode.Found, verify.status)
            assertTrue(
                verify.headers["Location"]!!.startsWith("https://app.example.com/callback?code="),
                "got ${verify.headers["Location"]}",
            )
        }

    @Test
    fun `the password step offers an email code to the identifier, without asking for an address`() =
        testApplication {
            tenants.update(acme(identifierFirst.copy(emailOtpLoginEnabled = true, magicLinkEnabled = true)))
            setUp()
            val browser = startFlow()
            browser.giveIdentifier("alice")
            val step2 = browser.get("/t/acme/authorize").bodyAsText()

            assertContains(step2, """name="password"""")
            val instead = step2.substringAfter("""class="auth-methods"""").substringBefore("</form>")
            assertContains(instead, """action="/t/acme/email-otp/send"""")
            assertContains(instead, """<input type="hidden" name="identifier" value="alice">""")
            assertContains(instead, "Email me a sign-in code instead")
            assertFalse(step2.contains("""href="/t/acme/email-otp""""), "no detour to the address page")

            val send = browser.post("/t/acme/email-otp/send", mapOf("identifier" to "alice"))
            assertEquals("/t/acme/email-otp/verify", send.headers["Location"])
            assertEquals("alice@acme.com", emails.otps.single().to)
        }

    @Test
    fun `with only links on, the password step offers a link to the identifier instead`() =
        testApplication {
            tenants.update(acme(identifierFirst.copy(magicLinkEnabled = true)))
            setUp()
            val browser = startFlow()
            browser.giveIdentifier("alice")
            val step2 = browser.get("/t/acme/authorize").bodyAsText()

            val instead = step2.substringAfter("""class="auth-methods"""").substringBefore("</form>")
            assertContains(instead, """action="/t/acme/magic-link/send"""")
            assertContains(instead, """name="identifier" value="alice"""")
            assertContains(instead, "Email me a sign-in link instead")
        }

    @Test
    fun `a passkey-only workspace keeps the single page`() =
        testApplication {
            tenants.update(acme(identifierFirst.copy(passwordLoginEnabled = false)))
            setUp()
            val body = Browser(createClient { followRedirects = false }).get(AUTHORIZE_URL).bodyAsText()

            assertFalse(body.contains("/authorize/identifier"))
        }

    private companion object {
        const val AUTHORIZE_URL =
            "/t/acme/authorize?response_type=code&client_id=spa-app" +
                "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback&scope=openid" +
                "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256"
    }
}
