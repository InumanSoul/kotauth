package com.kauth.e2e

import com.google.gson.JsonObject
import com.kauth.adapter.web.auth.authRoutes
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
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.domain.service.WebAuthnService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordPolicyPort
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.CDPSession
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
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A passkey answering the MFA step in a real browser, with Chromium's virtual authenticator. The
 * server's relying party is the in-memory fake, so this covers the page, its script and the
 * routes, not the cryptographic verification (YubicoRelyingPartyAdapterTest covers the options).
 */
class PasskeySecondFactorE2ETest {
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
        private val passkeys = FakeWebAuthnCredentialRepository()
        private val hasher = FakePasswordHasher()
        private val auditLog = FakeAuditLogPort()
        private val tokenPort = FakeTokenPort()
        private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)

        /** The passkey start limiter, closed by a test to act as if this IP were past its limit. */
        @Volatile private var startsAllowed = true
        private val startLimiter =
            object : com.kauth.domain.port.RateLimiterPort {
                override val maxRequests = 30
                override val windowSeconds = 60L

                override fun isAllowed(key: String) = startsAllowed

                override fun remaining(key: String) = if (startsAllowed) maxRequests else 0

                override fun reset(key: String) = Unit
            }

        private val tenant =
            Tenant(
                id = TenantId(1),
                slug = "acme",
                displayName = "Acme",
                issuerUrl = null,
                theme = TenantTheme.LIGHT,
                securityConfig = SecurityConfig(mfaPolicy = "required"),
                passkeysEnabled = true,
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
                                    emailPort = FakeEmailPort(),
                                    passwordPolicy = FakePasswordPolicyPort(),
                                    emailScope = scope,
                                ),
                            encryptionService = EncryptionService("e2e-test-secret-key-32-chars-minimum"),
                            translationPort = EnglishOnlyTranslation(),
                            mfaService =
                                MfaService(FakeMfaRepository(), users, tenants, hasher, auditLog, passkeys = passkeys),
                            mfaRateLimiter = limiter,
                            webAuthnService =
                                WebAuthnService(
                                    recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(),
                                    secondFactorStartLimiter =
                                        com.kauth.infrastructure.InMemoryRateLimiter(
                                            maxRequests = 1000,
                                            windowSeconds = 60,
                                        ),
                                    startLimiter = startLimiter,
                                    challenges = com.kauth.fakes.FakeWebAuthnChallengeRepository(),
                                    credentialRepository = passkeys,
                                    relyingParty = FakeRelyingPartyAdapter(),
                                    secretKey = "e2e-test-secret-key-32-chars-minimum",
                                    auditLog = auditLog,
                                    userRepository = users,
                                ),
                            passkeyRateLimiter = limiter,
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
    private lateinit var cdp: CDPSession
    private lateinit var authenticatorId: String

    @BeforeEach
    fun open() {
        startsAllowed = true
        tenants.clear()
        users.clear()
        apps.clear()
        sessions.clear()
        authCodes.clear()
        passkeys.clear()
        tenants.add(tenant)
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
                redirectUris = listOf(CALLBACK),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
            ),
        )
        passkeys.save(
            WebAuthnCredential(
                userId = alice.id!!,
                tenantId = tenant.id,
                credentialId = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID,
                publicKeyCose = ByteArray(4),
                signCounter = 0,
                aaguid = null,
                transports = listOf("internal"),
                name = "Laptop",
                backupEligible = true,
                backupState = true,
                createdAt = Instant.now().minusSeconds(3600),
                lastUsedAt = null,
            ),
        )
        context = browser.newContext()
        page = context.newPage()
        callbacks.clear()
        page.onRequest { request -> if (request.url().startsWith(CALLBACK)) callbacks += request.url() }
        cdp = context.newCDPSession(page)
        cdp.send("WebAuthn.enable")
        authenticatorId =
            cdp
                .send(
                    "WebAuthn.addVirtualAuthenticator",
                    JsonObject().apply {
                        add(
                            "options",
                            JsonObject().apply {
                                addProperty("protocol", "ctap2")
                                addProperty("transport", "internal")
                                addProperty("hasResidentKey", true)
                                addProperty("hasUserVerification", true)
                                addProperty("isUserVerified", true)
                                addProperty("automaticPresenceSimulation", true)
                            },
                        )
                    },
                ).get("authenticatorId")
                .asString
    }

    @AfterEach
    fun close() {
        context.close()
    }

    /** Puts Alice's passkey on the virtual authenticator, under the id the server has on file. */
    private fun holdAlicesPasskey() {
        val key =
            KeyPairGenerator
                .getInstance(
                    "EC",
                ).apply { initialize(ECGenParameterSpec("secp256r1")) }
                .generateKeyPair()
        val credentialId = Base64.getUrlDecoder().decode(FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)
        cdp.send(
            "WebAuthn.addCredential",
            JsonObject().apply {
                addProperty("authenticatorId", authenticatorId)
                add(
                    "credential",
                    JsonObject().apply {
                        addProperty("credentialId", Base64.getEncoder().encodeToString(credentialId))
                        addProperty("isResidentCredential", false)
                        addProperty("rpId", "localhost")
                        addProperty("privateKey", Base64.getEncoder().encodeToString(key.private.encoded))
                        addProperty("signCount", 0)
                    },
                )
            },
        )
    }

    private fun signInWithPassword() {
        page.navigate("$baseUrl$AUTHORIZE_PATH", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
        page.fill("#username", "alice")
        page.fill("#password", "correct-horse")
        page.click("button:has-text('Sign In')")
        page.waitForURL("**/t/acme/mfa-challenge")
    }

    @Test
    fun `a passkey-only user confirms a password sign-in with their passkey`() {
        signInWithPassword()
        assertEquals(0, page.locator("#code").count(), "no code form for a user without an authenticator app")
        holdAlicesPasskey()

        page.click("button:has-text('Confirm with your passkey')")

        page.waitForCondition({ callbacks.isNotEmpty() }, Page.WaitForConditionOptions().setTimeout(5000.0))
        assertTrue(callbacks.single().contains("code="), "Expected an authorization code in ${callbacks.single()}")
        assertEquals(listOf("pwd", "swk", "mfa"), authCodes.all().single().amr)
    }

    @Test
    fun `a passkey step that fails leaves the user on the challenge with no code`() {
        signInWithPassword()
        holdAlicesPasskey()
        cdp.send(
            "WebAuthn.setUserVerified",
            JsonObject().apply {
                addProperty("authenticatorId", authenticatorId)
                addProperty("isUserVerified", false)
            },
        )

        page.click("button:has-text('Confirm with your passkey')")

        page.waitForSelector("#passkey-error:not([hidden])")
        assertTrue(page.url().endsWith("/t/acme/mfa-challenge"))
        assertTrue(authCodes.all().isEmpty())
        assertTrue(callbacks.isEmpty())
    }

    @Test
    fun `a pending sign-in that is gone sends the browser back to sign in`() {
        signInWithPassword()
        holdAlicesPasskey()
        context.clearCookies(BrowserContext.ClearCookiesOptions().setName("KOTAUTH_MFA_PENDING"))

        page.click("button:has-text('Confirm with your passkey')")

        page.waitForURL("**/t/acme/authorize")
        assertTrue(authCodes.all().isEmpty())
    }

    @Test
    fun `a limited passkey start leaves the sign-in page quiet and the password working`() {
        startsAllowed = false
        val limited =
            page.waitForResponse({ it.url().endsWith("/passkeys/authenticate/start") }) {
                page.navigate("$baseUrl$AUTHORIZE_PATH", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
            }
        assertEquals(429, limited.status())
        assertTrue(page.locator("#passkey-error").isHidden, "autofill fails quietly")

        page.fill("#username", "alice")
        page.fill("#password", "correct-horse")
        page.click("button:has-text('Sign In')")

        page.waitForURL("**/t/acme/mfa-challenge")
    }
}
