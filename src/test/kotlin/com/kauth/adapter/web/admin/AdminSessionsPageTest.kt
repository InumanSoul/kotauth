package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Session
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Authentication → Sessions: the list, its filter, and revoking scoped to the workspace. */
class AdminSessionsPageTest : AuthenticationPageTestSupport() {
    private val master = TenantId(1)

    private fun session(
        tenantId: TenantId = workspaceId,
        userId: Int? = 10,
        clientId: Int? = null,
        ip: String = "198.51.100.7",
    ): Session =
        sessionRepo.save(
            Session(
                tenantId = tenantId,
                userId = userId?.let(::UserId),
                clientId = clientId?.let(::ApplicationId),
                accessTokenHash = "at-${sessionRepo.all().size}",
                refreshTokenHash = null,
                ipAddress = ip,
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )

    private fun seedPeople() {
        userRepo.add(user(10, workspaceId, "ada"))
        userRepo.add(user(11, workspaceId, "grace"))
        appRepo.add(
            Application(
                id = ApplicationId(5),
                tenantId = workspaceId,
                clientId = "ledger",
                name = "Ledger",
                description = null,
                accessType = AccessType.PUBLIC,
                enabled = true,
            ),
        )
    }

    // ─── Revoke one ─────────────────────────────────────────────────────────

    @Test
    fun `a session from another workspace is a 404, stays active and leaves no event`() =
        adminTest { client ->
            val theirs = session(tenantId = TenantId(99))

            val response = client.post("$ws/sessions/${theirs.id!!.value}/revoke") { }

            assertEquals(HttpStatusCode.NotFound, response.status)
            assertTrue(sessionRepo.findById(theirs.id)!!.isActive)
            assertTrue(auditLogPort.events.isEmpty())
        }

    @Test
    fun `revoking a session records one event with the acting admin`() =
        adminTest { client ->
            seedPeople()
            val mine = session(userId = 10, clientId = 5)

            val response = client.post("$ws/sessions/${mine.id!!.value}/revoke") { }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$ws/sessions?saved=revoked", response.headers["Location"])
            assertNotNull(sessionRepo.findById(mine.id)!!.revokedAt)
            val event = auditLogPort.events.single()
            assertEquals(AuditEventType.ADMIN_SESSION_REVOKED, event.eventType)
            assertEquals(UserId(10), event.userId)
            assertEquals(ApplicationId(5), event.clientId)
            assertEquals("admin", event.details["adminUsername"])
        }

    // ─── Revoke all ─────────────────────────────────────────────────────────

    @Test
    fun `revoke all on master keeps the admin's console session and records the actor`() {
        val console = session(tenantId = master, userId = 1)
        adminSessionId = console.id!!.value
        val colleague = session(tenantId = master, userId = 2)
        adminTest { client ->
            val response = client.post("/admin/workspaces/master/sessions/revoke-all") { }

            assertEquals("/admin/workspaces/master/sessions?saved=revoked_all", response.headers["Location"])
            assertNull(sessionRepo.findById(console.id)!!.revokedAt)
            assertNotNull(sessionRepo.findById(colleague.id!!)!!.revokedAt)
            val event = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_SESSIONS_REVOKED_ALL }
            assertEquals("admin", event.details["adminUsername"])
            assertEquals("1", event.details["sessionsRevoked"])
            assertEquals(
                HttpStatusCode.OK,
                client.get("/admin/workspaces/master/sessions").status,
                "still signed in to the console",
            )
        }
    }

    @Test
    fun `the revoke all bar states the true total and posts without JS`() =
        adminTest { client ->
            seedPeople()
            repeat(SESSIONS_PAGE_SIZE + 5) { session() }

            val html = client.get("$ws/sessions").bodyAsText()

            val bar = Regex("""<details[^>]*class="confirm-bar".*?</details>""", RegexOption.DOT_MATCHES_ALL).find(html)
            assertNotNull(bar, "the confirmation is a disclosure")
            assertContains(bar.value, EnglishStrings.SESSIONS_REVOKE_ALL)
            assertContains(
                bar.value,
                EnglishStrings.SESSIONS_REVOKE_ALL_CONFIRM.replace("{count}", "${SESSIONS_PAGE_SIZE + 5}"),
            )
            assertContains(bar.value, """action="$ws/sessions/revoke-all"""")
            assertContains(bar.value, """method="post"""")
            assertFalse(bar.value.contains("data-confirm"), "no dialog: the bar is the confirmation")
            assertContains(html, """<span class="page-header__count">${SESSIONS_PAGE_SIZE + 5}</span>""")
        }

    @Test
    fun `on master the bar counts what it revokes, leaving out the admin's console session`() {
        val console = session(tenantId = master, userId = 1)
        adminSessionId = console.id!!.value
        session(tenantId = master, userId = 2)
        session(tenantId = master, userId = 3)
        adminTest { client ->
            val html = client.get("/admin/workspaces/master/sessions").bodyAsText()

            val bar = Regex("""<details[^>]*class="confirm-bar".*?</details>""", RegexOption.DOT_MATCHES_ALL).find(html)
            assertNotNull(bar)
            assertContains(bar.value, EnglishStrings.SESSIONS_REVOKE_ALL_CONFIRM.replace("{count}", "2"))
            assertContains(bar.value, """role="group"""")
            assertContains(html, """<span class="page-header__count">3</span>""")
        }
    }

    @Test
    fun `the console session counts in another workspace's bar only if it lives there`() {
        val console = session(tenantId = master, userId = 1)
        adminSessionId = console.id!!.value
        session()
        session()
        adminTest { client ->
            val html = client.get("$ws/sessions").bodyAsText()

            assertContains(html, EnglishStrings.SESSIONS_REVOKE_ALL_CONFIRM.replace("{count}", "2"))
        }
    }

    @Test
    fun `there is nothing to revoke when no session is active`() =
        adminTest { client ->
            val html = client.get("$ws/sessions").bodyAsText()

            assertContains(html, EnglishStrings.EMPTY_WORKSPACE_SESSIONS)
            assertFalse(html.contains("confirm-bar"))
        }

    // ─── List and filter ────────────────────────────────────────────────────

    @Test
    fun `the list shows user, application, IP and dates, and a red-text revoke`() =
        adminTest { client ->
            seedPeople()
            session(userId = 10, clientId = 5, ip = "203.0.113.4")

            val html = client.get("$ws/sessions").bodyAsText()

            assertContains(html, """href="$ws/users/10"""")
            assertContains(html, "Ledger")
            assertContains(html, "203.0.113.4")
            assertContains(html, EnglishStrings.USER_SESSIONS_COL_STARTED)
            assertContains(html, EnglishStrings.COL_EXPIRES)
            assertContains(html, "btn--danger-text")
            assertFalse(html.contains("Session ID"))
        }

    @Test
    fun `the filter searches every active session on the server`() =
        adminTest { client ->
            seedPeople()
            session(userId = 10, clientId = 5)
            session(userId = 11, ip = "10.9.8.7")
            session(tenantId = TenantId(99), userId = null, ip = "10.9.8.6")

            val byApp = client.get("$ws/sessions?q=ledg").bodyAsText()
            assertContains(byApp, """href="$ws/users/10"""")
            assertFalse(byApp.contains("""href="$ws/users/11""""))
            assertContains(byApp, """value="ledg"""")

            val byIp = client.get("$ws/sessions?q=10.9.8").bodyAsText()
            assertContains(byIp, """href="$ws/users/11"""")
            assertFalse(byIp.contains("10.9.8.6"), "another workspace's session is never listed")

            val none = client.get("$ws/sessions?q=zzz").bodyAsText()
            assertContains(none, EnglishStrings.EMPTY_SESSIONS_NO_MATCH)
            assertContains(
                none,
                EnglishStrings.SESSIONS_REVOKE_ALL_CONFIRM.replace("{count}", "2"),
                message = "revoke all still states every active session, not the filtered ones",
            )
        }

    @Test
    fun `the session limit card sits below the list`() =
        adminTest { client ->
            seedPeople()
            session()

            val html = client.get("$ws/sessions").bodyAsText()

            assertTrue(html.indexOf("</table>") < html.indexOf("id=\"session-limit\""))
        }
}
