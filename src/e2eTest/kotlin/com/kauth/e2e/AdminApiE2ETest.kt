package com.kauth.e2e

import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.microsoft.playwright.Browser
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.options.WaitUntilState
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminApiE2ETest : E2ETestBase() {
    private val workspace =
        Tenant(
            id = TenantId(5),
            slug = "api-ws",
            displayName = "API Workspace",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private lateinit var api: ResourceServer

    @BeforeEach
    fun seed() {
        tenantRepo.add(workspace)
        api =
            resourceServerRepo.seed(
                ResourceServer(
                    tenantId = workspace.id,
                    identifier = "orders-api",
                    name = "Orders API",
                    scopes = listOf("read:orders", "write:orders"),
                    scopeDescriptions = mapOf("read:orders" to "See your orders"),
                ),
            )
    }

    private val editUrl get() = "$baseUrl/admin/workspaces/api-ws/apis/${api.id!!.value}/edit"
    private val textarea get() = page.locator("textarea[name=scopes]")
    private val status get() = page.locator("[data-save-status=api-form]")
    private val rows get() = page.locator("[data-scope-row]")

    private fun nameInput(index: Int): Locator = rows.nth(index).locator("[data-scope-name]")

    private fun descInput(index: Int): Locator = rows.nth(index).locator("[data-scope-desc]")

    @Test
    fun `scopes show as rows over the textarea, and row edits write the text`() {
        loginAsAdmin()
        navigateSafe(editUrl)

        assertEquals(2, rows.count())
        assertFalse(textarea.isVisible)
        assertEquals("read:orders", nameInput(0).inputValue())
        assertEquals("See your orders", descInput(0).inputValue())
        assertEquals("No unsaved changes", status.textContent())

        descInput(1).fill("Create orders")
        assertEquals("read:orders See your orders\nwrite:orders Create orders", textarea.inputValue())
        assertEquals("1 unsaved change", status.textContent())

        page.locator("[data-scope-add]").click()
        nameInput(2).fill("admin:orders")
        assertEquals("read:orders See your orders\nwrite:orders Create orders\nadmin:orders", textarea.inputValue())
        assertEquals("3", page.locator("[data-scope-count]").textContent())
        assertEquals("1 unsaved change", status.textContent(), "only the textarea counts as a change")

        rows.nth(0).locator("[data-scope-remove]").click()
        assertEquals("write:orders Create orders\nadmin:orders", textarea.inputValue())
    }

    @Test
    fun `text mode edits come back as rows, and Discard rebuilds the rows`() {
        loginAsAdmin()
        navigateSafe(editUrl)
        val mode = page.locator("[data-scope-mode]")

        mode.click()
        assertTrue(textarea.isVisible)
        assertEquals("Edit as rows", mode.textContent())
        textarea.fill("read:orders\nwrite:orders Change orders\nrefund:orders Refund an order")
        assertEquals("3", page.locator("[data-scope-count]").textContent())
        assertEquals("1 unsaved change", status.textContent())

        mode.click()
        assertFalse(textarea.isVisible)
        assertEquals(3, rows.count())
        assertEquals("refund:orders", nameInput(2).inputValue())
        assertEquals("Refund an order", descInput(2).inputValue())

        page.locator("[data-discard][form=api-form]").click()
        assertEquals(2, rows.count())
        assertEquals("See your orders", descInput(0).inputValue())
        assertEquals("No unsaved changes", status.textContent())
    }

    @Test
    fun `a repeated or invalid scope row holds Save`() {
        loginAsAdmin()
        navigateSafe(editUrl)

        nameInput(1).fill("read:orders")
        assertEquals("true", nameInput(1).getAttribute("aria-invalid"))
        assertEquals("Fix the highlighted fields", status.textContent())

        nameInput(1).fill("write orders")
        assertEquals("true", nameInput(1).getAttribute("aria-invalid"))

        nameInput(1).fill("write:orders")
        assertEquals(null, nameInput(1).getAttribute("aria-invalid"))
        assertEquals("No unsaved changes", status.textContent())
    }

    @Test
    fun `removing every scope warns that tokens are not narrowed, and the save stores none`() {
        loginAsAdmin()
        navigateSafe(editUrl)
        val empty = page.locator("[data-scope-empty]")
        assertFalse(empty.isVisible)

        rows.nth(0).locator("[data-scope-remove]").click()
        rows.nth(0).locator("[data-scope-remove]").click()
        assertTrue(empty.isVisible)

        page.locator("button[type=submit][form=api-form]").click()
        waitForList()
        assertEquals(emptyList(), resourceServerRepo.findById(workspace.id, api.id!!)!!.scopes)
    }

    @Test
    fun `a refused save marks the server's flagged rows until they are edited`() {
        loginAsAdmin()
        navigateSafe(editUrl)
        page.locator("[data-scope-mode]").click()
        textarea.fill("read:orders\nread:orders Again")
        // The page holds this back itself; submit() skips that check, as a page without JS would.
        page.evaluate("document.getElementById('api-form').submit()")
        page.waitForURL(
            Pattern.compile(".*/apis/\\d+$"),
            Page.WaitForURLOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(5000.0),
        )

        assertTrue(page.content().contains("Listed more than once: read:orders."))
        assertEquals(2, rows.count())
        assertEquals("true", nameInput(0).getAttribute("aria-invalid"))
        assertEquals("true", nameInput(1).getAttribute("aria-invalid"))

        rows.nth(1).locator("[data-scope-remove]").click()
        assertEquals(null, nameInput(0).getAttribute("aria-invalid"))
        assertEquals("read:orders", textarea.inputValue())
    }

    @Test
    fun `a scope the API already declares is not held to the new rules, but a new one is`() {
        val legacy =
            resourceServerRepo.seed(
                ResourceServer(
                    tenantId = workspace.id,
                    identifier = "legacy-api",
                    name = "Legacy",
                    scopes = listOf("lectura:catálogo"),
                ),
            )
        loginAsAdmin()
        navigateSafe("$baseUrl/admin/workspaces/api-ws/apis/${legacy.id!!.value}/edit")

        assertEquals(null, nameInput(0).getAttribute("aria-invalid"))
        page.locator("[data-scope-add]").click()
        nameInput(1).fill("escritura:catálogo")
        assertEquals("true", nameInput(1).getAttribute("aria-invalid"))
        rows.nth(1).locator("[data-scope-remove]").click()

        page.locator("input[name=name]").fill("Legacy v2")
        page.locator("button[type=submit][form=api-form]").click()
        waitForList()
        val stored = resourceServerRepo.findById(workspace.id, legacy.id!!)!!
        assertEquals("Legacy v2", stored.name)
        assertEquals(listOf("lectura:catálogo"), stored.scopes)
    }

    @Test
    fun `without JS the textarea is the editor and saves`() {
        val noJs = browser.newContext(Browser.NewContextOptions().setJavaScriptEnabled(false))
        try {
            val p = noJs.newPage()
            noJs.request().post("$baseUrl/test-admin-login")
            p.navigate(editUrl, Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED))

            assertTrue(p.locator("textarea[name=scopes]").isVisible)
            assertFalse(p.locator("[data-scope-rows]").isVisible)
            assertFalse(p.locator("[data-scope-mode]").isVisible)

            p.locator("textarea[name=scopes]").fill("read:orders See your orders\nrefund:orders")
            p.locator("button[type=submit][form=api-form]").click()
            p.waitForURL(
                Pattern.compile(".*/apis\\?saved=updated"),
                Page.WaitForURLOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(5000.0),
            )
            assertEquals(
                listOf("read:orders", "refund:orders"),
                resourceServerRepo.findById(workspace.id, api.id!!)!!.scopes,
            )
        } finally {
            noJs.close()
        }
    }

    private fun waitForList() {
        page.waitForURL(
            Pattern.compile(".*/apis\\?saved=updated"),
            Page.WaitForURLOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(5000.0),
        )
    }
}
