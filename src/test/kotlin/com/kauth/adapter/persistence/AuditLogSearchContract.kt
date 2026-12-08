package com.kauth.adapter.persistence

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditCategory
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.eventTypes
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogFilter
import com.kauth.domain.port.AuditLogSearch
import com.kauth.domain.port.CappedCount
import com.kauth.domain.port.UserRepository
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Logs page's search, run against the fake and against Postgres. Events are told apart by their `tag` detail. */
abstract class AuditLogSearchContract {
    protected abstract val users: UserRepository
    protected abstract val apps: ApplicationRepository
    protected abstract val search: AuditLogSearch

    /** A new, empty workspace in this implementation's world. */
    protected abstract fun newTenant(slug: String): TenantId

    /** Appends [event] with its own time, as the audit writer would. */
    protected abstract fun seed(event: AuditEvent)

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)

    private class World(
        val ws: TenantId,
        val foreign: TenantId,
        val events: List<AuditEvent>,
    )

    @Test
    fun `category filters to its event types`() {
        val w = world()
        AuditCategory.entries.forEach { category ->
            val expected = w.tagsWhere { it.eventType in category.eventTypes() }
            val filter = AuditLogFilter(category = category)
            assertTrue(expected.isNotEmpty(), "the seed covers $category")
            assertEquals(expected, tags(w.ws, filter), "$category")
            assertEquals(expected.size.toLong(), count(w.ws, filter), "$category")
        }
        assertEquals(w.events.size, tags(w.ws, AuditLogFilter()).size, "no category lists everything")
    }

    @Test
    fun `search matches username, email, client id, app name and IP, case-insensitively`() {
        val w = world()
        mapOf(
            "ALICE" to setOf("alice-login", "alice-token"),
            "Alice-${w.ws.value}@EXAMPLE" to setOf("alice-login", "alice-token"),
            "BILLING-web" to setOf("alice-token", "odd-billing"),
            "billing PORTAL" to setOf("alice-token", "odd-billing"),
            "crm" to setOf("crm-admin"),
            "198.51.100.7" to setOf("alice-login"),
        ).forEach { (q, expected) ->
            val filter = AuditLogFilter(search = q)
            assertEquals(expected, tags(w.ws, filter).toSet(), q)
            assertEquals(expected.size.toLong(), count(w.ws, filter), q)
        }
    }

    @Test
    fun `search treats percent, underscore and quote literally`() {
        val w = world()
        mapOf(
            "50%_'" to listOf("odd-billing"),
            "%" to listOf("odd-billing"),
            "_" to listOf("odd-billing"),
            "'" to listOf("odd-billing"),
            "%_'" to listOf("odd-billing"),
            "\\" to listOf("back-slash"),
            "a%" to emptyList(),
            "'; DROP TABLE audit_log; --" to emptyList(),
            "x".repeat(300) to emptyList(),
        ).forEach { (q, expected) ->
            val filter = AuditLogFilter(search = q)
            assertEquals(expected, tags(w.ws, filter), q)
            assertEquals(expected.size.toLong(), count(w.ws, filter), q)
        }
    }

    @Test
    fun `since excludes older events`() {
        val w = world()
        val since = now.minus(8, ChronoUnit.DAYS)
        val expected = w.tagsWhere { it.createdAt >= since }
        assertTrue(expected.size < w.events.size, "the seed has events older than $since")
        assertEquals(expected, tags(w.ws, AuditLogFilter(since = since)))
        assertEquals(expected.size.toLong(), count(w.ws, AuditLogFilter(since = since)))
        assertEquals(listOf("alice-login"), tags(w.ws, AuditLogFilter(since = now.minus(2, ChronoUnit.HOURS))))
    }

    @Test
    fun `an event whose user is gone still lists, with a null username, and matches by IP`() {
        val w = world()
        val entry = search.search(w.ws, AuditLogFilter(search = "203.0.113.9"), 10, 0).single()
        assertEquals("gone-user", entry.event.details["tag"])
        assertNull(entry.username)
        assertNull(entry.applicationName)
        assertNull(entry.applicationClientId)
        assertTrue(search.search(w.ws, AuditLogFilter(), 100, 0).any { it.username == null })

        val known = search.search(w.ws, AuditLogFilter(search = "alice"), 10, 0).first { it.applicationName != null }
        assertEquals("alice", known.username)
        assertEquals("Billing Portal", known.applicationName)
        assertEquals("billing-web", known.applicationClientId)
    }

    @Test
    fun `another workspace's events are never returned or counted`() {
        val w = world()
        // The other workspace has its own alice, billing-web and the same addresses.
        listOf("", "alice", "billing", "198.51.100.7", "203.0.113.9").forEach { q ->
            val filter = AuditLogFilter(search = q)
            val found = search.search(w.ws, filter, 1000, 0)
            assertTrue(found.all { it.event.tenantId == w.ws }, "'$q'")
            assertTrue(
                found.none {
                    it.event.details
                        .getValue("tag")
                        .startsWith("x-")
                },
                "'$q'",
            )
            assertEquals(found.size.toLong(), count(w.ws, filter), "'$q'")
        }
        assertEquals(2L, count(w.ws, AuditLogFilter(search = "alice")))
        assertEquals(2L, count(w.foreign, AuditLogFilter(search = "alice")))
        assertEquals(listOf("x-login"), tags(w.foreign, AuditLogFilter(search = "198.51.100.7")))
    }

    @Test
    fun `an event pointing at another workspace's user and application shows neither`() {
        val w = world()
        val cross = search.search(w.ws, AuditLogFilter(), 1000, 0).single { it.event.details["tag"] == "cross" }
        assertNull(cross.username)
        assertNull(cross.applicationName)
        assertNull(cross.applicationClientId)
        listOf("alice", "billing-web", "Billing Portal").forEach { q ->
            assertTrue("cross" !in tags(w.ws, AuditLogFilter(search = q)), q)
        }
        assertEquals(listOf("cross"), tags(w.ws, AuditLogFilter(search = "10.0.0.9")))
    }

    @Test
    fun `count equals the number of search results across pages`() {
        val w = world()
        listOf(
            AuditLogFilter(),
            AuditLogFilter(category = AuditCategory.SIGN_INS),
            AuditLogFilter(search = "alice"),
        ).forEach { f ->
            val all = search.search(w.ws, f, 1000, 0)
            assertEquals(all.size.toLong(), count(w.ws, f), "$f")
            val paged = (0 until all.size step 3).flatMap { search.search(w.ws, f, 3, it) }
            assertEquals(all, paged, "pages of 3 add up, $f")
        }
    }

    @Test
    fun `count stops at the cap and says so`() {
        val w = world()
        val all = w.events.size.toLong()
        assertEquals(CappedCount(3, capped = true), search.count(w.ws, AuditLogFilter(), cap = 3))
        assertEquals(CappedCount(all - 1, capped = true), search.count(w.ws, AuditLogFilter(), cap = w.events.size - 1))
        assertEquals(CappedCount(all, capped = false), search.count(w.ws, AuditLogFilter(), cap = w.events.size))
        assertEquals(CappedCount(1, capped = true), search.count(w.ws, AuditLogFilter(search = "alice"), cap = 1))
        assertEquals(CappedCount(2, capped = false), search.count(w.ws, AuditLogFilter(search = "alice"), cap = 2))
    }

    @Test
    fun `newest first, and events at the same instant by the later recorded first`() {
        val w = world()
        val all = search.search(w.ws, AuditLogFilter(), 1000, 0)
        assertEquals(all.map { it.event.createdAt }.sortedDescending(), all.map { it.event.createdAt })
        assertEquals(
            listOf("tie-second", "tie-first"),
            all.map { it.event.details.getValue("tag") }.filter { it.startsWith("tie-") },
        )
    }

    // ---- seed ----

    private fun count(
        ws: TenantId,
        filter: AuditLogFilter,
    ): Long = search.count(ws, filter, cap = 1000).value

    private fun tags(
        ws: TenantId,
        filter: AuditLogFilter,
    ): List<String> = search.search(ws, filter, 1000, 0).map { it.event.details.getValue("tag") }

    /** Tags of this workspace's events [keep] keeps, newest first, a later recorded tie first. */
    private fun World.tagsWhere(keep: (AuditEvent) -> Boolean): List<String> =
        events
            .withIndex()
            .filter { keep(it.value) }
            .sortedWith(compareBy({ -it.value.createdAt.toEpochMilli() }, { -it.index }))
            .map { it.value.details.getValue("tag") }

    private fun world(): World {
        val ws = newTenant("audit-search-${unique()}")
        val alice = user(ws, "alice")
        val odd = user(ws, "50%_'")
        user(ws, "50abc'") // a decoy the quote and wildcards would reach if they were not literal
        val billing = app(ws, "billing-web", "Billing Portal")
        val crm = app(ws, "crm-app", "CRM")
        // Another workspace with a user and an application of the same names, and the same addresses.
        val foreign = newTenant("audit-search-other-${unique()}")
        val foreignAlice = user(foreign, "alice")
        val foreignApp = app(foreign, "billing-web", "Billing Portal")
        val events =
            listOf(
                event(ws, "alice-login", AuditEventType.LOGIN_SUCCESS, alice, null, "198.51.100.7", hoursAgo(1)),
                event(ws, "alice-token", AuditEventType.TOKEN_ISSUED, alice, billing, "10.0.0.1", daysAgo(2)),
                event(ws, "odd-billing", AuditEventType.LOGIN_FAILED, odd, billing, "10.0.0.2", daysAgo(5)),
                event(ws, "crm-admin", AuditEventType.ADMIN_USER_UPDATED, null, crm, "10.0.0.3", daysAgo(12)),
                // What an audit row looks like once its user is deleted: the foreign key is set to null.
                event(ws, "gone-user", AuditEventType.LOGIN_FAILED, null, null, "203.0.113.9", daysAgo(20)),
                event(ws, "other-kind", AuditCategory.OTHER.eventTypes().first(), null, null, "10.0.0.4", daysAgo(40)),
                event(ws, "back-slash", AuditEventType.LOGIN_SUCCESS, null, null, "10.0.0.\\6", daysAgo(3)),
                // Points at the other workspace's user and application, which the foreign keys allow.
                event(ws, "cross", AuditEventType.TOKEN_ISSUED, foreignAlice, foreignApp, "10.0.0.9", daysAgo(4)),
                event(ws, "tie-first", AuditEventType.TOKEN_REFRESHED, null, null, "10.0.0.5", daysAgo(30)),
                event(ws, "tie-second", AuditEventType.TOKEN_REFRESHED, null, null, "10.0.0.5", daysAgo(30)),
            )
        events.forEach(::seed)

        listOf(
            event(
                foreign,
                "x-login",
                AuditEventType.LOGIN_SUCCESS,
                foreignAlice,
                foreignApp,
                "198.51.100.7",
                hoursAgo(1),
            ),
            event(foreign, "x-token", AuditEventType.TOKEN_ISSUED, foreignAlice, foreignApp, "10.0.0.1", daysAgo(1)),
            event(foreign, "x-gone", AuditEventType.LOGIN_FAILED, null, null, "203.0.113.9", hoursAgo(2)),
        ).forEach(::seed)
        return World(ws, foreign, events)
    }

    private fun hoursAgo(h: Long) = now.minus(h, ChronoUnit.HOURS)

    private fun daysAgo(d: Long) = now.minus(d, ChronoUnit.DAYS)

    private fun event(
        ws: TenantId,
        tag: String,
        type: AuditEventType,
        user: UserId?,
        app: ApplicationId?,
        ip: String,
        at: Instant,
    ) = AuditEvent(ws, user, app, type, ip, "agent", mapOf("tag" to tag), at)

    private fun user(
        ws: TenantId,
        username: String,
    ): UserId =
        users
            .save(
                User(
                    tenantId = ws,
                    username = username,
                    email = "$username-${ws.value}@example.test",
                    fullName = username,
                    passwordHash = "x",
                ),
            ).id!!

    private fun app(
        ws: TenantId,
        clientId: String,
        name: String,
    ): ApplicationId =
        apps
            .create(
                tenantId = ws,
                clientId = clientId,
                name = name,
                description = null,
                accessType = "public",
                redirectUris = listOf("https://app.example.test/cb"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
                clientSecretHash = null,
                audience = null,
            ).id

    private fun unique() = UUID.randomUUID().toString().take(8)
}
