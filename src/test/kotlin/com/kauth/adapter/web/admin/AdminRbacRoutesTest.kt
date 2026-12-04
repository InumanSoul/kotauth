package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Group
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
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
import com.kauth.fakes.FakeTenantClaimMapperRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.CachingClaimMapperService
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.KeyProvisioningService
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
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
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Group detail's IdP-managed indicator, plus the opposite message beside it: SCIM carries no
 * roles, so role assignment must not read as frozen along with the rest of the record.
 */
class AdminRbacRoutesTest {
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

    private val keyProvisioningService = mockk<KeyProvisioningService>(relaxed = true)
    private val encryptionService = EncryptionService("test-secret-key")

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

    private val roleGroupService =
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
        groupRepo.clear()
        apiKeyRepo.clear()
        auditLogPort.clear()
        tenantRepo.add(masterTenant)
        tenantRepo.add(workspace)
        userRepo.add(adminUser)
        val adminRole = roleRepo.add(Role(tenantId = TenantId(1), name = "admin", scope = RoleScope.TENANT))
        roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)
    }

    @Test
    fun `a provisioned group shows the IdP-managed badge and its externalId`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering", externalId = "idp-7"))

            val body = authed.get("/admin/workspaces/acme/groups/${group.id!!.value}").bodyAsText()

            assertTrue(body.contains(EnglishStrings.SCIM_IDP_MANAGED_BADGE))
            assertTrue(body.contains("idp-7"), "the correlation key must be readable, not just implied")
            assertTrue(body.contains(EnglishStrings.SCIM_IDP_MANAGED_MAY_BE_OVERWRITTEN))
        }

    @Test
    fun `a locally created group shows no badge`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering"))

            val body = authed.get("/admin/workspaces/acme/groups/${group.id!!.value}").bodyAsText()

            assertFalse(body.contains(EnglishStrings.SCIM_IDP_MANAGED_BADGE))
            assertFalse(body.contains(EnglishStrings.SCIM_IDP_MANAGED_MAY_BE_OVERWRITTEN))
        }

    @Test
    fun `a provisioned group still says role assignment is editable`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering", externalId = "idp-7"))

            val body = authed.get("/admin/workspaces/acme/groups/${group.id!!.value}").bodyAsText()

            // SCIM never carries roleIds, so the badge must not scare an operator off the one
            // thing only this page can change.
            assertTrue(body.contains(EnglishStrings.SCIM_IDP_MANAGED_ROLES_EDITABLE))
        }

    @Test
    fun `the group edit form tracks unsaved changes and the create form does not`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering"))

            val detail = authed.get("/admin/workspaces/acme/groups/${group.id!!.value}").bodyAsText()
            assertTrue(Regex("""<form[^>]*id="edit-group-form"[^>]*data-dirty-form""").containsMatchIn(detail))
            assertTrue(detail.contains("""data-save-status="edit-group-form""""))
            assertTrue(detail.contains("data-unsaved-dot"))

            val create = authed.get("/admin/workspaces/acme/groups/create").bodyAsText()
            assertFalse(create.contains("data-dirty-form"), "a create form has nothing to lose yet")
            assertFalse(create.contains("data-save-status"))
            assertTrue(create.contains("""form="create-group-form""""), "Create stays in the sticky header")
        }

    // ─── Refused changes are reported, not redirected ───────────────────────

    private fun noRedirectClient(builder: io.ktor.server.testing.ApplicationTestBuilder): HttpClient =
        builder.createClient {
            install(HttpCookies)
            followRedirects = false
        }

    private fun workspaceUser(
        id: Int,
        username: String,
    ): User =
        userRepo.add(
            User(
                id = UserId(id),
                tenantId = workspace.id,
                username = username,
                email = "$username@acme.test",
                fullName = username,
                passwordHash = hasher.hash("pw"),
                enabled = true,
            ),
        )

    private fun workspaceRole(name: String): Role =
        roleRepo.add(Role(tenantId = workspace.id, name = name, scope = RoleScope.TENANT))

    private suspend fun HttpClient.post(
        url: String,
        vararg fields: Pair<String, String>,
    ): HttpResponse =
        submitForm(
            url = url,
            formParameters = Parameters.build { fields.forEach { (k, v) -> append(k, v) } },
        )

    private suspend fun assertRefused(
        response: HttpResponse,
        message: String,
        pageTitle: String,
    ) {
        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        val body = response.bodyAsText()
        assertContains(body, """<span class="notice__title">$message</span>""")
        assertContains(body, """<h1 class="page-header__title">$pageTitle</h1>""")
    }

    @Test
    fun `adding a child role that would create a cycle is refused on the role page`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val parent = workspaceRole("editor")
            val child = workspaceRole("viewer")
            roleRepo.addChildRole(parent.id!!, child.id!!)

            val response =
                client.post(
                    "/admin/workspaces/acme/roles/${child.id!!.value}/children",
                    "childRoleId" to parent.id!!.value.toString(),
                )

            assertRefused(response, "Adding this child role would create a circular dependency.", "viewer")
            assertEquals(emptyList(), roleRepo.findChildRoleIds(child.id!!), "no child was added")
        }

    @Test
    fun `role changes the service refuses re-render the role page with its reason`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val role = workspaceRole("editor")
            val base = "/admin/workspaces/acme/roles/${role.id!!.value}"

            assertRefused(client.post("$base/edit", "name" to " "), "Role name is required.", "editor")
            assertRefused(
                client.post("$base/children", "childRoleId" to role.id!!.value.toString()),
                "A role cannot include itself.",
                "editor",
            )
            assertRefused(client.post("$base/assign-user", "userId" to "999"), "User not found.", "editor")
            // The console admin lives in the master workspace, so this workspace cannot see them.
            assertRefused(client.post("$base/unassign-user", "userId" to "1"), "User not found.", "editor")
            assertEquals("editor", roleRepo.findById(role.id!!)?.name)
        }

    @Test
    fun `role changes against a role outside the workspace answer 404 and change nothing`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val foreign = roleRepo.add(Role(tenantId = masterTenant.id, name = "other", scope = RoleScope.TENANT))
            val child = roleRepo.add(Role(tenantId = masterTenant.id, name = "child", scope = RoleScope.TENANT))
            roleRepo.addChildRole(foreign.id!!, child.id!!)
            val base = "/admin/workspaces/acme/roles/${foreign.id!!.value}"

            assertEquals(HttpStatusCode.NotFound, client.post("$base/delete").status)
            assertEquals(
                HttpStatusCode.NotFound,
                client.post("$base/remove-child", "childRoleId" to child.id!!.value.toString()).status,
            )
            assertNotNull(roleRepo.findById(foreign.id!!))
            assertEquals(listOf(child.id), roleRepo.findChildRoleIds(foreign.id!!))
        }

    @Test
    fun `accepted role changes redirect as before`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val role = workspaceRole("editor")
            val other = workspaceRole("viewer")
            val user = workspaceUser(2, "alice")
            val base = "/admin/workspaces/acme/roles/${role.id!!.value}"

            fun assertRedirect(
                response: HttpResponse,
                location: String,
            ) {
                assertEquals(HttpStatusCode.Found, response.status)
                assertEquals(location, response.headers["Location"])
            }

            assertRedirect(client.post("$base/edit", "name" to "editors"), base)
            assertRedirect(client.post("$base/children", "childRoleId" to other.id!!.value.toString()), base)
            assertRedirect(client.post("$base/remove-child", "childRoleId" to other.id!!.value.toString()), base)
            assertRedirect(
                client.post("$base/assign-user", "userId" to user.id!!.value.toString()),
                "$base?saved=assigned",
            )
            assertRedirect(
                client.post("$base/unassign-user", "userId" to user.id!!.value.toString()),
                "$base?saved=unassigned",
            )
            assertRedirect(client.post("$base/delete"), "/admin/workspaces/acme/roles")
        }

    @Test
    fun `group changes the service refuses re-render the group page with its reason`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering"))
            val foreignRole = roleRepo.add(Role(tenantId = masterTenant.id, name = "other", scope = RoleScope.TENANT))
            val base = "/admin/workspaces/acme/groups/${group.id!!.value}"

            assertRefused(client.post("$base/edit", "name" to " "), "Group name is required.", "Engineering")
            assertRefused(
                client.post("$base/assign-role", "roleId" to foreignRole.id!!.value.toString()),
                "Group and role must belong to the same workspace.",
                "Engineering",
            )
            assertRefused(client.post("$base/add-member", "userId" to "999"), "User not found.", "Engineering")
            assertRefused(client.post("$base/remove-member", "userId" to "1"), "User not found.", "Engineering")
            assertEquals(emptyList(), groupRepo.findRoleIdsForGroup(group.id!!))
            assertEquals("Engineering", groupRepo.findById(group.id!!)?.name)
        }

    @Test
    fun `group changes against a group outside the workspace answer 404`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val foreign = groupRepo.add(Group(tenantId = masterTenant.id, name = "Other"))
            val role = roleRepo.add(Role(tenantId = masterTenant.id, name = "other", scope = RoleScope.TENANT))
            groupRepo.assignRoleToGroup(foreign.id!!, role.id!!)

            val response =
                client.post(
                    "/admin/workspaces/acme/groups/${foreign.id!!.value}/unassign-role",
                    "roleId" to role.id!!.value.toString(),
                )

            assertEquals(HttpStatusCode.NotFound, response.status)
            assertEquals(listOf(role.id), groupRepo.findRoleIdsForGroup(foreign.id!!))
        }

    @Test
    fun `accepted group changes redirect as before`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering"))
            val role = workspaceRole("editor")
            val user = workspaceUser(2, "alice")
            val base = "/admin/workspaces/acme/groups/${group.id!!.value}"

            fun assertRedirect(
                response: HttpResponse,
                location: String,
            ) {
                assertEquals(HttpStatusCode.Found, response.status)
                assertEquals(location, response.headers["Location"])
            }

            assertRedirect(client.post("$base/edit", "name" to "Platform"), base)
            assertRedirect(client.post("$base/assign-role", "roleId" to role.id!!.value.toString()), base)
            assertRedirect(client.post("$base/unassign-role", "roleId" to role.id!!.value.toString()), base)
            assertRedirect(
                client.post("$base/add-member", "userId" to user.id!!.value.toString()),
                "$base?saved=member_added",
            )
            assertRedirect(
                client.post("$base/remove-member", "userId" to user.id!!.value.toString()),
                "$base?saved=member_removed",
            )
            assertRedirect(client.post("$base/delete"), "/admin/workspaces/acme/groups")
        }

    // ─── Every Remove confirms ──────────────────────────────────────────────

    private fun removeButtons(html: String): List<String> =
        Regex("""<button[^>]*>Remove</button>""").findAll(html).map { it.value }.toList()

    @Test
    fun `every Remove on the role page asks for confirmation`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val role = workspaceRole("editor")
            val child = workspaceRole("viewer")
            roleRepo.addChildRole(role.id!!, child.id!!)
            val user = workspaceUser(2, "alice")
            roleRepo.assignRoleToUser(user.id!!, role.id!!)

            val buttons = removeButtons(client.get("/admin/workspaces/acme/roles/${role.id!!.value}").bodyAsText())

            assertEquals(2, buttons.size, "one Remove per child role and per user")
            assertContains(buttons[0], """data-confirm="Remove viewer from role editor?"""")
            assertContains(buttons[1], """data-confirm="Remove role editor from alice?"""")
        }

    @Test
    fun `every Remove on the group page asks for confirmation`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering"))
            val role = workspaceRole("editor")
            groupRepo.assignRoleToGroup(group.id!!, role.id!!)
            val user = workspaceUser(2, "alice")
            groupRepo.addUserToGroup(user.id!!, group.id!!)

            val buttons =
                removeButtons(client.get("/admin/workspaces/acme/groups/${group.id!!.value}").bodyAsText())

            assertEquals(2, buttons.size, "one Remove per role and per member")
            assertContains(buttons[0], """data-confirm="Remove role editor from group Engineering?"""")
            assertContains(buttons[1], """data-confirm="Remove alice from group Engineering?"""")
        }

    private suspend fun login(client: HttpClient) {
        client.submitForm(url = "/test-admin-login", formParameters = Parameters.build { })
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
                call.sessions.set(AdminSession(userId = 1, tenantId = 1, username = "admin"))
                call.respond(HttpStatusCode.OK, "session set")
            }
            adminRoutes(
                accountService =
                    AdminAccountService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        auditLog = auditLogPort,
                        credentialFlowService = credentialFlowService(),
                    ),
                workspaceSettingsService =
                    com.kauth.domain.service
                        .WorkspaceSettingsService(tenantRepo, auditLogPort),
                adminUserService =
                    com.kauth.domain.service.AdminUserService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        sessionRepository = sessionRepo,
                        passwordHasher = hasher,
                        auditLog = auditLogPort,
                        credentialFlowService = credentialFlowService(),
                        collisionCheck =
                            com.kauth.domain.service
                                .IdentifierCollisionCheck(userRepo),
                        usernameGenerator =
                            com.kauth.domain.service
                                .UsernameGenerator(userRepo),
                    ),
                applicationManagementService =
                    com.kauth.domain.service.ApplicationManagementService(
                        applicationRepository = appRepo,
                        tenantRepository = tenantRepo,
                        passwordHasher = hasher,
                        auditLog = auditLogPort,
                    ),
                roleGroupService = roleGroupService,
                appInfo = AppInfo(),
                tenantRepository = tenantRepo,
                applicationRepository = appRepo,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                auditLogRepository = auditLogRepo,
                keyProvisioningService = keyProvisioningService,
                apiKeyService = ApiKeyService(apiKeyRepository = apiKeyRepo, tenantRepository = tenantRepo),
                encryptionService = encryptionService,
                roleRepository = roleRepo,
                userAttributeService =
                    com.kauth.domain.service.UserAttributeService(
                        userAttributeRepository = FakeUserAttributeRepository(),
                        userRepository = userRepo,
                    ),
                claimMapperService =
                    CachingClaimMapperService(mapperRepository = FakeTenantClaimMapperRepository()),
            )
        }
    }

    private fun credentialFlowService() =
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
}
