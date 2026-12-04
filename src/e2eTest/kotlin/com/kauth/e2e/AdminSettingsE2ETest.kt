package com.kauth.e2e

import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.options.WaitUntilState
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminSettingsE2ETest : E2ETestBase() {
    private val workspace =
        Tenant(
            id = TenantId(2),
            slug = "settings-ws",
            displayName = "Settings Workspace",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    @BeforeEach
    fun seedWorkspace() {
        tenantRepo.add(workspace)
    }

    @Test
    fun `general settings page does not leak value class toString`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings")

        val content = page.content()
        assertFalse(
            content.contains("TenantId(value="),
            "Settings page must not render TenantId value class toString",
        )
        assertTrue(
            content.contains("Settings Workspace") || content.contains("settings-ws"),
            "Settings page must render workspace name or slug",
        )
    }

    @Test
    fun `settings save redirects with saved param`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings")

        page.fill("input[name=displayName]", "Updated Workspace")
        page.locator("button[type=submit][form=general-form]").click()

        page.waitForURL(
            Pattern.compile(".*/settings\\?saved=true"),
            Page
                .WaitForURLOptions()
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                .setTimeout(5000.0),
        )
    }

    @Test
    fun `smtp settings page does not leak value class toString`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings/smtp")

        val content = page.content()
        assertFalse(
            content.contains("TenantId(value="),
            "SMTP page must not render TenantId value class toString",
        )
        assertTrue(
            content.contains("SMTP") || content.contains("smtp") || content.contains("Email"),
            "SMTP page must contain SMTP-related content",
        )
    }

    @Test
    fun `security policy page does not leak value class toString`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings/security")

        val content = page.content()
        assertFalse(
            content.contains("TenantId(value="),
            "Security page must not render TenantId value class toString",
        )
        assertTrue(
            content.contains("Security") || content.contains("Password") || content.contains("password"),
            "Security page must contain security-related content",
        )
    }

    // Stylesheets are not served here, so read the attribute rather than the layout.
    private fun isHidden(locator: Locator) = locator.getAttribute("hidden") != null

    @Test
    fun `an edit shows in the header and the sidebar, and Discard puts it back`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings")
        val status = page.locator("[data-save-status=general-form]")
        val discard = page.locator("[data-discard][form=general-form]")
        val dot = page.locator("[data-unsaved-dot]")
        val name = page.locator("input[name=displayName]")
        val original = name.inputValue()

        assertEquals("No unsaved changes", status.textContent())
        assertTrue(isHidden(discard))
        assertTrue(isHidden(dot))

        name.fill("Renamed Workspace")
        assertEquals("1 unsaved change", status.textContent())
        assertFalse(isHidden(discard))
        assertFalse(isHidden(dot))

        page.locator("input[name=tokenExpirySeconds]").fill("7200")
        assertEquals("2 unsaved changes", status.textContent())

        name.fill("")
        assertEquals("Fix the highlighted fields", status.textContent())
        assertTrue(page.locator("button[type=submit][form=general-form]").isDisabled())

        discard.click()
        assertEquals(original, name.inputValue())
        assertEquals("No unsaved changes", status.textContent())
        assertTrue(isHidden(discard))
        assertTrue(isHidden(dot))
        assertTrue(page.locator("button[type=submit][form=general-form]").isEnabled())
    }

    @Test
    fun `branding with colour inputs reads clean on load`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings/branding")

        assertEquals("No unsaved changes", page.locator("[data-save-status=branding-form]").textContent())
        assertTrue(isHidden(page.locator("[data-unsaved-dot]")))
    }

    @Test
    fun `the header Save of a form shows Saving and guards against a double submit`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings/smtp")
        // Keep the page here so the button's state can be read after the submit event.
        page.evaluate("document.addEventListener('submit', (e) => e.preventDefault(), true)")

        val save = page.locator("button[type=submit][form=smtp-form]")
        save.click()
        // Let the deferred recount after a click run: it must not undo the guard.
        page.evaluate("() => new Promise((r) => setTimeout(r, 0))")

        assertEquals("Saving\u2026", save.textContent())
        assertTrue(save.isDisabled())
    }

    @Test
    fun `the page reached after a save reads Saved until the first edit`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings")
        page.fill("input[name=displayName]", "Saved Workspace")
        page.locator("button[type=submit][form=general-form]").click()
        page.waitForURL(
            Pattern.compile(".*/settings\\?saved=true"),
            Page.WaitForURLOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(5000.0),
        )
        val status = page.locator("[data-save-status=general-form]")

        assertEquals("Saved", status.textContent())
        page.fill("input[name=displayName]", "Saved Workspace 2")
        assertEquals("1 unsaved change", status.textContent())
        page.fill("input[name=displayName]", "Saved Workspace")
        assertEquals("No unsaved changes", status.textContent())
    }
}
