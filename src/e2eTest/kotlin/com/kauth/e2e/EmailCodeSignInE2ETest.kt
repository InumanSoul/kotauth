package com.kauth.e2e

import com.kauth.adapter.web.auth.authRoutes
import com.kauth.domain.model.SecurityConfig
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
import com.microsoft.playwright.options.WaitForSelectorState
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
 * The hosted email sign-in pages in a real browser, with the shipped auth.js: the code page's
 * six cells, auto-submit and paste, and the "link instead" submit on the email page.
 */
class EmailCodeSignInE2ETest {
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
                securityConfig = SecurityConfig(emailOtpLoginEnabled = true, magicLinkEnabled = true),
            )

        private val alice =
            User(
                id = UserId(10),
                tenantId = TenantId(1),
                username = "alice",
                email = "alice@acme.com",
                fullName = "Alice",
                passwordHash = hasher.hash("unused"),
            )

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
                                    lockoutRepository = com.kauth.fakes.FakeEmailOtpLockoutRepository(),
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

    private lateinit var context: BrowserContext
    private lateinit var page: Page

    @BeforeEach
    fun open() {
        tenants.clear()
        users.clear()
        challenges.clear()
        sessions.clear()
        emails.clear()
        tenants.add(tenant)
        users.add(alice)
        context = browser.newContext()
        page = context.newPage()
    }

    @AfterEach
    fun close() {
        context.close()
    }

    private fun goTo(path: String) {
        page.navigate("$baseUrl$path", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
    }

    /** Asks for a code for alice and lands on the code page. */
    private fun requestCode(): String {
        goTo("/t/acme/email-otp")
        page.fill("#email", alice.email)
        page.click("button:has-text('Send code')")
        page.waitForURL("**/email-otp/verify")
        page.waitForSelector(".code-field--cells")
        return emails.otps.last().code
    }

    private fun cells(): String = page.locator(".code-field__cell").allTextContents().joinToString("")

    /** The code was posted and accepted. No application flow is open here, so nothing is issued. */
    private fun waitForCodeAccepted() {
        page.waitForCondition(
            { challenges.all().any { it.isConsumed } },
            Page.WaitForConditionOptions().setTimeout(5000.0),
        )
        page.waitForSelector(".code-field", Page.WaitForSelectorOptions().setState(WaitForSelectorState.DETACHED))
    }

    @Test
    fun `the email page sends a link instead when asked`() {
        goTo("/t/acme/email-otp")
        page.fill("#email", alice.email)
        page.click("button:has-text('Email me a sign-in link instead')")
        page.waitForLoadState()

        assertTrue(page.url().contains("/magic-link"), "Expected the link endpoint, at ${page.url()}")
        assertEquals(listOf("magic_link"), emails.sent.filter { it.to == alice.email }.map { it.type })
        assertTrue(emails.otps.isEmpty(), "No code is sent when the person asked for a link")
    }

    @Test
    fun `six typed digits submit the code without pressing sign in`() {
        val code = requestCode()

        page.locator("#code").pressSequentially(code)

        waitForCodeAccepted()
    }

    @Test
    fun `a pasted code fills the cells and submits`() {
        val code = requestCode()
        val spaced = code.take(3) + " " + code.drop(3)

        page.locator("#code").focus()
        page.evaluate(
            """text => {
                const data = new DataTransfer();
                data.setData('text/plain', text);
                document.getElementById('code').dispatchEvent(
                    new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }));
            }""",
            spaced,
        )

        waitForCodeAccepted()
    }

    @Test
    fun `a wrong code shows the error with empty cells and focus back in the input`() {
        val code = requestCode()
        val wrong = code.map { ((it - '0' + 1) % 10).toString() }.joinToString("")

        page.locator("#code").pressSequentially("12")
        assertEquals("12", cells())
        page.locator("#code").fill("")
        page.locator("#code").pressSequentially(wrong)

        page.waitForSelector(".alert-error")
        page.waitForSelector(".code-field--cells")
        assertTrue(page.url().endsWith("/email-otp/verify"))
        assertEquals("", page.inputValue("#code"))
        assertEquals("", cells())
        assertEquals(true, page.evaluate("document.activeElement && document.activeElement.id === 'code'"))
    }
}
