package com.kauth.e2e

import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.LocatorAssertions
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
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
    fun `email delivery page does not leak value class toString`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings/email")

        val content = page.content()
        assertFalse(
            content.contains("TenantId(value="),
            "Email delivery page must not render TenantId value class toString",
        )
        assertTrue(content.contains("Email delivery"), "Email delivery page must carry its heading")
    }

    @Test
    fun `an old console address lands on its new page with its query`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings/security?ref=bookmark")

        assertTrue(page.url().endsWith("/settings-ws/authentication/passwords?ref=bookmark"), page.url())
    }

    @Test
    fun `sign-in methods and MFA pages do not leak value class toString`() {
        loginAsAdmin()
        for ((path, heading) in listOf("sign-in-methods" to "Sign-in methods", "mfa" to "MFA and passkeys")) {
            navigateSafe("$baseUrl/admin/workspaces/settings-ws/authentication/$path")

            val content = page.content()
            assertFalse(content.contains("TenantId(value="), "$path must not render TenantId value class toString")
            assertTrue(content.contains(heading), "$path must carry its heading")
        }
    }

    @Test
    fun `a sign-in methods edit is tracked and the email link expiry saves`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/authentication/sign-in-methods")
        val status = page.locator("[data-save-status=sign-in-methods-form]")
        val ttl = page.locator("input[name=magicLinkTokenTtlMinutes]")

        ttl.fill("20")
        assertEquals("1 unsaved change", status.textContent())

        page.locator("button[type=submit][form=sign-in-methods-form]").click()
        page.waitForURL(
            Pattern.compile(".*/authentication/sign-in-methods\\?saved=true"),
            Page
                .WaitForURLOptions()
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                .setTimeout(5000.0),
        )
        assertEquals("20", page.locator("input[name=magicLinkTokenTtlMinutes]").inputValue())
    }

    @Test
    fun `turning every method off holds Save with the reason and turning one on clears it`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/authentication/sign-in-methods")
        val status = page.locator("[data-save-status=sign-in-methods-form]")
        val save = page.locator("button[type=submit][form=sign-in-methods-form]")
        val switches = page.locator("input[data-method-switch]")
        val force = Locator.SetCheckedOptions().setForce(true)

        for (i in 0 until switches.count()) switches.nth(i).setChecked(false, force)

        val reason = "Turn on at least one method, or nobody will be able to sign in."
        assertEquals(reason, status.textContent())
        assertEquals("invalid", status.getAttribute("data-state"))
        assertEquals("true", save.getAttribute("aria-disabled"))
        assertEquals("0 of 4 on", page.locator("[data-method-count]").textContent())

        switches.first().setChecked(true, force)
        assertEquals(null, save.getAttribute("aria-disabled"))
        assertEquals("1 of 4 on", page.locator("[data-method-count]").textContent())
    }

    @Test
    fun `a stricter MFA policy says how many users it sends to setup before saving`() {
        listOf(10, 11).forEach { id ->
            userRepo.add(
                com.kauth.domain.model.User(
                    id =
                        com.kauth.domain.model
                            .UserId(id),
                    tenantId = workspace.id,
                    username = "user$id",
                    email = "user$id@example.test",
                    fullName = "User $id",
                    passwordHash = "x",
                ),
            )
        }
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/authentication/mfa")
        val impact = page.locator("[data-mfa-impact]")
        assertTrue(isHidden(impact))

        page.locator("input[name=mfaPolicy][value=required]").check()
        assertFalse(isHidden(impact))
        assertEquals("2 users will be asked to set up a second factor at next sign-in.", impact.textContent())

        // Nobody here is an admin, so requiring it of admins affects no one.
        page.locator("input[name=mfaPolicy][value=required_admins]").check()
        assertTrue(isHidden(impact))

        page.locator("input[name=mfaPolicy][value=optional]").check()
        assertTrue(isHidden(impact))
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
        val save = page.locator("button[type=submit][form=general-form]")
        assertEquals("true", save.getAttribute("aria-disabled"))
        // A press shows the browser's validation on the field instead of sending the form.
        // Forced: Playwright won't press an aria-disabled button on its own.
        save.click(Locator.ClickOptions().setForce(true))
        assertEquals("displayName", page.evaluate("document.activeElement.name"))
        assertTrue(page.url().endsWith("/settings"), "an invalid form is not sent")

        discard.click()
        assertEquals(original, name.inputValue())
        assertEquals("No unsaved changes", status.textContent())
        assertTrue(isHidden(discard))
        assertTrue(isHidden(dot))
        assertEquals(null, save.getAttribute("aria-disabled"))
    }

    @Test
    fun `an access lifetime the refresh lifetime does not exceed holds Save and says why`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings")
        val status = page.locator("[data-save-status=general-form]")
        val error = page.locator("[data-error-for=refreshTokenExpirySeconds]")

        assertTrue(isHidden(error))
        assertEquals("= 1 hour", page.locator("[data-duration-for=tokenExpirySeconds]").textContent())

        page.locator("input[name=tokenExpirySeconds]").fill("86400")
        assertEquals("= 1 day", page.locator("[data-duration-for=tokenExpirySeconds]").textContent())
        assertEquals("Must be longer than the access token.", error.textContent())
        assertEquals("Fix the highlighted fields", status.textContent())

        page.locator("[data-discard][form=general-form]").click()
        assertTrue(isHidden(error))
        assertEquals("No unsaved changes", status.textContent())
    }

    @Test
    fun `the zero notes show only while their field reads 0`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/authentication/passwords")

        // Stylesheets are served here only if display is read from the browser, so check the computed style.
        fun shown(name: String) =
            page.locator("[data-zero-note=$name]").evaluate("e => getComputedStyle(e).display !== 'none'") as Boolean

        listOf("passwordPolicyHistoryCount", "passwordPolicyMaxAgeDays").forEach { name ->
            page.fill("input[name=$name]", "5")
            assertFalse(shown(name), "$name note hidden at 5")
            page.fill("input[name=$name]", "0")
            assertTrue(shown(name), "$name note shown at 0")
        }
    }

    @Test
    fun `the sentence users are told follows the password form`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/authentication/passwords")
        val sentence = page.locator("[data-pw-sentence]")

        page.fill("input[name=passwordPolicyMinLength]", "14")
        page.locator("input[name=passwordPolicyRequireNumber]").check()
        assertEquals("At least 14 characters, including a number.", sentence.textContent())

        page.fill("input[name=passwordPolicyMinLength]", "3")
        assertEquals("\u2026", sentence.textContent())
    }

    @Test
    fun `a switch toggled by its label counts as a change and Discard turns it back`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings")
        val status = page.locator("[data-save-status=general-form]")
        val credentials = page.locator("input[role=switch][name=corsAllowCredentials]")
        val wasOn = credentials.isChecked

        page.locator("label[for=switch-corsAllowCredentials]").click()
        assertEquals(!wasOn, credentials.isChecked)
        assertEquals("1 unsaved change", status.textContent())

        page.locator("[data-discard][form=general-form]").click()
        assertEquals(wasOn, credentials.isChecked)
        assertEquals("No unsaved changes", status.textContent())
    }

    @Test
    fun `a bot check edit counts on the Sign-up form and Discard restores it`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/authentication/sign-up")
        val status = page.locator("[data-save-status=sign-up-form]")
        val discard = page.locator("[data-discard][form=sign-up-form]")
        val dot = page.locator("[data-unsaved-dot]")

        val open = page.locator("input[role=switch][name=registrationEnabled]")
        val siteKey = page.locator("input[name=botCheckSiteKey]")

        assertEquals("No unsaved changes", status.textContent())
        val opened = !open.isChecked
        if (opened) page.locator("label[for=switch-registrationEnabled]").click()
        assertFalse(siteKey.isVisible, "the keys follow the bot check switch")
        page.locator("label[for=switch-botCheckEnabled]").click()
        siteKey.fill("site-key-123")
        assertEquals(if (opened) "3 unsaved changes" else "2 unsaved changes", status.textContent())
        assertFalse(isHidden(discard))
        assertFalse(isHidden(dot))

        discard.click()
        assertEquals("", siteKey.inputValue())
        assertFalse(siteKey.isVisible, "Discard turns the switch back off and hides the keys again")
        assertEquals("No unsaved changes", status.textContent())
        assertTrue(isHidden(dot))
    }

    @Test
    fun `the sign-up sections follow the open switch and the field list follows the name fields`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/authentication/sign-up")
        val open = page.locator("input[role=switch][name=registrationEnabled]")
        val botCheck = page.locator("input[name=botCheckEnabled]")
        val wasOn = open.isChecked

        page.locator("label[for=switch-registrationEnabled]").click()
        assertEquals(!wasOn, botCheck.isVisible, "the bot check shows only while sign-up is open")
        assertFalse(botCheck.isDisabled, "hidden, never disabled")

        page.locator("input[name=nameFormat]:not(:checked)").check()
        assertTrue(
            page
                .locator("[data-save-status=sign-up-form]")
                .textContent()
                .orEmpty()
                .contains("unsaved changes"),
        )
        page.locator("[data-discard][form=sign-up-form]").click()
        assertEquals(wasOn, open.isChecked)
        assertEquals(wasOn, botCheck.isVisible)
    }

    @Test
    fun `a sign-up switch toggled by its label counts as a change and Discard turns it back`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/authentication/sign-up")
        val status = page.locator("[data-save-status=sign-up-form]")
        val registration = page.locator("input[role=switch][name=registrationEnabled]")
        val wasOn = registration.isChecked

        page.locator("label[for=switch-registrationEnabled]").click()
        assertEquals(!wasOn, registration.isChecked)
        assertEquals("1 unsaved change", status.textContent())

        page.locator("[data-discard][form=sign-up-form]").click()
        assertEquals(wasOn, registration.isChecked)
        assertEquals("No unsaved changes", status.textContent())
    }

    @Test
    fun `a session limit edit marks its own card and saves on its own`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/sessions")
        val status = page.locator("[data-save-status=session-limit-form]")

        assertEquals("No unsaved changes", status.textContent())
        page.locator("input[name=maxConcurrentSessions]").fill("3")
        assertEquals("1 unsaved change", status.textContent())

        page.locator("button[type=submit][form=session-limit-form]").click()
        page.waitForURL(
            Pattern.compile(".*/sessions\\?saved=true"),
            Page.WaitForURLOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(5000.0),
        )
        assertEquals("Saved", page.locator("[data-save-status=session-limit-form]").textContent())
        assertEquals(3, tenantRepo.findBySlug("settings-ws")!!.maxConcurrentSessions)
    }

    @Test
    fun `branding with colour inputs reads clean on load`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings/branding")
        // The stored colours are upper case and the browser reports them lower case, so a
        // comparison against defaultValue would count every colour input as changed.
        assertEquals(
            true,
            page.evaluate(
                "[...document.querySelectorAll('input[type=color]')].some((i) => i.value !== i.defaultValue)",
            ),
        )

        // Make the script count: a click on something inert, then a tick for the deferred recount.
        page.locator("h1.page-header__title").click()
        page.evaluate("() => new Promise((r) => setTimeout(r, 0))")

        assertEquals("No unsaved changes", page.locator("[data-save-status=branding-form]").textContent())
        assertTrue(isHidden(page.locator("[data-unsaved-dot]")))
    }

    @Test
    fun `a typed hex colour counts at once, and Discard puts the preview and presets back`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings/branding")
        val status = page.locator("[data-save-status=branding-form]")
        val button = page.frameLocator("#preview-frame").locator("button.btn[type=submit]").first()
        val splitOnly = page.locator("[data-split-only]")
        val rounded = page.locator("[data-radius='8']")
        val dark = page.locator("[data-preset=dark]")
        val linkVerdict = page.locator("[data-contrast=link] [data-contrast-verdict]")
        val within3s = LocatorAssertions.HasCSSOptions().setTimeout(3000.0)

        // The accent brings its hover shade and button text with it.
        page.locator("#hex-accent").fill("#123456")
        assertEquals("3 unsaved changes", status.textContent())
        assertEquals("#0F2D4A", page.locator("#hex-accentHover").inputValue())
        assertEquals("#FFFFFF", page.locator("#hex-accentFg").inputValue())
        assertEquals("false", dark.getAttribute("aria-pressed"))
        assertEquals("fail", linkVerdict.getAttribute("data-state"))
        assertTrue(
            page
                .locator("[data-contrast-summary]")
                .textContent()
                .orEmpty()
                .startsWith("1 contrast warning"),
        )
        assertThat(button).hasCSS("background-color", "rgb(18, 52, 86)", within3s)

        page.locator("#field-radius").fill("12")
        assertEquals("false", rounded.getAttribute("aria-pressed"))
        page.locator("[data-branding-tab=layout]").click()
        assertEquals("true", page.locator("[data-branding-tab=layout]").getAttribute("aria-selected"))
        page.locator("input[name=themeLoginLayout][value=SPLIT]").check()
        assertFalse(isHidden(splitOnly))
        assertEquals("5 unsaved changes", status.textContent())

        page.locator("[data-discard][form=branding-form]").click()

        assertEquals("No unsaved changes", status.textContent())
        assertTrue(page.locator("input[name=themeLoginLayout][value=CENTERED]").isChecked())
        assertTrue(isHidden(splitOnly), "the split-only fields follow the restored layout")
        assertEquals("#1fbcff", page.locator("input[name=themeAccentColor]").inputValue())
        assertEquals("#1FBCFF", page.locator("#hex-accent").inputValue(), "the hex field follows the restored colour")
        assertEquals("#0AAEE8", page.locator("#hex-accentHover").inputValue(), "a restored accent derives nothing")
        assertEquals("true", rounded.getAttribute("aria-pressed"), "the radius preset follows")
        assertEquals("true", dark.getAttribute("aria-pressed"), "the theme preset follows")
        assertEquals("pass", linkVerdict.getAttribute("data-state"))
        assertThat(button).hasCSS("background-color", "rgb(31, 188, 255)", within3s)
    }

    @Test
    fun `the header Save of a form shows Saving and guards against a double submit`() {
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/settings-ws/settings/email")
        // Keep the page here so the button's state can be read after the submit event.
        page.evaluate("document.addEventListener('submit', (e) => e.preventDefault(), true)")

        val save = page.locator("button[type=submit][form=smtp-form]")
        save.click()
        // Let the deferred recount after a click run: it must not undo the guard.
        page.evaluate("() => new Promise((r) => setTimeout(r, 0))")

        assertEquals("Saving\u2026", save.textContent())
        assertTrue(save.isDisabled())

        // Back restores the page from the cache; Save must be usable again.
        page.evaluate("window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }))")
        assertEquals("Save changes", save.textContent())
        assertTrue(save.isEnabled())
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
