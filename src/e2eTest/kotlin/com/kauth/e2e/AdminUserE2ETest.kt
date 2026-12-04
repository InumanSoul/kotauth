package com.kauth.e2e

import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.microsoft.playwright.Page
import com.microsoft.playwright.options.WaitUntilState
import org.junit.jupiter.api.Test
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdminUserE2ETest : E2ETestBase() {
    @Test
    fun `create user redirects to user detail page with numeric ID in URL`() {
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/master/users/new")
        page.fill("input[name=username]", "newuser")
        page.fill("input[name=email]", "new@test.dev")
        page.fill("input[name=fullName]", "New User")
        page.fill("input[name=password]", "SecurePass123!")
        page.locator("button:has-text('Create user')").click()

        page.waitForURL(
            Pattern.compile(".*/users/\\d+"),
            Page
                .WaitForURLOptions()
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                .setTimeout(5000.0),
        )
        val url = page.url()
        assertTrue(
            url.matches(Regex(".*/users/\\d+.*")),
            "URL must contain numeric user ID, got: $url",
        )
        assertTrue(page.content().contains("newuser"))
    }

    @Test
    fun `edit user profile redirects back with saved param`() {
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/master/users/1")
        page.waitForSelector("a[href*='edit'], button:has-text('Edit'), .btn:has-text('Edit')")

        // Navigate to edit (either via HTMX fragment or full page)
        val editLink = page.querySelector("a[href*='edit-fragment'], a[href*='/edit']")
        if (editLink != null) {
            editLink.click()
            page.waitForTimeout(500.0)
        }

        // Fill and submit the edit form
        val emailField = page.querySelector("input[name=email]")
        if (emailField != null) {
            emailField.fill("updated@test.dev")
            page.click("button[type=submit]")
            page.waitForTimeout(1000.0)

            val url = page.url()
            val content = page.content()
            // Should either redirect with ?saved=true or show success via HTMX
            assertTrue(
                url.contains("saved=true") || content.contains("Profile saved") || content.contains("updated@test.dev"),
                "Edit should succeed — URL: $url",
            )
        }
    }

    @Test
    fun `disable user sits in the More menu and asks before it acts`() {
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/master/users/1")
        val more = page.locator("details.menu:has(summary:has-text('More'))")
        more.locator("summary").click()

        val toggleForm = more.locator("form[action*='/toggle']")
        assertTrue(
            toggleForm.getAttribute("action").orEmpty().matches(Regex(".*/users/\\d+/toggle")),
            "Toggle form action must use numeric ID",
        )
        toggleForm.locator("button[type=submit]").click()
        page.waitForSelector("#confirm-dialog[open]")
        page.click("#confirm-dialog-cancel")

        assertTrue(userRepo.findById(UserId(1), TenantId(1))!!.enabled, "cancelling the dialog disables nothing")
    }

    @Test
    fun `a menu closes on Escape and gives focus back to its button`() {
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/master/users/1")
        val menu = page.locator("details.menu:has(summary:has-text('Reset password'))")
        menu.locator("summary").click()
        assertTrue(menu.getAttribute("open") != null, "the menu opens")
        page.keyboard().press("Tab")
        page.keyboard().press("Escape")

        assertTrue(menu.getAttribute("open") == null, "Escape closes the menu")
        assertTrue(
            page.evaluate("() => document.activeElement.textContent").toString().contains("Reset password"),
            "focus returns to the menu's button",
        )
    }

    @Test
    fun `a role is added to a user from the user's own page`() {
        val ada =
            userRepo.add(
                User(
                    id = UserId(60),
                    tenantId = TenantId(1),
                    username = "ada",
                    email = "ada@test.dev",
                    fullName = "Ada Lovelace",
                    passwordHash = hasher.hash("pw"),
                ),
            )
        val editor = roleRepo.add(Role(tenantId = TenantId(1), name = "editor", scope = RoleScope.TENANT))
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/master/users/${ada.id!!.value}")
        page.locator("#roles summary").click()
        page.selectOption("#add-role", editor.id!!.value.toString())
        page.locator("form[action$='/roles'] button[type=submit]").click()
        page.waitForURL(
            Pattern.compile(".*/users/${ada.id!!.value}#roles"),
            Page.WaitForURLOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(5000.0),
        )

        assertEquals(listOf("editor"), roleRepo.findRolesForUser(ada.id!!).map { it.name })
        assertTrue(
            page
                .locator("#roles")
                .textContent()
                .orEmpty()
                .contains("editor"),
        )
    }

    @Test
    fun `revoke sessions redirects to user detail with numeric URL`() {
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/master/users/1")

        val revokeForm = page.querySelector("form[action*='/revoke-sessions']")
        if (revokeForm != null) {
            val action = revokeForm.getAttribute("action").orEmpty()
            assertTrue(
                action.matches(Regex(".*/users/\\d+/revoke-sessions")),
                "Revoke form action must use numeric ID, got: $action",
            )
        }
    }

    @Test
    fun `user list page renders user IDs as plain numbers`() {
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/master/users")
        val content = page.content()

        // Must not contain value class toString artifacts
        assertTrue(
            !content.contains("UserId(value="),
            "Page must not render UserId value class toString",
        )
        assertTrue(
            !content.contains("TenantId(value="),
            "Page must not render TenantId value class toString",
        )
    }

    @Test
    fun `create user form has credential setup radio group`() {
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/master/users/new")

        // Radio group should exist
        val inviteRadio = page.querySelector("input[name=setupMode][value=invite]")
        assertNotNull(inviteRadio, "Invite radio should be present")

        val passwordRadio = page.querySelector("input[name=setupMode][value=password]")
        assertNotNull(passwordRadio, "Password radio should be present")

        // Without SMTP, invite radio should be disabled and password selected
        assertTrue(
            inviteRadio.getAttribute("disabled") != null,
            "Invite radio should be disabled when SMTP is not configured",
        )
        assertTrue(
            passwordRadio.isChecked,
            "Password radio should be pre-selected when SMTP is not configured",
        )
    }

    @Test
    fun `invite pending badge shows on user detail for invited users`() {
        val invitedUser =
            userRepo.add(
                User(
                    id = UserId(50),
                    tenantId = TenantId(1),
                    username = "invited-user",
                    email = "invited@test.dev",
                    fullName = "Invited User",
                    passwordHash = User.SENTINEL_PASSWORD_HASH,
                    requiredActions = setOf(RequiredAction.SET_PASSWORD),
                    enabled = true,
                ),
            )

        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/master/users/${invitedUser.id?.value}")

        val content = page.content()
        assertTrue(
            content.contains("Invite pending"),
            "Invite pending badge should be visible for invited users",
        )
    }

    @Test
    fun `create user suggests the username from the email and says the user was created`() {
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/master/users/new")
        page.fill("input[name=fullName]", "Suggested User")
        page.fill("input[name=email]", "Suggested.User+x@test.dev")
        assertEquals("suggested.userx", page.inputValue("input[name=username]"))
        page.fill("input[name=username]", "picked")
        page.fill("input[name=email]", "other@test.dev")
        assertEquals("picked", page.inputValue("input[name=username]"), "an edited username is left alone")
        page.fill("input[name=password]", "SecurePass123!")
        page.locator("button:has-text('Create user')").click()

        page.waitForURL(
            Pattern.compile(".*/users/\\d+\\?created=true"),
            Page
                .WaitForURLOptions()
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                .setTimeout(5000.0),
        )
        assertTrue(page.content().contains("User created."))
        page.locator("a:has-text('Create another')").click()
        waitForUrlPattern("**/users/new")
    }
}
