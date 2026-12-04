package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Session
import com.kauth.domain.model.SessionId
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** One date format across the console, readable without JS, and the topbar search copy. */
class AdminTimestampAndTextRenderTest {
    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    private val workspace = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme Corp", issuerUrl = null)
    private val at = Instant.parse("2026-12-03T21:48:05.123Z")

    @Test
    fun `timestamp renders a time element with the ISO instant and UTC text`() {
        val html = createHTML().div { timestamp(at) }

        assertEquals(
            "<div><time datetime=\"2026-12-03T21:48:05Z\" title=\"2026-12-03T21:48:05Z\" data-local-time=\"\">" +
                "Dec 3, 2026 21:48 UTC</time></div>",
            html.trim(),
        )
    }

    @Test
    fun `date-only timestamp keeps the date and marks itself for the script`() {
        val html = createHTML().div { timestamp(at, dateOnly = true) }

        assertContains(html, "data-local-time=\"date\"")
        assertContains(html, ">Dec 3, 2026</time>")
    }

    @Test
    fun `timestampOr falls back to text when there is no instant`() {
        val html = createHTML().div { timestampOr(null, "Never") }

        assertEquals("<div>Never</div>", html.trim())
    }

    @Test
    fun `user detail renders local-time dates and no old timestamp format`() {
        val user =
            User(
                id = UserId(10),
                tenantId = TenantId(1),
                username = "jane",
                email = "jane@example.com",
                fullName = "Jane Doe",
                passwordHash = "x",
                createdAt = at,
            )
        val session =
            Session(
                id = SessionId(5),
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = null,
                accessTokenHash = "a",
                refreshTokenHash = null,
                createdAt = at,
                expiresAt = at.plusSeconds(3600),
            )
        val html =
            render(
                userDetailPageView(UserDetailPage(workspace, user, emptyList(), "admin", sessions = listOf(session))),
            )

        assertContains(html, "data-local-time")
        assertContains(html, "Dec 3, 2026 21:48 UTC")
        assertContains(html, "Full name")
        assertFalse(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""").containsMatchIn(html), "old yyyy-MM-dd format")
    }

    @Test
    fun `topbar search placeholder names what the console holds`() {
        val html = render(workspaceSettingsPageImpl(workspace, emptyList(), "admin"))

        assertContains(html, "placeholder=\"${EnglishStrings.ADMIN_TOPBAR_SEARCH_PLACEHOLDER}\"")
        assertEquals("Search users, apps, settings…", EnglishStrings.ADMIN_TOPBAR_SEARCH_PLACEHOLDER)
    }
}
