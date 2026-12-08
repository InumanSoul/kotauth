package com.kauth.e2e

import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.WebhookEventType
import com.microsoft.playwright.Page
import com.microsoft.playwright.options.WaitUntilState
import org.junit.jupiter.api.Test
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * An endpoint created in the console opens on its own page, sends a test event that shows as a delivered row with
 * its response, and regenerates its secret. The harness's fake sender answers 200 to every request.
 */
class AdminWebhookDetailE2ETest : E2ETestBase() {
    private val workspace =
        Tenant(
            id = TenantId(2),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    @Test
    fun `create, send a test event, open its row and regenerate the secret`() {
        tenantRepo.add(workspace)
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/acme/settings/webhooks/new")
        page.fill("input[name=url]", "https://hooks.example.com/kotauth")
        page.fill("input[name=description]", "Billing hooks")
        page.locator("input[name=events][value='${WebhookEventType.USER_CREATED.value}']").check()
        page.locator("button[type=submit][form=create-webhook-form]").click()
        page.waitForURL(Pattern.compile(".*/settings/webhooks/\\d+\\?created=1$"), waitOptions())
        val detailUrl = page.url().substringBefore("?")
        page.waitForSelector("text=Webhook created.")
        page.waitForSelector("text=Signing secret")
        val created =
            page
                .locator(".secret-card__new .copy-field__value")
                .textContent()
                .orEmpty()
                .trim()
        assertEquals(64, created.length)
        assertEquals(
            "Billing hooks",
            page
                .locator("h1")
                .textContent()
                .orEmpty()
                .trim(),
        )

        page.locator("button:has-text('Send test event')").click()
        page.waitForURL(Pattern.compile(".*\\?sent=test$"), waitOptions())
        page.waitForSelector("text=Test event sent.")
        val row = page.locator("details.wh-delivery:has(.wh-mono:has-text('test.ping'))")
        assertEquals(1, row.count())
        assertEquals(
            "Delivered",
            row
                .locator(".badge")
                .textContent()
                .orEmpty()
                .trim(),
        )

        row.locator("summary").click()
        val response = row.locator("dt:has-text('Response') + dd")
        assertTrue(response.isVisible, "the row opens")
        assertTrue(response.textContent().orEmpty().startsWith("200 OK"), response.textContent())

        page.locator("summary.secret-regen__toggle").click()
        val panel = page.locator(".secret-regen__panel")
        assertTrue(
            panel
                .textContent()
                .orEmpty()
                .contains("The current secret keeps working for 24 hours. Update your receiver before then."),
        )
        panel.locator("button:has-text('Regenerate')").click()
        page.waitForSelector(".secret-card__new")

        val fresh =
            page
                .locator(".secret-card__new .copy-field__value")
                .textContent()
                .orEmpty()
                .trim()
        assertEquals(64, fresh.length)
        assertNotEquals(created, fresh)
        assertTrue(page.locator("text=The previous secret also works until").isVisible)

        navigateSafe(detailUrl)
        assertEquals(0, page.locator(".secret-card__new").count(), "the new secret is shown once")
        assertTrue(!page.content().contains(fresh))
    }

    private fun waitOptions() =
        Page
            .WaitForURLOptions()
            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
            .setTimeout(5000.0)
}
