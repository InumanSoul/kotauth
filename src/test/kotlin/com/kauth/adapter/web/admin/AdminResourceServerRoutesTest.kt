package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.ResourceServerId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.ResourceServerService
import com.kauth.domain.service.RoleGroupService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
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
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdminResourceServerRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val auditLogRepo = FakeAuditLogRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()
    private val tokenPort = FakeTokenPort()
    private val fakeResourceServerRepo = FakeResourceServerRepository(appRepo)

    private val keyProvisioningService = mockk<KeyProvisioningService>(relaxed = true)
    private val encryptionService = EncryptionService("test-secret-key")

    private val tenantId = TenantId(2)
    private val tenantSlug = "acme"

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
            id = tenantId,
            slug = tenantSlug,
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
        fakeResourceServerRepo.clear()
        auditLogPort.clear()
        tokenPort.reset()
        tenantRepo.add(masterTenant)
        tenantRepo.add(workspace)
        userRepo.add(adminUser)
        val adminRole =
            roleRepo.add(
                Role(
                    tenantId = TenantId(1),
                    name = "admin",
                    scope = RoleScope.TENANT,
                ),
            )
        roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)
    }

    // =========================================================================
    // POST /apis — create
    // =========================================================================

    @Test
    fun `POST settings apis create persists scopes from newline-separated textarea`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/apis",
                    formParameters =
                        Parameters.build {
                            append("identifier", "https://api.example.com")
                            append("name", "Example API")
                            append("scopes", "read:invoices\nwrite:invoices\n")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val stored = fakeResourceServerRepo.findByIdentifier(tenantId, "https://api.example.com")
            assertEquals(listOf("read:invoices", "write:invoices"), stored?.scopes)
            val event = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_API_CREATED }
            assertEquals(
                mapOf(
                    "adminUserId" to "1",
                    "adminUsername" to "admin",
                    "identifier" to "https://api.example.com",
                    "scopes" to "2",
                ),
                event.details,
            )
        }

    @Test
    fun `POST settings apis create with no scopes stores empty list`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            authed.submitForm(
                url = "/admin/workspaces/$tenantSlug/apis",
                formParameters =
                    Parameters.build {
                        append("identifier", "https://api.example.com")
                        append("name", "Example API")
                    },
            )

            val stored = fakeResourceServerRepo.findByIdentifier(tenantId, "https://api.example.com")
            assertEquals(emptyList(), stored?.scopes)
        }

    // =========================================================================
    // POST /apis/{id} — update
    // =========================================================================

    @Test
    fun `POST settings apis id update modifies scopes`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val existing =
                fakeResourceServerRepo.seed(
                    ResourceServer(
                        id = ResourceServerId(1),
                        tenantId = tenantId,
                        identifier = "https://api.example.com",
                        name = "Example API",
                        scopes = listOf("read:orders"),
                        enabled = true,
                        createdAt = Instant.now(),
                    ),
                )

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/apis/${existing.id!!.value}",
                    formParameters =
                        Parameters.build {
                            append("name", "Example API")
                            append("scopes", "read:invoices\nwrite:invoices")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val stored = fakeResourceServerRepo.findByIdentifier(tenantId, "https://api.example.com")
            assertEquals(listOf("read:invoices", "write:invoices"), stored?.scopes)
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_API_UPDATED))
        }

    // =========================================================================
    // GET /apis — list page renders scope badges
    // =========================================================================

    @Test
    fun `GET settings apis list renders scope badges`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            fakeResourceServerRepo.seed(
                ResourceServer(
                    id = ResourceServerId(1),
                    tenantId = tenantId,
                    identifier = "https://api.example.com",
                    name = "Example API",
                    scopes = listOf("read:invoices", "write:invoices"),
                    enabled = true,
                    createdAt = Instant.now(),
                ),
            )

            val response = authed.get("/admin/workspaces/$tenantSlug/apis")

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("read:invoices"), "List page must render scope badges")
            assertTrue(body.contains("write:invoices"), "List page must render all scope badges")
            assertTrue(body.contains("badge--muted"), "Scope badges must use badge--muted class")
        }

    // =========================================================================
    // Scopes: rows and text share the one textarea field
    // =========================================================================

    @Test
    fun `scopes typed as text are stored and come back as the same text`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs = seedApi()

            val save =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}",
                    formParameters = form("Orders API", "read:orders See your orders\nwrite:orders"),
                )

            assertEquals(HttpStatusCode.Found, save.status)
            val stored = fakeResourceServerRepo.findById(tenantId, rs.id!!)!!
            assertEquals(listOf("read:orders", "write:orders"), stored.scopes)
            assertEquals(mapOf("read:orders" to "See your orders"), stored.scopeDescriptions)
            val page = authed.get("/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}/edit").bodyAsText()
            assertTrue(page.contains(">read:orders See your orders\nwrite:orders</textarea>"))
        }

    @Test
    fun `a real edit records exactly one ADMIN_API_UPDATED`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs = seedApi()

            authed.submitForm(
                url = "/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}",
                formParameters = form("Orders API v2", scopeLines(rs)),
            )

            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_API_UPDATED))
            assertEquals(1, auditLogPort.events.size)
        }

    @Test
    fun `an API that already declares a non-RFC scope still saves a name change`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs =
                fakeResourceServerRepo.seed(
                    ResourceServer(
                        tenantId = tenantId,
                        identifier = "legacy-api",
                        name = "Legacy",
                        scopes = listOf("lectura:catálogo", "read"),
                    ),
                )

            val edit = authed.get("/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}/edit").bodyAsText()
            val save =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}",
                    formParameters = form("Legacy v2", scopeLines(rs)),
                )

            assertTrue(edit.contains("data-declared=\"lectura:catálogo\nread\""))
            assertEquals(HttpStatusCode.Found, save.status)
            assertEquals("Legacy v2", fakeResourceServerRepo.findById(tenantId, rs.id!!)!!.name)
        }

    @Test
    fun `posting the edit page's text back unchanged records no update`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs = seedApi(descriptions = mapOf("read:orders" to "See your orders"))

            authed.submitForm(
                url = "/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}",
                formParameters = form(rs.name, scopeLines(rs)),
            )

            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_API_UPDATED))
        }

    @Test
    fun `a repeated scope is refused with 422, the typed text kept and the scope named`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs = seedApi()
            val typed = "read:orders First\nwrite:orders\nread:orders Again"

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}",
                    formParameters = form("Orders API", typed),
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains(">$typed</textarea>"), "The typed text must come back as typed")
            assertTrue(body.contains("Listed more than once: read:orders."))
            assertTrue(body.contains("data-flagged=\"read:orders\""))
            assertEquals(listOf("read:orders"), fakeResourceServerRepo.findById(tenantId, rs.id!!)!!.scopes)
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_API_UPDATED))
        }

    @Test
    fun `an invalid scope name is refused with 422 on create, naming it and keeping the form`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/apis",
                    formParameters =
                        Parameters.build {
                            append("identifier", "orders-api")
                            append("name", "Orders API")
                            append("scopes", "read:orders\nlectura:catálogo Ver")
                        },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("Not a valid scope: lectura:catálogo."))
            assertTrue(body.contains(">read:orders\nlectura:catálogo Ver</textarea>"))
            assertTrue(body.contains("value=\"orders-api\""))
            assertNull(fakeResourceServerRepo.findByIdentifier(tenantId, "orders-api"))
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_API_CREATED))
        }

    @Test
    fun `create records ADMIN_API_CREATED once`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            authed.submitForm(
                url = "/admin/workspaces/$tenantSlug/apis",
                formParameters =
                    Parameters.build {
                        append("identifier", "orders-api")
                        append("name", "Orders API")
                    },
            )

            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_API_CREATED))
            assertEquals(1, auditLogPort.events.size)
        }

    // =========================================================================
    // Enable, disable and delete
    // =========================================================================

    @Test
    fun `disable and enable each record one event, and a repeat records none`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs = seedApi()
            val base = "/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}"

            val disabled = authed.submitForm(url = "$base/disable", formParameters = Parameters.Empty)
            authed.submitForm(url = "$base/disable", formParameters = Parameters.Empty)
            authed.submitForm(url = "$base/enable", formParameters = Parameters.Empty)

            assertEquals(HttpStatusCode.Found, disabled.status)
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_API_DISABLED))
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_API_ENABLED))
        }

    @Test
    fun `delete page asks for the identifier`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs = seedApi()

            val response = authed.get("/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}/delete")

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("Type the audience identifier orders-api to confirm"))
        }

    @Test
    fun `delete with the wrong identifier is refused with 422 and deletes nothing`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs = seedApi()

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}/delete",
                    formParameters = Parameters.build { append("confirmIdentifier", "orders") },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("Nothing was deleted."))
            assertTrue(body.contains("value=\"orders\""))
            assertNotNull(fakeResourceServerRepo.findById(tenantId, rs.id!!))
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_API_DELETED))
        }

    @Test
    fun `delete with the identifier typed deletes once and returns to the list with a toast`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs = seedApi()

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}/delete",
                    formParameters = Parameters.build { append("confirmIdentifier", " orders-api ") },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/admin/workspaces/$tenantSlug/apis?saved=deleted", response.headers["Location"])
            assertNull(fakeResourceServerRepo.findById(tenantId, rs.id!!))
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_API_DELETED))
            assertTrue(authed.get(response.headers["Location"]!!).bodyAsText().contains("API deleted."))
        }

    @Test
    fun `another workspace's API is not found on every route and is left alone`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            tenantRepo.add(workspace.copy(id = TenantId(3), slug = "other", displayName = "Other"))
            val foreign = seedApi(tenant = TenantId(3))
            val base = "/admin/workspaces/$tenantSlug/apis/${foreign.id!!.value}"

            assertEquals(HttpStatusCode.NotFound, authed.get("$base/edit").status)
            assertEquals(HttpStatusCode.NotFound, authed.get("$base/delete").status)
            assertEquals(
                HttpStatusCode.NotFound,
                authed.submitForm(url = base, formParameters = form("Taken", "x")).status,
            )
            listOf("enable", "disable").forEach {
                assertEquals(
                    HttpStatusCode.NotFound,
                    authed.submitForm(url = "$base/$it", formParameters = Parameters.Empty).status,
                )
            }
            assertEquals(
                HttpStatusCode.NotFound,
                authed
                    .submitForm(
                        url = "$base/delete",
                        formParameters = Parameters.build { append("confirmIdentifier", "orders-api") },
                    ).status,
            )
            assertEquals(foreign, fakeResourceServerRepo.findById(TenantId(3), foreign.id!!))
            assertTrue(auditLogPort.events.isEmpty())
        }

    // =========================================================================
    // Used by
    // =========================================================================

    @Test
    fun `list and edit page show the applications authorized for an API`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val rs = seedApi()
            val unused = seedApi(identifier = "billing-api")
            val web = seedApp("web", "Web shop")
            val old = seedApp("old", "Old app", enabled = false)
            fakeResourceServerRepo.setAuthorizedResources(web.id, listOf(rs.id!!))
            fakeResourceServerRepo.setAuthorizedResources(old.id, listOf(rs.id!!))

            val listPage = authed.get("/admin/workspaces/$tenantSlug/apis").bodyAsText()
            val edit = authed.get("/admin/workspaces/$tenantSlug/apis/${rs.id!!.value}/edit").bodyAsText()
            val unusedEdit = authed.get("/admin/workspaces/$tenantSlug/apis/${unused.id!!.value}/edit").bodyAsText()

            assertTrue(listPage.contains("api-list__app\">Old app</span>"))
            assertTrue(listPage.contains("(disabled)"))
            assertTrue(listPage.contains("api-list__app\">Web shop</span>"))
            assertTrue(edit.contains("href=\"/admin/workspaces/$tenantSlug/applications/web\""))
            assertTrue(edit.contains("Removes it and its 2 application authorizations."))
            assertTrue(unusedEdit.contains("No application is authorized for this API yet."))
            assertFalse(unusedEdit.contains("applications/web"))
        }

    private fun form(
        name: String,
        scopes: String,
    ) = Parameters.build {
        append("name", name)
        append("scopes", scopes)
    }

    private fun seedApi(
        identifier: String = "orders-api",
        tenant: TenantId = tenantId,
        descriptions: Map<String, String> = emptyMap(),
    ): ResourceServer =
        fakeResourceServerRepo.seed(
            ResourceServer(
                tenantId = tenant,
                identifier = identifier,
                name = "Orders API",
                scopes = listOf("read:orders"),
                scopeDescriptions = descriptions,
            ),
        )

    private fun seedApp(
        clientId: String,
        name: String,
        enabled: Boolean = true,
    ): Application =
        appRepo.add(
            Application(
                id = ApplicationId(0),
                tenantId = tenantId,
                clientId = clientId,
                name = name,
                description = null,
                accessType = AccessType.CONFIDENTIAL,
                enabled = enabled,
            ),
        )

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
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, appRepo),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                auditLogRepository = auditLogRepo,
                keyProvisioningService = keyProvisioningService,
                encryptionService = encryptionService,
                userAttributeService =
                    com.kauth.domain.service.UserAttributeService(
                        userAttributeRepository = com.kauth.fakes.FakeUserAttributeRepository(),
                        userRepository = userRepo,
                    ),
                claimMapperService =
                    com.kauth.infrastructure.CachingClaimMapperService(
                        mapperRepository = com.kauth.fakes.FakeTenantClaimMapperRepository(),
                    ),
                resourceServerService = ResourceServerService(fakeResourceServerRepo, auditLogPort),
            )
        }
    }
}
