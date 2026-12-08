package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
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

            val detail = authed.get("/admin/workspaces/acme/groups/${group.id!!.value}?edit=1").bodyAsText()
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
    fun `child changes against a role outside the workspace answer 404 and change nothing`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val foreign = roleRepo.add(Role(tenantId = masterTenant.id, name = "other", scope = RoleScope.TENANT))
            val child = roleRepo.add(Role(tenantId = masterTenant.id, name = "child", scope = RoleScope.TENANT))
            roleRepo.addChildRole(foreign.id!!, child.id!!)
            val base = "/admin/workspaces/acme/roles/${foreign.id!!.value}"

            assertEquals(
                HttpStatusCode.NotFound,
                client.post("$base/remove-child", "childRoleId" to child.id!!.value.toString()).status,
            )
            assertNotNull(roleRepo.findById(foreign.id!!))
            assertEquals(listOf(child.id), roleRepo.findChildRoleIds(foreign.id!!))
        }

    @Test
    fun `the console passes its admin as actor on role and group events`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val member = workspaceUser(30, "dana")
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering"))

            client.post("/admin/workspaces/acme/roles", "name" to "editor", "scope" to "tenant")
            client.post("/admin/workspaces/acme/groups", "name" to "Platform")
            client.post(
                "/admin/workspaces/acme/groups/${group.id!!.value}/add-member",
                "userId" to member.id!!.value.toString(),
            )

            val recorded =
                auditLogPort.events.filter {
                    it.eventType in
                        setOf(
                            AuditEventType.ADMIN_ROLE_CREATED,
                            AuditEventType.ADMIN_GROUP_CREATED,
                            AuditEventType.ADMIN_GROUP_MEMBER_ADDED,
                        )
                }
            assertEquals(3, recorded.size)
            recorded.forEach { assertEquals("admin", it.details["adminUsername"], "${it.eventType}") }
            assertEquals(member.id, recorded.single { it.eventType == AuditEventType.ADMIN_GROUP_MEMBER_ADDED }.userId)
        }

    @Test
    fun `creating a workspace from the console names the admin on the workspace and both default roles`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)

            client.post("/admin/workspaces", "slug" to "newco", "displayName" to "New Co")

            val created = auditLogPort.events.filter { it.eventType == AuditEventType.ADMIN_TENANT_CREATED }
            val roles = auditLogPort.events.filter { it.eventType == AuditEventType.ADMIN_ROLE_CREATED }
            assertEquals(1, created.size)
            assertEquals(2, roles.size)
            assertTrue((created + roles).all { it.details["adminUsername"] == "admin" })
        }

    @Test
    fun `a console backup export records who exported it and never the passphrase`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)

            val response =
                client.post(
                    "/admin/workspaces/acme/settings/backup",
                    "passphrase" to "a-long-enough-passphrase",
                    "confirmPassphrase" to "a-long-enough-passphrase",
                    "confirmSlug" to "acme",
                )

            assertEquals(HttpStatusCode.OK, response.status)
            val event = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_TENANT_EXPORTED }
            assertEquals("admin", event.details["adminUsername"])
            assertEquals("acme", event.details["sourceSlug"])
            assertFalse(event.details.values.any { it.contains("a-long-enough-passphrase") })
        }

    @Test
    fun `removing a role from a group records the admin and the console passes it`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering"))
            val role = workspaceRole("editor")
            groupRepo.assignRoleToGroup(group.id!!, role.id!!)

            client.post(
                "/admin/workspaces/acme/groups/${group.id!!.value}/unassign-role",
                "roleId" to role.id!!.value.toString(),
            )

            val event = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_GROUP_ROLE_UNASSIGNED }
            assertEquals("admin", event.details["adminUsername"])
            assertEquals("editor", event.details["roleName"])
        }

    private fun editFormValue(
        html: String,
        formId: String,
        field: String,
    ): String? {
        val form = html.substringAfter("""id="$formId"""").substringBefore("</form>")
        val input = Regex("""<input[^>]*name="$field"[^>]*>""").find(form)?.value ?: return null
        return Regex("""value="([^"]*)"""").find(input)?.groupValues?.get(1)
    }

    @Test
    fun `a refused role edit shows what the admin typed, not the stored values`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val role = workspaceRole("editor")
            workspaceRole("viewer")

            val response =
                client.post(
                    "/admin/workspaces/acme/roles/${role.id!!.value}/edit",
                    "name" to "viewer",
                    "description" to "Typed description",
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val body = response.bodyAsText()
            assertContains(body, "already exists in this scope.")
            assertContains(
                body,
                """<h1 class="page-header__title">editor</h1>""",
                message = "the title keeps the stored name",
            )
            assertEquals("viewer", editFormValue(body, "edit-role-form", "name"))
            assertEquals("Typed description", editFormValue(body, "edit-role-form", "description"))
            assertEquals("editor", roleRepo.findById(role.id!!)?.name)
        }

    @Test
    fun `a refused group edit shows what the admin typed, not the stored values`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering", description = "Stored"))
            groupRepo.add(Group(tenantId = workspace.id, name = "Platform"))

            val response =
                client.post(
                    "/admin/workspaces/acme/groups/${group.id!!.value}/edit",
                    "name" to "Platform",
                    "description" to "Typed description",
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val body = response.bodyAsText()
            assertContains(body, "already exists at this level.")
            assertContains(body, """<h1 class="page-header__title">Engineering</h1>""")
            assertEquals("Platform", editFormValue(body, "edit-group-form", "name"))
            assertEquals("Typed description", editFormValue(body, "edit-group-form", "description"))
            assertEquals("Stored", groupRepo.findById(group.id!!)?.description)
        }

    @Test
    fun `deleting a role or group that is already gone goes back to the list`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val role = workspaceRole("editor")
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering"))
            val roleDelete = "/admin/workspaces/acme/roles/${role.id!!.value}/delete"
            val groupDelete = "/admin/workspaces/acme/groups/${group.id!!.value}/delete"

            // The second submit of a double click finds nothing left to delete.
            client.post(roleDelete)
            client.post(groupDelete)
            val roleAgain = client.post(roleDelete)
            val groupAgain = client.post(groupDelete)

            assertEquals(HttpStatusCode.Found, roleAgain.status)
            assertEquals("/admin/workspaces/acme/roles", roleAgain.headers["Location"])
            assertEquals(HttpStatusCode.Found, groupAgain.status)
            assertEquals("/admin/workspaces/acme/groups", groupAgain.headers["Location"])
        }

    @Test
    fun `deleting a role from another workspace goes to the list and leaves it in place`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val foreign = roleRepo.add(Role(tenantId = masterTenant.id, name = "other", scope = RoleScope.TENANT))

            val response = client.post("/admin/workspaces/acme/roles/${foreign.id!!.value}/delete")

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/admin/workspaces/acme/roles", response.headers["Location"])
            assertNotNull(roleRepo.findById(foreign.id!!))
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

            assertEquals(2, buttons.size, "one Remove per direct holder and per included role")
            assertContains(buttons[0], """data-confirm="Remove role editor from alice?"""")
            assertContains(buttons[1], """data-confirm="Remove viewer from role editor?"""")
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

            assertEquals(2, buttons.size, "one Remove per member and per role")
            assertContains(buttons[0], """data-confirm="Remove alice from group Engineering?"""")
            assertContains(buttons[1], """data-confirm="Remove role editor from group Engineering?"""")
        }

    // ─── Role page ──────────────────────────────────────────────────────────

    @Test
    fun `the role page says who has the role and why, with Remove only for direct holders`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val viewer = workspaceRole("viewer")
            val editor = workspaceRole("editor")
            roleRepo.addChildRole(editor.id!!, viewer.id!!)
            val org = groupRepo.add(Group(tenantId = workspace.id, name = "Org"))
            val team = groupRepo.add(Group(tenantId = workspace.id, name = "Team", parentGroupId = org.id))
            groupRepo.assignRoleToGroup(org.id!!, viewer.id!!)
            val alice = workspaceUser(2, "alice")
            val bob = workspaceUser(3, "bob")
            val carol = workspaceUser(4, "carol")
            roleRepo.assignRoleToUser(alice.id!!, viewer.id!!)
            groupRepo.addUserToGroup(alice.id!!, org.id!!)
            groupRepo.addUserToGroup(bob.id!!, team.id!!)
            roleRepo.assignRoleToUser(carol.id!!, editor.id!!)

            val body = client.get("/admin/workspaces/acme/roles/${viewer.id!!.value}").bodyAsText()

            assertContains(body, EnglishStrings.ROLE_KIND_WORKSPACE)
            assertContains(body, EnglishStrings.ROLE_HOLDERS_HEADING)
            val rows = Regex("""<tr>.*?</tr>""", RegexOption.DOT_MATCHES_ALL).findAll(body).map { it.value }.toList()
            val alicesRow = rows.single { it.contains("/users/2") }
            assertContains(alicesRow, "Assigned directly")
            assertContains(alicesRow, "Group: Org")
            assertContains(alicesRow, "Remove role viewer from alice? alice keeps it through Group: Org.")
            val bobsRow = rows.single { it.contains("/users/3") }
            assertContains(bobsRow, "Group: Team, from Org")
            assertFalse(bobsRow.contains(">Remove<"), "an inherited holder is removed by changing the group")
            val carolsRow = rows.single { it.contains("/users/4") }
            assertContains(carolsRow, "Role: editor")
            assertFalse(carolsRow.contains(">Remove<"))
            assertContains(body, EnglishStrings.ROLE_HOLDERS_ADD_HINT)
            // Given through groups: Org, counting everyone it reaches (alice in Org, bob below it).
            assertContains(body, """href="/admin/workspaces/acme/groups/${org.id!!.value}"""")
            assertContains(body, "2 members")
            assertContains(body, EnglishStrings.ROLE_GROUPS_HINT)
        }

    @Test
    fun `the role page lists what the role also grants and what tokens carry`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val admin = workspaceRole("admin-role")
            val editor = workspaceRole("editor")
            val viewer = workspaceRole("viewer")
            roleRepo.addChildRole(admin.id!!, editor.id!!)
            roleRepo.addChildRole(editor.id!!, viewer.id!!)

            val body = client.get("/admin/workspaces/acme/roles/${admin.id!!.value}").bodyAsText()

            assertContains(body, EnglishStrings.ROLE_INCLUDES_HEADING)
            assertContains(body, "Anyone with admin-role also gets: editor.")
            assertContains(body, ">${EnglishStrings.ROLE_INCLUDE}<")
            assertContains(body, EnglishStrings.ROLE_INCLUDES_CYCLE_HINT)
            assertContains(
                body,
                "Every access token issued to a signed-in user carries it, with every role it also grants:",
            )
            assertContains(body, "realm_access.roles")
            assertContains(body, "[&quot;admin-role&quot;, &quot;editor&quot;, &quot;viewer&quot;]")
            assertFalse(body.contains("only in tokens issued to"))
        }

    @Test
    fun `an application role says which application and lands in that client's resource_access`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val app =
                appRepo.add(
                    com.kauth.domain.model.Application(
                        id =
                            com.kauth.domain.model
                                .ApplicationId(50),
                        tenantId = workspace.id,
                        clientId = "billing-web",
                        name = "Billing",
                        description = null,
                        accessType = com.kauth.domain.model.AccessType.PUBLIC,
                        enabled = true,
                    ),
                )
            val role =
                roleRepo.add(
                    Role(tenantId = workspace.id, name = "payer", scope = RoleScope.CLIENT, clientId = app.id),
                )

            val body = client.get("/admin/workspaces/acme/roles/${role.id!!.value}").bodyAsText()

            assertContains(body, "Application role \u00b7 Billing")
            assertContains(body, "Access tokens issued to Billing carry it, with every role it also grants:")
            assertContains(body, "resource_access.billing-web.roles")
            assertContains(body, "[&quot;payer&quot;]")
            assertFalse(body.contains("only in tokens issued to"), "its own app's claim needs no caveat")
        }

    @Test
    fun `a role including another application's role says that claim reaches only that application`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)

            fun app(
                id: Int,
                clientId: String,
                name: String,
            ) = appRepo.add(
                com.kauth.domain.model.Application(
                    id =
                        com.kauth.domain.model
                            .ApplicationId(id),
                    tenantId = workspace.id,
                    clientId = clientId,
                    name = name,
                    description = null,
                    accessType = com.kauth.domain.model.AccessType.PUBLIC,
                    enabled = true,
                ),
            )
            val billing = app(50, "billing-web", "Billing")
            val reports = app(51, "reports-web", "Reports")
            val payer =
                roleRepo.add(
                    Role(tenantId = workspace.id, name = "payer", scope = RoleScope.CLIENT, clientId = billing.id),
                )
            val reader =
                roleRepo.add(
                    Role(tenantId = workspace.id, name = "reader", scope = RoleScope.CLIENT, clientId = reports.id),
                )
            roleRepo.addChildRole(payer.id!!, reader.id!!)

            val body = client.get("/admin/workspaces/acme/roles/${payer.id!!.value}").bodyAsText()

            assertContains(body, "resource_access.billing-web.roles")
            assertContains(body, "resource_access.reports-web.roles")
            assertContains(body, "(only in tokens issued to Reports)")
            assertFalse(body.contains("(only in tokens issued to Billing)"))
        }

    @Test
    fun `a disabled holder is marked Disabled`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val role = workspaceRole("viewer")
            val dora = userRepo.add(workspaceUser(5, "dora").copy(enabled = false))
            roleRepo.assignRoleToUser(dora.id!!, role.id!!)
            val eve = workspaceUser(6, "eve")
            roleRepo.assignRoleToUser(eve.id!!, role.id!!)

            val body = client.get("/admin/workspaces/acme/roles/${role.id!!.value}").bodyAsText()

            val rows = Regex("""<tr>.*?</tr>""", RegexOption.DOT_MATCHES_ALL).findAll(body).map { it.value }.toList()
            assertContains(rows.single { it.contains("/users/5") }, EnglishStrings.USERS_STATUS_DISABLED)
            assertFalse(rows.single { it.contains("/users/6") }.contains(EnglishStrings.USERS_STATUS_DISABLED))
        }

    @Test
    fun `the role page lists the first holders and counts the rest`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val role = workspaceRole("member")
            (1..ROLE_HOLDERS_SHOWN + 1).forEach { i ->
                roleRepo.assignRoleToUser(workspaceUser(1000 + i, "u${1000 + i}").id!!, role.id!!)
            }

            val body = client.get("/admin/workspaces/acme/roles/${role.id!!.value}").bodyAsText()

            assertContains(body, "Showing $ROLE_HOLDERS_SHOWN of ${ROLE_HOLDERS_SHOWN + 1}.")
            assertEquals(ROLE_HOLDERS_SHOWN, Regex("""href="/admin/workspaces/acme/users/""").findAll(body).count())
        }

    @Test
    fun `a group with 150 members shows 100 of 150`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Everyone"))
            val role = workspaceRole("member")
            groupRepo.assignRoleToGroup(group.id!!, role.id!!)
            (1..150).forEach { i -> groupRepo.addUserToGroup(workspaceUser(1000 + i, "u${1000 + i}").id!!, group.id!!) }
            userRepo.findByIdsRequests.clear()

            val body = client.get("/admin/workspaces/acme/groups/${group.id!!.value}").bodyAsText()

            assertContains(body, "Showing $GROUP_MEMBERS_SHOWN of 150.")
            assertEquals(GROUP_MEMBERS_SHOWN, Regex("""href="/admin/workspaces/acme/users/""").findAll(body).count())
            assertContains(body, "/users/1100\"")
            assertFalse(body.contains("/users/1101\""), "the 101st by username is counted, not listed")
            assertContains(body, "150 direct members get", message = "the roles note counts every member")
            assertEquals(GROUP_MEMBERS_SHOWN, userRepo.findByIdsRequests.single().size)
        }

    @Test
    fun `the role page counts a group's holders beyond the ones it lists`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val role = workspaceRole("member")
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Everyone"))
            groupRepo.assignRoleToGroup(group.id!!, role.id!!)
            (1..150).forEach { i -> groupRepo.addUserToGroup(workspaceUser(1000 + i, "u${1000 + i}").id!!, group.id!!) }

            val body = client.get("/admin/workspaces/acme/roles/${role.id!!.value}").bodyAsText()

            assertContains(body, "Showing $ROLE_HOLDERS_SHOWN of 150.")
            assertContains(body, "150 members")
        }

    @Test
    fun `delete sits in the More menu and editing opens only on Edit`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val role = workspaceRole("editor")
            val base = "/admin/workspaces/acme/roles/${role.id!!.value}"

            val body = client.get(base).bodyAsText()

            assertContains(body, """<details class="menu">""")
            assertContains(body, """data-confirm="Delete role editor?"""")
            assertContains(body, """href="$base?edit=1"""")
            assertFalse(body.contains("edit-role-form\""), "the edit form stays closed until Edit")
            val editing = client.get("$base?edit=1").bodyAsText()
            assertEquals("editor", editFormValue(editing, "edit-role-form", "name"))
        }

    // ─── Group page ─────────────────────────────────────────────────────────

    @Test
    fun `a top-level group says so and inherits nothing`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Org"))

            val body = client.get("/admin/workspaces/acme/groups/${group.id!!.value}").bodyAsText()

            assertContains(body, EnglishStrings.GROUP_TOP_LEVEL)
            assertContains(body, EnglishStrings.GROUP_INHERITED_TOP_LEVEL)
            assertContains(body, EnglishStrings.GROUP_MEMBERS_EMPTY)
            assertContains(body, EnglishStrings.GROUP_ROLES_NONE)
            assertContains(body, EnglishStrings.GROUP_PROVISIONING_LOCAL_BEFORE)
            assertContains(body, """data-confirm="Delete group Org?"""")
        }

    @Test
    fun `a provisioned group's provisioning card shows the IdP-managed details instead of the local note`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val group = groupRepo.add(Group(tenantId = workspace.id, name = "Engineering", externalId = "idp-42"))

            val body = client.get("/admin/workspaces/acme/groups/${group.id!!.value}").bodyAsText()

            assertContains(body, EnglishStrings.SCIM_IDP_MANAGED_HEADING)
            assertContains(body, "idp-42")
            assertContains(body, EnglishStrings.SCIM_IDP_MANAGED_ROLES_EDITABLE)
            assertFalse(body.contains(EnglishStrings.GROUP_PROVISIONING_LOCAL_BEFORE))
        }

    @Test
    fun `a subgroup links its parent and shows the roles it inherits from above`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val org = groupRepo.add(Group(tenantId = workspace.id, name = "Org"))
            val eng = groupRepo.add(Group(tenantId = workspace.id, name = "Eng", parentGroupId = org.id))
            val team = groupRepo.add(Group(tenantId = workspace.id, name = "Team", parentGroupId = eng.id))
            val viewer = workspaceRole("viewer")
            val deployer = workspaceRole("deployer")
            groupRepo.assignRoleToGroup(org.id!!, viewer.id!!)
            groupRepo.assignRoleToGroup(eng.id!!, deployer.id!!)

            val body = client.get("/admin/workspaces/acme/groups/${team.id!!.value}").bodyAsText()

            assertContains(body, """Inside <a href="/admin/workspaces/acme/groups/${eng.id!!.value}">Eng</a>""")
            assertContains(body, "from Eng")
            assertContains(body, "from Org")
            assertContains(body, """href="/admin/workspaces/acme/roles/${viewer.id!!.value}"""")
            assertContains(body, """href="/admin/workspaces/acme/roles/${deployer.id!!.value}"""")
        }

    @Test
    fun `a group with subgroups lists them and keeps delete disabled with the reason`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val org = groupRepo.add(Group(tenantId = workspace.id, name = "Org"))
            val eng = groupRepo.add(Group(tenantId = workspace.id, name = "Eng", parentGroupId = org.id))
            val role = workspaceRole("viewer")
            groupRepo.assignRoleToGroup(org.id!!, role.id!!)
            groupRepo.addUserToGroup(workspaceUser(2, "alice").id!!, org.id!!)

            val body = client.get("/admin/workspaces/acme/groups/${org.id!!.value}").bodyAsText()

            assertContains(body, """href="/admin/workspaces/acme/groups/${eng.id!!.value}"""")
            assertContains(body, """href="/admin/workspaces/acme/groups/create?parent=${org.id!!.value}"""")
            assertContains(body, EnglishStrings.GROUP_DELETE_BLOCKED)
            assertContains(body, "menu__item--disabled")
            assertContains(body, "1 direct member gets viewer.")
        }

    @Test
    fun `Create subgroup presets the parent and returns to it`() =
        testApplication {
            application { installTestApp() }
            val client = noRedirectClient(this)
            login(client)
            val org = groupRepo.add(Group(tenantId = workspace.id, name = "Org"))

            val form = client.get("/admin/workspaces/acme/groups/create?parent=${org.id!!.value}").bodyAsText()
            assertContains(form, """<option value="${org.id!!.value}" selected="selected">Org</option>""")

            val response =
                client.post("/admin/workspaces/acme/groups", "name" to "Eng", "parentGroupId" to "${org.id!!.value}")
            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/admin/workspaces/acme/groups/${org.id!!.value}", response.headers["Location"])
            assertEquals(org.id, groupRepo.findByName(workspace.id, "Eng", org.id)?.parentGroupId)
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
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, appRepo),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                auditLogRepository = auditLogRepo,
                keyProvisioningService = keyProvisioningService,
                auditLogPort = auditLogPort,
                backupExporterService =
                    com.kauth.domain.service.BackupExporterService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        applicationRepository = appRepo,
                        roleRepository = roleRepo,
                        groupRepository = groupRepo,
                        claimMapperRepository = FakeTenantClaimMapperRepository(),
                        identityProviderRepository = com.kauth.fakes.FakeIdentityProviderRepository(),
                        tenantKeyRepository = com.kauth.fakes.FakeTenantKeyRepository(),
                        userAttributeRepository = FakeUserAttributeRepository(),
                        auditLogRepository = null,
                    ),
                backupEncryptionPort = com.kauth.infrastructure.Pbkdf2AesGcmBackupEncryption(),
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
