package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminUserService
import com.kauth.domain.service.ApplicationManagementService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.UserAttributeService
import com.kauth.domain.service.UsernameGenerator
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeAuditLogSearch
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantClaimMapperRepository
import com.kauth.fakes.FakeTenantEmailBrandingRepository
import com.kauth.fakes.FakeTenantKeyRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.CachingClaimMapperService
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.KeyProvisioningService
import io.ktor.client.HttpClient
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
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The rail, each section's sidebar, and the Applications list. */
class AdminNavigationTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()

    private val ws = "/admin/workspaces/acme"

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        roleRepo.clear()
        appRepo.clear()
        tenantRepo.add(tenant(1, "master", "Master"))
        tenantRepo.add(tenant(2, "acme", "Acme Corp"))
        userRepo.add(
            User(
                id = UserId(1),
                tenantId = TenantId(1),
                username = "admin",
                email = "admin@kotauth.dev",
                fullName = "Admin",
                passwordHash = hasher.hash("admin-pass"),
                enabled = true,
            ),
        )
        val adminRole = roleRepo.add(Role(tenantId = TenantId(1), name = "admin", scope = RoleScope.TENANT))
        roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)
    }

    @Test
    fun `the rail lists every section in order with its landing page`() =
        adminTest { client ->
            val rail = railItems(client.get(ws).bodyAsText())

            assertEquals(
                listOf(
                    "Overview" to ws,
                    "Apps" to "$ws/applications",
                    "Directory" to "$ws/users",
                    "Auth" to "$ws/authentication/sign-in-methods",
                    "Logs" to "$ws/logs",
                    "Settings" to "$ws/settings",
                ),
                rail.map { it.label to it.href },
            )
        }

    @Test
    fun `the rail says Auth while the sidebar heading and breadcrumbs keep Authentication`() =
        adminTest { client ->
            val html = client.get("$ws/authentication/passwords").bodyAsText()

            assertEquals(listOf("Auth"), railItems(html).filter { it.active }.map { it.label })
            assertContains(html, """<span class="rail__label">Auth</span>""")
            assertContains(sidebarOf(html), """<span class="sidebar__heading">Authentication</span>""")
            assertContains(html, """class="breadcrumb__link">Authentication</a>""")
        }

    @Test
    fun `the dashboard is Overview and has no sidebar`() =
        adminTest { client ->
            val html = client.get(ws).bodyAsText()

            assertEquals(listOf("Overview"), railItems(html).filter { it.active }.map { it.label })
            assertFalse(html.contains("""class="sidebar""""), "Overview renders no sidebar")
        }

    @Test
    fun `the audit log has no sidebar`() =
        adminTest { client ->
            val html = client.get("$ws/logs").bodyAsText()

            assertEquals(listOf("Logs"), railItems(html).filter { it.active }.map { it.label })
            assertFalse(html.contains("""class="sidebar""""), "Logs renders no sidebar")
        }

    @Test
    fun `the Authentication sidebar lists its pages in order with Sessions after a divider`() =
        adminTest { client ->
            val sidebar = sidebarOf(client.get("$ws/sessions").bodyAsText())

            assertEquals(
                listOf(
                    "Sign-in methods" to "$ws/authentication/sign-in-methods",
                    "Sign-up" to "$ws/authentication/sign-up",
                    "Passwords" to "$ws/authentication/passwords",
                    "MFA and passkeys" to "$ws/authentication/mfa",
                    "Sessions" to "$ws/sessions",
                ),
                sidebarItems(sidebar),
            )
            assertEquals(1, Regex("sidebar__divider").findAll(sidebar).count())
            assertTrue(
                sidebar.indexOf("sidebar__divider") < sidebar.indexOf("$ws/sessions"),
                "the divider sits before Sessions",
            )
            assertEquals(listOf("Sessions"), activeSidebarItems(sidebar))
        }

    @Test
    fun `the Settings sidebar lists its pages in order`() =
        adminTest { client ->
            val sidebar = sidebarOf(client.get("$ws/settings").bodyAsText())

            assertEquals(
                listOf(
                    "General",
                    "Branding",
                    "Account portal",
                    "Email delivery",
                    "Signing keys",
                    "API keys",
                    "Webhooks",
                    "Claim mappers",
                    "Backup",
                ),
                sidebarItems(sidebar).map { it.first },
            )
            assertContains(sidebar, "$ws/settings/account-portal")
            assertContains(sidebar, "$ws/settings/email")
            assertFalse(sidebar.contains("Identity providers"), "identity providers moved to Authentication")
            assertFalse(sidebar.contains("SMTP"), "SMTP is now Email delivery")
            assertEquals(2, Regex("sidebar__divider").findAll(sidebar).count())
        }

    @Test
    fun `the Apps sidebar lists Applications then APIs`() =
        adminTest { client ->
            appRepo.add(app(1, "acme-web", "Acme Web"))
            val sidebar = sidebarOf(client.get("$ws/applications/acme-web").bodyAsText())

            assertEquals(
                listOf("Applications" to "$ws/applications", "APIs" to "$ws/apis"),
                sidebarItems(sidebar),
            )
            assertEquals(listOf("Applications"), activeSidebarItems(sidebar))
            assertFalse(sidebar.contains("Acme Web"), "the sidebar no longer lists each application")
        }

    @Test
    fun `the applications list links each application by name`() =
        adminTest { client ->
            appRepo.add(app(1, "acme-web", "Acme Web"))
            appRepo.add(app(2, "acme-api", "Acme API", AccessType.CONFIDENTIAL, enabled = false))

            val response = client.get("$ws/applications")
            val html = response.bodyAsText()

            assertEquals(HttpStatusCode.OK, response.status)
            assertContains(html, "content-inner--wide")
            assertEquals(listOf("Apps"), railItems(html).filter { it.active }.map { it.label })
            val rowLinks =
                Regex("""<a href="([^"]+)" class="data-table__name">([^<]+)</a>""")
                    .findAll(html)
                    .map { it.groupValues[2] to it.groupValues[1] }
                    .toList()
            assertEquals(
                setOf("Acme Web" to "$ws/applications/acme-web", "Acme API" to "$ws/applications/acme-api"),
                rowLinks.toSet(),
            )
            assertEquals(2, rowLinks.size)
            assertContains(html, """<span class="data-table__meta">acme-api</span>""")
            assertContains(html, "Disabled")
            assertTrue(
                Regex("""page-header__actions.*?<a href="$ws/applications/new"[^>]*>.*?Create application""")
                    .containsMatchIn(html.replace("\n", "")),
                "Create application is the header action",
            )
            assertFalse(html.contains("empty-line"))
        }

    @Test
    fun `an empty applications list says so in one line`() =
        adminTest { client ->
            val html = client.get("$ws/applications").bodyAsText()

            assertContains(html, """<p class="empty-line">${EnglishStrings.EMPTY_APPLICATIONS}</p>""")
            assertFalse(html.contains("data-table__name"))
        }

    @Test
    fun `application pages trail back to the applications list`() =
        adminTest { client ->
            appRepo.add(app(1, "acme-web", "Acme Web"))
            val crumb = """<a href="$ws/applications" class="breadcrumb__link">Applications</a>"""

            listOf("$ws/applications/acme-web", "$ws/applications/acme-web/edit", "$ws/applications/new")
                .forEach { url ->
                    val html = client.get(url).bodyAsText()
                    assertContains(html, crumb, message = url)
                    assertEquals(listOf("Applications"), activeSidebarItems(sidebarOf(html)), url)
                }
        }

    // ─── HTML helpers ───────────────────────────────────────────────────────

    private data class RailItem(
        val label: String,
        val href: String,
        val active: Boolean,
    )

    private fun railItems(html: String): List<RailItem> {
        val rail = html.substringAfter("""<div class="rail">""").substringBefore("rail__spacer")
        return Regex("""<a href="([^"]+)" class="rail__item( rail__item--active)?" title="([^"]+)">""")
            .findAll(rail)
            .map {
                RailItem(
                    label = it.groupValues[3],
                    href = it.groupValues[1],
                    active = it.groupValues[2].isNotEmpty(),
                )
            }.toList()
    }

    private fun sidebarOf(html: String): String {
        assertContains(html, """<div class="sidebar">""")
        return html.substringAfter("""<div class="sidebar">""").substringBefore("""<div class="main">""")
    }

    private val sidebarLink = Regex("""<a href="([^"]+)" class="sidebar__item[^"]*"><span>([^<]+)</span>""")

    private fun sidebarItems(sidebar: String): List<Pair<String, String>> =
        sidebarLink.findAll(sidebar).map { it.groupValues[2] to it.groupValues[1] }.toList()

    private fun activeSidebarItems(sidebar: String): List<String> =
        Regex("""class="sidebar__item sidebar__item--active"><span>([^<]+)</span>""")
            .findAll(sidebar)
            .map { it.groupValues[1] }
            .toList()

    // ─── Fixtures ───────────────────────────────────────────────────────────

    private fun tenant(
        id: Int,
        slug: String,
        name: String,
    ) = Tenant(id = TenantId(id), slug = slug, displayName = name, issuerUrl = null, theme = TenantTheme.DEFAULT)

    private fun app(
        id: Int,
        clientId: String,
        name: String,
        accessType: AccessType = AccessType.PUBLIC,
        enabled: Boolean = true,
    ) = Application(
        id = ApplicationId(id),
        tenantId = TenantId(2),
        clientId = clientId,
        name = name,
        description = null,
        accessType = accessType,
        enabled = enabled,
        redirectUris = emptyList(),
    )

    // ─── Harness ────────────────────────────────────────────────────────────

    private fun adminTest(block: suspend ApplicationTestBuilder.(HttpClient) -> Unit) =
        testApplication {
            application { installTestApp() }
            val client = createClient { install(HttpCookies) }
            client.submitForm(url = "/test-admin-login", formParameters = Parameters.build { })
            block(client)
        }

    private fun io.ktor.server.application.Application.installTestApp() {
        install(ContentNegotiation) { json() }
        install(Sessions) {
            cookie<AdminSession>("KOTAUTH_ADMIN") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        val credentialFlow =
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
        routing {
            post("/test-admin-login") {
                call.sessions.set(AdminSession(userId = 1, tenantId = 1, username = "admin"))
                call.respond(HttpStatusCode.OK, "session set")
            }
            adminRoutes(
                accountService = AdminAccountService(tenantRepo, userRepo, auditLogPort, credentialFlow),
                workspaceSettingsService =
                    WorkspaceSettingsService(
                        tenantRepository = tenantRepo,
                        auditLog = auditLogPort,
                        themeRepository = FakeThemeRepository(),
                        emailBrandingRepository = FakeTenantEmailBrandingRepository(),
                    ),
                adminUserService =
                    AdminUserService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        sessionRepository = sessionRepo,
                        passwordHasher = hasher,
                        auditLog = auditLogPort,
                        credentialFlowService = credentialFlow,
                        collisionCheck = IdentifierCollisionCheck(userRepo),
                        usernameGenerator = UsernameGenerator(userRepo),
                    ),
                applicationManagementService =
                    ApplicationManagementService(
                        applicationRepository = appRepo,
                        tenantRepository = tenantRepo,
                        passwordHasher = hasher,
                        auditLog = auditLogPort,
                    ),
                roleGroupService =
                    RoleGroupService(
                        roleRepository = roleRepo,
                        groupRepository = groupRepo,
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        applicationRepository = appRepo,
                        auditLog = auditLogPort,
                    ),
                appInfo = AppInfo(),
                tenantRepository = tenantRepo,
                applicationRepository = appRepo,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                auditLogRepository = FakeAuditLogRepository(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                auditLogSearch = FakeAuditLogSearch(userRepo, appRepo),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                keyProvisioningService = KeyProvisioningService(tenantRepo, FakeTenantKeyRepository()),
                encryptionService = EncryptionService("test-secret-key"),
                roleRepository = roleRepo,
                userAttributeService = UserAttributeService(FakeUserAttributeRepository(), userRepo),
                claimMapperService = CachingClaimMapperService(FakeTenantClaimMapperRepository()),
            )
        }
    }
}
