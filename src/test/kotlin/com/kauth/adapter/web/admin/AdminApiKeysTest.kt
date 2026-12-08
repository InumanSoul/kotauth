package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.RoleGroupService
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.KeyProvisioningService
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Integration tests for admin API key management UI routes.
 */
class AdminApiKeysTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val auditLogRepo = FakeAuditLogRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val apiKeyRepo = FakeApiKeyRepository()
    private val hasher = FakePasswordHasher()
    private val tokenPort = FakeTokenPort()

    private val keyProvisioningService = mockk<KeyProvisioningService>(relaxed = true)
    private val encryptionService = EncryptionService("test-secret-key")

    private val apiKeyService =
        ApiKeyService(
            apiKeyRepository = apiKeyRepo,
            tenantRepository = tenantRepo,
            auditLog = auditLogPort,
        )

    private val masterTenant =
        Tenant(
            id = TenantId(1),
            slug = "master",
            displayName = "Master",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val workspace =
        Tenant(
            id = TenantId(2),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val adminUser =
        User(
            id = UserId(1),
            tenantId = TenantId(1),
            username = "admin",
            email = "admin@kotauth.dev",
            fullName = "Admin",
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
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    private fun buildAdminService() =
        AdminAccountService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            auditLog = auditLogPort,
            credentialFlowService = buildCredentialFlowService(),
        )

    private fun buildAdminUserService() =
        com.kauth.domain.service.AdminUserService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            sessionRepository = sessionRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            credentialFlowService = buildCredentialFlowService(),
            collisionCheck =
                com.kauth.domain.service
                    .IdentifierCollisionCheck(userRepo),
            usernameGenerator =
                com.kauth.domain.service
                    .UsernameGenerator(userRepo),
        )

    private fun buildAppMgmtService() =
        com.kauth.domain.service.ApplicationManagementService(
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

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        roleRepo.clear()
        apiKeyRepo.clear()
        auditLogPort.clear()
        tokenPort.reset()
        tenantRepo.add(masterTenant)
        tenantRepo.add(workspace)
        userRepo.add(adminUser)
        val adminRole =
            roleRepo.add(
                com.kauth.domain.model.Role(
                    tenantId = TenantId(1),
                    name = "admin",
                    scope = com.kauth.domain.model.RoleScope.TENANT,
                ),
            )
        roleRepo.assignRoleToUser(
            UserId(1),
            adminRole.id!!,
        )
    }

    // =========================================================================
    // API key management
    // =========================================================================

    @Test
    fun `GET api-keys list returns 200`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response = authed.get("/admin/workspaces/acme/settings/api-keys")

            assertEquals(HttpStatusCode.OK, response.status)
        }

    @Test
    fun `POST api-keys creates a key and shows raw key`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/api-keys",
                    formParameters =
                        Parameters.build {
                            append("name", "Test Key")
                            append("scopes", ApiScope.USERS_READ)
                            append("scopes", ApiScope.USERS_WRITE)
                        },
                )

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("kauth_"), "Response must show the raw API key")
            val event = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_API_KEY_CREATED }
            assertEquals("Test Key", event.details["keyName"])
            assertEquals(adminUser.username, event.details["adminUsername"])
        }

    @Test
    fun `POST api-keys with a duplicate name re-renders the form with a validation error`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            apiKeyService.create(TenantId(2), "Cobalto ERP", listOf(ApiScope.USERS_READ))

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/api-keys",
                    formParameters =
                        Parameters.build {
                            append("name", "Cobalto ERP")
                            append("scopes", ApiScope.USERS_READ)
                        },
                )

            assertEquals(
                HttpStatusCode.UnprocessableEntity,
                response.status,
                "a duplicate name must be a validation error, not a 500",
            )
            val body = response.bodyAsText()
            assertTrue(body.contains("already exists"), "the form must name the duplicate-name constraint")
        }

    @Test
    fun `POST api-keys revoke redirects back to list`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val created = apiKeyService.create(TenantId(2), "Revokable", listOf(ApiScope.USERS_READ))
            val keyId = (created as com.kauth.domain.service.ApiKeyResult.Success).value.apiKey.id!!

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/api-keys/$keyId/revoke",
                    formParameters = Parameters.build { },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/admin/workspaces/acme/settings/api-keys?saved=revoked", response.headers["Location"])
            assertEquals(
                adminUser.username,
                auditLogPort.events
                    .single {
                        it.eventType ==
                            AuditEventType.ADMIN_API_KEY_REVOKED
                    }.details["adminUsername"],
            )
            val page = authed.get("/admin/workspaces/acme/settings/api-keys?saved=revoked").bodyAsText()
            assertTrue(page.contains(com.kauth.adapter.web.EnglishStrings.TOAST_API_KEY_REVOKED))
        }

    @Test
    fun `POST api-keys delete redirects back to list`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val created = apiKeyService.create(TenantId(2), "Deletable", listOf(ApiScope.ROLES_READ))
            val keyId = (created as com.kauth.domain.service.ApiKeyResult.Success).value.apiKey.id!!

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/api-keys/$keyId/delete",
                    formParameters = Parameters.build { },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/admin/workspaces/acme/settings/api-keys?saved=deleted", response.headers["Location"])
            assertEquals(
                adminUser.username,
                auditLogPort.events
                    .single {
                        it.eventType ==
                            AuditEventType.ADMIN_API_KEY_DELETED
                    }.details["adminUsername"],
            )
            val page = authed.get("/admin/workspaces/acme/settings/api-keys?saved=deleted").bodyAsText()
            assertTrue(page.contains(com.kauth.adapter.web.EnglishStrings.TOAST_API_KEY_DELETED))
        }

    // =========================================================================
    // Session guard must stop the pipeline (#124)
    // =========================================================================

    /**
     * `onCall` hooks do not short-circuit. When the session guard responds with a redirect to
     * the login page, every later route-scoped plugin still runs — including the workspace
     * resolver, whose last act is to append the `kotauth_last_ws` cookie. Appending a header to
     * an already-committed response throws `UnsupportedOperationException` under Netty, so the
     * caller sees a 500 instead of the redirect.
     *
     * The test engine is more permissive than Netty and lets the append succeed, which is why
     * 2,500 passing tests never caught this. So these assert the property that actually matters
     * and is observable in both engines: once the guard has responded, the resolver does not
     * touch the response. No `kotauth_last_ws` cookie can appear on a login redirect.
     */
    @Test
    fun `unauthenticated POST under a workspace redirects to login without running the resolver`() =
        testApplication {
            application { installTestApp() }
            val noFollow = createClient { followRedirects = false }

            val response =
                noFollow.submitForm(
                    url = "/admin/workspaces/acme/settings/api-keys",
                    formParameters =
                        Parameters.build {
                            append("name", "Test Key")
                            append("scopes", ApiScope.USERS_READ)
                        },
                )

            assertEquals(
                HttpStatusCode.Found,
                response.status,
                "an unauthenticated POST must redirect to login, not fail",
            )
            assertTrue(
                response.headers["Location"]?.contains("/admin/login") == true,
                "expected a redirect to the login page, got: ${response.headers["Location"]}",
            )
            assertTrue(
                response.headers
                    .getAll("Set-Cookie")
                    .orEmpty()
                    .none { it.contains("kotauth_last_ws") },
                "the workspace resolver ran after the guard had already responded — under Netty " +
                    "this append throws and the caller gets a 500 (#124). Set-Cookie was: " +
                    "${response.headers.getAll("Set-Cookie")}",
            )
        }

    @Test
    fun `unauthenticated GET under a workspace redirects to login without running the resolver`() =
        testApplication {
            application { installTestApp() }
            val noFollow = createClient { followRedirects = false }

            val response = noFollow.get("/admin/workspaces/acme")

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(response.headers["Location"]?.contains("/admin/login") == true)
            assertTrue(
                response.headers
                    .getAll("Set-Cookie")
                    .orEmpty()
                    .none { it.contains("kotauth_last_ws") },
                "the workspace resolver ran after the guard had already responded (#124). " +
                    "Set-Cookie was: ${response.headers.getAll("Set-Cookie")}",
            )
        }

    // =========================================================================
    // Helpers
    // =========================================================================

    private suspend fun login(client: io.ktor.client.HttpClient) {
        client.submitForm(
            url = "/test-admin-login",
            formParameters = Parameters.build { },
        )
    }

    private fun io.ktor.server.application.Application.installTestApp() {
        install(ContentNegotiation) { json() }
        install(Sessions) {
            cookie<AdminSession>("KOTAUTH_ADMIN") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        routing {
            post("/test-admin-login") {
                call.sessions.set(
                    AdminSession(
                        userId = 1,
                        tenantId = 1,
                        username = "admin",
                    ),
                )
                call.respond(HttpStatusCode.OK, "session set")
            }
            adminRoutes(
                accountService = buildAdminService(),
                workspaceSettingsService =
                    com.kauth.domain.service
                        .WorkspaceSettingsService(tenantRepo, auditLogPort),
                adminUserService = buildAdminUserService(),
                applicationManagementService = buildAppMgmtService(),
                roleGroupService = buildRoleGroupService(),
                appInfo = AppInfo(),
                tenantRepository = tenantRepo,
                applicationRepository = appRepo,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                auditLogRepository = auditLogRepo,
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, appRepo),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                keyProvisioningService = keyProvisioningService,
                apiKeyService = apiKeyService,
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
            )
        }
    }
}
