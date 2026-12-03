package com.kauth.adapter.web.auth

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The hosted sign-in pages name the application whose OAuth flow is open. */
class SignInAppBrandingRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val authCodeRepo = FakeAuthorizationCodeRepository()
    private val sessionRepo = FakeSessionRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val tokenPort = FakeTokenPort()
    private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)
    private val mfaService = mockk<MfaService>(relaxed = true)
    private val selfService = mockk<CredentialFlowService>(relaxed = true)
    private val encryptionService = EncryptionService("test-secret-key-32-chars-minimum-len")

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT.copy(showSignInApp = true),
            securityConfig = SecurityConfig(magicLinkEnabled = true),
        )

    private val alice =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@acme.com",
            fullName = "Alice",
            passwordHash = hasher.hash("doesnt-matter"),
            enabled = true,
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
            grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
            iconUrl = "https://cdn.example.com/spa.svg",
            loginTagline = "Plan your week",
            brandColor = "#0A6EBD",
        )

    private val otherApp =
        spaApp.copy(
            id = ApplicationId(2),
            clientId = "other-app",
            name = "Other",
            redirectUris = listOf("https://other.example.com/callback"),
            loginTagline = null,
            brandColor = null,
        )

    @BeforeTest
    fun reset() {
        tenantRepo.clear()
        userRepo.clear()
        appRepo.clear()
        authCodeRepo.clear()
        sessionRepo.clear()
        auditLog.clear()
        tokenPort.reset()
        tenantRepo.add(tenant)
        userRepo.add(alice)
        appRepo.add(spaApp)
        appRepo.add(otherApp)
    }

    private fun authService() =
        AuthService(
            userRepository = userRepo,
            tenantRepository = tenantRepo,
            passwordHasher = hasher,
            auditLog = auditLog,
            identifierResolver = UserIdentifierResolver(userRepo),
            collisionCheck = IdentifierCollisionCheck(userRepo),
        )

    private fun oauthService() =
        OAuthService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            applicationRepository = appRepo,
            sessionRepository = sessionRepo,
            authCodeRepository = authCodeRepo,
            tokenPort = tokenPort,
            passwordHasher = hasher,
            auditLog = auditLog,
        )

    private fun appBlock(): io.ktor.server.application.Application.() -> Unit =
        {
            install(ContentNegotiation) { json() }
            routing {
                authRoutes(
                    authService = authService(),
                    oauthService = oauthService(),
                    tenantRepository = tenantRepo,
                    loginRateLimiter = limiter,
                    registerRateLimiter = limiter,
                    tokenRateLimiter = limiter,
                    credentialFlowService = selfService,
                    mfaService = mfaService,
                    encryptionService = encryptionService,
                    translationPort = EnglishOnlyTranslation(),
                )
            }
        }

    private val authorizeUrl =
        "/t/acme/authorize" +
            "?response_type=code" +
            "&client_id=spa-app" +
            "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback" +
            "&scope=openid"

    private val badge = "<span class=\"brand-app__name\">to continue to SPA</span>"

    @Test
    fun `the login page opened by authorize names the application`() =
        testApplication {
            application(appBlock())
            val html = client.get(authorizeUrl).bodyAsText()

            assertTrue(html.contains(badge), "login page must name the application")
            assertTrue(html.contains("--app-brand:#0A6EBD"))
        }

    @Test
    fun `pages later in the flow read the application from the auth context cookie`() =
        testApplication {
            application(appBlock())
            val browser = createClient { install(HttpCookies) }
            browser.get(authorizeUrl)

            listOf("/t/acme/register", "/t/acme/magic-link", "/t/acme/forgot-password").forEach { path ->
                val html = browser.get(path).bodyAsText()
                assertTrue(html.contains(badge), "$path must name the application")
            }
        }

    @Test
    fun `sign-in links on the flow's pages lead back into the same flow`() =
        testApplication {
            application(appBlock())
            val browser =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            browser.get(authorizeUrl)

            listOf("/t/acme/register", "/t/acme/forgot-password", "/t/acme/magic-link").forEach { path ->
                val html = browser.get(path).bodyAsText()
                assertTrue(html.contains("href=\"/t/acme/authorize\""), "$path links back to the flow")
                assertFalse(html.contains("href=\"/t/acme/account/login\""), "$path must not drop the flow")
            }
            val back = browser.get("/t/acme/authorize")
            assertEquals(HttpStatusCode.OK, back.status)
            assertTrue(back.bodyAsText().contains(badge), "the resumed sign-in is still the application's")
        }

    @Test
    fun `without a flow the sign-in link still reaches the portal sign-in`() =
        testApplication {
            application(appBlock())
            val browser = createClient { followRedirects = false }

            val response = browser.get("/t/acme/authorize")

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/t/acme/account/login", response.headers["Location"])
        }

    @Test
    fun `without an OAuth flow the pages carry only the workspace branding`() =
        testApplication {
            application(appBlock())
            listOf("/t/acme/register", "/t/acme/magic-link").forEach { path ->
                val html = client.get(path).bodyAsText()
                assertFalse(html.contains("brand-app"), "$path outside a flow")
            }
        }

    @Test
    fun `a new authorize request shows its own application, not the one in an earlier cookie`() =
        testApplication {
            application(appBlock())
            val browser = createClient { install(HttpCookies) }
            browser.get(authorizeUrl)

            val other =
                browser
                    .get(
                        "/t/acme/authorize?response_type=code&client_id=other-app" +
                            "&redirect_uri=https%3A%2F%2Fother.example.com%2Fcallback&scope=openid",
                    ).bodyAsText()
            assertTrue(other.contains("<span class=\"brand-app__name\">to continue to Other</span>"))
            assertFalse(other.contains(badge))
            assertFalse(other.contains("--app-brand"), "Other has no brand colour")
        }

    @Test
    fun `a refused authorize link shows no application, even with an earlier flow's cookie`() =
        testApplication {
            application(appBlock())
            val browser = createClient { install(HttpCookies) }
            browser.get(authorizeUrl)

            val response =
                browser.get(
                    "/t/acme/authorize?response_type=code&client_id=spa-app" +
                        "&redirect_uri=https%3A%2F%2Fattacker.example.com%2Fphish",
                )
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertFalse(response.bodyAsText().contains("brand-app"))
        }

    @Test
    fun `a disabled application does not brand the pages`() =
        testApplication {
            application(appBlock())
            val browser = createClient { install(HttpCookies) }
            browser.get(authorizeUrl)
            appRepo.setEnabled(spaApp.id, false)

            val html = browser.get("/t/acme/register").bodyAsText()
            assertFalse(html.contains("brand-app"))
        }
}
