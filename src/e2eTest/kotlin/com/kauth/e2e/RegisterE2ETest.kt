package com.kauth.e2e

import com.kauth.adapter.web.auth.authRoutes
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordPolicyPort
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.options.WaitUntilState
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Signing up on the hosted register page in a real browser, inside an application's OAuth flow:
 * each name format, an email-only workspace with no username field, and signing back in.
 */
class RegisterE2ETest {
    companion object {
        private lateinit var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
        private lateinit var playwright: Playwright
        private lateinit var browser: Browser
        private var port = 0
        private val baseUrl get() = "http://localhost:$port"

        private val tenants = FakeTenantRepository()
        private val users = FakeUserRepository()
        private val apps = FakeApplicationRepository()
        private val authCodes = FakeAuthorizationCodeRepository()
        private val sessions = FakeSessionRepository()
        private val hasher = FakePasswordHasher()
        private val auditLog = FakeAuditLogPort()
        private val tokenPort = FakeTokenPort()
        private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)

        private val tenant =
            Tenant(
                id = TenantId(1),
                slug = "acme",
                displayName = "Acme",
                issuerUrl = null,
                theme = TenantTheme.LIGHT,
                registrationEnabled = true,
                securityConfig = SecurityConfig(loginIdentifierMode = LoginIdentifierMode.EMAIL),
            )

        private val spa =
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
            )

        private const val CALLBACK = "https://app.example.com/callback"
        private const val AUTHORIZE_PATH =
            "/t/acme/authorize?response_type=code&client_id=spa-app" +
                "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback&scope=openid" +
                "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256"

        @JvmStatic
        @BeforeAll
        fun start() {
            port = ServerSocket(0).use { it.localPort }
            server =
                embeddedServer(Netty, port = port) {
                    install(ContentNegotiation) { json() }
                    routing {
                        staticResources("/static", "static")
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
                            loginRateLimiter = limiter,
                            registerRateLimiter = limiter,
                            tokenRateLimiter = limiter,
                            credentialFlowService =
                                CredentialFlowService(
                                    userRepository = users,
                                    tenantRepository = tenants,
                                    sessionRepository = sessions,
                                    passwordHasher = hasher,
                                    auditLog = auditLog,
                                    evTokenRepo = FakeEmailVerificationTokenRepository(),
                                    prTokenRepo = FakePasswordResetTokenRepository(),
                                    emailPort = FakeEmailPort(),
                                    passwordPolicy = FakePasswordPolicyPort(),
                                    emailScope = CoroutineScope(Dispatchers.Unconfined),
                                ),
                            encryptionService = EncryptionService("e2e-test-secret-key-32-chars-minimum"),
                            translationPort = EnglishOnlyTranslation(),
                        )
                    }
                }
            server.start(wait = false)

            playwright = Playwright.create()
            val headless = System.getProperty("playwright.headless", "true").toBoolean()
            browser = playwright.chromium().launch(BrowserType.LaunchOptions().setHeadless(headless))
        }

        @JvmStatic
        @AfterAll
        fun stop() {
            browser.close()
            playwright.close()
            server.stop(500, 1000)
        }
    }

    private val callbacks = java.util.concurrent.CopyOnWriteArrayList<String>()
    private lateinit var context: BrowserContext
    private lateinit var page: Page

    @BeforeEach
    fun open() {
        tenants.clear()
        users.clear()
        apps.clear()
        sessions.clear()
        authCodes.clear()
        apps.add(spa)
        newBrowser()
    }

    private fun newBrowser() {
        if (::context.isInitialized) context.close()
        context = browser.newContext()
        page = context.newPage()
        // The application isn't running; the browser asking for its callback is what counts.
        callbacks.clear()
        page.onRequest { request -> if (request.url().startsWith(CALLBACK)) callbacks += request.url() }
    }

    @AfterEach
    fun close() {
        context.close()
    }

    private fun openRegister(names: NameFormat) {
        tenants.add(tenant.copy(nameFormat = names))
        page.navigate("$baseUrl$AUTHORIZE_PATH&prompt=create", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
        page.waitForSelector("button:has-text('Create Account')")
        assertEquals(0, page.locator("#username").count(), "an email workspace asks for no username")
        assertEquals(1, page.locator("input[type=password]").count(), "the password is asked for once")
    }

    private fun submit(
        email: String,
        password: String = "Str0ng-Passw0rd!",
    ) {
        page.fill("#email", email)
        page.fill("#password", password)
        page.click("button:has-text('Create Account')")
    }

    private fun assertBackAtTheApplication() {
        page.waitForCondition({ callbacks.isNotEmpty() }, Page.WaitForConditionOptions().setTimeout(5000.0))
        assertTrue(callbacks.last().contains("code="), "Expected an authorization code in ${callbacks.last()}")
    }

    @Test
    fun `a full-name workspace signs someone up and back in to the application`() {
        openRegister(NameFormat.FULL_NAME)
        page.fill("#fullName", "Ada Lovelace")
        submit("ada@example.com")
        assertBackAtTheApplication()

        val user = assertNotNull(users.findByEmail(TenantId(1), "ada@example.com"))
        assertEquals("Ada Lovelace", user.fullName)
        assertTrue(Regex("user\\.[a-z2-9]{12}").matches(user.username), user.username)

        newBrowser()
        page.navigate("$baseUrl$AUTHORIZE_PATH", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
        page.fill("#username", "ada@example.com")
        page.fill("#password", "Str0ng-Passw0rd!")
        page.click("button:has-text('Sign In')")
        assertBackAtTheApplication()
    }

    @Test
    fun `a first-and-last-name workspace stores both parts`() {
        openRegister(NameFormat.GIVEN_FAMILY)
        assertEquals(0, page.locator("#fullName").count())
        page.fill("#givenName", "Grace")
        page.fill("#familyName", "Hopper")
        submit("grace@example.com")
        assertBackAtTheApplication()

        val user = assertNotNull(users.findByEmail(TenantId(1), "grace@example.com"))
        assertEquals("Grace Hopper", user.fullName)
        assertEquals("Grace", user.givenName)
        assertEquals("Hopper", user.familyName)
    }

    @Test
    fun `the password toggle shows what was typed`() {
        openRegister(NameFormat.FULL_NAME)
        page.fill("#password", "Str0ng-Passw0rd!")
        page.click("[data-toggle-password=password]")
        assertEquals("text", page.getAttribute("#password", "type"))
    }
}
