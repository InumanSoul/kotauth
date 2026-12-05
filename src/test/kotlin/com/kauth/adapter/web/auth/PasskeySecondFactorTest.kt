package com.kauth.adapter.web.auth

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.MfaEnrollment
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
import com.kauth.domain.service.WebAuthnResult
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
import com.kauth.infrastructure.TotpUtil
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A passkey answers the MFA step of a sign-in whose first factor was not multi-factor (ADR-34). */
class PasskeySecondFactorTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val sessions = FakeSessionRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val tokenPort = FakeTokenPort()
    private val mfaRepository = FakeMfaRepository()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val relyingParty = FakeRelyingPartyAdapter()
    private val encryptionService = EncryptionService("test-secret-key-32-chars-minimum-len")
    private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)

    private val acme =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            securityConfig = SecurityConfig(mfaPolicy = "required"),
            passkeysEnabled = true,
        )

    private fun user(
        id: Int,
        name: String,
    ) = User(
        id = UserId(id),
        tenantId = acme.id,
        username = name,
        email = "$name@acme.com",
        fullName = name,
        passwordHash = hasher.hash("correct-horse"),
        enabled = true,
        emailVerified = true,
    )

    private val alice = user(10, "alice")
    private val bob = user(11, "bob")

    @BeforeTest
    fun reset() {
        tenants.clear()
        users.clear()
        apps.clear()
        authCodes.clear()
        sessions.clear()
        mfaRepository.clear()
        passkeys.clear()
        auditLog.clear()
        tokenPort.reset()
        relyingParty.throwOnFinishAssertion = null
        tenants.add(acme)
        users.add(alice)
        users.add(bob)
        apps.add(
            Application(
                id = ApplicationId(1),
                tenantId = acme.id,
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

    private val challenges = com.kauth.fakes.FakeWebAuthnChallengeRepository()

    private fun ApplicationTestBuilder.setUp(
        mfaRateLimiter: InMemoryRateLimiter = limiter,
        startLimiter: InMemoryRateLimiter = limiter,
        secondFactorStartLimiter: InMemoryRateLimiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60),
    ) {
        challenges.clear()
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
                    loginRateLimiter = limiter,
                    registerRateLimiter = limiter,
                    tokenRateLimiter = limiter,
                    encryptionService = encryptionService,
                    translationPort = EnglishOnlyTranslation(),
                    mfaService = MfaService(mfaRepository, users, tenants, hasher, auditLog, passkeys = passkeys),
                    mfaRateLimiter = mfaRateLimiter,
                    webAuthnService =
                        WebAuthnService(
                            recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(),
                            secondFactorStartLimiter = secondFactorStartLimiter,
                            startLimiter = startLimiter,
                            challenges = challenges,
                            credentialRepository = passkeys,
                            relyingParty = relyingParty,
                            secretKey = "test-secret-key-32-chars-minimum-len",
                            auditLog = auditLog,
                            userRepository = users,
                        ),
                    passkeyRateLimiter = limiter,
                )
            }
        }
    }

    private fun authContextCookie(): String =
        encryptionService.signCookie(
            listOf(
                "code",
                "spa-app",
                "https://app.example.com/callback",
                "openid",
                "xyz",
                "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                "S256",
                "",
                System.currentTimeMillis().toString(),
            ).joinToString("|"),
        )

    /** A browser's cookie jar, enough for this flow: the response's cookies replace the request's. */
    private class Browser(
        val client: HttpClient,
        val cookies: MutableMap<String, String>,
    ) {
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

        suspend fun postJson(
            path: String,
            body: String,
        ): HttpResponse =
            client
                .post(path) {
                    header("Cookie", header())
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }.also(::remember)
    }

    private fun ApplicationTestBuilder.browser(): Browser =
        Browser(createClient { followRedirects = false }, mutableMapOf("KOTAUTH_AUTH_CONTEXT" to authContextCookie()))

    private suspend fun Browser.signInWithPassword() =
        post("/t/acme/authorize", mapOf("username" to "alice", "password" to "correct-horse"))

    private suspend fun Browser.startPasskey() = postJson("/t/acme/mfa-challenge/passkey/start", "{}")

    /** An assertion whose clientDataJSON signs [challenge], the fake relying party's by default. */
    private suspend fun Browser.finishPasskey(
        challenge: String = FakeRelyingPartyAdapter.CANNED_CHALLENGE,
        path: String = "/t/acme/mfa-challenge/passkey/finish",
    ): HttpResponse {
        val clientData =
            java.util.Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString("""{"type":"webauthn.get","challenge":"$challenge"}""".toByteArray())
        val id = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID
        return postJson(path, """{"credential":{"id":"$id","response":{"clientDataJSON":"$clientData"}}}""")
    }

    private fun HttpResponse.json() =
        Json.parseToJsonElement(kotlinx.coroutines.runBlocking { bodyAsText() }).jsonObject

    private fun passkeyFor(
        owner: UserId,
        credentialId: String = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID,
    ) = passkeys.save(
        WebAuthnCredential(
            userId = owner,
            tenantId = acme.id,
            credentialId = credentialId,
            publicKeyCose = ByteArray(4),
            signCounter = 0,
            aaguid = null,
            transports = emptyList(),
            name = "Phone",
            backupEligible = true,
            backupState = true,
            createdAt = Instant.now().minusSeconds(3600),
            lastUsedAt = null,
        ),
    )

    private fun enrollAuthenticator(): String {
        val secret = TotpUtil.generateSecret()
        mfaRepository.saveEnrollment(
            MfaEnrollment(userId = alice.id!!, tenantId = acme.id, secret = secret, verified = true),
        )
        return secret
    }

    private fun issuedAmr() = authCodes.all().single().amr

    @Test
    fun `a passkey-only user on a required workspace confirms a password sign-in with their passkey`() =
        testApplication {
            setUp()
            passkeyFor(alice.id!!)
            val browser = browser()

            assertEquals("/t/acme/mfa-challenge", browser.signInWithPassword().headers["Location"])
            assertTrue(authCodes.all().isEmpty(), "A password alone issues nothing")

            val page = browser.get("/t/acme/mfa-challenge").bodyAsText()
            assertTrue(page.contains("Confirm with your passkey"), page)
            assertFalse(page.contains("id=\"code\""), "No code form for a user without an authenticator app")
            assertTrue(page.contains("data-passkey-mode=\"second-factor\""))

            val options = browser.startPasskey()
            assertEquals(HttpStatusCode.OK, options.status)
            assertEquals(
                listOf(listOf(FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID)),
                relyingParty.secondFactorAllowLists,
            )

            val finish = browser.finishPasskey()
            assertEquals(HttpStatusCode.OK, finish.status)
            val redirect = finish.json()["redirect_url"]!!.jsonPrimitive.content
            assertTrue(redirect.startsWith("https://app.example.com/callback?code="), redirect)
            assertEquals(listOf("pwd", "swk", "mfa"), issuedAmr())
            assertTrue(AuthMethods.isMultiFactor(issuedAmr()))
            assertFalse(MFA_PENDING_COOKIE in browser.cookies, "The pending sign-in is spent")
            assertTrue(auditLog.events.any { it.eventType == AuditEventType.MFA_CHALLENGE_SUCCESS })
        }

    @Test
    fun `under an optional policy a passkey-only user's password sign-in owes nothing, as before`() =
        testApplication {
            tenants.update(acme.copy(securityConfig = SecurityConfig(mfaPolicy = "optional")))
            setUp()
            passkeyFor(alice.id!!)

            val response = browser().signInWithPassword()

            assertTrue(response.headers["Location"].orEmpty().startsWith("https://app.example.com/callback?code="))
            assertEquals(listOf("pwd"), issuedAmr())
        }

    @Test
    fun `under an optional policy a client asking for multi-factor gets the passkey step`() =
        testApplication {
            tenants.update(acme.copy(securityConfig = SecurityConfig(mfaPolicy = "optional")))
            setUp()
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.cookies.remove("KOTAUTH_AUTH_CONTEXT")
            val multiFactor = "&acr_values=" + java.net.URLEncoder.encode(AuthMethods.ACR_MULTI_FACTOR, "UTF-8")
            assertEquals(HttpStatusCode.OK, browser.get(authorizeUrl + multiFactor).status)

            assertEquals("/t/acme/mfa-challenge", browser.signInWithPassword().headers["Location"])
            assertTrue(authCodes.all().isEmpty())
            browser.startPasskey()
            assertEquals(HttpStatusCode.OK, browser.finishPasskey().status)
            assertEquals(listOf("pwd", "swk", "mfa"), issuedAmr())
        }

    private val authorizeUrl =
        "/t/acme/authorize?response_type=code&client_id=spa-app" +
            "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback&scope=openid" +
            "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256"

    @Test
    fun `another user's credential is refused and no code is issued`() =
        testApplication {
            setUp()
            passkeyFor(alice.id!!, credentialId = "alice-phone")
            passkeyFor(bob.id!!)
            val browser = browser()
            browser.signInWithPassword()
            browser.startPasskey()

            val finish = browser.finishPasskey()

            assertEquals(HttpStatusCode.BadRequest, finish.status)
            assertEquals("CredentialNotFound", finish.json()["error"]!!.jsonPrimitive.content)
            assertTrue(authCodes.all().isEmpty())
            assertTrue(MFA_PENDING_COOKIE in browser.cookies, "The user stays on the challenge")
            assertEquals(HttpStatusCode.OK, browser.get("/t/acme/mfa-challenge").status)
        }

    @Test
    fun `a failed assertion leaves the user on the challenge and a retry can still pass`() =
        testApplication {
            setUp()
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.signInWithPassword()
            browser.startPasskey()
            relyingParty.throwOnFinishAssertion = "cancelled"

            assertEquals(HttpStatusCode.BadRequest, browser.finishPasskey().status)
            assertTrue(authCodes.all().isEmpty())
            assertTrue(auditLog.events.any { it.eventType == AuditEventType.MFA_CHALLENGE_FAILED })

            relyingParty.throwOnFinishAssertion = null
            assertEquals(HttpStatusCode.BadRequest, browser.finishPasskey().status, "The used challenge is gone")
            browser.startPasskey()
            assertEquals(HttpStatusCode.OK, browser.finishPasskey().status)
        }

    @Test
    fun `a finish without a pending sign-in is refused`() =
        testApplication {
            setUp()
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.signInWithPassword()
            browser.startPasskey()
            browser.cookies.remove(MFA_PENDING_COOKIE)

            val finish = browser.finishPasskey()

            assertEquals(HttpStatusCode.Unauthorized, finish.status)
            assertTrue(authCodes.all().isEmpty())
            assertEquals(HttpStatusCode.Unauthorized, browser.startPasskey().status)
        }

    @Test
    fun `a finish with an expired pending sign-in is refused`() =
        testApplication {
            setUp()
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.signInWithPassword()
            browser.startPasskey()
            val stale = System.currentTimeMillis() - (MFA_PENDING_TTL_SECONDS + 1) * 1000
            browser.cookies[MFA_PENDING_COOKIE] = encryptionService.signCookie("10|acme|$stale|pwd")

            assertEquals(HttpStatusCode.Unauthorized, browser.finishPasskey().status)
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `a challenge started for one pending user cannot finish another's`() =
        testApplication {
            setUp()
            passkeyFor(alice.id!!)
            passkeyFor(bob.id!!, credentialId = "bob-phone")
            val browser = browser()
            browser.signInWithPassword()
            browser.startPasskey()
            browser.cookies[MFA_PENDING_COOKIE] =
                encryptionService.signCookie("11|acme|${System.currentTimeMillis()}|pwd")

            val finish = browser.finishPasskey()

            assertEquals(HttpStatusCode.BadRequest, finish.status)
            assertEquals("InvalidChallenge", finish.json()["error"]!!.jsonPrimitive.content)
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `a replayed challenge is refused`() =
        testApplication {
            setUp()
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.signInWithPassword()
            browser.startPasskey()
            val captured = browser.cookies.toMap()

            assertEquals(HttpStatusCode.OK, browser.finishPasskey().status)
            assertEquals(1, authCodes.all().size)

            browser.cookies.clear()
            browser.cookies.putAll(captured)
            val replay = browser.finishPasskey()

            assertEquals(HttpStatusCode.BadRequest, replay.status)
            assertEquals("InvalidChallenge", replay.json()["error"]!!.jsonPrimitive.content)
            assertEquals(1, authCodes.all().size, "No second code")
        }

    @Test
    fun `with the per-IP passkey bucket exhausted the second-factor start still works`() =
        testApplication {
            setUp(startLimiter = InMemoryRateLimiter(maxRequests = 0, windowSeconds = 60))
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.signInWithPassword()

            assertEquals(HttpStatusCode.OK, browser.startPasskey().status)
            assertEquals(1, challenges.all.size)
        }

    @Test
    fun `starts past the per-user limit answer 429 and store no challenge`() =
        testApplication {
            setUp(secondFactorStartLimiter = InMemoryRateLimiter(maxRequests = 1, windowSeconds = 300))
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.signInWithPassword()
            assertEquals(HttpStatusCode.OK, browser.startPasskey().status)

            val limited = browser.startPasskey()

            assertEquals(HttpStatusCode.TooManyRequests, limited.status)
            assertEquals("RateLimited", limited.json()["error"]!!.jsonPrimitive.content)
            assertEquals(1, challenges.all.size, "the limited start stored nothing")
        }

    @Test
    fun `wrong codes and passkey answers spend one shared budget`() =
        testApplication {
            setUp(mfaRateLimiter = InMemoryRateLimiter(maxRequests = 3, windowSeconds = 60))
            enrollAuthenticator()
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.signInWithPassword()

            repeat(3) {
                assertEquals(
                    HttpStatusCode.Unauthorized,
                    browser.post("/t/acme/mfa-challenge", mapOf("code" to "000000")).status,
                )
            }
            browser.startPasskey()
            val finish = browser.finishPasskey()

            assertEquals(HttpStatusCode.TooManyRequests, finish.status)
            assertEquals("RateLimited", finish.json()["error"]!!.jsonPrimitive.content)
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `a pending sign-in from another workspace cannot start or finish a passkey step`() =
        testApplication {
            tenants.add(acme.copy(id = TenantId(2), slug = "globex"))
            setUp()
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.cookies[MFA_PENDING_COOKIE] =
                encryptionService.signCookie("10|globex|${System.currentTimeMillis()}|pwd")

            assertEquals(HttpStatusCode.Unauthorized, browser.startPasskey().status)
            assertEquals(HttpStatusCode.Unauthorized, browser.finishPasskey().status)
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `with passkeys off a passkey-only user is sent to set up an authenticator app as before`() =
        testApplication {
            tenants.update(acme.copy(passkeysEnabled = false))
            setUp()
            passkeyFor(alice.id!!)
            val browser = browser()

            assertEquals("/t/acme/mfa-enroll", browser.signInWithPassword().headers["Location"])
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `an authenticator-only user sees the code form alone and cannot start a passkey step`() =
        testApplication {
            setUp()
            val secret = enrollAuthenticator()
            val browser = browser()
            assertEquals("/t/acme/mfa-challenge", browser.signInWithPassword().headers["Location"])

            val page = browser.get("/t/acme/mfa-challenge").bodyAsText()
            assertTrue(page.contains("name=\"code\""))
            assertFalse(page.contains("passkey-confirm-btn"))
            assertEquals(HttpStatusCode.BadRequest, browser.startPasskey().status)

            val response = browser.post("/t/acme/mfa-challenge", mapOf("code" to TotpUtil.generateCode(secret)))
            assertTrue(response.headers["Location"].orEmpty().startsWith("https://app.example.com/callback?code="))
            assertEquals(listOf("pwd", "otp", "mfa"), issuedAmr())
        }

    @Test
    fun `a user with both factors is offered both and may answer with the passkey`() =
        testApplication {
            setUp()
            enrollAuthenticator()
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.signInWithPassword()

            val page = browser.get("/t/acme/mfa-challenge").bodyAsText()
            assertTrue(page.contains("name=\"code\""))
            assertTrue(page.contains("Use a passkey instead"))

            browser.startPasskey()
            assertEquals(HttpStatusCode.OK, browser.finishPasskey().status)
            assertEquals(listOf("pwd", "swk", "mfa"), issuedAmr())
        }

    @Test
    fun `a user with both factors may answer with the authenticator code`() =
        testApplication {
            setUp()
            val secret = enrollAuthenticator()
            passkeyFor(alice.id!!)
            val browser = browser()
            browser.signInWithPassword()

            val response = browser.post("/t/acme/mfa-challenge", mapOf("code" to TotpUtil.generateCode(secret)))

            assertTrue(response.headers["Location"].orEmpty().startsWith("https://app.example.com/callback?code="))
            assertEquals(listOf("pwd", "otp", "mfa"), issuedAmr())
        }

    @Test
    fun `a passkey-only user signs in with a recovery code at the challenge`() =
        testApplication {
            setUp()
            passkeyFor(alice.id!!)
            val mfa = MfaService(mfaRepository, users, tenants, hasher, auditLog, passkeys = passkeys)
            val codes = mfa.recoveryCodesForFirstPasskey(alice.id!!, acme.id)!!
            val browser = browser()
            browser.signInWithPassword()

            val page = browser.get("/t/acme/mfa-challenge").bodyAsText()
            assertTrue(page.contains("Use a recovery code instead"), page)
            assertTrue(page.contains("id=\"recovery-code\""))

            val response = browser.post("/t/acme/mfa-challenge", mapOf("code" to codes.first()))

            assertTrue(response.headers["Location"].orEmpty().startsWith("https://app.example.com/callback?code="))
            assertEquals(listOf("pwd", "otp", "mfa"), issuedAmr())
            assertEquals(MfaService.RECOVERY_CODE_COUNT - 1, mfa.recoveryCodesLeft(alice.id!!, acme.id))
        }

    @Test
    fun `an old recovery code is refused at the challenge once a passkey is revoked`() =
        testApplication {
            setUp()
            val passkey = passkeyFor(alice.id!!)
            val mfa = MfaService(mfaRepository, users, tenants, hasher, auditLog, passkeys = passkeys)
            val codes = mfa.recoveryCodesForFirstPasskey(alice.id!!, acme.id)!!
            enrollAuthenticator()
            val webAuthn =
                WebAuthnService(
                    secondFactorStartLimiter = limiter,
                    startLimiter = limiter,
                    challenges = challenges,
                    credentialRepository = passkeys,
                    relyingParty = relyingParty,
                    secretKey = "test-secret-key-32-chars-minimum-len",
                    auditLog = auditLog,
                    userRepository = users,
                    recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(mfaRepository, passkeys),
                )
            assertTrue(webAuthn.revoke(alice.id!!, passkey.id!!, acme.id) is WebAuthnResult.Success)
            val browser = browser()
            browser.signInWithPassword()

            val response = browser.post("/t/acme/mfa-challenge", mapOf("code" to codes.first()))

            assertTrue(response.headers["Location"].isNullOrEmpty(), "The old code signs nobody in")
            assertTrue(authCodes.all().isEmpty())
            assertTrue(response.bodyAsText().contains("name=\"code\""), "The challenge is shown again")
        }
}
