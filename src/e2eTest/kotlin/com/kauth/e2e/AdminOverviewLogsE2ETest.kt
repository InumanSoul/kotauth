package com.kauth.e2e

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.microsoft.playwright.Page
import com.microsoft.playwright.options.FormData
import com.microsoft.playwright.options.RequestOptions
import com.microsoft.playwright.options.WaitUntilState
import org.junit.jupiter.api.Test
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A hosted sign-in shows on the Overview's Sign-ins tile and, through its link, as a row on the Logs page. */
class AdminOverviewLogsE2ETest : E2ETestBase() {
    private val workspace =
        Tenant(
            id = TenantId(2),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            registrationEnabled = false,
        )

    private fun seedWorkspace() {
        tenantRepo.add(workspace)
        userRepo.add(
            User(
                id = UserId(20),
                tenantId = workspace.id,
                username = "alice",
                email = "alice@acme.test",
                fullName = "Alice",
                passwordHash = hasher.hash("correct-horse"),
                emailVerified = true,
            ),
        )
        appRepo.add(
            Application(
                id = ApplicationId(20),
                tenantId = workspace.id,
                clientId = "spa-app",
                name = "SPA",
                description = null,
                accessType = AccessType.PUBLIC,
                enabled = true,
                redirectUris = listOf(CALLBACK),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
            ),
        )
    }

    /** Signs alice in on the hosted page and exchanges the code, as the application would. */
    private fun signInAlice() {
        val verifier = "e2e-verifier-" + "x".repeat(40)
        val challenge =
            Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        navigateSafe(
            "$baseUrl/t/acme/authorize?response_type=code&client_id=spa-app" +
                "&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback&scope=openid" +
                "&code_challenge=$challenge&code_challenge_method=S256",
        )
        page.fill("#username", "alice")
        page.fill("#password", "correct-horse")
        // The browser is sent on to the application, which does not exist here: the request carries the code.
        val callback =
            page.waitForRequest(
                { it.url().startsWith(CALLBACK) },
            ) { page.click("button:has-text('Sign In')") }
        val code =
            URI(callback.url())
                .rawQuery
                .split("&")
                .first { it.startsWith("code=") }
                .removePrefix("code=")

        val response =
            context.request().post(
                "$baseUrl/t/acme/protocol/openid-connect/token",
                RequestOptions.create().setForm(
                    FormData
                        .create()
                        .set("grant_type", "authorization_code")
                        .set("code", code)
                        .set("client_id", "spa-app")
                        .set("redirect_uri", CALLBACK)
                        .set("code_verifier", verifier),
                ),
            )
        assertEquals(200, response.status(), response.text())
    }

    @Test
    fun `a hosted sign-in counts on the Overview and opens on the Logs page`() {
        seedWorkspace()
        signInAlice()
        loginAsAdmin()

        navigateSafe("$baseUrl/admin/workspaces/acme")
        val tile = page.locator("a.insight-item:has-text('Sign-ins, last 24 h')")
        assertEquals(
            "1",
            tile
                .locator(".insight-item__value")
                .textContent()
                .orEmpty()
                .trim(),
        )

        tile.click()
        page.waitForURL(Pattern.compile(".*/workspaces/acme/logs\\?c=signins&range=24h$"), waitOptions())
        val signedIn = page.locator(".log-event__summary:has-text('Signed in')")
        assertEquals(1, signedIn.count())

        val search = page.locator(".logs-filter input[name=q]")
        search.fill("nobody-here")
        page.waitForSelector("text=No events match.")
        page.waitForURL(Pattern.compile(".*q=nobody-here.*"), waitOptions())
        search.fill("alice")
        page.waitForSelector(".log-event__summary:has-text('Signed in')")
        page.waitForURL(Pattern.compile(".*q=alice.*"), waitOptions())

        val row = page.locator("details.log-event:has(.log-event__summary:has-text('Signed in'))")
        row.locator(".log-event__summary").click()
        val detail = row.locator(".log-event__detail")
        assertTrue(detail.isVisible, "the row opens")
        assertTrue(detail.locator("dt:has-text('Outcome')").isVisible)
        assertEquals(
            "Succeeded",
            detail
                .locator("dt:has-text('Outcome') + dd")
                .textContent()
                .orEmpty()
                .trim(),
        )
        val exact = detail.locator("dt:has-text('Exact time') + dd time")
        assertTrue(exact.getAttribute("datetime").orEmpty().matches(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ""")))
        val shown = exact.textContent().orEmpty()
        assertTrue(shown.matches(Regex(""".*\d\d:\d\d:\d\d.*""")), shown)
    }

    private fun waitOptions() =
        Page
            .WaitForURLOptions()
            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
            .setTimeout(5000.0)

    private companion object {
        const val CALLBACK = "https://app.example.com/callback"
    }
}
