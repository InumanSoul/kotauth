package com.kauth.adapter.web.admin

import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import kotlinx.html.HTML
import kotlinx.html.div
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** On/off settings are switches posting the same fields; requirement lists stay checkboxes; danger is never primary. */
class AdminSwitchesAndDangerZoneRenderTest {
    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    private val workspace = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme Corp", issuerUrl = null)

    /** The opening `<input …>` tag for the named control. */
    private fun inputTag(
        html: String,
        name: String,
    ): String {
        val at = html.indexOf("name=\"$name\"")
        assertTrue(at >= 0, "no control named $name")
        return html.substring(html.lastIndexOf("<input", at), html.indexOf(">", at) + 1)
    }

    @Test
    fun `a switch row is a checkbox with the switch role, its name, and value true`() {
        val html =
            createHTML().div {
                switchRow(name = "smtpEnabled", checked = true, label = "Enable email delivery", description = "Hint")
            }
        val tag = inputTag(html, "smtpEnabled")

        assertContains(tag, "type=\"checkbox\"")
        assertContains(tag, "role=\"switch\"")
        assertContains(tag, "value=\"true\"")
        assertContains(tag, "checked")
        assertContains(tag, "aria-describedby=\"switch-smtpEnabled-desc\"")
        assertContains(html, "for=\"switch-smtpEnabled\"")
    }

    @Test
    fun `settings pages render their on and off fields as switches`() {
        val pages =
            mapOf(
                render(workspaceSettingsPageImpl(workspace, emptyList(), "admin")) to listOf("corsAllowCredentials"),
                render(signUpPageImpl(workspace, emptyList(), "admin")) to
                    listOf("registrationEnabled", "emailVerificationRequired", "emailOtpSignupEnabled"),
                render(passwordsPageImpl(workspace, emptyList(), "admin")) to listOf("hibpCheckEnabled"),
                render(accountPortalPageImpl(workspace, emptyList(), "admin", "https://id.acme.test/t/acme/account")) to
                    listOf("usernameChangeEnabled"),
            )
        pages.forEach { (html, names) ->
            names.forEach { name ->
                val tag = inputTag(html, name)
                assertContains(tag, "role=\"switch\"", message = name)
                assertContains(tag, "value=\"true\"", message = name)
            }
        }
    }

    @Test
    fun `password requirements stay checkboxes`() {
        val html = render(passwordsPageImpl(workspace, emptyList(), "admin"))

        listOf(
            "passwordPolicyRequireSpecial",
            "passwordPolicyRequireUppercase",
            "passwordPolicyRequireNumber",
            "passwordPolicyBlacklistEnabled",
        ).forEach { name ->
            val tag = inputTag(html, name)
            assertFalse(tag.contains("role=\"switch\""), "$name is a requirement, not a switch")
            assertContains(tag, "value=\"true\"", message = name)
        }
    }

    @Test
    fun `a user's danger zone is a red-bordered card with no primary button`() {
        val locked =
            User(
                id = UserId(9),
                tenantId = workspace.id,
                username = "ada",
                email = "ada@acme.example",
                fullName = "Ada Lovelace",
                passwordHash = "x",
                lockedUntil = Instant.now().plusSeconds(600),
            )
        val html = render(userDetailPageImpl(workspace, locked, emptyList(), emptyList(), "admin"))
        val zone = html.substringAfter("class=\"ov-card danger-zone\"")

        assertTrue(zone.length < html.length, "the danger zone renders")
        assertContains(zone, "Unlock this account")
        assertFalse(zone.contains("btn--primary"), "danger zone actions are never primary")
        assertContains(zone, "btn btn--danger btn--sm")
    }

    @Test
    fun `enabling a disabled user is a ghost button, not a red one`() {
        val disabled =
            User(
                id = UserId(10),
                tenantId = workspace.id,
                username = "bob",
                email = "bob@acme.example",
                fullName = "Bob",
                passwordHash = "x",
                enabled = false,
            )
        val html = render(userDetailPageImpl(workspace, disabled, emptyList(), emptyList(), "admin"))
        val enableButton = html.substringAfter("/users/10/toggle").substringBefore("</button>")

        assertContains(enableButton, "btn btn--ghost btn--sm")
        assertFalse(enableButton.contains("btn--danger"))
    }

    @Test
    fun `an empty attribute list points at the claim mappers`() {
        val user =
            User(
                id = UserId(11),
                tenantId = workspace.id,
                username = "cy",
                email = "cy@acme.example",
                fullName = "Cy",
                passwordHash = "x",
            )
        val html = render(userDetailPageImpl(workspace, user, emptyList(), emptyList(), "admin"))

        assertContains(html, "No custom attributes.")
        assertContains(html, "href=\"/admin/workspaces/acme/settings/claim-mappers\"")
    }
}
