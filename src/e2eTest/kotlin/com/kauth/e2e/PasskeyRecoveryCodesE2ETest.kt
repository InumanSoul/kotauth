package com.kauth.e2e

import com.google.gson.JsonObject
import com.kauth.adapter.web.portal.PortalSession
import com.kauth.adapter.web.portal.passkeyPortalRoutes
import com.kauth.adapter.web.portal.passkeyRegistrationFinishRoute
import com.kauth.adapter.web.portal.portalRoutes
import com.kauth.adapter.web.portal.recoveryCodePortalRoutes
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.RelyingPartyAdapter
import com.kauth.domain.service.AccountSelfService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.WebAuthnService
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnChallengeRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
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
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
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
 * A first passkey added in the account portal comes with recovery codes, shown once, in a real
 * browser with Chromium's virtual authenticator. The relying party is the in-memory fake, with
 * creation options complete enough for the browser to run the ceremony.
 */
class PasskeyRecoveryCodesE2ETest {
    companion object {
        private lateinit var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
        private lateinit var playwright: Playwright
        private lateinit var browser: Browser
        private var port = 0
        private val baseUrl get() = "http://localhost:$port"

        private val tenants = FakeTenantRepository()
        private val users = FakeUserRepository()
        private val sessions = FakeSessionRepository()
        private val passkeys = FakeWebAuthnCredentialRepository()
        private val mfaRepository = FakeMfaRepository()
        private val hasher = FakePasswordHasher()
        private val auditLog = FakeAuditLogPort()
        private val encryption = EncryptionService("e2e-test-secret-key-32-chars-minimum")
        private const val CHALLENGE = "cmVjb3ZlcnktY29kZXMtY2hhbGxlbmdl"
        private lateinit var mfaService: MfaService

        private val tenant =
            Tenant(
                id = TenantId(1),
                slug = "acme",
                displayName = "Acme",
                issuerUrl = null,
                theme = TenantTheme.LIGHT,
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

        /** The fake, with creation options a browser can run: the fake's own are a bare challenge. */
        private val relyingParty: RelyingPartyAdapter =
            object : RelyingPartyAdapter by FakeRelyingPartyAdapter() {
                override fun startRegistration(
                    userHandle: ByteArray,
                    username: String,
                    displayName: String,
                    excludeCredentialIds: List<String>,
                ): Pair<String, String> {
                    val handle =
                        java.util.Base64
                            .getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(userHandle)
                    val options =
                        """{"publicKey":{"rp":{"id":"localhost","name":"Acme"},""" +
                            """"user":{"id":"$handle","name":"$username","displayName":"$displayName"},""" +
                            """"challenge":"$CHALLENGE","pubKeyCredParams":[{"type":"public-key","alg":-7}],""" +
                            """"timeout":60000,"excludeCredentials":[],""" +
                            """"authenticatorSelection":{"residentKey":"required","userVerification":"preferred"},""" +
                            """"attestation":"none"}}"""
                    return options to CHALLENGE
                }
            }

        @JvmStatic
        @BeforeAll
        fun start() {
            port = ServerSocket(0).use { it.localPort }
            mfaService = MfaService(mfaRepository, users, tenants, hasher, auditLog, passkeys = passkeys)
            val webAuthnService =
                WebAuthnService(
                    credentialRepository = passkeys,
                    relyingParty = relyingParty,
                    challenges = FakeWebAuthnChallengeRepository(),
                    startLimiter = InMemoryRateLimiter(1000, 60),
                    secondFactorStartLimiter = InMemoryRateLimiter(1000, 60),
                    secretKey = "e2e-test-secret-key-32-chars-minimum",
                    auditLog = auditLog,
                    userRepository = users,
                    recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(mfaRepository, passkeys),
                )
            server =
                embeddedServer(Netty, port = port) {
                    install(ContentNegotiation) { json() }
                    install(Sessions) {
                        cookie<PortalSession>("KOTAUTH_PORTAL") {
                            cookie.path = "/"
                            transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
                        }
                    }
                    routing {
                        staticResources("/static", "static")
                        get("/test-portal-login") {
                            call.sessions.set(
                                PortalSession(
                                    userId = 10,
                                    tenantId = 1,
                                    tenantSlug = "acme",
                                    username = "alice",
                                    portalSessionId = 1,
                                ),
                            )
                            call.respondRedirect("/t/acme/account/passkeys")
                        }
                        portalRoutes(
                            accountSelfService =
                                AccountSelfService(
                                    userRepository = users,
                                    tenantRepository = tenants,
                                    sessionRepository = sessions,
                                    passwordHasher = hasher,
                                    auditLog = auditLog,
                                    emailPort = FakeEmailPort(),
                                    emailScope = CoroutineScope(Dispatchers.Unconfined),
                                ),
                            tenantRepository = tenants,
                            mfaService = mfaService,
                            encryptionService = encryption,
                            translationPort = EnglishOnlyTranslation(),
                            webAuthnService = webAuthnService,
                        )
                        passkeyPortalRoutes(
                            webAuthnService = webAuthnService,
                            encryptionService = encryption,
                            tenantRepository = tenants,
                            userRepository = users,
                        )
                        recoveryCodePortalRoutes(
                            mfaService = mfaService,
                            webAuthnService = webAuthnService,
                            tenantRepository = tenants,
                            sessionRepository = null,
                            mfaRateLimiter = InMemoryRateLimiter(1000, 60),
                        )
                        passkeyRegistrationFinishRoute(
                            webAuthnService = webAuthnService,
                            mfaService = mfaService,
                            encryptionService = encryption,
                            tenantRepository = tenants,
                            userRepository = users,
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
    private lateinit var cdp: com.microsoft.playwright.CDPSession
    private lateinit var authenticatorId: String

    @BeforeEach
    fun open() {
        tenants.clear()
        users.clear()
        passkeys.clear()
        mfaRepository.clear()
        tenants.add(tenant)
        users.add(alice)
        context = browser.newContext()
        context.grantPermissions(listOf("clipboard-read", "clipboard-write"))
        page = context.newPage()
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

    /** Alice's passkey on file and on the virtual authenticator, under the id the fake verifies. */
    private fun holdAlicesPasskey() {
        passkeys.save(
            com.kauth.domain.model.WebAuthnCredential(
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
                createdAt = java.time.Instant.now(),
                lastUsedAt = null,
            ),
        )
        val key =
            java.security.KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(java.security.spec.ECGenParameterSpec("secp256r1")) }
                .generateKeyPair()
        val credentialId =
            java.util.Base64
                .getUrlDecoder()
                .decode(FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)
        cdp.send(
            "WebAuthn.addCredential",
            JsonObject().apply {
                addProperty("authenticatorId", authenticatorId)
                add(
                    "credential",
                    JsonObject().apply {
                        addProperty(
                            "credentialId",
                            java.util.Base64
                                .getEncoder()
                                .encodeToString(credentialId),
                        )
                        addProperty("isResidentCredential", false)
                        addProperty("rpId", "localhost")
                        addProperty(
                            "privateKey",
                            java.util.Base64
                                .getEncoder()
                                .encodeToString(key.private.encoded),
                        )
                        addProperty("signCount", 0)
                    },
                )
            },
        )
    }

    @AfterEach
    fun close() {
        context.close()
    }

    @Test
    fun `a first passkey shows 8 recovery codes once and the MFA page counts them`() {
        page.navigate("$baseUrl/test-portal-login", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
        page.waitForURL("**/t/acme/account/passkeys")
        assertTrue(page.locator("#passkey-codes-panel").isHidden)

        page.click("#add-passkey-btn")
        page.fill("#passkey-name-dialog-input", "Laptop")
        page.click("#passkey-name-dialog-save")

        page.waitForSelector("#passkey-codes-panel:not([hidden])")
        val codes = page.locator("#passkey-codes-panel .recovery-code").allTextContents()
        assertEquals(8, codes.size)
        assertTrue(codes.all { it.matches(Regex("[0-9a-f]{16}")) }, codes.toString())
        assertEquals(8, mfaRepository.countUnusedRecoveryCodes(tenant.id, alice.id!!))

        page.click("#passkey-codes-panel [data-codes-done]")
        page.waitForSelector("text=Laptop")
        assertTrue(page.locator("#passkey-codes-panel").isHidden, "The codes are shown once")
        assertEquals(0, page.locator(".recovery-code").count())

        page.navigate("$baseUrl/t/acme/account/mfa", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
        assertTrue(page.locator("#recovery-codes-card").innerText().contains("8 of 8 left."))
        assertEquals(0, page.locator(".recovery-code").count())
    }

    @Test
    fun `a passkey user confirms with their passkey and gets a new set that replaces the old`() {
        holdAlicesPasskey()
        val old = mfaService.recoveryCodesForFirstPasskey(alice.id!!, tenant.id)!!
        page.navigate("$baseUrl/test-portal-login", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
        page.navigate("$baseUrl/t/acme/account/mfa", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))

        page.click("#recovery-codes-card button:has-text('Generate new codes')")
        assertTrue(page.locator("#recovery-codes-card").innerText().contains("Your old codes stop working."))
        page.click("#recovery-codes-card button:has-text('Confirm with your passkey')")

        page.waitForSelector("#recovery-codes-card [data-step=codes]:not([hidden])")
        val fresh = page.locator("#recovery-codes-card .recovery-code").allTextContents()
        assertEquals(8, fresh.size)
        assertTrue(fresh.none { it in old })
        assertEquals(8, mfaRepository.countUnusedRecoveryCodes(tenant.id, alice.id!!))
        assertTrue(
            mfaRepository.findUnusedRecoveryCodes(alice.id!!).none { stored ->
                old.any { hasher.verify(it, stored.codeHash) }
            },
        )
    }

    @Test
    fun `revoking a passkey while an authenticator remains retires the codes and points to a new set`() {
        holdAlicesPasskey()
        mfaService.recoveryCodesForFirstPasskey(alice.id!!, tenant.id)
        mfaRepository.saveEnrollment(
            com.kauth.domain.model.MfaEnrollment(
                userId = alice.id!!,
                tenantId = tenant.id,
                secret = "s",
                verified = true,
            ),
        )
        page.navigate("$baseUrl/test-portal-login", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))

        page.click(".passkey-revoke-btn")
        page.click("#confirm-dialog-ok")
        page.waitForURL("**/t/acme/account/passkeys?notice=recovery-codes-revoked")

        val notice = page.locator("#recovery-codes-revoked")
        assertTrue(notice.innerText().contains("Your recovery codes stopped working when you removed a passkey."))
        assertEquals("/t/acme/account/mfa#recovery-codes-card", notice.locator("a").getAttribute("href"))
        assertEquals(0, mfaRepository.countUnusedRecoveryCodes(tenant.id, alice.id!!))
    }

    @Test
    fun `a limited check shows the rate-limit message`() {
        holdAlicesPasskey()
        mfaService.recoveryCodesForFirstPasskey(alice.id!!, tenant.id)
        page.navigate("$baseUrl/test-portal-login", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
        page.navigate("$baseUrl/t/acme/account/mfa", Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD))
        page.route("**/recovery-codes/passkey/start") { route ->
            route.fulfill(
                com.microsoft.playwright.Route
                    .FulfillOptions()
                    .setStatus(429)
                    .setContentType("application/json")
                    .setBody("""{"error":"RateLimited"}"""),
            )
        }

        page.click("#recovery-codes-card button:has-text('Generate new codes')")
        page.click("#recovery-codes-card button:has-text('Confirm with your passkey')")

        page.waitForSelector("#recovery-codes-card [data-regen-error]:not([hidden])")
        assertTrue(page.locator("#recovery-codes-card [data-regen-error]").innerText().contains("Too many attempts"))
        assertEquals(8, mfaRepository.countUnusedRecoveryCodes(tenant.id, alice.id!!))
    }
}
