package com.kauth.adapter.web.auth

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.EmailConfirmationService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A workspace that requires a confirmed email holds every sign-in until the link is opened, and
 * a sign-up with a taken email or username looks exactly like a new one.
 */
class EmailConfirmationRoutesTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val sessions = FakeSessionRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val email = FakeEmailPort()
    private val encryptionService = EncryptionService("test-secret-key-32-chars-minimum-len")
    private val inline = CoroutineScope(Dispatchers.Unconfined)

    private fun acme(required: Boolean = true) =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT.copy(showSignInApp = true),
            emailVerificationRequired = required,
            smtpEnabled = true,
            smtpHost = "smtp.example.com",
            smtpPort = 587,
            smtpUsername = "noreply@acme.com",
            smtpPassword = "secret",
            smtpFromAddress = "noreply@acme.com",
            smtpFromName = "Acme",
        )

    private fun alice(verified: Boolean) =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@acme.com",
            fullName = "Alice",
            passwordHash = hasher.hash("correct-horse"),
            enabled = true,
            emailVerified = verified,
        )

    @BeforeTest
    fun reset() {
        tenants.clear()
        users.clear()
        apps.clear()
        authCodes.clear()
        sessions.clear()
        auditLog.clear()
        email.clear()
        tenants.add(acme())
        users.add(alice(verified = false))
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

    private fun generous() = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)

    private fun ApplicationTestBuilder.setUp(noticeMax: Int = 3) {
        val credentialFlow =
            CredentialFlowService(
                userRepository = users,
                tenantRepository = tenants,
                sessionRepository = sessions,
                passwordHasher = hasher,
                auditLog = auditLog,
                evTokenRepo = FakeEmailVerificationTokenRepository(),
                prTokenRepo = FakePasswordResetTokenRepository(),
                emailPort = email,
                emailScope = inline,
            )
        val confirmation =
            EmailConfirmationService(
                userRepository = users,
                credentialFlowService = credentialFlow,
                emailPort = email,
                auditLog = auditLog,
                linkLimiter = generous(),
                noticeLimiter = InMemoryRateLimiter(maxRequests = noticeMax, windowSeconds = 3600),
                baseUrl = "http://localhost",
                emailScope = inline,
            )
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
                            credentialFlowService = credentialFlow,
                        ),
                    oauthService =
                        OAuthService(
                            tenantRepository = tenants,
                            userRepository = users,
                            applicationRepository = apps,
                            sessionRepository = sessions,
                            authCodeRepository = authCodes,
                            tokenPort = FakeTokenPort(),
                            passwordHasher = hasher,
                            auditLog = auditLog,
                        ),
                    tenantRepository = tenants,
                    credentialFlowService = credentialFlow,
                    loginRateLimiter = generous(),
                    registerRateLimiter = generous(),
                    tokenRateLimiter = generous(),
                    encryptionService = encryptionService,
                    translationPort = EnglishOnlyTranslation(),
                    mfaService = MfaService(FakeMfaRepository(), users, tenants, hasher, auditLog),
                    baseUrl = "http://localhost",
                    emailConfirmationService = confirmation,
                )
            }
        }
    }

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

    private suspend fun Browser.signIn(): HttpResponse =
        post("/t/acme/authorize", mapOf("username" to "alice", "password" to "correct-horse"))

    private suspend fun Browser.register(
        username: String,
        address: String,
    ): HttpResponse {
        val form = get("/t/acme/register").bodyAsText()
        val csrf =
            Regex("""name="csrf" value="([^"]+)"""")
                .find(form)
                ?.groupValues
                ?.get(1)
                .orEmpty()
        return post(
            "/t/acme/register",
            mapOf(
                "username" to username,
                "email" to address,
                "fullName" to "New Person",
                "password" to "Str0ng-Passw0rd!",
                "confirmPassword" to "Str0ng-Passw0rd!",
                "csrf" to csrf,
            ),
        )
    }

    private fun lastLinkPath(): String {
        val url = email.sent.last { it.type == "verification" }.url
        return url.removePrefix("http://localhost")
    }

    @Test
    fun `an unconfirmed password sign-in gets no code and lands on the check-email page`() =
        testApplication {
            setUp()
            val browser = startFlow()
            val response = browser.signIn()

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/t/acme/verify-email/pending", response.headers["Location"])
            assertTrue(authCodes.all().isEmpty(), "no authorization code")
            assertTrue(sessions.all().isEmpty(), "no session")
            assertEquals("alice@acme.com", email.sent.single { it.type == "verification" }.to)

            val page = browser.get("/t/acme/verify-email/pending")
            assertEquals(HttpStatusCode.OK, page.status)
            val body = page.bodyAsText()
            assertContains(body, "alice@acme.com")
            assertContains(body, """action="/t/acme/verify-email/resend"""")
            assertContains(body, "/t/acme/verify-email/change")
        }

    @Test
    fun `a confirmed user signs in as before`() =
        testApplication {
            users.update(alice(verified = true))
            setUp()
            val response = startFlow().signIn()

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(assertNotNull(response.headers["Location"]).startsWith("https://app.example.com/callback?code="))
        }

    @Test
    fun `a workspace that does not require confirmation signs unconfirmed users in`() =
        testApplication {
            tenants.update(acme(required = false))
            setUp()
            val response = startFlow().signIn()

            assertTrue(assertNotNull(response.headers["Location"]).startsWith("https://app.example.com/callback?code="))
        }

    @Test
    fun `opening the link in the same browser finishes the application's sign-in`() =
        testApplication {
            setUp()
            val browser = startFlow()
            browser.signIn()

            val response = browser.get(lastLinkPath())

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(assertNotNull(response.headers["Location"]).startsWith("https://app.example.com/callback?code="))
            assertEquals(1, authCodes.all().size)
            assertTrue(users.findById(UserId(10), TenantId(1))!!.emailVerified)
            assertNull(browser.cookies[CONFIRM_PENDING_COOKIE], "the hold is cleared")
        }

    @Test
    fun `the held sign-in is not finished for an account disabled meanwhile`() =
        testApplication {
            setUp()
            val browser = startFlow()
            browser.signIn()
            users.update(users.findById(UserId(10), TenantId(1))!!.copy(enabled = false))

            val response = browser.get(lastLinkPath())

            assertEquals(HttpStatusCode.OK, response.status, "confirmed, but not signed in")
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `the held sign-in is not finished once the password changed after it`() =
        testApplication {
            setUp()
            val browser = startFlow()
            browser.signIn()
            users.update(
                users.findById(UserId(10), TenantId(1))!!.copy(lastPasswordChangeAt = Instant.now().plusSeconds(5)),
            )

            val response = browser.get(lastLinkPath())

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `the hold cookie is not sent on another site's form post, and leaving it takes a POST`() =
        testApplication {
            setUp()
            val held = startFlow().signIn()
            val cookie =
                held.headers
                    .getAll(
                        "Set-Cookie",
                    ).orEmpty()
                    .single { it.startsWith("$CONFIRM_PENDING_COOKIE=") }

            assertTrue(cookie.contains("SameSite=Lax", ignoreCase = true))
            assertNotEquals(
                HttpStatusCode.Found,
                Browser(createClient { followRedirects = false }).get("/t/acme/verify-email/change").status,
            )
        }

    @Test
    fun `opening the link in another browser confirms and offers to sign in`() =
        testApplication {
            setUp()
            startFlow().signIn()

            val other = Browser(createClient { followRedirects = false })
            val response = other.get(lastLinkPath())

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertContains(body, "Email confirmed")
            assertContains(body, "/t/acme/authorize")
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `a dead link says so`() =
        testApplication {
            setUp()
            val response = Browser(createClient { followRedirects = false }).get("/t/acme/verify-email?token=nope")

            assertEquals(HttpStatusCode.BadRequest, response.status)
        }

    @Test
    fun `an SSO session is not reused for an unconfirmed user`() =
        testApplication {
            users.update(alice(verified = true))
            setUp()
            val browser = startFlow()
            browser.signIn()
            users.update(alice(verified = false))

            val response = browser.get(AUTHORIZE_URL)

            assertEquals("/t/acme/verify-email/pending", response.headers["Location"], "held, not a code")
            assertEquals(1, authCodes.all().size, "only the first sign-in issued a code")
        }

    @Test
    fun `sign-up in a workspace that requires confirmation shows the check-email page`() =
        testApplication {
            setUp()
            val browser = startFlow()
            val response = browser.register("newbie", "newbie@example.com")

            assertEquals("/t/acme/verify-email/pending", response.headers["Location"])
            assertTrue(authCodes.all().isEmpty())
            assertNotNull(users.findByEmail(TenantId(1), "newbie@example.com"))
            assertEquals("newbie@example.com", email.sent.single { it.type == "verification" }.to)

            val confirmed = browser.get(lastLinkPath())
            assertTrue(
                assertNotNull(confirmed.headers["Location"]).startsWith("https://app.example.com/callback?code="),
            )
        }

    @Test
    fun `sign-up with a taken email looks like a new one, creates nothing and tells the owner`() =
        testApplication {
            setUp()
            val before = users.all().size
            val fresh = startFlow().register("newbie", "newbie@example.com")
            val taken = startFlow().register("someone", "Alice@acme.com")

            assertEquals(fresh.status, taken.status)
            assertEquals(fresh.headers["Location"], taken.headers["Location"])
            assertEquals(before + 1, users.all().size, "only the new sign-up created an account")
            val notice = email.sent.single { it.type == "signup_existing" }
            assertEquals("alice@acme.com", notice.to)
            assertEquals("http://localhost/t/acme/account/login", notice.url)
        }

    @Test
    fun `the held sign-up cookie is the same size for a taken email as for a new one`() =
        testApplication {
            setUp()
            // Same-length addresses: the address itself is in the cookie, and the visitor typed it.
            val fresh = startFlow().register("zelda", "zelda@acme.com")
            val taken = startFlow().register("someone", "alice@acme.com")

            fun pendingCookie(response: HttpResponse) =
                response.headers
                    .getAll("Set-Cookie")
                    .orEmpty()
                    .single { it.startsWith("$CONFIRM_PENDING_COOKIE=") }
                    .substringBefore(";")

            assertEquals(pendingCookie(fresh).length, pendingCookie(taken).length)
        }

    @Test
    fun `without required confirmation a taken email is told plainly and nobody is emailed`() =
        testApplication {
            tenants.update(acme(required = false))
            setUp()
            val response = startFlow().register("someone", "alice@acme.com")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(response.bodyAsText().contains("An account with that email already exists."))
            assertTrue(email.sent.none { it.type == "signup_existing" })
        }

    @Test
    fun `without email delivery a taken email is told plainly, since no link could arrive`() =
        testApplication {
            tenants.update(acme().copy(smtpEnabled = false))
            setUp()
            val response = startFlow().register("someone", "alice@acme.com")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(response.bodyAsText().contains("An account with that email already exists."))
        }

    @Test
    fun `sign-up with a taken username tells the typed address to choose another`() =
        testApplication {
            setUp()
            val browser = startFlow()
            val response = browser.register("alice", "newcomer@example.com")

            assertEquals("/t/acme/verify-email/pending", response.headers["Location"])
            assertNull(users.findByEmail(TenantId(1), "newcomer@example.com"))
            assertEquals("newcomer@example.com", email.sent.single { it.type == "signup_username_taken" }.to)
            assertContains(browser.get("/t/acme/verify-email/pending").bodyAsText(), "newcomer@example.com")
        }

    @Test
    fun `the owner notice is rate limited, resends included`() =
        testApplication {
            setUp(noticeMax = 2)
            val browser = startFlow()
            browser.register("someone", "alice@acme.com")
            repeat(4) { browser.post("/t/acme/verify-email/resend") }

            assertEquals(2, email.sent.count { it.type == "signup_existing" })
        }

    @Test
    fun `resend sends the link again and says so`() =
        testApplication {
            setUp()
            val browser = startFlow()
            browser.signIn()
            val response = browser.post("/t/acme/verify-email/resend")

            assertEquals("/t/acme/verify-email/pending?resent=true", response.headers["Location"])
            assertEquals(2, email.sent.count { it.type == "verification" })
        }

    @Test
    fun `use another email goes back to where the person came from, keeping the flow`() =
        testApplication {
            setUp()
            val signingIn = startFlow()
            signingIn.signIn()
            val fromSignIn = signingIn.post("/t/acme/verify-email/change")
            assertEquals("/t/acme/authorize", fromSignIn.headers["Location"])
            assertNull(signingIn.cookies[CONFIRM_PENDING_COOKIE])
            assertContains(signingIn.get("/t/acme/authorize").bodyAsText(), "SPA")

            val signingUp = startFlow()
            signingUp.register("newbie", "newbie@example.com")
            assertEquals("/t/acme/register", signingUp.post("/t/acme/verify-email/change").headers["Location"])
        }

    @Test
    fun `the check-email page without a hold goes to sign-in`() =
        testApplication {
            setUp()
            val response = Browser(createClient { followRedirects = false }).get("/t/acme/verify-email/pending")

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/t/acme/authorize", response.headers["Location"])
            assertFalse(email.sent.any())
        }

    private companion object {
        const val AUTHORIZE_URL =
            "/t/acme/authorize?response_type=code&client_id=spa-app" +
                "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback&scope=openid" +
                "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256"
    }
}
