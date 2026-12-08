package com.kauth.adapter.web

import com.kauth.adapter.web.auth.authRoutes
import com.kauth.config.StaticSocialProviderResolver
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventSets
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.BrokeredReferenceHasher
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Session
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.port.SocialUserProfile
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.EmailOtpService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.ImpersonationService
import com.kauth.domain.service.JitProvisioningService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.SocialLoginService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.domain.service.WebAuthnService
import com.kauth.domain.util.sha256Hex
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailOtpChallengeRepository
import com.kauth.fakes.FakeEmailOtpLockoutRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordPolicyPort
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeSocialAccountRepository
import com.kauth.fakes.FakeSocialProviderPort
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnChallengeRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.fakes.fakeRecoveryCodes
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
import io.ktor.http.encodeURLParameter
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
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every first-factor sign-in flow ends in one of [AuditEventSets.SIGN_IN_COMPLETED], so the console's
 * sign-in counts miss none of them. Each test drives a flow through its route and reads the audit log.
 */
class SignInCompletionEventsTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val sessions = FakeSessionRepository()
    private val roles = FakeRoleRepository()
    private val resources = FakeResourceServerRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val emails = FakeEmailPort()
    private val tokenPort = FakeTokenPort()
    private val evTokens = FakeEmailVerificationTokenRepository()
    private val prTokens = FakePasswordResetTokenRepository()
    private val passwordPolicy = FakePasswordPolicyPort()
    private val challenges = FakeEmailOtpChallengeRepository()
    private val credentials = FakeWebAuthnCredentialRepository()
    private val relyingParty = FakeRelyingPartyAdapter()
    private val passkeyChallenges = FakeWebAuthnChallengeRepository()
    private val socialAccounts = FakeSocialAccountRepository()
    private val identityProviders = FakeIdentityProviderRepository()
    private val google = FakeSocialProviderPort(ProviderKey.GOOGLE)
    private val mfaRepository = FakeMfaRepository()
    private val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
    private val challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
    private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)
    private val secret = "test-secret-key-32-chars-minimum-len"
    private val encryptionService = EncryptionService(secret)

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            smtpEnabled = true,
            smtpHost = "smtp.example.com",
            smtpPort = 587,
            smtpUsername = "noreply@acme.com",
            smtpPassword = "secret",
            smtpFromAddress = "noreply@acme.com",
            smtpFromName = "Acme",
            passkeysEnabled = true,
            securityConfig = SecurityConfig(magicLinkEnabled = true, emailOtpLoginEnabled = true),
        )

    private val alice =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@acme.com",
            fullName = "Alice",
            passwordHash = hasher.hash("secret"),
            enabled = true,
            emailVerified = true,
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

    @BeforeTest
    fun reset() {
        tenants.clear()
        users.clear()
        apps.clear()
        authCodes.clear()
        sessions.clear()
        roles.clear()
        resources.clear()
        auditLog.clear()
        emails.clear()
        tokenPort.reset()
        passkeyChallenges.clear()
        mfaRepository.clear()
        google.clear()
        tenants.add(tenant)
        users.add(alice)
        apps.add(spaApp)
        identityProviders.seed(TenantId(1), "google")
        credentials.save(
            WebAuthnCredential(
                id = 1L,
                userId = alice.id!!,
                tenantId = tenant.id,
                credentialId = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID,
                publicKeyCose = ByteArray(77) { it.toByte() },
                signCounter = 0L,
                aaguid = UUID.fromString("00000000-0000-0000-0000-000000000000"),
                transports = listOf("internal"),
                name = "Alice's key",
                backupEligible = true,
                backupState = false,
                createdAt = Instant.now(),
                lastUsedAt = null,
            ),
        )
    }

    private fun credentialFlowService() =
        CredentialFlowService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = sessions,
            passwordHasher = hasher,
            auditLog = auditLog,
            evTokenRepo = evTokens,
            prTokenRepo = prTokens,
            emailPort = emails,
            passwordPolicy = passwordPolicy,
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    private fun authService() =
        AuthService(
            userRepository = users,
            tenantRepository = tenants,
            passwordHasher = hasher,
            auditLog = auditLog,
            identifierResolver = UserIdentifierResolver(users),
            collisionCheck = IdentifierCollisionCheck(users),
        )

    private fun oauthService() =
        OAuthService(
            tenantRepository = tenants,
            userRepository = users,
            applicationRepository = apps,
            sessionRepository = sessions,
            authCodeRepository = authCodes,
            tokenPort = tokenPort,
            passwordHasher = hasher,
            auditLog = auditLog,
            resourceServerRepository = resources,
        )

    private fun emailOtpService() =
        EmailOtpService(
            tenantRepository = tenants,
            userRepository = users,
            challengeRepository = challenges,
            lockoutRepository = FakeEmailOtpLockoutRepository(),
            applicationRepository = apps,
            authorizationCodeRepository = authCodes,
            emailPort = emails,
            auditLog = auditLog,
            resourceServerRepository = resources,
            roleRepository = roles,
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    private fun webAuthnService() =
        WebAuthnService(
            recoveryCodes = fakeRecoveryCodes(),
            secondFactorStartLimiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60),
            startLimiter = limiter,
            challenges = passkeyChallenges,
            credentialRepository = credentials,
            relyingParty = relyingParty,
            secretKey = secret,
            auditLog = auditLog,
            userRepository = users,
        )

    private fun socialLoginService() =
        SocialLoginService(
            identityProviderRepository = identityProviders,
            socialAccountRepository = socialAccounts,
            userRepository = users,
            tenantRepository = tenants,
            passwordHasher = hasher,
            auditLog = auditLog,
            providerResolver = StaticSocialProviderResolver(mapOf(ProviderKey.GOOGLE to google)),
            collisionCheck = IdentifierCollisionCheck(users),
            jitProvisioning =
                JitProvisioningService(
                    userRepository = users,
                    socialAccountRepository = socialAccounts,
                    auditLog = auditLog,
                    references = BrokeredReferenceHasher(secret),
                ),
        )

    private fun ApplicationTestBuilder.installRoutes() {
        application {
            install(ContentNegotiation) { json() }
            routing {
                authRoutes(
                    authService = authService(),
                    oauthService = oauthService(),
                    tenantRepository = tenants,
                    loginRateLimiter = limiter,
                    registerRateLimiter = limiter,
                    tokenRateLimiter = limiter,
                    credentialFlowService = credentialFlowService(),
                    encryptionService = encryptionService,
                    translationPort = EnglishOnlyTranslation(),
                    emailOtpService = emailOtpService(),
                    otpIpRateLimiter = limiter,
                    webAuthnService = webAuthnService(),
                    passkeyRateLimiter = limiter,
                    socialLoginService = socialLoginService(),
                    identityProviderRepository = identityProviders,
                    socialRateLimiter = limiter,
                    auditLogPort = auditLog,
                    mfaService = MfaService(mfaRepository, users, tenants, hasher, auditLog, passkeys = credentials),
                    mfaRateLimiter = limiter,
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
                "",
                challenge,
                "S256",
                "",
                System.currentTimeMillis().toString(),
            ).joinToString("|"),
        )

    /** A browser's cookie jar, enough for these flows: the response's cookies replace the request's. */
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

    private fun ApplicationTestBuilder.browser(withAuthContext: Boolean = true): Browser =
        Browser(
            createClient { followRedirects = false },
            if (withAuthContext) mutableMapOf("KOTAUTH_AUTH_CONTEXT" to authContextCookie()) else mutableMapOf(),
        )

    private fun codeFrom(location: String?): String {
        assertTrue(location.orEmpty().startsWith("https://app.example.com/callback?code="), "Location: $location")
        return location!!.substringAfter("code=").substringBefore("&")
    }

    private suspend fun Browser.exchange(code: String): HttpResponse =
        post(
            "/t/acme/protocol/openid-connect/token",
            mapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "client_id" to "spa-app",
                "redirect_uri" to "https://app.example.com/callback",
                "code_verifier" to verifier,
            ),
        )

    private suspend fun Browser.signInWithPassword() =
        post("/t/acme/authorize", mapOf("username" to "alice", "password" to "secret"))

    private fun sessionCreated() = auditLog.events.filter { it.eventType == AuditEventType.SESSION_CREATED }

    private fun assertOneSignIn(flow: String) {
        val created = sessionCreated()
        assertEquals(1, created.size, "$flow: ${auditLog.events.map { it.eventType }}")
        assertEquals(alice.id, created.single().userId)
        assertEquals(spaApp.id, created.single().clientId)
        assertTrue(created.single().eventType in AuditEventSets.SIGN_IN_COMPLETED)
    }

    private fun enrollTotp(): String {
        val secret = TotpUtil.generateSecret()
        mfaRepository.saveEnrollment(
            MfaEnrollment(userId = alice.id!!, tenantId = tenant.id, secret = secret, verified = true),
        )
        return secret
    }

    private fun requireMfa() {
        tenants.update(tenant.copy(securityConfig = tenant.securityConfig.copy(mfaPolicy = "required")))
    }

    private suspend fun Browser.finishPasskey(path: String): HttpResponse {
        val clientData =
            java.util.Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString(
                    """{"type":"webauthn.get","challenge":"${FakeRelyingPartyAdapter.CANNED_CHALLENGE}"}"""
                        .toByteArray(),
                )
        val id = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID
        return postJson(path, """{"credential":{"id":"$id","response":{"clientDataJSON":"$clientData"}}}""")
    }

    private fun HttpResponse.redirectUrl() =
        Json
            .parseToJsonElement(kotlinx.coroutines.runBlocking { bodyAsText() })
            .jsonObject["redirect_url"]!!
            .jsonPrimitive.content

    @Test
    fun `a password sign-in records one session`() =
        testApplication {
            installRoutes()
            val browser = browser()

            val signIn = browser.signInWithPassword()
            assertEquals(0, sessionCreated().size, "Not until the code is exchanged for a session")
            browser.exchange(codeFrom(signIn.headers["Location"]))

            assertOneSignIn("password")
        }

    @Test
    fun `an email code sign-in records one session`() =
        testApplication {
            installRoutes()
            val browser = browser()
            browser.post("/t/acme/email-otp/send", mapOf("email" to "alice@acme.com"))

            val verify = browser.post("/t/acme/email-otp/verify", mapOf("code" to emails.otps.single().code))
            browser.exchange(codeFrom(verify.headers["Location"]))

            assertOneSignIn("email code")
        }

    @Test
    fun `a magic link sign-in records one session`() =
        testApplication {
            installRoutes()
            credentialFlowService().initiateMagicLink(
                email = "alice@acme.com",
                tenantSlug = "acme",
                baseUrl = "http://localhost",
                ipAddress = null,
            )
            val link = emails.sent.single { it.type == "magic_link" }.url
            val browser = browser()

            val consume =
                browser.get(
                    "/t/acme/magic-link/consume?token=${link.substringAfter("?token=").substringBefore("&")}",
                )
            browser.exchange(codeFrom(consume.headers["Location"]))

            assertOneSignIn("magic link")
        }

    @Test
    fun `a passkey sign-in records one session`() =
        testApplication {
            installRoutes()
            val browser = browser()
            browser.postJson("/t/acme/passkeys/authenticate/start", "{}")

            val finish = browser.finishPasskey("/t/acme/passkeys/authenticate/finish")
            assertEquals(HttpStatusCode.OK, finish.status)
            browser.exchange(codeFrom(finish.redirectUrl()))

            assertOneSignIn("passkey")
        }

    @Test
    fun `a passkey call with no application waiting records no session`() =
        testApplication {
            installRoutes()
            val browser = browser(withAuthContext = false)
            browser.postJson("/t/acme/passkeys/authenticate/start", "{}")

            val finish = browser.finishPasskey("/t/acme/passkeys/authenticate/finish")

            assertEquals(HttpStatusCode.OK, finish.status)
            assertEquals(0, sessionCreated().size)
        }

    @Test
    fun `a social sign-in records one session`() =
        testApplication {
            installRoutes()
            google.profileToReturn =
                SocialUserProfile(
                    providerUserId = "google|10",
                    email = alice.email,
                    name = "Alice",
                    emailVerified = true,
                )
            val browser = browser(withAuthContext = false)
            val redirect =
                browser.get(
                    "/t/acme/auth/social/google/redirect?response_type=code&client_id=spa-app" +
                        "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback" +
                        "&code_challenge=$challenge&code_challenge_method=S256",
                )
            val state = redirect.headers["Location"]!!.substringAfter("state=").encodeURLParameter()

            val callback = browser.get("/t/acme/auth/social/google/callback?code=abc&state=$state")
            browser.exchange(codeFrom(callback.headers["Location"]))

            assertOneSignIn("social")
        }

    @Test
    fun `a second application signing in through the existing SSO session records one session for it`() =
        testApplication {
            installRoutes()
            apps.add(
                spaApp.copy(
                    id = ApplicationId(2),
                    clientId = "other-app",
                    redirectUris = listOf("https://other.example.com/callback"),
                ),
            )
            val browser = browser()
            browser.exchange(codeFrom(browser.signInWithPassword().headers["Location"]))
            auditLog.clear()

            val silent =
                browser.get(
                    "/t/acme/authorize?response_type=code&client_id=other-app&scope=openid" +
                        "&redirect_uri=https%3A%2F%2Fother.example.com%2Fcallback" +
                        "&code_challenge=$challenge&code_challenge_method=S256",
                )
            val location = silent.headers["Location"].orEmpty()
            assertTrue(location.startsWith("https://other.example.com/callback?code="), "Location: $location")
            browser.post(
                "/t/acme/protocol/openid-connect/token",
                mapOf(
                    "grant_type" to "authorization_code",
                    "code" to location.substringAfter("code=").substringBefore("&"),
                    "client_id" to "other-app",
                    "redirect_uri" to "https://other.example.com/callback",
                    "code_verifier" to verifier,
                ),
            )

            val created = sessionCreated()
            assertEquals(1, created.size, "${auditLog.events.map { it.eventType }}")
            assertEquals(ApplicationId(2), created.single().clientId)
            assertEquals(alice.id, created.single().userId)
        }

    @Test
    fun `a password sign-in with a TOTP step records one session, only after the second factor`() =
        testApplication {
            installRoutes()
            val secret = enrollTotp()
            val browser = browser()

            val signIn = browser.signInWithPassword()
            assertEquals("/t/acme/mfa-challenge", signIn.headers["Location"])
            assertEquals(0, sessionCreated().size)
            assertTrue(authCodes.all().isEmpty())

            val challenge = browser.post("/t/acme/mfa-challenge", mapOf("code" to TotpUtil.generateCode(secret)))
            assertEquals(0, sessionCreated().size, "A code is not a session")
            browser.exchange(codeFrom(challenge.headers["Location"]))

            assertOneSignIn("password and TOTP")
        }

    @Test
    fun `a password sign-in with a passkey step records one session, only after the second factor`() =
        testApplication {
            installRoutes()
            requireMfa()
            val browser = browser()

            assertEquals("/t/acme/mfa-challenge", browser.signInWithPassword().headers["Location"])
            assertEquals(0, sessionCreated().size)
            browser.postJson("/t/acme/mfa-challenge/passkey/start", "{}")

            val finish = browser.finishPasskey("/t/acme/mfa-challenge/passkey/finish")
            assertEquals(0, sessionCreated().size, "A passkey answer is not a session")
            browser.exchange(codeFrom(finish.redirectUrl()))

            assertOneSignIn("password and passkey")
        }

    @Test
    fun `a password sign-in whose second factor is never completed records no session`() =
        testApplication {
            installRoutes()
            enrollTotp()
            val browser = browser()

            assertEquals("/t/acme/mfa-challenge", browser.signInWithPassword().headers["Location"])
            browser.post("/t/acme/mfa-challenge", mapOf("code" to "000000"))

            assertEquals(0, sessionCreated().size)
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `a refresh-token rotation records no new sign-in`() =
        testApplication {
            installRoutes()
            val browser = browser()
            val code = codeFrom(browser.signInWithPassword().headers["Location"])
            val tokens = browser.exchange(code)
            val refreshToken =
                Json
                    .parseToJsonElement(tokens.bodyAsText())
                    .jsonObject["refresh_token"]!!
                    .jsonPrimitive.content
            assertEquals(1, sessionCreated().size)

            val refreshed =
                browser.post(
                    "/t/acme/protocol/openid-connect/token",
                    mapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to "spa-app"),
                )

            assertEquals(HttpStatusCode.OK, refreshed.status)
            assertEquals(1, sessionCreated().size, "Only the original sign-in")
            assertTrue(auditLog.hasEvent(AuditEventType.TOKEN_REFRESHED))
        }

    @Test
    fun `a client_credentials grant records no sign-in`() =
        testApplication {
            installRoutes()
            apps.add(
                spaApp.copy(
                    id = ApplicationId(2),
                    clientId = "svc",
                    accessType = AccessType.CONFIDENTIAL,
                    grantTypes = GrantType.defaultsFor(AccessType.CONFIDENTIAL),
                ),
                secretHash = hasher.hash("s3cret"),
            )
            val browser = browser(withAuthContext = false)

            val response =
                browser.post(
                    "/t/acme/protocol/openid-connect/token",
                    mapOf("grant_type" to "client_credentials", "client_id" to "svc", "client_secret" to "s3cret"),
                )

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(0, sessionCreated().size)
            assertTrue(auditLog.hasEvent(AuditEventType.TOKEN_ISSUED))
        }

    @Test
    fun `impersonation records no sign-in`() {
        val master =
            tenants.add(
                Tenant(id = TenantId(0), slug = Tenant.MASTER_SLUG, displayName = "Master", issuerUrl = null),
            )
        val admin =
            users.add(
                User(
                    tenantId = master.id,
                    username = "admin",
                    email = "admin@kauth.local",
                    fullName = "Admin",
                    passwordHash = "x",
                ),
            )
        val adminSession =
            sessions.save(
                Session(
                    tenantId = master.id,
                    userId = admin.id,
                    clientId = null,
                    accessTokenHash = sha256Hex("admin-access"),
                    refreshTokenHash = null,
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )

        ImpersonationService(users, tenants, sessions, tokenPort, auditLog).startImpersonation(
            adminUserId = admin.id!!,
            adminUsername = admin.username,
            adminSessionId = adminSession.id!!,
            targetTenantId = tenant.id,
            targetUserId = alice.id!!,
        )

        assertTrue(auditLog.hasEvent(AuditEventType.ADMIN_IMPERSONATION_STARTED))
        assertEquals(0, sessionCreated().size)
    }
}
