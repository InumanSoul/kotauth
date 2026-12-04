package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import kotlinx.html.HTML
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * View-layer tests for the Overview card on [ApplicationViews.applicationDetailPageImpl].
 *
 * Grant types were previously only visible on the Edit form — an operator debugging an
 * `unauthorized_client` error had to leave the detail page to see what was registered.
 */
class ApplicationViewsRenderTest {
    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    private val workspace =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private fun app(
        grantTypes: Set<GrantType>,
        tokenExpiryOverride: Int? = null,
    ): Application =
        Application(
            id = ApplicationId(1),
            tenantId = TenantId(1),
            clientId = "billing-worker",
            name = "Billing Worker",
            description = null,
            accessType = AccessType.CONFIDENTIAL,
            enabled = true,
            redirectUris = emptyList(),
            grantTypes = grantTypes,
            tokenExpiryOverride = tokenExpiryOverride,
        )

    @Test
    fun `Overview card lists each registered grant type`() {
        val html =
            render(
                applicationDetailPageImpl(
                    workspace = workspace,
                    application = app(setOf(GrantType.CLIENT_CREDENTIALS)),
                    allWorkspaces = emptyList(),
                    loggedInAs = "admin",
                ),
            )

        assertTrue(html.contains(EnglishStrings.GRANT_TYPES_LABEL))
        assertTrue(html.contains(GrantType.CLIENT_CREDENTIALS.label))
        assertFalse(html.contains(GrantType.AUTHORIZATION_CODE.label))
    }

    @Test
    fun `Overview card shows None for a bearer-only app with no grants`() {
        val html =
            render(
                applicationDetailPageImpl(
                    workspace = workspace,
                    application = app(emptySet()),
                    allWorkspaces = emptyList(),
                    loggedInAs = "admin",
                ),
            )

        assertTrue(html.contains(EnglishStrings.GRANT_TYPES_LABEL))
        assertTrue(html.contains(">None<"))
    }

    private fun detail(
        grantTypes: Set<GrantType>,
        availableDefaultRoles: List<Role> = emptyList(),
        tokenExpiryOverride: Int? = null,
    ): String =
        render(
            applicationDetailPageImpl(
                workspace = workspace,
                application = app(grantTypes, tokenExpiryOverride),
                allWorkspaces = emptyList(),
                loggedInAs = "admin",
                availableDefaultRoles = availableDefaultRoles,
            ),
        )

    @Test
    fun `a client-credentials-only app hides the sign-in cards and says why`() {
        val html = detail(setOf(GrantType.CLIENT_CREDENTIALS))

        assertFalse(html.contains(EnglishStrings.APP_REDIRECT_URIS))
        assertFalse(html.contains(EnglishStrings.APP_OPEN_SIGN_IN))
        assertFalse(html.contains(EnglishStrings.APP_DEFAULT_ROLES))
        assertFalse(html.contains(">${EnglishStrings.APP_LAUNCHER}<"))
        assertTrue(html.contains(EnglishStrings.APP_NO_INTERACTIVE_SIGN_IN))
    }

    @Test
    fun `an authorization-code app keeps the sign-in cards`() {
        val html = detail(setOf(GrantType.AUTHORIZATION_CODE, GrantType.REFRESH_TOKEN))

        assertTrue(html.contains(EnglishStrings.APP_REDIRECT_URIS))
        assertFalse(html.contains(EnglishStrings.APP_OPEN_SIGN_IN), "no redirect URI yet, so nothing to open")
        assertTrue(html.contains(EnglishStrings.APP_DEFAULT_ROLES))
        assertFalse(html.contains(EnglishStrings.APP_NO_INTERACTIVE_SIGN_IN))
    }

    @Test
    fun `the default-role picker starts on a placeholder, not the first role`() {
        val admin = Role(id = RoleId(7), tenantId = TenantId(1), name = "admin")
        val html = detail(setOf(GrantType.AUTHORIZATION_CODE), availableDefaultRoles = listOf(admin))

        val placeholder = Regex("""<option[^>]*value=""[^>]*>${EnglishStrings.APP_DEFAULT_ROLE_PLACEHOLDER}</option>""")
        assertTrue(placeholder.containsMatchIn(html))
        val selectedOption = Regex("""<option[^>]*selected[^>]*>([^<]*)</option>""").find(html)
        assertTrue(selectedOption?.groupValues?.get(1) == EnglishStrings.APP_DEFAULT_ROLE_PLACEHOLDER)
    }

    @Test
    fun `an app with its own token lifetime shows it as a readable duration`() {
        val html = detail(setOf(GrantType.CLIENT_CREDENTIALS), tokenExpiryOverride = 900)

        assertTrue(html.contains(EnglishStrings.APP_TOKEN_LIFETIMES_OWN))
        assertTrue(html.contains("access 15 minutes, refresh 1 day"))
        assertFalse(html.contains(EnglishStrings.APP_TOKEN_LIFETIMES_WORKSPACE))
    }

    @Test
    fun `an app without its own token lifetime shows the workspace defaults`() {
        val html = detail(setOf(GrantType.CLIENT_CREDENTIALS))

        assertTrue(html.contains(EnglishStrings.APP_TOKEN_LIFETIMES_WORKSPACE))
        assertTrue(html.contains("access 1 hour, refresh 1 day"))
    }

    @Test
    fun `durations read in the largest whole unit`() {
        assertEquals("45 seconds", readableDuration(45))
        assertEquals("1 minute", readableDuration(60))
        assertEquals("90 minutes", readableDuration(5400))
        assertEquals("2 hours", readableDuration(7200))
        assertEquals("2 days", readableDuration(172_800))
    }

    @Test
    fun `an application with nothing set shows an empty line on every card`() {
        val html =
            render(
                applicationDetailPageImpl(
                    workspace = workspace,
                    application = app(setOf(GrantType.AUTHORIZATION_CODE)).copy(accessType = AccessType.PUBLIC),
                    allWorkspaces = emptyList(),
                    loggedInAs = "admin",
                    authorizedApis = emptyList(),
                ),
            )

        assertTrue(html.contains(EnglishStrings.EMPTY_REDIRECT_URIS))
        assertTrue(html.contains(EnglishStrings.AUTHORIZED_APIS_CARD_EMPTY))
        assertTrue(html.contains(EnglishStrings.EMPTY_LAUNCHER))
        assertTrue(html.contains(EnglishStrings.APP_DEFAULT_ROLES_EMPTY))
        assertTrue(html.contains(EnglishStrings.APP_SECRET_NONE_PUBLIC))
        assertFalse(html.contains(EnglishStrings.APP_SECRET_REGENERATE))
    }

    @Test
    fun `a confidential app's secret card is masked and regenerates behind an inline confirmation`() {
        val html = detail(setOf(GrantType.CLIENT_CREDENTIALS))

        assertTrue(html.contains("••••"))
        assertTrue(html.contains("<details class=\"secret-regen\">"))
        assertTrue(html.contains(EnglishStrings.APP_SECRET_REGENERATE_WARNING))
        assertTrue(html.contains("/applications/billing-worker/regenerate-secret"))
        assertFalse(html.contains(EnglishStrings.APP_SECRET_SHOWN_ONCE))
    }

    @Test
    fun `disabling asks first, enabling does not`() {
        val enabled = detail(setOf(GrantType.CLIENT_CREDENTIALS))
        val disabled =
            render(
                applicationDetailPageImpl(
                    workspace = workspace,
                    application = app(setOf(GrantType.CLIENT_CREDENTIALS)).copy(enabled = false),
                    allWorkspaces = emptyList(),
                    loggedInAs = "admin",
                ),
            )

        assertTrue(
            enabled.contains("data-confirm=\"Disable Billing Worker? Sign-ins and token requests are refused.\""),
        )
        assertTrue(disabled.contains(EnglishStrings.APP_ENABLE))
        assertFalse(disabled.contains("data-confirm=\"Disable"))
    }

    @Test
    fun `a refused delete shows as a disabled menu item with the reason`() {
        val html =
            render(
                applicationDetailPageView(
                    ApplicationDetailPage(
                        workspace = workspace,
                        application = app(setOf(GrantType.AUTHORIZATION_CODE)).copy(clientId = "kotauth-portal"),
                        allWorkspaces = emptyList(),
                        loggedInAs = "admin",
                        deleteRefusal = "Built in.",
                    ),
                ),
            )

        assertFalse(html.contains("href=\"/admin/workspaces/acme/applications/kotauth-portal/delete\""))
        assertTrue(
            Regex(
                """aria-disabled="true"[^>]*>\s*<span class="menu__label">${EnglishStrings.APP_DELETE_MENU}""",
            ).containsMatchIn(html),
        )
        assertTrue(html.contains("Built in."))
    }

    private val spa =
        app(setOf(GrantType.AUTHORIZATION_CODE)).copy(
            clientId = "acme-mobile",
            accessType = AccessType.PUBLIC,
            redirectUris = listOf("com.acme.mobile://callback", "https://app.example.com/cb"),
        )

    @Test
    fun `Open Login sends a complete authorization request to the first redirect URI`() {
        val url = assertNotNull(loginPreviewUrl("acme", spa))
        val query =
            url.substringAfter("?").split("&").associate {
                it.substringBefore("=") to java.net.URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8)
            }

        assertTrue(url.startsWith("/t/acme/authorize?"))
        assertEquals("code", query["response_type"])
        assertEquals("acme-mobile", query["client_id"])
        assertEquals("com.acme.mobile://callback", query["redirect_uri"])
        assertEquals("openid", query["scope"])
        assertEquals("S256", query["code_challenge_method"])
        assertEquals(43, query["code_challenge"]?.length)
        assertEquals("login", query["prompt"], "an open session still shows the page")
        assertTrue(query["state"].orEmpty().isNotBlank())
    }

    @Test
    fun `Open Login is hidden when the application can't start a sign-in`() {
        assertNull(loginPreviewUrl("acme", spa.copy(redirectUris = emptyList())))
        assertNull(loginPreviewUrl("acme", spa.copy(enabled = false)))
        assertNull(loginPreviewUrl("acme", spa.copy(grantTypes = setOf(GrantType.CLIENT_CREDENTIALS))))
    }
}
