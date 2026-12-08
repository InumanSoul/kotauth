package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.UserId
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Logs: the category tabs, search, range, paging, grouping and the expanded row. */
class AdminLogsPageTest : AuthenticationPageTestSupport() {
    private val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)

    private fun event(
        type: AuditEventType = AuditEventType.LOGIN_SUCCESS,
        ageSeconds: Long = 60,
        userId: Int? = null,
        ip: String? = "198.51.100.7",
        userAgent: String? = null,
        details: Map<String, String> = emptyMap(),
    ) = auditSearch.add(
        AuditEvent(
            tenantId = workspaceId,
            userId = userId?.let(::UserId),
            clientId = null,
            eventType = type,
            ipAddress = ip,
            userAgent = userAgent,
            details = details,
            createdAt = now.minusSeconds(ageSeconds),
        ),
    )

    private fun selectedRange(html: String): String? =
        Regex("""<option value="([^"]+)"[^>]*selected""").find(html)?.groupValues?.get(1)

    @Test
    fun `the default range is 24h and shows the 24h option selected`() =
        adminTest { client ->
            event(ageSeconds = 3600)
            event(type = AuditEventType.TOKEN_ISSUED, ageSeconds = 3 * 86400L)

            val html = client.get("$ws/logs").bodyAsText()

            assertEquals("24h", selectedRange(html))
            assertContains(html, "First step passed")
            assertFalse(html.contains("token issued"), "an event from 3 days ago is outside 24h")
            assertEquals(Instant::class, auditSearch.lastFilter!!.since!!::class)
        }

    @Test
    fun `an unknown range falls back to 24h`() =
        adminTest { client ->
            val html = client.get("$ws/logs?range=forever").bodyAsText()

            assertEquals("24h", selectedRange(html))
            assertTrue(auditSearch.lastFilter!!.since != null, "the search is never unbounded")
        }

    @Test
    fun `a chosen range is selected and widens the window`() =
        adminTest { client ->
            event(type = AuditEventType.TOKEN_ISSUED, ageSeconds = 3 * 86400L)

            val html = client.get("$ws/logs?range=7d").bodyAsText()

            assertEquals("7d", selectedRange(html))
            assertContains(html, "token issued")
        }

    @Test
    fun `c=failures lists only failure events`() =
        adminTest { client ->
            event(type = AuditEventType.LOGIN_SUCCESS)
            event(type = AuditEventType.LOGIN_FAILED)
            event(type = AuditEventType.TOKEN_ISSUED)

            val html = client.get("$ws/logs?c=failures").bodyAsText()

            assertContains(html, "login failed")
            assertFalse(html.contains("First step passed"))
            assertFalse(html.contains("token issued"))
            assertContains(html, """aria-current="true"""")
        }

    @Test
    fun `a completed sign-in reads Signed in and a passed first step reads First step passed`() =
        adminTest { client ->
            event(type = AuditEventType.SESSION_CREATED, ip = "10.0.0.1")
            event(type = AuditEventType.LOGIN_SUCCESS, ip = "10.0.0.2")
            event(type = AuditEventType.TOKEN_ISSUED, ip = "10.0.0.3")

            val html = client.get("$ws/logs").bodyAsText()

            assertContains(html, ">${EnglishStrings.LOGS_EVENT_SESSION_CREATED}<")
            assertContains(html, ">${EnglishStrings.LOGS_EVENT_LOGIN_SUCCESS}<")
            assertContains(html, ">token issued<")
            assertFalse(html.contains("session created"))
            assertFalse(html.contains("login success"))
            assertEquals("Signed in", EnglishStrings.LOGS_EVENT_SESSION_CREATED)
            assertEquals("First step passed", EnglishStrings.LOGS_EVENT_LOGIN_SUCCESS)
        }

    @Test
    fun `a stored type this build doesn't know reads as unrecognised, not a sign-in`() =
        adminTest { client ->
            event(type = AuditEventType.UNKNOWN, ip = "10.0.0.9")

            val all = client.get("$ws/logs").bodyAsText()

            assertContains(all, ">${EnglishStrings.LOGS_EVENT_UNKNOWN}<")
            assertEquals("Unrecognised event", EnglishStrings.LOGS_EVENT_UNKNOWN)
            assertFalse(all.contains(">${EnglishStrings.LOGS_EVENT_LOGIN_SUCCESS}<"))
            listOf("signins", "failures", "admin", "tokens").forEach { tab ->
                val html = client.get("$ws/logs?c=$tab").bodyAsText()
                assertFalse(html.contains(EnglishStrings.LOGS_EVENT_UNKNOWN), "shown under $tab")
            }
        }

    @Test
    fun `q is echoed escaped in the search box`() =
        adminTest { client ->
            val html = client.get("$ws/logs?q=%22%3E%3Cscript%3Ealert(1)%3C/script%3E").bodyAsText()

            assertFalse(html.contains("<script>alert(1)"), "never raw")
            assertContains(html, """value="&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;"""")
        }

    @Test
    fun `page=0, -1 and abc show page 1`() =
        adminTest { client ->
            repeat(LOGS_PAGE_SIZE + 5) { event(ageSeconds = it.toLong(), ip = "10.0.0.${it % 250}") }

            listOf("0", "-1", "abc").forEach { page ->
                val html = client.get("$ws/logs?page=$page").bodyAsText()
                assertContains(html, "Page 1 of 2", message = "page=$page")
            }
            assertContains(client.get("$ws/logs?page=99").bodyAsText(), "Page 2 of 2")
        }

    @Test
    fun `Logs shows 10,000+ when capped`() =
        adminTest { client ->
            repeat(LOGS_COUNT_CAP + 1) { event(ageSeconds = it.toLong(), ip = "10.0.${it / 250}.${it % 250}") }

            val first = client.get("$ws/logs").bodyAsText()
            assertContains(first, "10,000+ events")
            assertContains(first, "Page 1 of ${LOGS_COUNT_CAP / LOGS_PAGE_SIZE}")
            val last = client.get("$ws/logs?page=999").bodyAsText()
            assertContains(last, "Page ${LOGS_COUNT_CAP / LOGS_PAGE_SIZE} of ${LOGS_COUNT_CAP / LOGS_PAGE_SIZE}")
        }

    @Test
    fun `Logs shows no total when under the cap`() =
        adminTest { client ->
            repeat(3) { event(ageSeconds = it.toLong()) }

            assertFalse(client.get("$ws/logs").bodyAsText().contains("+ events"))
        }

    @Test
    fun `the footer counts rows and events`() =
        adminTest { client ->
            repeat(3) { event(type = AuditEventType.EMAIL_OTP_REJECTED, ageSeconds = it.toLong()) }
            event(type = AuditEventType.LOGIN_SUCCESS, ageSeconds = 10)

            val html = client.get("$ws/logs").bodyAsText()

            assertContains(
                html,
                EnglishStrings.LOGS_FOOTER.replace("{rows}", "2").replace("{events}", "4"),
            )
            assertContains(html, "× 3")
        }

    @Test
    fun `no matches show No events match with Clear filters`() =
        adminTest { client ->
            val html = client.get("$ws/logs?q=nobody").bodyAsText()

            assertContains(html, "No events match.")
            assertContains(html, "Clear filters")
            assertContains(html, """href="$ws/logs"""")
        }

    @Test
    fun `a wider range with no matches offers Clear filters`() =
        adminTest { client ->
            val html = client.get("$ws/logs?range=7d").bodyAsText()

            assertContains(html, "No events match.")
            assertContains(html, """<a href="$ws/logs" class="empty-line__action">Clear filters</a>""")
        }

    @Test
    fun `an empty log with nothing chosen shows no Clear filters`() =
        adminTest { client ->
            listOf("$ws/logs", "$ws/logs?range=24h", "$ws/logs?range=forever&c=nope").forEach { url ->
                val html = client.get(url).bodyAsText()

                assertContains(html, "No events match.", message = url)
                assertFalse(html.contains("Clear filters"), url)
            }
        }

    @Test
    fun `an expanded row shows the event code, outcome, browser and details without hash fields`() =
        adminTest { client ->
            userRepo.add(user(10, workspaceId, "ada"))
            event(
                type = AuditEventType.EMAIL_OTP_REJECTED,
                userId = 10,
                userAgent =
                    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                        "Chrome/142.0.0.0 Safari/537.36",
                details = mapOf("reason" to "bad_code", "row_hash" to "deadbeef", "prev_hash" to "cafe"),
            )

            val html = client.get("$ws/logs").bodyAsText()

            assertContains(html, "<details")
            assertContains(html, "EMAIL_OTP_REJECTED")
            assertContains(html, "Failed")
            assertContains(html, "Chrome 142 on macOS")
            assertContains(html, "bad_code")
            assertContains(html, """data-local-time="exact"""")
            assertContains(html, "ada")
            assertFalse(html.contains("deadbeef") || html.contains("cafe"), "chain fields stay out")
        }

    @Test
    fun `a grouped row shows its time span`() =
        adminTest { client ->
            repeat(2) { event(type = AuditEventType.EMAIL_OTP_REJECTED, ageSeconds = 100L + it) }

            val html = client.get("$ws/logs").bodyAsText()

            assertContains(html, EnglishStrings.LOGS_DETAIL_SPAN)
        }

    @Test
    fun `an event from another workspace never lists`() =
        adminTest { client ->
            auditSearch.add(
                AuditEvent(
                    tenantId =
                        com.kauth.domain.model
                            .TenantId(99),
                    userId = null,
                    clientId = null,
                    eventType = AuditEventType.TOKEN_ISSUED,
                    ipAddress = "203.0.113.9",
                    userAgent = null,
                    createdAt = now.minusSeconds(5),
                ),
            )

            assertFalse(client.get("$ws/logs").bodyAsText().contains("203.0.113.9"))
        }

    @Test
    fun `there is no Export CSV control`() =
        adminTest { client ->
            event()

            val response = client.get("$ws/logs")

            assertEquals(HttpStatusCode.OK, response.status)
            assertFalse(response.bodyAsText().contains("Export", ignoreCase = true))
        }

    @Test
    fun `each load runs one search and one count`() =
        adminTest { client ->
            repeat(5) { event(ageSeconds = it.toLong()) }

            client.get("$ws/logs")

            assertEquals(1, auditSearch.searchCalls)
            assertEquals(1, auditSearch.countCalls)
        }
}
