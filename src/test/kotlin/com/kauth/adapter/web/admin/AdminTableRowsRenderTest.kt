package com.kauth.adapter.web.admin

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Group
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import kotlinx.html.HTML
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** A table row is one link to its item; empty lists are one muted line, never a second create button. */
class AdminTableRowsRenderTest {
    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    /** The page's own content, without the shell's workspace switcher and context panel. */
    private fun content(html: String): String = html.substringAfter("content-inner")

    private val workspace = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme Corp", issuerUrl = null)

    private val user =
        User(
            id = UserId(7),
            tenantId = workspace.id,
            username = "ada",
            email = "ada@acme.example",
            fullName = "Ada Lovelace",
            passwordHash = "x",
        )

    private fun usersPage(users: List<User>): String =
        render(
            AdminView.userListPage(
                workspace = workspace,
                users = users,
                allWorkspaces = emptyList(),
                loggedInAs = "admin",
                search = null,
                page = 1,
                totalPages = 1,
                totalCount = users.size.toLong(),
                pageSize = 25,
            ),
        )

    private fun rolesPage(roles: List<Role>) = render(rolesListPageImpl(workspace, roles, emptyList(), "admin"))

    private fun groupsPage(groups: List<Group>) =
        render(groupsListPageImpl(workspace, groups, emptyList(), emptyList(), "admin"))

    private fun workspacesPage(workspaces: List<Tenant>) =
        render(workspaceListPageImpl(workspaces, emptyList(), "admin"))

    private fun appsPage(apps: List<Application>) =
        render(
            applicationsListPageImpl(
                workspace = workspace,
                allWorkspaces = emptyList(),
                apps = apps,
                loggedInAs = "admin",
            ),
        )

    private val app =
        Application(
            id = ApplicationId(3),
            tenantId = workspace.id,
            clientId = "billing-web",
            name = "Billing",
            description = null,
            accessType = AccessType.PUBLIC,
            enabled = true,
        )

    @Test
    fun `list rows carry no View detail button and end in a chevron`() {
        val pages =
            mapOf(
                "users" to usersPage(listOf(user)),
                "roles" to rolesPage(listOf(Role(id = RoleId(1), tenantId = workspace.id, name = "admin"))),
                "groups" to groupsPage(listOf(Group(id = GroupId(1), tenantId = workspace.id, name = "staff"))),
                "workspaces" to workspacesPage(listOf(workspace)),
                "apps" to appsPage(listOf(app)),
            )

        pages.forEach { (name, html) ->
            assertFalse(html.contains("View detail"), "$name list still renders a View detail button")
            assertContains(html, "data-table__chevron", message = "$name rows lack the trailing chevron")
            assertContains(html, "class=\"data-table__name\"", message = "$name rows lack the row link")
        }
    }

    @Test
    fun `each linked row has exactly one link`() {
        val html = usersPage(listOf(user))
        val row = html.substringAfter("id=\"user-table-body\"").substringBefore("</tbody>")

        assertEquals(1, Regex("<a ").findAll(row).count(), "A row is one link and one tab stop")
    }

    @Test
    fun `a webhook row is one link, with its actions left to the endpoint page`() {
        val endpoint =
            WebhookEndpoint(
                id = 4,
                tenantId = workspace.id,
                url = "https://hooks.acme.example/in",
                secret = "s",
                events = setOf(WebhookEventType.USER_CREATED),
            )
        val html = render(webhooksListPageImpl(workspace, listOf(endpoint), emptyMap(), emptyList(), "admin"))
        val row = content(html).substringAfter("<tbody>").substringBefore("</tbody>")

        assertEquals(1, Regex("<a ").findAll(row).count())
        assertContains(row, "/settings/webhooks/4\"")
        assertFalse(row.contains("<button") || row.contains("<form"))
    }

    @Test
    fun `empty lists render one line without a second create link`() {
        val cases =
            mapOf(
                "roles" to (rolesPage(emptyList()) to "/roles/create"),
                "groups" to (groupsPage(emptyList()) to "/groups/create"),
                "apps" to (appsPage(emptyList()) to "/applications/new"),
                "users" to (usersPage(emptyList()) to "/users/new"),
                "webhooks" to
                    (
                        render(webhooksListPageImpl(workspace, emptyList(), emptyMap(), emptyList(), "admin")) to
                            "/webhooks/new"
                    ),
            )

        cases.forEach { (name, pair) ->
            val (html, createHref) = pair
            assertContains(html, "class=\"empty-line\"", message = "$name empty list is not an empty line")
            assertFalse(html.contains("empty-state"), "$name empty list still renders the first-run block")
            assertEquals(
                1,
                Regex(Regex.escape(createHref) + "\"").findAll(content(html)).count(),
                "$name: the header's create button is the only create link",
            )
        }
    }

    @Test
    fun `a filtered user list offers to clear the filter inline`() {
        val html =
            render(
                AdminView.userListPage(
                    workspace = workspace,
                    users = emptyList(),
                    allWorkspaces = emptyList(),
                    loggedInAs = "admin",
                    search = "zed",
                    page = 1,
                    totalPages = 1,
                    totalCount = 0,
                    pageSize = 25,
                ),
            )

        assertContains(html, "No users match “zed”.")
        assertContains(html, "class=\"empty-line__action\"")
    }

    @Test
    fun `tables placed directly in the page scroll in their own container`() {
        assertContains(rolesPage(listOf(Role(id = RoleId(1), tenantId = workspace.id, name = "admin"))), "table-scroll")
        assertContains(usersPage(listOf(user)), "table-scroll")
    }

    @Test
    fun `the first-run workspace page keeps its block but drops the duplicate create button`() {
        val html = workspacesPage(emptyList())

        assertContains(html, "empty-state")
        assertEquals(1, Regex(Regex.escape("/admin/workspaces/new\"")).findAll(content(html)).count())
    }
}
