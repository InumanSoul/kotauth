package com.kauth.adapter.web.auth

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.RequiredAction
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
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordPolicyPort
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Accepting an invite signs the user in and links them back to the application the invite named. */
class AcceptInviteRoutesTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val sessions = FakeSessionRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val emails = FakeEmailPort()
    private val tokenPort = FakeTokenPort()
    private val evTokens = FakeEmailVerificationTokenRepository()
    private val prTokens = FakePasswordResetTokenRepository()
    private val passwordPolicy = FakePasswordPolicyPort()
    private val mfaRepository = FakeMfaRepository()
    private val encryptionService = EncryptionService("test-secret-key-32-chars-minimum-len")
    private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)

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
            securityConfig = SecurityConfig(),
        )

    private val invitee =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@acme.com",
            fullName = "Alice",
            passwordHash = User.SENTINEL_PASSWORD_HASH,
            requiredActions = setOf(RequiredAction.SET_PASSWORD),
        )

    private val acmeApp =
        Application(
            id = ApplicationId(1),
            tenantId = TenantId(1),
            clientId = "spa-app",
            name = "Acme Web",
            description = null,
            accessType = AccessType.PUBLIC,
            enabled = true,
            redirectUris = listOf("https://app.example.com/callback"),
            grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
            launcherUrl = "https://app.example.com/start",
        )

    private val authorizeUrl =
        "/t/acme/authorize" +
            "?response_type=code" +
            "&client_id=spa-app" +
            "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback" +
            "&scope=openid" +
            "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM" +
            "&code_challenge_method=S256"

    @BeforeTest
    fun reset() {
        tenants.clear()
        users.clear()
        apps.clear()
        authCodes.clear()
        sessions.clear()
        prTokens.clear()
        evTokens.clear()
        emails.clear()
        auditLog.clear()
        passwordPolicy.clear()
        tokenPort.reset()
        tenants.add(tenant)
        users.add(invitee)
        apps.add(acmeApp)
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
            applicationRepository = apps,
        )

    private fun appBlock(): io.ktor.server.application.Application.() -> Unit =
        {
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
                    loginRateLimiter = limiter,
                    registerRateLimiter = limiter,
                    tokenRateLimiter = limiter,
                    credentialFlowService = credentialFlowService(),
                    mfaService = MfaService(mfaRepository, users, tenants, hasher, auditLog),
                    encryptionService = encryptionService,
                    translationPort = EnglishOnlyTranslation(),
                )
            }
        }

    private fun sendInvite(applicationId: ApplicationId? = acmeApp.id): String {
        val user = users.findById(invitee.id!!, tenant.id)!!
        credentialFlowService().initiateInvite(user, tenant, "http://localhost", applicationId)
        return emails.sent
            .single { it.type == "invite" }
            .url
            .substringAfter("?token=")
    }

    private suspend fun ApplicationTestBuilder.accept(
        token: String,
        slug: String = "acme",
        extra: Parameters = Parameters.Empty,
    ): HttpResponse {
        val client = createClient { followRedirects = false }
        val page = client.get("/t/$slug/accept-invite?token=$token")
        val csrfCookie =
            page.headers
                .getAll("Set-Cookie")
                .orEmpty()
                .first { it.startsWith("KOTAUTH_INVITE_CSRF=") }
                .substringBefore(";")
        val nonce = Regex("""name="csrf" value="([^"]+)"""").find(page.bodyAsText())!!.groupValues[1]
        return client.submitForm(
            url = "/t/$slug/accept-invite",
            formParameters =
                Parameters.build {
                    append("token", token)
                    append("csrf", nonce)
                    append("new_password", "Str0ng-pass-123")
                    appendAll(extra)
                },
        ) { header("Cookie", csrfCookie) }
    }

    private fun HttpResponse.ssoCookie(): String? =
        headers
            .getAll("Set-Cookie")
            .orEmpty()
            .firstOrNull { it.startsWith("KOTAUTH_SSO=") && !it.startsWith("KOTAUTH_SSO=;") }

    @Test
    fun `accepting an invite for an app sets the SSO cookie and links to the app launcherUrl`() =
        testApplication {
            application(appBlock())
            val response = accept(sendInvite())

            assertEquals(HttpStatusCode.OK, response.status)
            val cookie = assertNotNull(response.ssoCookie())
            assertTrue(cookie.contains("Path=/t/acme"), cookie)
            val body = response.bodyAsText()
            assertTrue(body.contains("href=\"https://app.example.com/start\""), body)
            assertTrue(body.contains("Continue to Acme Web"))
        }

    @Test
    fun `accepting an invite without an app links to the account portal`() =
        testApplication {
            application(appBlock())
            val response = accept(sendInvite(applicationId = null))

            assertEquals(HttpStatusCode.OK, response.status)
            assertNotNull(response.ssoCookie())
            assertTrue(response.bodyAsText().contains("href=\"/t/acme/account/login\""))
        }

    @Test
    fun `a non-http launcherUrl is not linked`() =
        testApplication {
            apps.add(acmeApp.copy(launcherUrl = "javascript:alert(1)"))
            application(appBlock())
            val body = accept(sendInvite()).bodyAsText()

            assertFalse(body.contains("javascript:"), body)
            assertTrue(body.contains("href=\"/t/acme/account/login\""))
        }

    @Test
    fun `a disabled user gets no SSO cookie`() =
        testApplication {
            application(appBlock())
            val token = sendInvite()
            users.update(users.findById(invitee.id!!, tenant.id)!!.copy(enabled = false))

            val response = accept(token)

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertNull(response.ssoCookie())
        }

    @Test
    fun `accept records LOGIN_SUCCESS with method invite`() =
        testApplication {
            application(appBlock())
            accept(sendInvite())

            val login = auditLog.events.single { it.eventType == AuditEventType.LOGIN_SUCCESS }
            assertEquals("invite", login.details["method"])
            assertEquals(acmeApp.id, login.clientId)
            assertEquals(invitee.id, login.userId)
        }

    @Test
    fun `after accept, authorize issues a code silently`() =
        testApplication {
            application(appBlock())
            val cookie = accept(sendInvite()).ssoCookie()!!.substringBefore(";")

            val response =
                createClient { followRedirects = false }.get("$authorizeUrl&prompt=none") {
                    header("Cookie", cookie)
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(
                response.headers["Location"]!!.startsWith("https://app.example.com/callback?code="),
                response.headers["Location"],
            )
        }

    @Test
    fun `after accept under mfaPolicy required, authorize routes to MFA enrollment`() =
        testApplication {
            tenants.add(tenant.copy(securityConfig = SecurityConfig(mfaPolicy = "required")))
            application(appBlock())
            val cookie = accept(sendInvite()).ssoCookie()!!.substringBefore(";")

            val response =
                createClient { followRedirects = false }.get(authorizeUrl) {
                    header("Cookie", cookie)
                }

            val location = response.headers["Location"].orEmpty()
            assertFalse(location.contains("code="), location)
            assertTrue(location.contains("/mfa-enroll"), location)
        }

    @Test
    fun `a cross-site post without the page's nonce gets no session and leaves the invite unused`() =
        testApplication {
            application(appBlock())
            val token = sendInvite()

            val response =
                createClient { followRedirects = false }.submitForm(
                    url = "/t/acme/accept-invite",
                    formParameters =
                        Parameters.build {
                            append("token", token)
                            append("csrf", "attacker-chosen")
                            append("new_password", "Str0ng-pass-123")
                        },
                )

            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertNull(response.ssoCookie())
            assertNull(prTokens.all().single().usedAt)
            assertEquals(User.SENTINEL_PASSWORD_HASH, users.findById(invitee.id!!, tenant.id)!!.passwordHash)
        }

    @Test
    fun `an invite from another workspace is refused at this one`() =
        testApplication {
            tenants.add(tenant.copy(id = TenantId(2), slug = "globex", displayName = "Globex"))
            application(appBlock())
            val token = sendInvite()

            val response = accept(token, slug = "globex")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertNull(response.ssoCookie())
            assertNull(prTokens.all().single().usedAt)
        }

    @Test
    fun `an invite for a deleted app falls back to the account portal`() =
        testApplication {
            application(appBlock())
            val token = sendInvite()
            apps.softDelete(acmeApp.id)

            val body = accept(token).bodyAsText()

            assertTrue(body.contains("href=\"/t/acme/account/login\""), body)
        }

    @Test
    fun `the SSO cookie is SameSite Lax`() =
        testApplication {
            application(appBlock())

            assertTrue(accept(sendInvite()).ssoCookie()!!.contains("SameSite=Lax"))
        }

    @Test
    fun `an invite sent without a name asks for one, keeps it on a refusal, then stores it`() =
        testApplication {
            application(appBlock())
            users.add(invitee.copy(fullName = ""))
            val token = sendInvite()

            val page = client.get("/t/acme/accept-invite?token=$token").bodyAsText()
            assertTrue(page.contains("name=\"fullName\""), "the invitee is asked for a name")

            val refused = accept(token)
            assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
            assertTrue(refused.bodyAsText().contains("Your name is required."))

            val accepted = accept(token, extra = Parameters.build { append("fullName", "Alice Liddell") })
            assertEquals(HttpStatusCode.OK, accepted.status)
            assertEquals("Alice Liddell", users.findById(invitee.id!!, tenant.id)!!.fullName)
        }

    @Test
    fun `an invite the admin named shows no name field`() =
        testApplication {
            application(appBlock())
            val page = client.get("/t/acme/accept-invite?token=${sendInvite()}").bodyAsText()
            assertFalse(page.contains("name=\"fullName\""))
            assertFalse(page.contains("name=\"givenName\""))
        }
}
