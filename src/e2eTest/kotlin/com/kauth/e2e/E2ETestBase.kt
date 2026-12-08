package com.kauth.e2e

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.admin.AdminSession
import com.kauth.adapter.web.admin.adminRoutes
import com.kauth.adapter.web.auth.authRoutes
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.ThemeRepository
import com.kauth.domain.service.AccountSelfService
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminUserService
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.ApplicationManagementService
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.domain.service.UsernameGenerator
import com.kauth.domain.service.WebhookService
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeAuditLogSearch
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import com.kauth.infrastructure.KeyProvisioningService
import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.options.WaitUntilState
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

abstract class E2ETestBase {
    companion object {
        lateinit var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
        lateinit var playwright: Playwright
        lateinit var browser: Browser
        var port: Int = 0
        val baseUrl get() = "http://localhost:$port"

        val tenantRepo = FakeTenantRepository()
        val userRepo = FakeUserRepository()
        val appRepo = FakeApplicationRepository()
        val sessionRepo = FakeSessionRepository(userRepo, appRepo)
        val roleRepo = FakeRoleRepository()
        val groupRepo = FakeGroupRepository()
        val auditLogRepo = FakeAuditLogRepository()
        val auditLogPort = FakeAuditLogPort()
        val apiKeyRepo = FakeApiKeyRepository()
        val webhookEndpointRepo = FakeWebhookEndpointRepository()
        val webhookDeliveryRepo = FakeWebhookDeliveryRepository(webhookEndpointRepo)
        val resourceServerRepo = FakeResourceServerRepository(appRepo)
        val hasher = FakePasswordHasher()
        val tokenPort = FakeTokenPort()
        val authCodeRepo = FakeAuthorizationCodeRepository()
        val encryptionService = EncryptionService("e2e-test-secret-key-32chars!!")
        val keyProvisioningService = mockk<KeyProvisioningService>(relaxed = true)

        val masterTenant =
            Tenant(
                id = TenantId(1),
                slug = "master",
                displayName = "Master",
                issuerUrl = null,
                theme = TenantTheme.DEFAULT,
            )

        val adminUser =
            User(
                id = UserId(1),
                tenantId = TenantId(1),
                username = "admin",
                email = "admin@kotauth.dev",
                fullName = "Admin User",
                passwordHash = hasher.hash("admin-pass"),
                enabled = true,
            )

        private fun buildCredentialFlowService() =
            CredentialFlowService(
                userRepository = userRepo,
                tenantRepository = tenantRepo,
                sessionRepository = sessionRepo,
                passwordHasher = hasher,
                auditLog = auditLogPort,
                evTokenRepo = FakeEmailVerificationTokenRepository(),
                prTokenRepo = FakePasswordResetTokenRepository(),
                emailPort = FakeEmailPort(),
            )

        private fun buildSelfService() =
            AccountSelfService(
                userRepository = userRepo,
                tenantRepository = tenantRepo,
                sessionRepository = sessionRepo,
                passwordHasher = hasher,
                auditLog = auditLogPort,
                emailPort = FakeEmailPort(),
            )

        private fun buildAccountService() =
            AdminAccountService(
                tenantRepository = tenantRepo,
                userRepository = userRepo,
                auditLog = auditLogPort,
                credentialFlowService = buildCredentialFlowService(),
            )

        private fun buildAdminUserService() =
            AdminUserService(
                tenantRepository = tenantRepo,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                passwordHasher = hasher,
                auditLog = auditLogPort,
                credentialFlowService = buildCredentialFlowService(),
                collisionCheck = IdentifierCollisionCheck(userRepo),
                usernameGenerator = UsernameGenerator(userRepo),
            )

        private fun buildWorkspaceSettingsService() =
            WorkspaceSettingsService(
                tenantRepository = tenantRepo,
                auditLog = auditLogPort,
                themeRepository = tenantThemes,
            )

        // Production reads a workspace's theme through a join, so a saved theme shows on its Tenant.
        private val tenantThemes =
            object : ThemeRepository {
                override fun findByTenantId(tenantId: TenantId): TenantTheme? = tenantRepo.findById(tenantId)?.theme

                override fun upsert(
                    tenantId: TenantId,
                    theme: TenantTheme,
                ): TenantTheme {
                    tenantRepo.findById(tenantId)?.let { tenantRepo.update(it.copy(theme = theme)) }
                    return theme
                }
            }

        private fun buildApplicationManagementService() =
            ApplicationManagementService(
                applicationRepository = appRepo,
                tenantRepository = tenantRepo,
                passwordHasher = hasher,
                auditLog = auditLogPort,
            )

        private fun buildRoleGroupService() =
            RoleGroupService(
                roleRepository = roleRepo,
                groupRepository = groupRepo,
                tenantRepository = tenantRepo,
                userRepository = userRepo,
                applicationRepository = appRepo,
                auditLog = auditLogPort,
            )

        private fun buildApiKeyService() =
            ApiKeyService(
                apiKeyRepository = apiKeyRepo,
                tenantRepository = tenantRepo,
            )

        private fun buildOAuthService() =
            OAuthService(
                tenantRepository = tenantRepo,
                userRepository = userRepo,
                applicationRepository = appRepo,
                sessionRepository = sessionRepo,
                authCodeRepository = authCodeRepo,
                tokenPort = tokenPort,
                passwordHasher = hasher,
                auditLog = auditLogPort,
            )

        private fun buildAuthService() =
            AuthService(
                userRepository = userRepo,
                tenantRepository = tenantRepo,
                passwordHasher = hasher,
                auditLog = auditLogPort,
                identifierResolver = UserIdentifierResolver(userRepo),
                collisionCheck = IdentifierCollisionCheck(userRepo),
            )

        private fun buildWebhookService() =
            WebhookService(
                endpointRepository = webhookEndpointRepo,
                deliveryRepository = webhookDeliveryRepo,
                sender = FakeWebhookSender(),
                scope = CoroutineScope(Dispatchers.Unconfined),
            )

        private fun findFreePort(): Int = ServerSocket(0).use { it.localPort }

        @JvmStatic
        @BeforeAll
        fun startServer() {
            port = findFreePort()

            server =
                embeddedServer(Netty, port = port) {
                    install(ContentNegotiation) { json() }
                    install(Sessions) {
                        cookie<AdminSession>("KOTAUTH_ADMIN") {
                            transform(
                                io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication(
                                    ByteArray(32),
                                ),
                            )
                        }
                    }
                    install(StatusPages) {
                        exception<Throwable> { call, cause ->
                            cause.printStackTrace()
                            call.respondText(
                                "E2E Server Error: ${cause.message}",
                                status = HttpStatusCode.InternalServerError,
                            )
                        }
                    }
                    routing {
                        // The shipped scripts, so a page's behaviour can be checked. Stylesheets stay
                        // unserved: the selectors here click inputs a styled chip would hide.
                        staticResources("/static/js", "static/js")
                        // The hosted pages' stylesheet, so the branding preview frame draws real colors.
                        staticResources("/static", "static") {
                            exclude { !it.path.endsWith("/kotauth-auth.css") }
                        }
                        val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)
                        // The hosted sign-in, so a workspace sign-in reaches the console's audit pages.
                        authRoutes(
                            authService = buildAuthService(),
                            oauthService = buildOAuthService(),
                            tenantRepository = tenantRepo,
                            loginRateLimiter = limiter,
                            registerRateLimiter = limiter,
                            tokenRateLimiter = limiter,
                            credentialFlowService = buildCredentialFlowService(),
                            encryptionService = encryptionService,
                            translationPort = EnglishOnlyTranslation(),
                        )
                        // Test-only route to inject an admin session for E2E tests
                        post("/test-admin-login") {
                            call.sessions.set(
                                AdminSession(
                                    userId = 1,
                                    tenantId = 1,
                                    username = "admin",
                                ),
                            )
                            call.respondRedirect("/admin")
                        }
                        adminRoutes(
                            accountService = buildAccountService(),
                            workspaceSettingsService = buildWorkspaceSettingsService(),
                            adminUserService = buildAdminUserService(),
                            applicationManagementService = buildApplicationManagementService(),
                            roleGroupService = buildRoleGroupService(),
                            appInfo = AppInfo(),
                            tenantRepository = tenantRepo,
                            applicationRepository = appRepo,
                            userRepository = userRepo,
                            sessionRepository = sessionRepo,
                            auditLogRepository = auditLogRepo,
                            auditLogSearch = FakeAuditLogSearch(userRepo, appRepo) { auditLogPort.events },
                            workspaceOverviewService =
                                com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo, roleRepo) {
                                    auditLogPort.events
                                },
                            keyProvisioningService = keyProvisioningService,
                            apiKeyService = buildApiKeyService(),
                            webhookService = buildWebhookService(),
                            webhookEndpointService =
                                com.kauth.domain.service.WebhookEndpointService(
                                    webhookEndpointRepo,
                                    auditLogPort,
                                    FakeWebhookSender(),
                                ),
                            encryptionService = encryptionService,
                            roleRepository = roleRepo,
                            userAttributeService =
                                com.kauth.domain.service.UserAttributeService(
                                    userAttributeRepository = com.kauth.fakes.FakeUserAttributeRepository(),
                                    userRepository = userRepo,
                                ),
                            claimMapperService =
                                com.kauth.infrastructure.CachingClaimMapperService(
                                    mapperRepository = com.kauth.fakes.FakeTenantClaimMapperRepository(),
                                ),
                            securityMethodsService =
                                com.kauth.domain.service.SecurityMethodsService(
                                    identityProviderRepository = com.kauth.fakes.FakeIdentityProviderRepository(),
                                ),
                            resourceServerService =
                                com.kauth.domain.service
                                    .ResourceServerService(resourceServerRepo, auditLogPort),
                            mfaService =
                                com.kauth.fakes.FakeMfaRepository().let { mfaRepo ->
                                    com.kauth.domain.service.MfaService(
                                        mfaRepository = mfaRepo,
                                        userRepository = userRepo,
                                        tenantRepository = tenantRepo,
                                        passwordHasher = hasher,
                                        auditLog = auditLogPort,
                                        overview =
                                            com.kauth.fakes.FakeMfaOverviewQuery(
                                                userRepo,
                                                mfaRepo,
                                                com.kauth.fakes.FakeWebAuthnCredentialRepository(),
                                                roleRepo,
                                            ),
                                    )
                                },
                        )
                    }
                }
            server.start(wait = false)
            waitForServer()

            playwright = Playwright.create()
            val headless = System.getProperty("playwright.headless", "true").toBoolean()
            browser =
                playwright.chromium().launch(
                    com.microsoft.playwright.BrowserType
                        .LaunchOptions()
                        .setHeadless(headless),
                )
        }

        private fun waitForServer(
            timeoutMs: Long = 10_000,
            intervalMs: Long = 200,
        ) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                try {
                    val conn = URL("$baseUrl/admin/login").openConnection() as HttpURLConnection
                    conn.connectTimeout = 500
                    conn.readTimeout = 500
                    conn.requestMethod = "GET"
                    if (conn.responseCode in 200..499) return
                } catch (_: Exception) {
                    // server not ready yet
                }
                Thread.sleep(intervalMs)
            }
            error("Server did not become ready within ${timeoutMs}ms")
        }

        @JvmStatic
        @AfterAll
        fun stopServer() {
            browser.close()
            playwright.close()
            server.stop(500, 1000)
        }
    }

    protected lateinit var context: BrowserContext
    protected lateinit var page: Page

    @BeforeEach
    fun setupBrowser() {
        tenantRepo.clear()
        userRepo.clear()
        appRepo.clear()
        sessionRepo.clear()
        roleRepo.clear()
        groupRepo.clear()
        auditLogPort.clear()
        apiKeyRepo.clear()
        webhookEndpointRepo.clear()
        webhookDeliveryRepo.clear()
        resourceServerRepo.clear()
        tokenPort.reset()
        authCodeRepo.clear()

        tenantRepo.add(masterTenant)
        userRepo.add(adminUser)
        // Seed admin role + assignment for OAuth callback role check
        val adminRole =
            roleRepo.add(
                com.kauth.domain.model.Role(
                    tenantId = TenantId(1),
                    name = "admin",
                    scope = com.kauth.domain.model.RoleScope.TENANT,
                ),
            )
        roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)

        context = browser.newContext()
        page = context.newPage()
    }

    @AfterEach
    fun teardownBrowser() {
        context.close()
    }

    protected fun navigateSafe(url: String) {
        page.navigate(url, Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED))
    }

    protected fun waitForUrlPattern(glob: String) {
        page.waitForURL(
            glob,
            Page
                .WaitForURLOptions()
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                .setTimeout(5000.0),
        )
    }

    protected fun loginAsAdmin() {
        // POST to the test-only login route to inject an admin session cookie
        val apiContext = context.request()
        apiContext.post("$baseUrl/test-admin-login")
        // Navigate to admin — the session cookie is now set in the browser context
        navigateSafe("$baseUrl/admin")
        waitForUrlPattern("**/admin/**")
    }
}
