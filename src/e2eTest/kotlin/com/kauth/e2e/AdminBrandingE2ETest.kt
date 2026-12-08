package com.kauth.e2e

import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.LocatorAssertions
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.WaitUntilState
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class AdminBrandingE2ETest : E2ETestBase() {
    private val workspace =
        Tenant(
            id = TenantId(2),
            slug = "branding-ws",
            displayName = "Branding Workspace",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val within3s = LocatorAssertions.HasCSSOptions().setTimeout(3000.0)

    @BeforeEach
    fun seedWorkspace() {
        tenantRepo.add(workspace)
    }

    @Test
    fun `change the accent, see the real page update, save`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/branding-ws/settings/branding")
        val frame = page.frameLocator("#preview-frame")
        val button = frame.locator("button.btn[type=submit]").first()
        val status = page.locator("#branding-status")
        val accentHex = page.locator("#hex-accent")
        assertThat(button).isVisible()

        accentHex.fill("#ff0055")
        accentHex.fill("#00aa55")

        assertThat(button).hasCSS("background-color", "rgb(0, 170, 85)", within3s)
        assertThat(status).hasText(Pattern.compile("^\\d+ unsaved changes?$"))
        assertNotEquals("No unsaved changes", status.textContent())

        page.locator("[data-preview-page=register]").click()
        val registerTitle = EnglishOnlyTranslation().t("REGISTER_TITLE", "en")
        assertThat(frame.locator("h1")).hasText(registerTitle, LocatorAssertions.HasTextOptions().setTimeout(3000.0))

        // The hex field holds back a partial value, so force a draft the validator refuses.
        accentHex.fill("#12")
        assertEquals("#00aa55", page.locator("input[name=themeAccentColor]").inputValue())
        page.evaluate("document.querySelector('input[name=themeAccentColor]').type = 'text'")
        page.locator("input[name=themeAccentColor]").fill("#12")

        assertThat(page.locator("#preview-error")).not().isEmpty(LocatorAssertions.IsEmptyOptions().setTimeout(3000.0))
        assertThat(frame.locator("button.btn[type=submit]").first()).hasCSS("background-color", "rgb(0, 170, 85)")

        accentHex.fill("#00aa55")
        assertThat(page.locator("#preview-error")).isEmpty(LocatorAssertions.IsEmptyOptions().setTimeout(3000.0))
        page.locator("button[type=submit][form=branding-form]").click()
        page.waitForURL(
            Pattern.compile(".*/settings/branding\\?saved=true"),
            Page.WaitForURLOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(5000.0),
        )

        assertThat(page.locator("#branding-status")).hasText("Saved")
        assertEquals(
            "#00aa55",
            tenantRepo
                .findBySlug("branding-ws")!!
                .theme.accentColor
                .lowercase(),
        )
    }

    @Test
    fun `a preset sets every color and the radius, and the tabs and device follow the keyboard and clicks`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/branding-ws/settings/branding")
        val frame = page.frameLocator("#preview-frame")

        page.locator("[data-preset=simple]").click()
        assertEquals("#111114", page.locator("input[name=themeAccentColor]").inputValue())
        assertEquals("#d0d0d5", page.locator("input[name=themeBorderColor]").inputValue())
        assertEquals("0", page.locator("#field-radius").inputValue())
        assertEquals("true", page.locator("[data-preset=simple]").getAttribute("aria-pressed"))
        assertEquals("false", page.locator("[data-preset=dark]").getAttribute("aria-pressed"))
        assertEquals("true", page.locator("[data-radius='0']").getAttribute("aria-pressed"))
        assertEquals("A preset replaces every color and the corner radius.", page.locator("#preset-note").textContent())
        assertThat(frame.locator("button.btn[type=submit]").first())
            .hasCSS("background-color", "rgb(17, 17, 20)", within3s)

        page.locator("[data-preview-device=phone]").click()
        assertEquals("phone", page.locator("#preview-stage").getAttribute("data-device"))

        page.locator("[data-branding-tab=theme]").focus()
        page.keyboard().press("ArrowRight")
        assertEquals("true", page.locator("[data-branding-tab=brand]").getAttribute("aria-selected"))
        assertEquals(null, page.locator("[data-branding-panel=brand]").getAttribute("hidden"))
        assertEquals("", page.locator("[data-branding-panel=theme]").getAttribute("hidden"))
    }
}
