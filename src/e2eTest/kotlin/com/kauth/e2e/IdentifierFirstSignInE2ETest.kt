package com.kauth.e2e

import com.kauth.adapter.web.auth.authRoutes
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
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailOtpChallengeRepository
import com.kauth.fakes.FakeEmailOtpLockoutRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordPolicyPort
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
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
import kotlin.test.assertTrue

/**
 * Identifier-first sign-in in a real browser, inside an application's OAuth flow: the identifier
 * alone, then the password or an email code sent to the account it names.
 */
class IdentifierFirstSignInE2ETest {
    companion object {
        private lateinit var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
        private lateinit var playwright: Playwright
        private lateinit var browser: Browser
        private var port = 0
        private val baseUrl get() = "http://localhost:$port"

        private val tenants = FakeTenantRepository()
        private val users = FakeUserRepository()
        private val apps = FakeApplicationRepository()
        private val challenges = FakeEmailOtpChallengeRepository()
        private val authCodes = FakeAuthorizationCodeRepository()
        private val sessions = FakeSessionRepository()
        private val hasher = FakePasswordHasher()
        private val auditLog = FakeAuditLogPort()
        private val emails = FakeEmailPort()
        private val tokenPort = FakeTokenPort()
        private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)

        private val tenant =
            Tenant(
                id = TenantId(1),
                slug = "acme",
                displayName = "Acme",
                issuerUrl = null,
                theme = TenantTheme.LIGHT,
                smtpEnabled = true,
                smtpHost = "smtp.example.com",
                smtpFromAddress = "noreply@acme.com",
                securityConfig =
                    SecurityConfig(
                        signInFlow = SignInFlow.IDENTIFIER_FIRST,
                        loginIdentifierMode = LoginIdentifierMode.EITHER,
                        emailOtpLoginEnabled = true,
                    ),
            )

        private val alice =
            User(
                id = UserId(10),
                tenantId = TenantId(1),
                username = "alice",
                email = "alice@acme.com",
                fullName = "Alice",
                passwordHash = hasher.hash("correct-horse"),
                emailVerified = true,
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
            val scope = CoroutineScope(Dispatchers.Unconfined)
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
                                    emailPort = emails,
                                    passwordPolicy = FakePasswordPolicyPort(),
                                    emailScope = scope,
                                ),
                            encryptionService = EncryptionService("e2e-test-secret-key-32-chars-minimum"),
                            translationPort = EnglishOnlyTranslation(),
                            emailOtpService =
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
                                    emailScope = scope,
                                ),
                            otpIpRateLimiter = limiter,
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
        challenges.clear()
        sessions.clear()
        authCodes.clear()
        emails.clear()
        tenants.add(tenant)
        users.add(alice)
        apps.add(spa)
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

    /** Opens the application's sign-in and gives [identifier] at the first step. */
    private fun firstStep(identifier: String) {
        page.navigate("$baseUrl$AUTHORIZE_PATH", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
        assertEquals(0, page.locator("#password").count(), "the first step asks for the identifier alone")
        page.fill("#username", identifier)
        page.click("button:has-text('Continue')")
        page.waitForSelector(".identity-chip")
    }

    private fun assertBackAtTheApplication() {
        page.waitForCondition({ callbacks.isNotEmpty() }, Page.WaitForConditionOptions().setTimeout(5000.0))
        assertTrue(callbacks.single().contains("code="), "Expected an authorization code in ${callbacks.single()}")
        assertEquals(1, authCodes.all().size)
    }

    @Test
    fun `a password sign-in goes through both steps back to the application`() {
        firstStep("alice")

        page.fill("#password", "correct-horse")
        page.click("button:has-text('Sign In')")

        assertBackAtTheApplication()
    }

    @Test
    fun `an email code sign-in goes through both steps back to the application`() {
        firstStep("alice")

        page.click("button:has-text('Email me a sign-in code instead')")
        page.waitForURL("**/email-otp/verify")
        page.waitForSelector(".code-field--cells")
        assertEquals("alice@acme.com", emails.otps.single().to)

        page.locator("#code").pressSequentially(emails.otps.single().code)

        assertBackAtTheApplication()
    }
}
