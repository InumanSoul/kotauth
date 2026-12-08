package com.kauth.adapter.web

import com.kauth.adapter.web.auth.authRoutes
import com.kauth.config.StaticSocialProviderResolver
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventSets
import com.kauth.domain.model.BrokeredReferenceHasher
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.SecurityConfig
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
import com.kauth.domain.service.JitProvisioningService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.SocialLoginService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.domain.service.WebAuthnService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailOtpChallengeRepository
import com.kauth.fakes.FakeEmailOtpLockoutRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeIdentityProviderRepository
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
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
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
                "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                "S256",
                "",
                System.currentTimeMillis().toString(),
            ).joinToString("|"),
        )

    private fun assertRecordedCompletion(flow: String) {
        val completed = auditLog.events.filter { it.eventType in AuditEventSets.SIGN_IN_COMPLETED }
        assertTrue(
            completed.any { it.userId == alice.id },
            "$flow recorded no SIGN_IN_COMPLETED event for alice: ${auditLog.events.map { it.eventType }}",
        )
    }

    @Test
    fun `a password sign-in records a completed sign-in`() =
        testApplication {
            installRoutes()
            val browser =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            browser.get(
                "/t/acme/authorize?response_type=code&client_id=spa-app&scope=openid" +
                    "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback" +
                    "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256",
            )

            val response =
                browser.post("/t/acme/authorize") {
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody("username=alice&password=secret")
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertRecordedCompletion("password sign-in")
        }

    @Test
    fun `an email code sign-in records a completed sign-in`() =
        testApplication {
            installRoutes()
            val noFollow = createClient { followRedirects = false }
            val send =
                noFollow.submitForm(
                    url = "/t/acme/email-otp/send",
                    formParameters = Parameters.build { append("email", "alice@acme.com") },
                ) { header("Cookie", "KOTAUTH_AUTH_CONTEXT=${authContextCookie()}") }
            val cookie = send.headers["Set-Cookie"]!!.substringAfter("KOTAUTH_AUTH_CONTEXT=").substringBefore(";")

            noFollow.submitForm(
                url = "/t/acme/email-otp/verify",
                formParameters = Parameters.build { append("code", emails.otps.single().code) },
            ) { header("Cookie", "KOTAUTH_AUTH_CONTEXT=$cookie") }

            assertRecordedCompletion("email code sign-in")
        }

    @Test
    fun `a magic link sign-in records a completed sign-in`() =
        testApplication {
            installRoutes()
            credentialFlowService().initiateMagicLink(
                email = "alice@acme.com",
                tenantSlug = "acme",
                baseUrl = "http://localhost",
                ipAddress = null,
            )
            val link = emails.sent.single { it.type == "magic_link" }.url
            val token = link.substringAfter("?token=").substringBefore("&")

            createClient { followRedirects = false }
                .get("/t/acme/magic-link/consume?token=$token") {
                    header("Cookie", "KOTAUTH_AUTH_CONTEXT=${authContextCookie()}")
                }

            assertRecordedCompletion("magic link sign-in")
        }

    @Test
    fun `a passkey sign-in records a completed sign-in`() =
        testApplication {
            installRoutes()
            val browser =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            browser.post("/t/acme/passkeys/authenticate/start")

            val finish: HttpResponse =
                browser.post("/t/acme/passkeys/authenticate/finish") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"credential":{"type":"public-key","id":"${FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID}"}}""",
                    )
                }

            assertEquals(HttpStatusCode.OK, finish.status)
            assertRecordedCompletion("passkey sign-in")
        }

    @Test
    fun `a social sign-in records a completed sign-in`() =
        testApplication {
            installRoutes()
            google.profileToReturn =
                SocialUserProfile(
                    providerUserId = "google|10",
                    email = alice.email,
                    name = "Alice",
                    emailVerified = true,
                )
            val browser =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            val redirect =
                browser.get(
                    "/t/acme/auth/social/google/redirect?response_type=code&client_id=spa-app" +
                        "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback" +
                        "&code_challenge=client-challenge&code_challenge_method=S256",
                )
            val state = redirect.headers["Location"]!!.substringAfter("state=").encodeURLParameter()

            browser.get("/t/acme/auth/social/google/callback?code=abc&state=$state")

            assertRecordedCompletion("social sign-in")
        }
}
