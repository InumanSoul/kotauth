package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Session
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The workspace Overview: what needs attention, the four tiles, recent activity, applications and the setup. */
class AdminOverviewPageTest : AuthenticationPageTestSupport() {
    private val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)

    private fun closeSignUp() = tenantRepo.update(stored().copy(registrationEnabled = false))

    private fun setPolicy(policy: String) =
        tenantRepo.update(stored().copy(securityConfig = stored().securityConfig.copy(mfaPolicy = policy)))

    private fun member(
        id: Int,
        username: String,
        enabled: Boolean = true,
    ): User = userRepo.add(user(id, workspaceId, username).copy(enabled = enabled))

    private fun makeAdmin(user: User) {
        val role =
            roleRepo.findByName(workspaceId, "admin", RoleScope.TENANT, null)
                ?: roleRepo.add(Role(tenantId = workspaceId, name = "admin", scope = RoleScope.TENANT))
        roleRepo.assignRoleToUser(user.id!!, role.id!!)
    }

    private fun failingWebhook(
        url: String,
        description: String = "",
    ): WebhookEndpoint {
        val hook =
            webhookEndpoints.save(
                WebhookEndpoint(
                    tenantId = workspaceId,
                    url = url,
                    description = description,
                    secret = "s",
                    events = setOf(WebhookEventType.USER_CREATED),
                ),
            )
        val statuses = List(4) { WebhookDeliveryStatus.FAILED } + List(2) { WebhookDeliveryStatus.DELIVERED }
        statuses.forEachIndexed { i, status ->
            webhookDeliveries.save(
                WebhookDelivery(
                    endpointId = hook.id!!,
                    eventType = WebhookEventType.USER_CREATED,
                    payload = "{}",
                    status = status,
                    attempts = 1,
                    createdAt = now.minus(i.toLong(), ChronoUnit.MINUTES),
                ),
            )
        }
        return hook
    }

    /** Ten failed sign-ins for [user] within two minutes, ending a minute ago. */
    private fun failureBurst(user: User): Instant {
        val end = now.minus(1, ChronoUnit.MINUTES)
        repeat(10) { i ->
            workspaceQuery.add(
                AuditEvent(
                    workspaceId,
                    user.id,
                    null,
                    AuditEventType.LOGIN_FAILED,
                    "10.0.0.9",
                    null,
                    createdAt =
                        end.minusSeconds(
                            i * 10L,
                        ),
                ),
            )
        }
        return end
    }

    private fun recent(
        type: AuditEventType,
        ageSeconds: Long,
        userId: UserId? = null,
        ip: String? = "198.51.100.7",
    ) = auditSearch.add(AuditEvent(workspaceId, userId, null, type, ip, null, createdAt = now.minusSeconds(ageSeconds)))

    private fun attentionItems(html: String): List<String> =
        Regex("""<a [^>]*class="attention-item"[^>]*>.*?</a>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(html)
            .map { it.value }
            .toList()

    private fun section(
        html: String,
        title: String,
    ): String = html.substringAfter("""class="ov-card__title">$title""").substringBefore("</section>")

    @Test
    fun `each attention item renders its title, why-line and action link, red first`() =
        adminTest { client ->
            val hook = failingWebhook("https://hooks.example.com/a")
            val admin = member(10, "root")
            makeAdmin(admin)
            failureBurst(member(11, "jordan"))

            val items = attentionItems(client.get(ws).bodyAsText())

            assertEquals(4, items.size)
            assertContains(items[0], "attention-item__mark--red")
            assertContains(items[0], "A webhook is failing")
            assertContains(items[0], "4 of the last 6 deliveries to https://hooks.example.com failed.")
            assertContains(items[0], """href="$ws/settings/webhooks/${hook.id}"""")
            assertContains(items[0], "Open webhooks")

            assertContains(items[0], """<span class="sr-only">Urgent</span>""")
            assertContains(items[1], "attention-item__mark--amber")
            assertContains(items[1], """<span class="sr-only">Warning</span>""")
            assertContains(items[1], "Email addresses are not verified")
            assertContains(items[1], "Sign-up is open, so anyone can register with an address they do not own.")
            assertContains(items[1], """href="$ws/authentication/sign-up"""")
            assertContains(items[1], "Review sign-up")

            assertContains(items[2], "Admins have no second factor")
            assertContains(items[2], "1 admin can sign in without a second factor.")
            assertContains(items[2], """href="$ws/authentication/mfa"""")
            assertContains(items[2], "Review MFA")

            assertContains(items[3], "Repeated failed sign-in attempts")
            assertContains(items[3], "10 failed sign-ins for jordan within 5 minutes, ending ")
            assertContains(items[3], "Open logs")
        }

    @Test
    fun `the burst time is HH-mm in UTC until local-time js rewrites it`() =
        adminTest { client ->
            val end = failureBurst(member(11, "jordan"))

            val item = attentionItems(client.get(ws).bodyAsText()).single { "Repeated failed" in it }

            val hhmm =
                java.time.format.DateTimeFormatter
                    .ofPattern("HH:mm")
                    .withZone(java.time.ZoneOffset.UTC)
            assertContains(item, """datetime="$end"""")
            assertContains(item, """data-local-time="time"""")
            assertContains(item, ">${hhmm.format(end)} UTC</time>.")
        }

    @Test
    fun `several admins without a second factor read in the plural`() =
        adminTest { client ->
            makeAdmin(member(10, "root"))
            makeAdmin(member(12, "ops"))

            assertContains(client.get(ws).bodyAsText(), "2 admins can sign in without a second factor.")
        }

    @Test
    fun `under the required policy users without a second factor are counted, singular at one`() =
        adminTest { client ->
            setPolicy("required")
            member(10, "solo")

            val html = client.get(ws).bodyAsText()

            assertContains(html, "Users still need a second factor")
            assertContains(html, "1 user has none and will be sent to setup at their next sign-in.")
            assertFalse(html.contains("Admins have no second factor"))

            member(12, "duo")
            assertContains(
                client.get(ws).bodyAsText(),
                "2 users have none and will be sent to setup at their next sign-in.",
            )
        }

    @Test
    fun `the failed sign-in action links to logs with c=failures, range=24h and q=who, URL-encoded`() =
        adminTest { client ->
            failureBurst(member(11, "a&b #c"))

            val item = attentionItems(client.get(ws).bodyAsText()).single { "Repeated failed" in it }

            assertContains(item, """href="$ws/logs?c=failures&amp;range=24h&amp;q=a%26b+%23c"""")
            assertContains(item, "for a&amp;b #c within")
        }

    @Test
    fun `a webhook URL that does not parse reads this endpoint`() =
        adminTest { client ->
            failingWebhook("https://hooks.example.com/<script>?a=1&b=2")

            val html = client.get(ws).bodyAsText()

            assertFalse(html.contains("<script>?a"), "the URL is never markup")
            assertFalse(html.contains("&lt;script&gt;"), "nor shown")
            assertContains(html, "deliveries to ${EnglishStrings.OVERVIEW_WEBHOOK_THIS_ENDPOINT} failed.")
            assertEquals("this endpoint", EnglishStrings.OVERVIEW_WEBHOOK_THIS_ENDPOINT)
        }

    @Test
    fun `a webhook URL shows only its scheme, host and port`() =
        adminTest { client ->
            failingWebhook("https://user:pw@hooks.example.com:8443/x?token=abc")

            val item = attentionItems(client.get(ws).bodyAsText()).single { "A webhook is failing" in it }

            assertContains(item, "deliveries to https://hooks.example.com:8443 failed.")
            assertFalse(item.contains("pw"), "the password never shows")
            assertFalse(item.contains("abc"), "the query string never shows")
            assertFalse(item.contains("/x"), "the path never shows")
        }

    @Test
    fun `a webhook host with an underscore has no parsed host and reads this endpoint`() =
        adminTest { client ->
            failingWebhook("https://my_hooks.example.com/x")

            val item = attentionItems(client.get(ws).bodyAsText()).single { "A webhook is failing" in it }

            assertContains(item, "deliveries to this endpoint failed.")
            assertFalse(item.contains("my_hooks"))
        }

    @Test
    fun `a webhook with a description is named by it`() =
        adminTest { client ->
            failingWebhook("https://hooks.example.com/x", description = "Billing <sync>")

            val item = attentionItems(client.get(ws).bodyAsText()).single { "A webhook is failing" in it }

            assertContains(item, "deliveries to Billing &lt;sync&gt; failed.")
            assertFalse(item.contains("hooks.example.com"))
        }

    @Test
    fun `a username containing {time} does not split the burst sentence`() =
        adminTest { client ->
            failureBurst(member(11, "x{time}y"))

            val item = attentionItems(client.get(ws).bodyAsText()).single { "Repeated failed" in it }

            assertContains(item, "for x{time}y within 5 minutes, ending <time")
            assertEquals(1, Regex("<time").findAll(item).count())
        }

    @Test
    fun `no items render Nothing needs attention`() =
        adminTest { client ->
            closeSignUp()

            val html = client.get(ws).bodyAsText()

            assertContains(html, EnglishStrings.OVERVIEW_ATTENTION_NONE)
            assertEquals("Nothing needs attention.", EnglishStrings.OVERVIEW_ATTENTION_NONE)
            assertTrue(attentionItems(html).isEmpty())
        }

    @Test
    fun `the four tiles show their counts and sub-lines and link to Users, Applications, Sessions and Logs`() =
        adminTest { client ->
            val alice = member(10, "alice")
            member(11, "bob")
            member(12, "carol", enabled = false)
            app("web", enabled = true)
            app("api", enabled = false)
            repeat(2) { session(alice) }
            workspaceQuery.add(
                AuditEvent(workspaceId, alice.id, null, AuditEventType.SESSION_CREATED, null, null, createdAt = now),
            )
            repeat(3) {
                workspaceQuery.add(
                    AuditEvent(
                        workspaceId,
                        null,
                        null,
                        AuditEventType.LOGIN_FAILED,
                        "10.0.0.$it",
                        null,
                        createdAt = now,
                    ),
                )
            }

            val tiles = tiles(client.get(ws).bodyAsText())

            assertEquals(
                listOf(
                    Tile("$ws/users", "Users", "3", "2 active · 1 disabled"),
                    Tile("$ws/applications", "Applications", "2", "1 active"),
                    Tile("$ws/sessions", "Active sessions", "2", "1 user signed in"),
                    Tile(
                        "$ws/logs?c=signins&amp;range=24h",
                        "Sign-ins, last 24 h",
                        "1",
                        "Completed sign-ins · 3 failed attempts",
                    ),
                ),
                tiles,
            )
        }

    @Test
    fun `unknown events are not counted as sign-ins on the Overview`() =
        adminTest { client ->
            repeat(4) {
                workspaceQuery.add(
                    AuditEvent(workspaceId, null, null, AuditEventType.UNKNOWN, "10.0.0.$it", null, createdAt = now),
                )
            }

            val tile = tiles(client.get(ws).bodyAsText()).last()

            assertEquals("0", tile.value)
            assertEquals("Completed sign-ins · 0 failed attempts", tile.note)
            assertTrue(attentionItems(client.get(ws).bodyAsText()).none { "Repeated failed" in it })
        }

    @Test
    fun `applications all enabled read All active, and one failed attempt is singular`() =
        adminTest { client ->
            app("web", enabled = true)
            workspaceQuery.add(
                AuditEvent(workspaceId, null, null, AuditEventType.LOGIN_FAILED, "10.0.0.1", null, createdAt = now),
            )

            val tiles = tiles(client.get(ws).bodyAsText())

            assertEquals("All active", tiles[1].note)
            assertEquals("Completed sign-ins · 1 failed attempt", tiles[3].note)
            assertEquals("0 users signed in", tiles[2].note)
        }

    @Test
    fun `recent activity shows 6 rows and an All logs link`() =
        adminTest { client ->
            val jordan = member(11, "jordan")
            (1..7).forEach { recent(AuditEventType.LOGIN_SUCCESS, ageSeconds = it * 60L, userId = jordan.id) }
            recent(AuditEventType.SESSION_CREATED, ageSeconds = 30, userId = jordan.id)
            recent(AuditEventType.LOGIN_FAILED, ageSeconds = 1, ip = "203.0.113.4")

            val card = section(client.get(ws).bodyAsText(), "Recent activity")

            val rows = Regex("""class="activity-row"""").findAll(card).count()
            assertEquals(6, rows)
            assertContains(card, """<a href="$ws/logs?range=30d" class="ov-card__link">All logs</a>""")
            assertEquals(6, Regex("""<a href="$ws/logs\?range=30d" class="activity-row"""").findAll(card).count())
            assertContains(card, "activity-row__dot--failed")
            assertContains(card, "203.0.113.4")
            assertContains(card, "activity-row__dot--succeeded")
            assertContains(card, "jordan")
            assertContains(card, "First step passed")
            assertContains(card, "Signed in")
            assertContains(card, "data-local-time")
        }

    @Test
    fun `applications list name, client id and type with a Create application link`() =
        adminTest { client ->
            app("web", enabled = true)
            appRepo.add(
                Application(
                    id = ApplicationId(0),
                    tenantId = workspaceId,
                    clientId = "backend",
                    name = "Backend",
                    description = null,
                    accessType = AccessType.CONFIDENTIAL,
                    enabled = true,
                ),
            )

            val card = section(client.get(ws).bodyAsText(), EnglishStrings.OVERVIEW_APPLICATIONS)

            assertContains(card, """href="$ws/applications/new"""")
            assertContains(card, "Create application")
            assertContains(card, """href="$ws/applications/web"""")
            assertContains(card, "web · public")
            assertContains(card, "backend · confidential")
        }

    @Test
    fun `the setup summary shows sign-up, methods, policy, lifetimes in words and email delivery`() =
        adminTest { client ->
            seedEverythingOn()

            val card = section(client.get(ws).bodyAsText(), "How this workspace is set up")

            assertContains(card, "Open to anyone")
            assertContains(card, "Password, passkey, email code, email link")
            assertContains(card, "Required for everyone")
            assertContains(card, "Access 30 minutes · refresh 10 hours")
            assertContains(card, "On · smtp.acme.test:587")
        }

    @Test
    fun `invite-only sign-up and no email delivery read so`() =
        adminTest { client ->
            tenantRepo.update(stored().copy(registrationEnabled = false, smtpEnabled = false))

            val card = section(client.get(ws).bodyAsText(), "How this workspace is set up")

            assertContains(card, "Invite only")
            assertContains(card, "Optional")
            assertContains(card, "Access 1 hour · refresh 1 day")
            assertContains(card, ">Off<")
        }

    @Test
    fun `the backup-imported toast still shows`() =
        adminTest { client ->
            val html = client.get("$ws?saved=imported&rewrites=0&newsubjects=0").bodyAsText()

            assertContains(html, EnglishStrings.TOAST_BACKUP_IMPORTED)
        }

    @Test
    fun `an empty workspace renders without error`() =
        adminTest { client ->
            val response = client.get(ws)
            val html = response.bodyAsText()

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(listOf("0", "0", "0", "0"), tiles(html).map { it.value })
            assertContains(html, EnglishStrings.OVERVIEW_RECENT_NONE)
            assertContains(html, EnglishStrings.EMPTY_APPLICATIONS)
            // R10: a fresh workspace has open sign-up without verification, which is worth flagging.
            assertEquals(1, attentionItems(html).size)
            assertContains(html, "Email addresses are not verified")
        }

    private data class Tile(
        val href: String,
        val label: String,
        val value: String,
        val note: String,
    )

    private fun tiles(html: String): List<Tile> =
        Regex(
            """<a href="([^"]+)" class="insight-item">\s*<span class="insight-item__label">([^<]+)</span>""" +
                """\s*<span class="insight-item__value">([^<]+)</span>\s*<span class="insight-item__hint">([^<]+)</span>""",
        ).findAll(html)
            .map { m -> m.groupValues.let { Tile(it[1], it[2], it[3], it[4].replace("&middot;", "·")) } }
            .toList()

    private fun app(
        clientId: String,
        enabled: Boolean,
    ) = appRepo.add(
        Application(
            id = ApplicationId(0),
            tenantId = workspaceId,
            clientId = clientId,
            name = clientId.replaceFirstChar { it.uppercaseChar() },
            description = null,
            accessType = AccessType.PUBLIC,
            enabled = enabled,
        ),
    )

    private fun session(user: User) =
        sessionRepo.save(
            Session(
                tenantId = workspaceId,
                userId = user.id,
                clientId = null,
                accessTokenHash = UUID.randomUUID().toString(),
                refreshTokenHash = null,
                expiresAt = now.plus(1, ChronoUnit.HOURS),
            ),
        )
}
