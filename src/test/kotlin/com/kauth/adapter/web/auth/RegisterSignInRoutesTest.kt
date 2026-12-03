package com.kauth.adapter.web.auth

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.ProviderKind
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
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
import io.mockk.every
import io.mockk.mockk
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Signing up inside an application's OAuth flow signs the person in and finishes that flow. */
class RegisterSignInRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val authCodeRepo = FakeAuthorizationCodeRepository()
    private val sessionRepo = FakeSessionRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val tokenPort = FakeTokenPort()
    private val identityProviders = FakeIdentityProviderRepository()
    private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)
    private val mfaService = mockk<MfaService>(relaxed = true)
    private val credentialFlowService = mockk<CredentialFlowService>(relaxed = true)
    private val encryptionService = EncryptionService("test-secret-key-32-chars-minimum-len")

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            securityConfig = SecurityConfig(magicLinkEnabled = true),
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
        )

    private val authorizeUrl =
        "/t/acme/authorize?response_type=code&client_id=spa-app" +
            "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback&scope=openid&state=xyz" +
            "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256"

    @BeforeTest
    fun reset() {
        tenantRepo.clear()
        userRepo.clear()
        appRepo.clear()
        authCodeRepo.clear()
        sessionRepo.clear()
        auditLog.clear()
        tokenPort.reset()
        identityProviders.clear()
        tenantRepo.add(tenant)
        appRepo.add(spaApp)
    }

    private fun ApplicationTestBuilder.installApp() {
        application {
            install(ContentNegotiation) { json() }
            routing {
                authRoutes(
                    authService =
                        AuthService(
                            userRepository = userRepo,
                            tenantRepository = tenantRepo,
                            passwordHasher = hasher,
                            auditLog = auditLog,
                            identifierResolver = UserIdentifierResolver(userRepo),
                            collisionCheck = IdentifierCollisionCheck(userRepo),
                        ),
                    oauthService =
                        OAuthService(
                            tenantRepository = tenantRepo,
                            userRepository = userRepo,
                            applicationRepository = appRepo,
                            sessionRepository = sessionRepo,
                            authCodeRepository = authCodeRepo,
                            tokenPort = tokenPort,
                            passwordHasher = hasher,
                            auditLog = auditLog,
                        ),
                    tenantRepository = tenantRepo,
                    loginRateLimiter = limiter,
                    registerRateLimiter = limiter,
                    tokenRateLimiter = limiter,
                    credentialFlowService = credentialFlowService,
                    mfaService = mfaService,
                    encryptionService = encryptionService,
                    translationPort = EnglishOnlyTranslation(),
                    identityProviderRepository = identityProviders,
                )
            }
        }
    }

    private fun ApplicationTestBuilder.browser(): HttpClient =
        createClient {
            install(HttpCookies)
            followRedirects = false
        }

    /** The form token the register page hands this browser. */
    private suspend fun HttpClient.openRegisterPage(): String {
        val page = get("/t/acme/register").bodyAsText()
        return assertNotNull(Regex("name=\"csrf\" value=\"([^\"]+)\"").find(page)).groupValues[1]
    }

    private suspend fun HttpClient.signUp(csrf: String?): HttpResponse =
        submitForm(
            url = "/t/acme/register",
            formParameters =
                Parameters.build {
                    if (csrf != null) append("csrf", csrf)
                    append("username", "bob")
                    append("email", "bob@acme.com")
                    append("fullName", "Bob")
                    append("password", "Correct-Horse-9-Battery")
                    append("confirmPassword", "Correct-Horse-9-Battery")
                },
        )

    private fun HttpResponse.setsCookie(name: String): Boolean =
        headers.getAll("Set-Cookie").orEmpty().any { it.startsWith("$name=") && !it.startsWith("$name=;") }

    @Test
    fun `signing up inside an application's flow returns to the application with a code`() =
        testApplication {
            installApp()
            val browser = browser()
            browser.get("$authorizeUrl&prompt=create")

            val response = browser.signUp(browser.openRegisterPage())

            assertEquals(HttpStatusCode.Found, response.status)
            val location = assertNotNull(response.headers["Location"])
            assertTrue(location.startsWith("https://app.example.com/callback?code="), "was: $location")
            assertTrue(location.contains("state=xyz"))
            assertTrue(response.setsCookie("KOTAUTH_SSO"), "the new account gets the workspace session")
        }

    @Test
    fun `signing up in a flow records the sign-in as well as the registration`() =
        testApplication {
            installApp()
            val browser = browser()
            browser.get(authorizeUrl)

            browser.signUp(browser.openRegisterPage())

            assertTrue(auditLog.hasEvent(AuditEventType.REGISTER_SUCCESS))
            val signIn = auditLog.events.single { it.eventType == AuditEventType.LOGIN_SUCCESS }
            assertEquals("register", signIn.details["method"])
            assertNotNull(signIn.userId)
        }

    @Test
    fun `a workspace that requires MFA sends the new account to set it up before any code`() =
        testApplication {
            every { mfaService.isMfaRequired(any(), any()) } returns true
            tenantRepo.update(tenant.copy(securityConfig = tenant.securityConfig.copy(mfaPolicy = "required")))
            installApp()
            val browser = browser()
            browser.get(authorizeUrl)

            val response = browser.signUp(browser.openRegisterPage())

            assertEquals("/t/acme/mfa-enroll", response.headers["Location"])
            assertTrue(authCodeRepo.all().isEmpty(), "no code before the second factor is set up")
        }

    @Test
    fun `when the code cannot be issued the new account lands on the flow's login page`() =
        testApplication {
            installApp()
            val browser = browser()
            // A public client without PKCE gets as far as the login page, and no further.
            browser.get(authorizeUrl.substringBefore("&code_challenge="))

            val response = browser.signUp(browser.openRegisterPage())

            assertEquals("/t/acme/authorize?registered=true", response.headers["Location"])
            assertNotNull(userRepo.findByUsername(TenantId(1), "bob"), "the account is kept")
        }

    @Test
    fun `signing up outside a flow still ends on the account portal's login`() =
        testApplication {
            installApp()
            val browser = browser()

            val response = browser.signUp(browser.openRegisterPage())

            assertEquals("/t/acme/account/login", response.headers["Location"])
            assertFalse(response.setsCookie("KOTAUTH_SSO"))
            assertFalse(auditLog.hasEvent(AuditEventType.LOGIN_SUCCESS))
        }

    @Test
    fun `a sign-up form this browser never loaded is refused and creates no account`() =
        testApplication {
            installApp()
            val browser = browser()
            browser.get(authorizeUrl)

            val response = browser.signUp(csrf = null)

            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertTrue(response.bodyAsText().contains("name=\"csrf\""), "the form comes back with a fresh token")
            assertNull(userRepo.findByUsername(TenantId(1), "bob"))
            assertFalse(response.setsCookie("KOTAUTH_SSO"))
        }

    @Test
    fun `a token from another browser does not pass`() =
        testApplication {
            installApp()
            val stolen = browser().openRegisterPage()
            val victim = browser()
            victim.get(authorizeUrl)
            victim.openRegisterPage()

            val response = victim.signUp(stolen)

            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertNull(userRepo.findByUsername(TenantId(1), "bob"))
        }

    @Test
    fun `a passwordless workspace still sends the magic link instead of signing in`() =
        testApplication {
            tenantRepo.update(
                tenant.copy(securityConfig = tenant.securityConfig.copy(passwordLoginEnabled = false)),
            )
            installApp()
            val browser = browser()
            browser.get(authorizeUrl)

            val response = browser.signUp(browser.openRegisterPage())

            assertEquals("/t/acme/magic-link?sent=true", response.headers["Location"])
            assertFalse(response.setsCookie("KOTAUTH_SSO"))
        }

    @Test
    fun `provider buttons on the register page keep the application's flow`() =
        testApplication {
            identityProviders.add(
                IdentityProvider(
                    tenantId = TenantId(1),
                    provider = ProviderKey.GOOGLE,
                    clientId = "client",
                    clientSecret = "secret",
                    kind = ProviderKind.OAUTH2,
                ),
            )
            installApp()
            val browser = browser()
            browser.get(authorizeUrl)

            val page = browser.get("/t/acme/register").bodyAsText()

            val href =
                assertNotNull(
                    Regex("href=\"(/t/acme/auth/social/google/redirect[^\"]*)\"").find(page),
                ).groupValues[1]
            assertTrue(href.contains("oauth_client_id=spa-app"), "was: $href")
            assertTrue(href.contains("state=xyz"), "was: $href")
        }
}
