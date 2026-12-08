package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Session
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.WorkspaceDeletionService
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTransactionRunner
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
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
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The console's delete: Settings → General → Danger zone. */
class AdminWorkspaceDeleteTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val sessionRepo = FakeSessionRepository()
    private val auditLogPort = FakeAuditLogPort()

    private val master = Tenant(TenantId(1), "master", "Master", issuerUrl = null, theme = TenantTheme.DEFAULT)
    private val acme = Tenant(TenantId(2), "acme", "Acme Corp", issuerUrl = null, theme = TenantTheme.DEFAULT)
    private val beta = Tenant(TenantId(3), "beta", "Beta", issuerUrl = null, theme = TenantTheme.DEFAULT)

    @BeforeTest
    fun setup() {
        tenantRepo.add(master)
        tenantRepo.add(acme)
        tenantRepo.add(beta)
    }

    private fun Application.installTestApp() {
        install(ContentNegotiation) { json() }
        install(Sessions) {
            cookie<AdminSession>("KOTAUTH_ADMIN") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        routing {
            post("/test-admin-login") {
                call.sessions.set(AdminSession(userId = 1, tenantId = 1, username = "admin"))
                call.respond(HttpStatusCode.OK, "session set")
            }
            val apps = FakeApplicationRepository()
            adminRoutes(
                accountService = mockk<AdminAccountService>(relaxed = true),
                workspaceSettingsService = WorkspaceSettingsService(tenantRepo, auditLogPort),
                adminUserService = mockk(relaxed = true),
                applicationManagementService = mockk(relaxed = true),
                roleGroupService = mockk(relaxed = true),
                appInfo = AppInfo(),
                tenantRepository = tenantRepo,
                applicationRepository = apps,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, apps),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, apps, sessionRepo),
                auditLogRepository = FakeAuditLogRepository(),
                keyProvisioningService = mockk(relaxed = true),
                encryptionService = EncryptionService("test-secret-key"),
                userAttributeService = mockk(relaxed = true),
                claimMapperService = mockk(relaxed = true),
                workspaceDeletionService =
                    WorkspaceDeletionService(
                        tenantRepository = tenantRepo,
                        sessionRepository = sessionRepo,
                        auditLog = auditLogPort,
                        transactionRunner = FakeTransactionRunner.passThrough(),
                    ),
            )
        }
    }

    private suspend fun ApplicationTestBuilder.admin(): HttpClient {
        val client =
            createClient {
                install(HttpCookies)
                followRedirects = false
            }
        client.submitForm("/test-admin-login", Parameters.build { })
        return client
    }

    private suspend fun HttpClient.deleteWorkspace(
        slug: String,
        confirm: String,
    ) = submitForm(
        "/admin/workspaces/$slug/settings/delete",
        Parameters.build { append("confirmSlug", confirm) },
    )

    @Test
    fun `the general settings page has a danger zone gated on typing the slug`() =
        testApplication {
            application { installTestApp() }
            val body = admin().get("/admin/workspaces/acme/settings").bodyAsText()

            assertContains(body, EnglishStrings.WORKSPACE_DELETE_TITLE)
            assertContains(body, """action="/admin/workspaces/acme/settings/delete"""")
            assertContains(body, """data-confirm-slug="acme"""")
            assertContains(body, """data-confirm-target="#workspace-delete-button"""")
        }

    @Test
    fun `master's settings page offers no delete`() =
        testApplication {
            application { installTestApp() }
            val body = admin().get("/admin/workspaces/master/settings").bodyAsText()

            assertFalse(EnglishStrings.WORKSPACE_DELETE_TITLE in body)
        }

    @Test
    fun `typing the slug deletes the workspace, signs its users out and leaves the list`() =
        testApplication {
            application { installTestApp() }
            val admin = admin()
            sessionRepo.save(
                Session(
                    tenantId = acme.id,
                    userId = UserId(10),
                    clientId = null,
                    accessTokenHash = "at",
                    refreshTokenHash = "rt",
                    expiresAt = Instant.now().plusSeconds(3600),
                    refreshExpiresAt = Instant.now().plusSeconds(86400),
                ),
            )

            val response = admin.deleteWorkspace("acme", "acme")

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/admin/workspaces?deleted=true", response.headers["Location"])
            assertNull(tenantRepo.findBySlug("acme"))
            assertNull(sessionRepo.findActiveByRefreshTokenHash("rt"), "the refresh token must be revoked")
            val event = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_TENANT_DELETED }
            assertEquals(master.id, event.tenantId)
            assertEquals(UserId(1), event.userId)
            assertEquals("console", event.details["via"])

            val list = admin.get("/admin/workspaces?deleted=true").bodyAsText()
            assertContains(list, EnglishStrings.TOAST_WORKSPACE_DELETED)
            assertFalse("/admin/workspaces/acme" in list, "the list and switcher must not link to it")
            assertContains(list, "/admin/workspaces/beta")
            assertEquals(HttpStatusCode.NotFound, admin.get("/admin/workspaces/acme").status)
            assertEquals(HttpStatusCode.NotFound, admin.get("/admin/workspaces/acme/settings").status)
        }

    @Test
    fun `the smart redirect skips a deleted last-visited workspace`() =
        testApplication {
            application { installTestApp() }
            val admin = admin()
            admin.get("/admin/workspaces/acme")
            admin.deleteWorkspace("acme", "acme")

            assertEquals("/admin/workspaces/beta", admin.get("/admin").headers["Location"])
        }

    @Test
    fun `a wrong confirmation re-renders the page with an error and deletes nothing`() =
        testApplication {
            application { installTestApp() }

            val response = admin().deleteWorkspace("acme", "acm")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, "Type the workspace slug exactly")
            assertTrue(
                Regex("""<details[^>]*workspace-delete[^>]*open""").containsMatchIn(html),
                "the reveal stays open",
            )
            assertContains(Regex("""<input[^>]*name="confirmSlug"[^>]*>""").find(html)!!.value, """value="acm"""")
            assertNotNull(tenantRepo.findBySlug("acme"))
            assertTrue(auditLogPort.events.none { it.eventType == AuditEventType.ADMIN_TENANT_DELETED })
        }

    @Test
    fun `master cannot be deleted from the console`() =
        testApplication {
            application { installTestApp() }

            val response = admin().deleteWorkspace("master", "master")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertNotNull(tenantRepo.findBySlug("master"))
        }
}
