package com.kauth.adapter.web.auth

import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.domain.service.WebAuthnService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PasskeyAuthRoutesTest {
    private val encryptionService = EncryptionService("test-secret-key-32chars-long-xxxx")
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val credentialRepo = FakeWebAuthnCredentialRepository()
    private val relyingParty = FakeRelyingPartyAdapter()
    private val auditLog = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val sessions = FakeSessionRepository()
    private val roles = FakeRoleRepository()
    private val tokenPort = FakeTokenPort()
    private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)
    private val blockedLimiter = InMemoryRateLimiter(maxRequests = 0, windowSeconds = 60)
    private val challenges = com.kauth.fakes.FakeWebAuthnChallengeRepository()

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            passkeysEnabled = true,
        )

    private val alice =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@acme.dev",
            fullName = "Alice",
            passwordHash = hasher.hash("secret"),
            enabled = true,
        )

    private val seededCredential =
        WebAuthnCredential(
            id = 1L,
            userId = UserId(10),
            tenantId = TenantId(1),
            credentialId = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID,
            publicKeyCose = ByteArray(77) { it.toByte() },
            signCounter = 0L,
            aaguid = UUID.fromString("00000000-0000-0000-0000-000000000000"),
            transports = listOf("internal"),
            name = "Alice's Key",
            backupEligible = true,
            backupState = false,
            createdAt = Instant.now(),
            lastUsedAt = null,
        )

    private fun buildWebAuthnService(startLimiter: InMemoryRateLimiter = limiter) =
        WebAuthnService(
            recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(),
            secondFactorStartLimiter =
                com.kauth.infrastructure.InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60),
            startLimiter = startLimiter,
            challenges = challenges,
            credentialRepository = credentialRepo,
            relyingParty = relyingParty,
            secretKey = "test-secret-key-32chars-long-xxxx",
            auditLog = auditLog,
            userRepository = userRepo,
        )

    private fun buildOAuthService() =
        OAuthService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            applicationRepository = apps,
            sessionRepository = sessions,
            authCodeRepository = authCodes,
            tokenPort = tokenPort,
            passwordHasher = hasher,
            auditLog = auditLog,
        )

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        credentialRepo.clear()
        auditLog.clear()
        apps.clear()
        authCodes.clear()
        sessions.clear()
        roles.clear()
        tenantRepo.add(tenant)
        userRepo.add(alice)
        credentialRepo.save(seededCredential)
        relyingParty.throwOnFinishAssertion = null
        challenges.clear()
    }

    private val mfaRepository = com.kauth.fakes.FakeMfaRepository()

    private fun appBlock(
        rateLimiter: InMemoryRateLimiter = limiter,
        mfa: com.kauth.domain.service.MfaService? = null,
        startLimiter: InMemoryRateLimiter = limiter,
    ): io.ktor.server.application.Application.() -> Unit =
        {
            install(ContentNegotiation) { json() }
            routing {
                authRoutes(
                    authService =
                        com.kauth.domain.service.AuthService(
                            userRepository = userRepo,
                            tenantRepository = tenantRepo,
                            passwordHasher = hasher,
                            auditLog = auditLog,
                            identifierResolver = UserIdentifierResolver(userRepo),
                            collisionCheck =
                                com.kauth.domain.service
                                    .IdentifierCollisionCheck(userRepo),
                        ),
                    oauthService = buildOAuthService(),
                    tenantRepository = tenantRepo,
                    loginRateLimiter = limiter,
                    registerRateLimiter = limiter,
                    tokenRateLimiter = limiter,
                    credentialFlowService =
                        com.kauth.domain.service.CredentialFlowService(
                            userRepository = userRepo,
                            tenantRepository = tenantRepo,
                            sessionRepository = sessions,
                            passwordHasher = hasher,
                            auditLog = auditLog,
                            evTokenRepo = com.kauth.fakes.FakeEmailVerificationTokenRepository(),
                            prTokenRepo = com.kauth.fakes.FakePasswordResetTokenRepository(),
                            emailPort = com.kauth.fakes.FakeEmailPort(),
                            passwordPolicy = com.kauth.fakes.FakePasswordPolicyPort(),
                            emailScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
                        ),
                    encryptionService = encryptionService,
                    translationPort = EnglishOnlyTranslation(),
                    webAuthnService = buildWebAuthnService(startLimiter),
                    passkeyRateLimiter = rateLimiter,
                    mfaService = mfa,
                )
            }
        }

    // =========================================================================
    // POST /passkeys/authenticate/start
    // =========================================================================

    @Test
    fun `starts past the per-IP limit answer 429 and store no challenge`() =
        testApplication {
            application(appBlock(startLimiter = InMemoryRateLimiter(maxRequests = 2, windowSeconds = 60)))
            relyingParty.nextAssertionChallenges.addAll(listOf("YzE", "YzI", "YzM"))
            repeat(2) {
                assertEquals(HttpStatusCode.OK, client.post("/t/acme/passkeys/authenticate/start").status)
            }

            val limited = client.post("/t/acme/passkeys/authenticate/start")

            assertEquals(HttpStatusCode.TooManyRequests, limited.status)
            assertEquals("60", limited.headers[HttpHeaders.RetryAfter])
            assertTrue(
                limited.headers
                    .getAll(HttpHeaders.SetCookie)
                    .orEmpty()
                    .none { it.startsWith("KOTAUTH_PASSKEY_AUTH=") },
            )
            assertEquals(2, challenges.all.size, "the limited start stored nothing")
        }

    @Test
    fun `the sign-in page still renders and signs in with a password while starts are limited`() =
        testApplication {
            application(appBlock(startLimiter = blockedLimiter))
            addSpaApp()
            val browser =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            assertEquals(HttpStatusCode.TooManyRequests, browser.post("/t/acme/passkeys/authenticate/start").status)

            val page =
                browser.get(
                    "/t/acme/authorize?response_type=code&client_id=spa-app&scope=openid" +
                        "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback",
                )
            assertEquals(HttpStatusCode.OK, page.status)
            val html = page.bodyAsText()
            assertTrue("name=\"password\"" in html && "data-passkey-mode=\"login\"" in html)

            val signIn =
                browser.post("/t/acme/authorize") {
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody("username=alice&password=secret")
                }
            assertEquals(HttpStatusCode.Found, signIn.status)
            assertTrue(signIn.headers[HttpHeaders.Location]!!.startsWith("https://app.example.com/callback?code="))
            assertTrue(challenges.all.isEmpty())
        }

    @Test
    fun `POST passkeys authenticate start returns options and sets challenge cookie`() =
        testApplication {
            application(appBlock())
            val response = client.post("/t/acme/passkeys/authenticate/start")
            assertEquals(HttpStatusCode.OK, response.status)
            val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
            assertNotNull(body["publicKey"], "Response must contain publicKey field")
            val setCookie = response.headers[HttpHeaders.SetCookie].orEmpty()
            assertTrue(setCookie.contains("KOTAUTH_PASSKEY_AUTH="), "Must set KOTAUTH_PASSKEY_AUTH cookie")
        }

    @Test
    fun `POST passkeys authenticate start returns 400 when passkeys disabled for tenant`() =
        testApplication {
            tenantRepo.clear()
            tenantRepo.add(tenant.copy(passkeysEnabled = false))
            application(appBlock())
            val response = client.post("/t/acme/passkeys/authenticate/start")
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }

    // =========================================================================
    // POST /passkeys/authenticate/finish
    // =========================================================================

    @Test
    fun `POST passkeys authenticate finish returns 400 when challenge cookie missing`() =
        testApplication {
            application(appBlock())
            val response =
                client.post("/t/acme/passkeys/authenticate/finish") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"credential":{"type":"public-key","id":"${FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID}"}}""",
                    )
                }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("InvalidChallenge", body["error"]?.jsonPrimitive?.content)
        }

    @Test
    fun `POST passkeys authenticate finish returns 429 when rate limited`() =
        testApplication {
            application(appBlock(rateLimiter = blockedLimiter))
            // Obtain a valid challenge cookie first via start
            val startClient = createClient { install(HttpCookies) }
            startClient.post("/t/acme/passkeys/authenticate/start")

            val response =
                startClient.post("/t/acme/passkeys/authenticate/finish") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"credential":{"type":"public-key","id":"${FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID}"}}""",
                    )
                }
            assertEquals(HttpStatusCode.TooManyRequests, response.status)
        }

    @Test
    fun `POST passkeys authenticate finish happy path returns user_id when no OAuth context`() =
        testApplication {
            application(appBlock())
            val cookieClient =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            cookieClient.post("/t/acme/passkeys/authenticate/start")
            val response =
                cookieClient.post("/t/acme/passkeys/authenticate/finish") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"credential":{"type":"public-key","id":"${FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID}"}}""",
                    )
                }
            assertEquals(HttpStatusCode.OK, response.status)
            val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("10", body["user_id"]?.jsonPrimitive?.content)
        }

    private fun credentialSigning(challenge: String): String {
        val clientData =
            java.util.Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString("""{"type":"webauthn.get","challenge":"$challenge"}""".toByteArray())
        return """{"credential":{"type":"public-key","id":"${FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID}",""" +
            """"response":{"clientDataJSON":"$clientData"}}}"""
    }

    @Test
    fun `finish verifies against the challenge the authenticator signed when several are pending`() =
        testApplication {
            // The sign-in page's autofill and its button, or two open tabs, each start a ceremony.
            application(appBlock())
            val cookieClient = createClient { install(HttpCookies) }
            relyingParty.nextAssertionChallenges.addAll(listOf("Y2hhbGxlbmdlLWE", "Y2hhbGxlbmdlLWI"))
            cookieClient.post("/t/acme/passkeys/authenticate/start")
            cookieClient.post("/t/acme/passkeys/authenticate/start")

            val response =
                cookieClient.post("/t/acme/passkeys/authenticate/finish") {
                    contentType(ContentType.Application.Json)
                    setBody(credentialSigning("Y2hhbGxlbmdlLWE"))
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue("Y2hhbGxlbmdlLWE" in relyingParty.verifiedAssertionRequests.single())
        }

    @Test
    fun `a challenge used for sign-in is dropped while the others stay pending`() =
        testApplication {
            application(appBlock())
            val cookieClient = createClient { install(HttpCookies) }
            relyingParty.nextAssertionChallenges.addAll(listOf("Y2hhbGxlbmdlLWE", "Y2hhbGxlbmdlLWI"))
            cookieClient.post("/t/acme/passkeys/authenticate/start")
            cookieClient.post("/t/acme/passkeys/authenticate/start")
            relyingParty.queueAssertion()
            relyingParty.queueAssertion(FakeRelyingPartyAdapter.DEFAULT_ASSERTION_RESULT.copy(newSignCounter = 2L))

            listOf("Y2hhbGxlbmdlLWE", "Y2hhbGxlbmdlLWI", "Y2hhbGxlbmdlLWE").forEach { challenge ->
                cookieClient.post("/t/acme/passkeys/authenticate/finish") {
                    contentType(ContentType.Application.Json)
                    setBody(credentialSigning(challenge))
                }
            }

            val verified = relyingParty.verifiedAssertionRequests
            assertTrue("Y2hhbGxlbmdlLWE" in verified[0])
            assertTrue("Y2hhbGxlbmdlLWI" in verified[1])
            assertTrue(
                verified.size == 2,
                "a spent challenge must not reach verification again, got $verified",
            )
        }

    @Test
    fun `a signed challenge cookie the server holds no record of is refused`() =
        testApplication {
            application(appBlock())
            val forged =
                encryptionService.signCookie(
                    java.util.Base64
                        .getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(FakeRelyingPartyAdapter.CANNED_ASSERTION_REQUEST_JSON.toByteArray()),
                )

            val response =
                client.post("/t/acme/passkeys/authenticate/finish") {
                    header(HttpHeaders.Cookie, "KOTAUTH_PASSKEY_AUTH=$forged")
                    contentType(ContentType.Application.Json)
                    setBody(credentialSigning(FakeRelyingPartyAdapter.CANNED_CHALLENGE))
                }

            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertTrue(relyingParty.verifiedAssertionRequests.isEmpty())
        }

    @Test
    fun `a replayed finish with the same cookie and assertion is refused`() =
        testApplication {
            application(appBlock())
            val start = client.post("/t/acme/passkeys/authenticate/start")
            val cookie =
                start.headers
                    .getAll(HttpHeaders.SetCookie)!!
                    .single { it.startsWith("KOTAUTH_PASSKEY_AUTH=") }
                    .substringBefore(';')
            val finish = {
                kotlinx.coroutines.runBlocking {
                    client.post("/t/acme/passkeys/authenticate/finish") {
                        header(HttpHeaders.Cookie, cookie)
                        contentType(ContentType.Application.Json)
                        setBody(credentialSigning(FakeRelyingPartyAdapter.CANNED_CHALLENGE))
                    }
                }
            }

            assertEquals(HttpStatusCode.OK, finish().status)
            val replay = finish()

            assertEquals(HttpStatusCode.BadRequest, replay.status)
            assertEquals(
                "InvalidChallenge",
                Json
                    .parseToJsonElement(replay.bodyAsText())
                    .jsonObject["error"]
                    ?.jsonPrimitive
                    ?.content,
            )
            assertEquals(1, relyingParty.verifiedAssertionRequests.size, "the replay never reached verification")
        }

    @Test
    fun `only the three most recent challenges stay pending`() =
        testApplication {
            application(appBlock())
            val cookieClient = createClient { install(HttpCookies) }
            val challenges = listOf("YzE", "YzI", "YzM", "YzQ")
            relyingParty.nextAssertionChallenges.addAll(challenges)
            repeat(challenges.size) { cookieClient.post("/t/acme/passkeys/authenticate/start") }

            cookieClient.post("/t/acme/passkeys/authenticate/finish") {
                contentType(ContentType.Application.Json)
                setBody(credentialSigning("YzE"))
            }

            // The oldest fell out, so verification gets the newest request and refuses the signature.
            assertTrue("YzQ" in relyingParty.verifiedAssertionRequests.single())
        }

    @Test
    fun `POST passkeys authenticate finish returns 400 on counter replay`() =
        testApplication {
            // Seed credential with high counter (100), DEFAULT_ASSERTION_RESULT returns counter=1
            credentialRepo.clear()
            credentialRepo.save(seededCredential.copy(signCounter = 100L))
            application(appBlock())
            val cookieClient =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            cookieClient.post("/t/acme/passkeys/authenticate/start")
            val response =
                cookieClient.post("/t/acme/passkeys/authenticate/finish") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"credential":{"type":"public-key","id":"${FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID}"}}""",
                    )
                }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("CounterReplayDetected", body["error"]?.jsonPrimitive?.content)
        }

    @Test
    fun `POST passkeys authenticate finish returns 400 on tenant mismatch`() =
        testApplication {
            // Seed credential belonging to a different tenant
            credentialRepo.clear()
            credentialRepo.save(seededCredential.copy(tenantId = TenantId(999)))
            application(appBlock())
            val cookieClient =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            cookieClient.post("/t/acme/passkeys/authenticate/start")
            val response =
                cookieClient.post("/t/acme/passkeys/authenticate/finish") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"credential":{"type":"public-key","id":"${FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID}"}}""",
                    )
                }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("TenantMismatch", body["error"]?.jsonPrimitive?.content)
        }

    @Test
    fun `POST passkeys authenticate finish returns 400 when user disabled`() =
        testApplication {
            userRepo.clear()
            userRepo.add(alice.copy(enabled = false))
            application(appBlock())
            val cookieClient =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            cookieClient.post("/t/acme/passkeys/authenticate/start")
            val response =
                cookieClient.post("/t/acme/passkeys/authenticate/finish") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"credential":{"type":"public-key","id":"${FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID}"}}""",
                    )
                }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("UserDisabled", body["error"]?.jsonPrimitive?.content)
        }

    @Test
    fun `POST passkeys authenticate finish with OAuth context redirects to authorization code`() =
        testApplication {
            application(appBlock())
            val redirectUrl = finishWithOAuthContext()
            assertTrue(
                redirectUrl.startsWith("https://app.example.com/callback?code="),
                "Expected redirect_url to callback with code, got: $redirectUrl",
            )

            assertNotNull(userRepo.findById(UserId(10), TenantId(1))!!.lastLoginAt, "A passkey sign-in is recorded")
        }

    @Test
    fun `a verified passkey counts as both factors even when the user has TOTP`() =
        testApplication {
            mfaRepository.clear()
            enrollTotp()
            application(appBlock(mfa = mfaService()))
            val redirectUrl = finishWithOAuthContext()
            assertTrue(
                redirectUrl.startsWith("https://app.example.com/callback?code="),
                "A passkey with user verification needs no TOTP, got: $redirectUrl",
            )
        }

    @Test
    fun `a passkey without user verification still owes the TOTP challenge`() =
        testApplication {
            mfaRepository.clear()
            enrollTotp()
            relyingParty.queueAssertion(FakeRelyingPartyAdapter.DEFAULT_ASSERTION_RESULT.copy(userVerified = false))
            application(appBlock(mfa = mfaService()))
            assertEquals("/t/acme/mfa-challenge", finishWithOAuthContext())
            assertTrue(authCodes.all().isEmpty(), "No code may be issued before the second factor")

            assertNull(userRepo.findById(UserId(10), TenantId(1))!!.lastLoginAt, "Not until the second factor")
        }

    private fun mfaService() =
        com.kauth.domain.service
            .MfaService(mfaRepository, userRepo, tenantRepo, hasher, auditLog)

    private fun enrollTotp() {
        mfaRepository.saveEnrollment(
            com.kauth.domain.model.MfaEnrollment(
                userId = alice.id!!,
                tenantId = tenant.id,
                secret = "secret",
                verified = true,
            ),
        )
    }

    private fun addSpaApp() {
        apps.add(
            com.kauth.domain.model.Application(
                id =
                    com.kauth.domain.model
                        .ApplicationId(1),
                tenantId = TenantId(1),
                clientId = "spa-app",
                name = "SPA",
                description = null,
                accessType = com.kauth.domain.model.AccessType.CONFIDENTIAL,
                enabled = true,
                redirectUris = listOf("https://app.example.com/callback"),
                grantTypes =
                    com.kauth.domain.model.GrantType
                        .defaultsFor(com.kauth.domain.model.AccessType.CONFIDENTIAL),
            ),
        )
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.finishWithOAuthContext(): String {
        addSpaApp()
        val plainClient = createClient { followRedirects = false }
        val startResponse = plainClient.post("/t/acme/passkeys/authenticate/start")
        val challengeCookieValue =
            startResponse.headers[HttpHeaders.SetCookie]
                .orEmpty()
                .substringAfter("KOTAUTH_PASSKEY_AUTH=")
                .substringBefore(";")
        val oauthCookieValue =
            buildAuthContextCookieValue(
                params =
                    AuthView.OAuthParams(
                        responseType = "code",
                        clientId = "spa-app",
                        redirectUri = "https://app.example.com/callback",
                        scope = "openid",
                    ),
                encryptionService = encryptionService,
            )
        val response =
            plainClient.post("/t/acme/passkeys/authenticate/finish") {
                contentType(ContentType.Application.Json)
                setBody(
                    """{"credential":{"type":"public-key","id":"${FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID}"}}""",
                )
                header(
                    "Cookie",
                    "KOTAUTH_PASSKEY_AUTH=$challengeCookieValue; KOTAUTH_AUTH_CONTEXT=$oauthCookieValue",
                )
            }
        assertEquals(HttpStatusCode.OK, response.status)
        val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        return body["redirect_url"]?.jsonPrimitive?.content.orEmpty()
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /**
     * Builds a signed KOTAUTH_AUTH_CONTEXT cookie value carrying the given OAuth params.
     * Mirrors the encoding performed by [AuthHelpers.setAuthContextCookie].
     */
    private fun buildAuthContextCookieValue(
        params: AuthView.OAuthParams,
        encryptionService: EncryptionService,
    ): String {
        val payload =
            listOf(
                params.responseType ?: "",
                params.clientId ?: "",
                params.redirectUri ?: "",
                params.scope ?: "",
                params.state ?: "",
                params.codeChallenge ?: "",
                params.codeChallengeMethod ?: "",
                params.nonce ?: "",
                System.currentTimeMillis().toString(),
                "", // otpChallengeId
                "", // otpEmail
                params.resources.joinToString(","),
            ).joinToString("|")
        return encryptionService.signCookie(payload)
    }
}
