package com.kauth.adapter.web.auth

import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.port.BotVerdict
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.BotCheckService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeBotVerifier
import com.kauth.fakes.FakeCorsPort
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegisterBotCheckTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)
    private val verifier = FakeBotVerifier()
    private val tenantId = TenantId(1)
    private val activeCheck = BotCheckConfig(enabled = true, siteKey = "site-key-123", secretKey = "secret-456")

    private fun ApplicationTestBuilder.installApp(botCheck: BotCheckConfig) {
        tenantRepo.add(
            Tenant(
                id = tenantId,
                slug = "acme",
                displayName = "Acme Corp",
                issuerUrl = null,
                theme = TenantTheme.DEFAULT,
                registrationEnabled = true,
                botCheck = botCheck,
            ),
        )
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
                            applicationRepository = FakeApplicationRepository(),
                            sessionRepository = FakeSessionRepository(),
                            authCodeRepository = FakeAuthorizationCodeRepository(),
                            tokenPort = FakeTokenPort(),
                            passwordHasher = hasher,
                            auditLog = auditLog,
                        ),
                    tenantRepository = tenantRepo,
                    loginRateLimiter = limiter,
                    registerRateLimiter = limiter,
                    tokenRateLimiter = limiter,
                    credentialFlowService = mockk<CredentialFlowService>(relaxed = true),
                    mfaService = mockk<MfaService>(relaxed = true),
                    encryptionService = EncryptionService("test-secret-key"),
                    translationPort = EnglishOnlyTranslation(),
                    corsPort = FakeCorsPort(),
                    botCheckService = BotCheckService(listOf(verifier)),
                )
            }
        }
    }

    private suspend fun ApplicationTestBuilder.register(extra: ParametersBuilder.() -> Unit = {}) =
        client.submitRegisterForm(
            url = "/t/acme/register",
            formParameters =
                Parameters.build {
                    append("username", "mallory")
                    append("email", "mallory@example.com")
                    append("fullName", "Mallory")
                    append("password", "Str0ng-Passw0rd!")
                    append("confirmPassword", "Str0ng-Passw0rd!")
                    extra()
                },
        )

    private fun created() = userRepo.findByUsername(tenantId, "mallory")

    @Test
    fun `with the check off the page has no widget, script or honeypot, and the CSP no Cloudflare`() =
        testApplication {
            installApp(BotCheckConfig(siteKey = "site-key-123", secretKey = "secret-456"))

            val response = client.get("/t/acme/register")
            val body = response.bodyAsText()

            assertFalse(body.contains("cf-turnstile"))
            assertFalse(body.contains("challenges.cloudflare.com"))
            assertFalse(body.contains("name=\"website\""))
            assertFalse(response.headers["Content-Security-Policy"]!!.contains("challenges.cloudflare.com"))
        }

    @Test
    fun `with the check off a sign-up goes through without asking the provider`() =
        testApplication {
            installApp(BotCheckConfig())

            register()

            assertNotNull(created())
            assertTrue(verifier.calls.isEmpty())
        }

    @Test
    fun `with the check on the page carries the widget, the script and a honeypot, and the CSP allows them`() =
        testApplication {
            installApp(activeCheck)

            val response = client.get("/t/acme/register")
            val body = response.bodyAsText()
            val csp = response.headers["Content-Security-Policy"]!!

            assertTrue(body.contains("class=\"cf-turnstile\""))
            assertTrue(body.contains("data-sitekey=\"site-key-123\""))
            assertTrue(body.contains("https://challenges.cloudflare.com/turnstile/v0/api.js"))
            assertTrue(body.contains("data-action=\"register\""))
            val honeypot = assertNotNull(Regex("<input[^>]*name=\"fax\"[^>]*>").find(body)).value
            assertTrue(honeypot.contains("autocomplete=\"off\""))
            assertTrue(honeypot.contains("data-1p-ignore"), "password managers leave it alone")
            assertTrue(honeypot.contains("data-lpignore=\"true\""))
            assertFalse(body.contains("secret-456"), "the secret key never reaches the page")
            assertTrue(csp.contains("script-src 'self' https://challenges.cloudflare.com"))
            assertTrue(csp.contains("frame-src 'self' https://challenges.cloudflare.com"))
        }

    @Test
    fun `the sign-in page never allows the challenge origin, even with the check on`() =
        testApplication {
            installApp(activeCheck)

            val response = client.get("/t/acme/authorize")

            assertFalse(response.headers["Content-Security-Policy"].orEmpty().contains("challenges.cloudflare.com"))
            assertFalse(response.bodyAsText().contains("challenges.cloudflare.com"))
        }

    @Test
    fun `a token the provider accepts creates the account`() =
        testApplication {
            installApp(activeCheck)

            register { append("cf-turnstile-response", "good-token") }

            assertNotNull(created())
            assertEquals("good-token", verifier.calls.single().token)
            assertEquals("secret-456", verifier.calls.single().secretKey)
        }

    @Test
    fun `a token the provider refuses creates nothing`() =
        testApplication {
            installApp(activeCheck)
            verifier.verdict = BotVerdict.REJECTED

            val response = register { append("cf-turnstile-response", "bad-token") }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(response.bodyAsText().contains("couldn"), "the page explains the check failed")
            assertNull(created())
        }

    @Test
    fun `no token creates nothing`() =
        testApplication {
            installApp(activeCheck)

            val response = register()

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertNull(created())
            assertTrue(verifier.calls.isEmpty())
        }

    @Test
    fun `a filled-in honeypot creates nothing and never asks the provider`() =
        testApplication {
            installApp(activeCheck)

            val response =
                register {
                    append("cf-turnstile-response", "good-token")
                    append("fax", "+1 555 0100")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertNull(created())
            assertTrue(verifier.calls.isEmpty())
        }

    @Test
    fun `the provider is asked for a token solved on the register form`() =
        testApplication {
            installApp(activeCheck)

            register { append("cf-turnstile-response", "tok") }

            assertEquals(
                "register",
                verifier.calls
                    .single()
                    .expected
                    ?.action,
            )
        }

    @Test
    fun `an enabled check whose secret can't be read refuses the sign-up even when failing open`() =
        testApplication {
            installApp(activeCheck.copy(secretKey = null, secretUnreadable = true, failOpen = true))

            val response = register { append("cf-turnstile-response", "tok") }

            assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
            assertNull(created())
            assertTrue(verifier.calls.isEmpty())
        }

    @Test
    fun `an unreachable provider refuses the sign-up by default`() =
        testApplication {
            installApp(activeCheck)
            verifier.verdict = BotVerdict.UNAVAILABLE

            val response = register { append("cf-turnstile-response", "tok") }

            assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
            assertNull(created())
        }

    @Test
    fun `an unreachable provider lets the sign-up through when the workspace fails open`() =
        testApplication {
            installApp(activeCheck.copy(failOpen = true))
            verifier.verdict = BotVerdict.UNAVAILABLE

            register { append("cf-turnstile-response", "tok") }

            assertNotNull(created())
        }

    @Test
    fun `a failed check keeps what was typed, except the passwords`() =
        testApplication {
            installApp(activeCheck)
            verifier.verdict = BotVerdict.REJECTED

            val body = register { append("cf-turnstile-response", "bad") }.bodyAsText()

            assertTrue(body.contains("value=\"mallory@example.com\""))
            assertFalse(body.contains("Str0ng-Passw0rd!"))
        }
}
