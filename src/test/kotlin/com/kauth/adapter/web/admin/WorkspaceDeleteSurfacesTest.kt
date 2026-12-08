package com.kauth.adapter.web.admin

import com.kauth.adapter.web.api.apiRoutes
import com.kauth.adapter.web.auth.authRoutes
import com.kauth.adapter.web.plugin.WorkspaceHostCache
import com.kauth.adapter.web.plugin.WorkspaceHostPlugin
import com.kauth.adapter.web.portal.PortalSession
import com.kauth.adapter.web.portal.launcherRoutes
import com.kauth.adapter.web.portal.portalRoutes
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.service.ApiKeyResult
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.LauncherService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.domain.service.WorkspaceCreationService
import com.kauth.domain.service.WorkspaceDeletionService
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeTransactionRunner
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.ApiKeyPrincipal
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * A deleted workspace answers 404 on every `/t/{slug}/...` surface — discovery, JWKS, authorize,
 * token, userinfo, the admin REST API, the account portal and the launcher — whether or not the
 * request reaches a route, and a live workspace beside it is untouched.
 */
class WorkspaceDeleteSurfacesTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val roleRepo = FakeRoleRepository()
    private val sessionRepo = FakeSessionRepository()
    private val authCodeRepo = FakeAuthorizationCodeRepository()
    private val apiKeyRepo = FakeApiKeyRepository()
    private val audit = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()
    private val tokenPort = FakeTokenPort()
    private val encryption = EncryptionService("test-secret-key")
    private val apiKeyService = ApiKeyService(apiKeyRepository = apiKeyRepo, tenantRepository = tenantRepo)
    private val hostCache = WorkspaceHostCache(tenantRepo)

    private val master = Tenant(TenantId(1), "master", "Master", issuerUrl = null, theme = TenantTheme.DEFAULT)
    private val acme = Tenant(TenantId(2), "acme", "Acme", issuerUrl = null, theme = TenantTheme.DEFAULT)
    private val beta = Tenant(TenantId(3), "beta", "Beta", issuerUrl = null, theme = TenantTheme.DEFAULT)

    private var masterKey = ""
    private var acmeKey = ""
    private var betaKey = ""

    @BeforeTest
    fun setup() {
        tenantRepo.add(master)
        tenantRepo.add(acme)
        tenantRepo.add(beta)
        masterKey = key(master.id, ApiScope.TENANTS_WRITE)
        acmeKey = key(acme.id, ApiScope.WORKSPACE_READ)
        betaKey = key(beta.id, ApiScope.WORKSPACE_READ)
    }

    private fun key(
        tenantId: TenantId,
        scope: String,
    ): String = (apiKeyService.create(tenantId, "k-$scope", listOf(scope)) as ApiKeyResult.Success).value.rawKey

    private val oauthService =
        OAuthService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            applicationRepository = appRepo,
            sessionRepository = sessionRepo,
            authCodeRepository = authCodeRepo,
            tokenPort = tokenPort,
            passwordHasher = hasher,
            auditLog = audit,
        )

    private fun Application.installSurfaces(withHostPlugin: Boolean) {
        if (withHostPlugin) {
            install(WorkspaceHostPlugin) {
                tenantRepository = tenantRepo
                cache = hostCache
            }
        }
        install(ContentNegotiation) { json() }
        install(Sessions) { cookie<PortalSession>("KOTAUTH_PORTAL") }
        install(Authentication) {
            bearer("api-key") {
                authenticate { c -> if (c.token.startsWith("kauth_")) ApiKeyPrincipal(rawToken = c.token) else null }
            }
        }
        val deletion =
            WorkspaceDeletionService(
                tenantRepository = tenantRepo,
                sessionRepository = sessionRepo,
                auditLog = audit,
                transactionRunner = FakeTransactionRunner.passThrough(),
                onDeleted = { hostCache.invalidate() },
            )
        val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)
        routing {
            adminTenantRoutes(apiKeyService, tenantRepo, mockk<WorkspaceCreationService>(relaxed = true), deletion)
            authRoutes(
                authService =
                    AuthService(
                        userRepository = userRepo,
                        tenantRepository = tenantRepo,
                        passwordHasher = hasher,
                        auditLog = audit,
                        identifierResolver = UserIdentifierResolver(userRepo),
                        collisionCheck = IdentifierCollisionCheck(userRepo),
                    ),
                oauthService = oauthService,
                tenantRepository = tenantRepo,
                loginRateLimiter = limiter,
                registerRateLimiter = limiter,
                tokenRateLimiter = limiter,
                credentialFlowService = mockk(relaxed = true),
                encryptionService = encryption,
                translationPort = EnglishOnlyTranslation(),
            )
            apiRoutes(
                apiKeyService = apiKeyService,
                tenantRepository = tenantRepo,
                roleRepository = roleRepo,
                groupRepository = mockk(relaxed = true),
                applicationRepository = appRepo,
                sessionRepository = sessionRepo,
                auditLogRepository = mockk(relaxed = true),
                roleGroupService = mockk(relaxed = true),
                accountService = mockk(relaxed = true),
                adminUserService = mockk(relaxed = true),
                mfaService = mockk(relaxed = true),
                applicationManagementService = mockk(relaxed = true),
                userAttributeService = mockk(relaxed = true),
                claimMapperService = mockk(relaxed = true),
                emailOtpService = mockk(relaxed = true),
                otpEmailRateLimiter = limiter,
                otpIpRateLimiter = limiter,
                apiWriteRateLimiter = limiter,
                apiReadRateLimiter = limiter,
                webhookEndpointService = mockk(relaxed = true),
                resourceServerService = mockk(relaxed = true),
                webAuthnService = mockk(relaxed = true),
                webAuthnCredentialRepository = mockk(relaxed = true),
                transactionRunner = FakeTransactionRunner.passThrough(),
                userRepository = userRepo,
            )
            portalRoutes(
                accountSelfService = mockk(relaxed = true),
                tenantRepository = tenantRepo,
                sessionRepository = sessionRepo,
                oauthService = oauthService,
                encryptionService = encryption,
                translationPort = EnglishOnlyTranslation(),
            )
            launcherRoutes(
                launcherService = LauncherService(appRepo, roleRepo),
                tenantRepository = tenantRepo,
                translationPort = EnglishOnlyTranslation(),
            )
        }
    }

    /** One request per surface the workspace exposes, keyed by what it is. */
    private suspend fun surfaces(
        client: HttpClient,
        slug: String,
        workspaceKey: String,
    ): Map<String, HttpResponse> =
        mapOf(
            "discovery" to client.get("/t/$slug/.well-known/openid-configuration"),
            "jwks" to client.get("/t/$slug/protocol/openid-connect/certs"),
            "authorize" to
                client.get(
                    "/t/$slug/authorize?response_type=code&client_id=spa&redirect_uri=https%3A%2F%2Fapp.test%2Fcb",
                ),
            "token" to
                client.submitForm(
                    "/t/$slug/protocol/openid-connect/token",
                    Parameters.build {
                        append("grant_type", "client_credentials")
                        append("client_id", "svc")
                        append("client_secret", "s")
                    },
                ),
            "admin api" to client.get("/t/$slug/api/v1/workspace") { bearerAuth(workspaceKey) },
            "portal" to client.get("/t/$slug/account/login"),
            "launcher" to client.get("/t/$slug/launcher"),
        )

    private suspend fun deleteAcme(client: HttpClient) =
        assertEquals(
            HttpStatusCode.NoContent,
            client.delete("/admin/api/v1/tenants/acme?confirm=acme") { bearerAuth(masterKey) }.status,
        )

    @Test
    fun `every surface of a deleted workspace answers 404`() =
        testApplication {
            application { installSurfaces(withHostPlugin = true) }
            val noFollow = createClient { followRedirects = false }
            // Every surface is mounted and answers something other than 404 while the workspace lives.
            for ((surface, response) in surfaces(noFollow, "acme", acmeKey)) {
                assertNotEquals(HttpStatusCode.NotFound, response.status, "$surface before the delete")
            }

            deleteAcme(noFollow)

            for ((surface, response) in surfaces(noFollow, "acme", acmeKey)) {
                assertEquals(HttpStatusCode.NotFound, response.status, surface)
            }
        }

    @Test
    fun `the routes refuse a deleted workspace even before the host policy hears of it`() =
        testApplication {
            // Another replica, whose host cache has not reloaded yet: the lookup itself hides it.
            application { installSurfaces(withHostPlugin = false) }
            val noFollow = createClient { followRedirects = false }

            deleteAcme(noFollow)

            val responses = surfaces(noFollow, "acme", acmeKey)
            for (surface in listOf("discovery", "jwks", "authorize", "admin api", "portal", "launcher")) {
                assertEquals(HttpStatusCode.NotFound, responses.getValue(surface).status, surface)
            }
            assertEquals(false, responses.getValue("token").status.value in 200..299, "no token is issued")
        }

    @Test
    fun `a live workspace beside the deleted one keeps answering`() =
        testApplication {
            application { installSurfaces(withHostPlugin = true) }
            val noFollow = createClient { followRedirects = false }

            deleteAcme(noFollow)

            assertEquals(HttpStatusCode.OK, noFollow.get("/t/beta/.well-known/openid-configuration").status)
            assertEquals(HttpStatusCode.OK, noFollow.get("/t/beta/api/v1/workspace") { bearerAuth(betaKey) }.status)
        }
}
