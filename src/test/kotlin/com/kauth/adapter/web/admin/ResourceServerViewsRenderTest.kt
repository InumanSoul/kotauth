package com.kauth.adapter.web.admin

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuthorizedApplication
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.ResourceServerId
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import kotlinx.html.HTML
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * View-layer tests for the APIs pages in [ResourceServerViews].
 *
 * The APIs nav entry lives in the Apps sidebar, not Settings. These pages must render with
 * `Rail.APPS` so the "Apps" rail item — and the "APIs" entry inside it — actually highlight.
 */
class ResourceServerViewsRenderTest {
    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    private val workspace =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    @Test
    fun `resource servers list page marks the Apps rail active, not Settings`() {
        val html =
            render(
                resourceServersListPageImpl(
                    workspace = workspace,
                    allWorkspaces = emptyList(),
                    loggedInAs = "admin",
                    resources = emptyList(),
                ),
            )

        assertTrue(
            html.contains("title=\"Apps\" class=\"rail__item rail__item--active\"") ||
                html.contains("class=\"rail__item rail__item--active\" title=\"Apps\""),
            "Apps rail icon must be highlighted",
        )
        assertFalse(
            html.contains("title=\"Settings\" class=\"rail__item rail__item--active\"") ||
                html.contains("class=\"rail__item rail__item--active\" title=\"Settings\""),
            "Settings rail icon must NOT be highlighted on the APIs page",
        )
        assertTrue(
            Regex("<a href=\"[^\"]*apis[^\"]*\"[^>]*sidebar__item--active").containsMatchIn(html) ||
                Regex("sidebar__item--active[^>]*>\\s*<span>\\s*APIs").containsMatchIn(html),
            "The APIs entry in the Apps sidebar must be highlighted",
        )
    }

    @Test
    fun `resource server form page marks the Apps rail active, not Settings`() {
        val html =
            render(
                apiFormPageView(
                    ApiFormPage(workspace = workspace, allWorkspaces = emptyList(), loggedInAs = "admin"),
                ),
            )

        assertTrue(
            html.contains("title=\"Apps\" class=\"rail__item rail__item--active\"") ||
                html.contains("class=\"rail__item rail__item--active\" title=\"Apps\""),
            "Apps rail icon must be highlighted",
        )
        assertFalse(
            html.contains("title=\"Settings\" class=\"rail__item rail__item--active\"") ||
                html.contains("class=\"rail__item rail__item--active\" title=\"Settings\""),
            "Settings rail icon must NOT be highlighted on the APIs page",
        )
    }

    private val api =
        ResourceServer(
            id = ResourceServerId(7),
            tenantId = TenantId(1),
            identifier = "orders-api",
            name = "Orders API",
            scopes = listOf("read:orders", "write:orders"),
            scopeDescriptions = mapOf("read:orders" to "See your orders"),
        )

    private fun app(
        id: Int,
        name: String,
        enabled: Boolean = true,
    ) = AuthorizedApplication(ApplicationId(id), name.lowercase().replace(' ', '-'), name, enabled)

    private fun list(
        resources: List<ResourceServer>,
        usedBy: Map<ResourceServerId, List<AuthorizedApplication>> = emptyMap(),
    ) = render(resourceServersListPageImpl(workspace, emptyList(), "admin", resources, usedBy))

    private fun form(page: ApiFormPage) = render(apiFormPageView(page))

    private fun editPage(
        stored: ResourceServer = api,
        usedBy: List<AuthorizedApplication> = emptyList(),
    ) = ApiFormPage(
        workspace = workspace,
        allWorkspaces = emptyList(),
        loggedInAs = "admin",
        api = stored,
        identifier = stored.identifier,
        name = stored.name,
        scopesText = scopeLines(stored),
        usedBy = usedBy,
    )

    @Test
    fun `an empty list says so with a Register API link and no table`() {
        val html = list(emptyList())

        assertTrue(html.contains("No APIs yet."))
        assertTrue(html.contains("class=\"empty-line__action\">Register API</a>"))
        assertFalse(html.contains("data-table"))
    }

    @Test
    fun `each row links to its API and shows the identifier under the name`() {
        val html = list(listOf(api))

        assertTrue(
            html.contains("href=\"/admin/workspaces/acme/apis/7/edit\" class=\"data-table__name\">Orders API</a>"),
        )
        assertTrue(html.contains("api-list__identifier\">orders-api</span>"))
        assertTrue(html.contains("badge badge--active\">Enabled"))
    }

    @Test
    fun `the scopes column shows three scopes and how many more`() {
        val many = api.copy(scopes = listOf("a", "b", "c", "d", "e"))

        val html = list(listOf(many))

        listOf("a", "b", "c").forEach { assertTrue(html.contains("badge badge--muted\">$it</span>"), it) }
        assertFalse(html.contains("badge badge--muted\">d</span>"))
        assertTrue(html.contains("+2 more"))
    }

    @Test
    fun `an API with no scopes shows Any scope and the note explaining it`() {
        val withNote = list(listOf(api.copy(scopes = emptyList())))
        val withoutNote = list(listOf(api))

        assertTrue(withNote.contains("badge badge--warn\">Any scope</span>"))
        assertTrue(withNote.contains("keeps every scope the application asked for"))
        assertFalse(withoutNote.contains("Any scope"))
    }

    @Test
    fun `used by shows two application names, how many more, and marks a disabled one`() {
        val apps = listOf(app(1, "Admin panel", enabled = false), app(2, "Web shop"), app(3, "Mobile"))

        val html = list(listOf(api), mapOf(api.id!! to apps))

        assertTrue(html.contains("api-list__app\">Admin panel</span>"))
        assertTrue(html.contains("(disabled)"))
        assertTrue(html.contains("api-list__app\">Web shop</span>"))
        assertFalse(html.contains("Mobile"))
        assertTrue(html.contains("api-list__more\"> +1</span>"))
    }

    @Test
    fun `an API no application uses shows a dash`() {
        val html = list(listOf(api))

        assertTrue(html.contains("aria-label=\"Not used yet\">\u2014</span>"))
    }

    @Test
    fun `the register form has an editable identifier and the scopes textarea, rows hidden until JS`() {
        val html = form(ApiFormPage(workspace = workspace, allWorkspaces = emptyList(), loggedInAs = "admin"))

        assertTrue(html.contains("name=\"identifier\""))
        assertTrue(html.contains("name=\"scopes\""))
        assertTrue(Regex("<div hidden[^>]*data-scope-rows").containsMatchIn(html))
        assertTrue(Regex("<button[^>]*hidden[^>]*data-scope-mode").containsMatchIn(html))
        assertTrue(html.contains("No scopes listed. Tokens are not narrowed"))
        assertFalse(html.contains("data-dirty-form"))
        assertFalse(html.contains("Danger zone"))
        assertFalse(html.contains("data-declared"))
    }

    @Test
    fun `the edit form shows the identifier read-only with its hint, and the scopes as text`() {
        val html = form(editPage())

        assertFalse(html.contains("name=\"identifier\""))
        assertTrue(html.contains("api-identifier__value\">orders-api</span>"))
        assertTrue(html.contains("The aud claim your API checks. It cannot be changed."))
        assertTrue(html.contains(">read:orders See your orders\nwrite:orders</textarea>"))
        assertTrue(html.contains("data-dirty-form"))
        assertTrue(html.contains("data-declared=\"read:orders\nwrite:orders\""))
        assertTrue(Regex("data-scope-empty=\"\"[^>]*hidden|hidden[^>]*data-scope-empty").containsMatchIn(html))
    }

    @Test
    fun `refused scopes are flagged for the rows and the textarea is marked invalid`() {
        val html = form(editPage().copy(scopesText = "read\nread", flaggedScopes = listOf("read", "x\"y")))

        assertTrue(html.contains("data-flagged=\"read\nx&quot;y\""))
        assertTrue(html.contains("aria-invalid=\"true\""))
        assertEquals(1, Regex(">read\nread</textarea>").findAll(html).count())
    }

    @Test
    fun `used by lists each application linked to its page, or says none`() {
        val html = form(editPage(usedBy = listOf(app(1, "Web shop"), app(2, "Old app", enabled = false))))
        val empty = form(editPage())

        assertTrue(html.contains("href=\"/admin/workspaces/acme/applications/web-shop\""))
        assertTrue(html.contains("badge badge--warn\">Disabled</span>"))
        assertTrue(empty.contains("No application is authorized for this API yet."))
    }

    @Test
    fun `an enabled API offers Disable with a confirmation, a disabled one Enable without`() {
        val enabled = form(editPage())
        val disabled = form(editPage(api.copy(enabled = false)))

        assertTrue(
            Regex("action=\"/admin/workspaces/acme/apis/7/disable\"[\\s\\S]*?data-confirm=").containsMatchIn(enabled),
        )
        assertTrue(enabled.contains("btn btn--danger btn--sm"))
        assertTrue(disabled.contains("/apis/7/enable"))
        assertFalse(disabled.contains("data-confirm=\"Disable"))
        assertTrue(disabled.contains("This API is disabled"))
    }

    @Test
    fun `delete in the danger zone leads to the typed confirmation page`() {
        val html = form(editPage())

        assertTrue(html.contains("href=\"/admin/workspaces/acme/apis/7/delete\""))
    }

    @Test
    fun `the delete page asks for the identifier and keeps what was typed`() {
        val html =
            render(
                apiDeletePageView(
                    ApiDeletePage(
                        workspace = workspace,
                        allWorkspaces = emptyList(),
                        loggedInAs = "admin",
                        api = api,
                        authorizations = 2,
                        error = "Type the audience identifier exactly to confirm. Nothing was deleted.",
                        typed = "orders",
                    ),
                ),
            )

        assertTrue(html.contains("Type the audience identifier orders-api to confirm"))
        assertTrue(html.contains("name=\"confirmIdentifier\""))
        assertTrue(html.contains("value=\"orders\""))
        assertTrue(html.contains("Nothing was deleted."))
        assertTrue(html.contains("loses that authorization"))
    }
}
