package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.WebhookSendError
import com.kauth.domain.port.WebhookDeliveryRepository
import com.kauth.domain.port.WebhookEndpointRepository
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The delivery-detail half of [WebhookDeliveryRepository] and the secret rotation and updates of
 * [WebhookEndpointRepository], run against the fakes and against Postgres.
 */
abstract class WebhookDeliveryRepositoryContract {
    protected abstract val endpoints: WebhookEndpointRepository
    protected abstract val deliveries: WebhookDeliveryRepository

    /** A new, empty workspace in this implementation's world. */
    protected abstract fun newTenant(slug: String): TenantId

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
    private val lease = now.plusSeconds(300)

    @Test
    fun `claimAttempt wins once for the same expected count`() {
        val ep = endpoint(newTenant("claim-${unique()}"))
        val d = deliver(ep, minutesAgo(5), WebhookDeliveryStatus.PENDING, attempts = 1)

        val first = deliveries.claimAttempt(d.id!!, expectedAttempts = 1, now = now, leaseUntil = lease)
        val second = deliveries.claimAttempt(d.id!!, expectedAttempts = 1, now = now, leaseUntil = lease)

        assertTrue(first)
        assertFalse(second)
        val stored = deliveries.findById(d.id!!)!!
        assertEquals(2, stored.attempts)
        assertEquals(now, stored.lastAttemptAt)
    }

    @Test
    fun `a claimed row is not due until its lease passes`() {
        val ep = endpoint(newTenant("lease-${unique()}"))
        val d = deliver(ep, minutesAgo(10), WebhookDeliveryStatus.PENDING, 1, next = minutesAgo(1))

        assertTrue(deliveries.claimAttempt(d.id!!, expectedAttempts = 1, now = now, leaseUntil = lease))

        assertEquals(lease, deliveries.findById(d.id!!)!!.nextAttemptAt)
        assertFalse(d.id in deliveries.findDue(now.plusSeconds(1), limit = 1_000).map { it.id })
        assertTrue(d.id in deliveries.findDue(lease, limit = 1_000).map { it.id })
    }

    @Test
    fun `recordOutcome applies only for the latest claim`() {
        val ep = endpoint(newTenant("outcome-${unique()}"))
        val d = deliver(ep, minutesAgo(10), WebhookDeliveryStatus.PENDING, 1, next = minutesAgo(1))
        assertTrue(
            deliveries.claimAttempt(d.id!!, expectedAttempts = 1, now = minutesAgo(9), leaseUntil = minutesAgo(4)),
        )
        assertTrue(deliveries.claimAttempt(d.id!!, expectedAttempts = 2, now = now, leaseUntil = lease))
        val before = deliveries.findById(d.id!!)!!

        val stale =
            d.copy(
                status = WebhookDeliveryStatus.FAILED,
                attempts = 2,
                lastAttemptAt = minutesAgo(9),
                responseStatus = 500,
                durationMs = 7,
                nextAttemptAt = null,
            )
        assertFalse(deliveries.recordOutcome(stale))
        assertEquals(before, deliveries.findById(d.id!!))

        val current =
            stale.copy(
                status = WebhookDeliveryStatus.DELIVERED,
                attempts = 3,
                lastAttemptAt = now,
                responseStatus = 200,
            )
        assertTrue(deliveries.recordOutcome(current))
        assertEquals(current, deliveries.findById(d.id!!))
    }

    @Test
    fun `claimAttempt refuses a delivered row`() {
        val ep = endpoint(newTenant("claim-done-${unique()}"))
        val d = deliver(ep, minutesAgo(5), WebhookDeliveryStatus.DELIVERED, attempts = 1)

        assertFalse(deliveries.claimAttempt(d.id!!, expectedAttempts = 1, now = now, leaseUntil = lease))
        assertEquals(1, deliveries.findById(d.id!!)!!.attempts)
    }

    @Test
    fun `findDue returns only pending rows that are due`() {
        val ep = endpoint(newTenant("due-${unique()}"))
        val due = deliver(ep, minutesAgo(10), WebhookDeliveryStatus.PENDING, 1, next = minutesAgo(1))
        val fresh = deliver(ep, minutesAgo(5), WebhookDeliveryStatus.PENDING, 0)
        val dueNow = deliver(ep, minutesAgo(2), WebhookDeliveryStatus.PENDING, 2, next = now)
        val future = deliver(ep, minutesAgo(9), WebhookDeliveryStatus.PENDING, 1, next = now.plusSeconds(300))
        val delivered = deliver(ep, minutesAgo(8), WebhookDeliveryStatus.DELIVERED, 1, next = minutesAgo(1))
        val failed = deliver(ep, minutesAgo(7), WebhookDeliveryStatus.FAILED, 4, next = minutesAgo(1))
        val mine = setOf(due, fresh, dueNow, future, delivered, failed).map { it.id }.toSet()

        val found = deliveries.findDue(now, limit = 1_000).map { it.id }.filter { it in mine }

        assertEquals(listOf(due.id, fresh.id, dueNow.id), found)
    }

    @Test
    fun `a pending row from before V88 with attempts 1 is due`() {
        val ep = endpoint(newTenant("pre-v88-${unique()}"))
        val stranded = deliver(ep, minutesAgo(6), WebhookDeliveryStatus.PENDING, 1)

        assertTrue(stranded.id in deliveries.findDue(now, limit = 1_000).map { it.id })
    }

    @Test
    fun `findForEndpoint and countForEndpoint filter failed or retrying`() {
        val ws = newTenant("detail-${unique()}")
        val ep = endpoint(ws)
        val other = endpoint(ws)
        val delivered = deliver(ep, minutesAgo(4), WebhookDeliveryStatus.DELIVERED, 1)
        val failed = deliver(ep, minutesAgo(3), WebhookDeliveryStatus.FAILED, 4)
        val fresh = deliver(ep, minutesAgo(2), WebhookDeliveryStatus.PENDING, 0)
        val retrying = deliver(ep, minutesAgo(1), WebhookDeliveryStatus.PENDING, 2)
        deliver(other, minutesAgo(1), WebhookDeliveryStatus.FAILED, 4)

        assertEquals(
            listOf(retrying.id, fresh.id, failed.id, delivered.id),
            deliveries.findForEndpoint(ws, ep, failedOnly = false).map { it.id },
        )
        assertEquals(
            listOf(retrying.id, failed.id),
            deliveries.findForEndpoint(ws, ep, failedOnly = true).map { it.id },
        )
        assertEquals(
            listOf(retrying.id),
            deliveries.findForEndpoint(ws, ep, failedOnly = false, limit = 1).map { it.id },
        )
        assertEquals(4, deliveries.countForEndpoint(ws, ep, failedOnly = false))
        assertEquals(2, deliveries.countForEndpoint(ws, ep, failedOnly = true))
    }

    @Test
    fun `findForEndpoint and countForEndpoint of another workspace's endpoint are empty`() {
        val ep = endpoint(newTenant("detail-mine-${unique()}"))
        deliver(ep, minutesAgo(1), WebhookDeliveryStatus.FAILED, 4)
        val other = newTenant("detail-theirs-${unique()}")

        assertTrue(deliveries.findForEndpoint(other, ep, failedOnly = false).isEmpty())
        assertEquals(0, deliveries.countForEndpoint(other, ep, failedOnly = false))
    }

    @Test
    fun `findById with another workspace returns null`() {
        val ws = newTenant("byid-${unique()}")
        val d = deliver(endpoint(ws), minutesAgo(1))
        val other = newTenant("byid-other-${unique()}")

        assertEquals(d.id, deliveries.findById(d.id!!, ws)?.id)
        assertNull(deliveries.findById(d.id!!, other))
    }

    @Test
    fun `purgeOlderThan deletes only older rows and returns the count`() {
        val ep = endpoint(newTenant("purge-${unique()}"))
        val cutoff = now.minus(400, ChronoUnit.DAYS)
        val old1 = deliver(ep, cutoff.minus(2, ChronoUnit.DAYS))
        val old2 = deliver(ep, cutoff.minusSeconds(1))
        val kept = deliver(ep, cutoff.plusSeconds(1))

        val purged = deliveries.purgeOlderThan(cutoff)

        assertEquals(2, purged)
        assertNull(deliveries.findById(old1.id!!))
        assertNull(deliveries.findById(old2.id!!))
        assertEquals(kept.id, deliveries.findById(kept.id!!)?.id)
    }

    @Test
    fun `recentForEndpoints skips test ping`() {
        val ws = newTenant("recent-ping-${unique()}")
        val ep = endpoint(ws)
        val real = deliver(ep, minutesAgo(2))
        deliver(ep, minutesAgo(1), eventType = WebhookEventType.TEST_PING)

        assertEquals(listOf(real.id), deliveries.recentForEndpoints(ws, listOf(ep)).getValue(ep).map { it.id })
        assertEquals(2, deliveries.findForEndpoint(ws, ep, failedOnly = false).size)
    }

    @Test
    fun `recordOutcome round-trips duration, snippet, error and next attempt`() {
        val ws = newTenant("update-${unique()}")
        val d = deliver(endpoint(ws), minutesAgo(3), WebhookDeliveryStatus.PENDING, 0)
        assertTrue(deliveries.claimAttempt(d.id!!, expectedAttempts = 0, now = minutesAgo(1), leaseUntil = lease))
        val attempted =
            d.copy(
                attempts = 1,
                lastAttemptAt = minutesAgo(1),
                responseStatus = null,
                durationMs = 10_001,
                responseSnippet = "upstream \"timeout\"\n",
                error = WebhookSendError.TIMEOUT,
                nextAttemptAt = now.plusSeconds(30),
            )

        assertTrue(deliveries.recordOutcome(attempted))

        assertEquals(attempted, deliveries.findById(d.id!!, ws))
        val answered = attempted.copy(responseStatus = 503, error = null, nextAttemptAt = null, durationMs = 12)
        assertTrue(deliveries.recordOutcome(answered))
        assertEquals(answered, deliveries.findById(d.id!!))
    }

    @Test
    fun `rotateSecret moves the current secret to previous and sets its expiry`() {
        val ws = newTenant("rotate-${unique()}")
        val ep = endpoint(ws, secret = "first")
        val expires = now.plus(24, ChronoUnit.HOURS)

        assertTrue(endpoints.rotateSecret(ep, ws, "second", expires))
        val rotated = endpoints.findById(ep, ws)!!
        assertEquals("second", rotated.secret)
        assertEquals("first", rotated.previousSecret)
        assertEquals(expires, rotated.previousSecretExpiresAt)

        assertTrue(endpoints.rotateSecret(ep, ws, "third", expires.plusSeconds(60)))
        val again = endpoints.findById(ep, ws)!!
        assertEquals("third", again.secret)
        assertEquals("second", again.previousSecret)
        assertEquals(expires.plusSeconds(60), again.previousSecretExpiresAt)
    }

    @Test
    fun `clearExpiredPreviousSecrets drops only previous secrets whose overlap has ended`() {
        val ws = newTenant("expire-${unique()}")
        // Far in the past, so no other row's overlap ends before it.
        val at = now.minus(400, ChronoUnit.DAYS)
        val ended = endpoint(ws, secret = "a")
        val endsNow = endpoint(ws, secret = "b")
        val running = endpoint(ws, secret = "c")
        endpoints.rotateSecret(ended, ws, "a2", at.minusSeconds(1))
        endpoints.rotateSecret(endsNow, ws, "b2", at)
        endpoints.rotateSecret(running, ws, "c2", at.plusSeconds(1))

        assertEquals(2, endpoints.clearExpiredPreviousSecrets(at))

        for (id in listOf(ended, endsNow)) {
            val cleared = endpoints.findById(id, ws)!!
            assertNull(cleared.previousSecret)
            assertNull(cleared.previousSecretExpiresAt)
        }
        assertEquals("a2", endpoints.findById(ended, ws)!!.secret)
        val kept = endpoints.findById(running, ws)!!
        assertEquals("c", kept.previousSecret)
        assertEquals(at.plusSeconds(1), kept.previousSecretExpiresAt)
        assertEquals(0, endpoints.clearExpiredPreviousSecrets(at))
    }

    @Test
    fun `rotateSecret of another workspace's endpoint returns false`() {
        val ws = newTenant("rotate-mine-${unique()}")
        val ep = endpoint(ws, secret = "first")
        val other = newTenant("rotate-theirs-${unique()}")

        assertFalse(endpoints.rotateSecret(ep, other, "stolen", now.plusSeconds(60)))
        val unchanged = endpoints.findById(ep, ws)!!
        assertEquals("first", unchanged.secret)
        assertNull(unchanged.previousSecret)
        assertNull(unchanged.previousSecretExpiresAt)
    }

    @Test
    fun `update leaves the secrets alone`() {
        val ws = newTenant("update-ep-${unique()}")
        val ep = endpoint(ws, secret = "first")
        endpoints.rotateSecret(ep, ws, "second", now.plusSeconds(60))
        val stored = endpoints.findById(ep, ws)!!

        endpoints.update(
            stored.copy(
                url = "https://hooks.example.com/moved",
                description = "moved",
                secret = "ignored",
                previousSecret = null,
                previousSecretExpiresAt = null,
            ),
        )

        val updated = endpoints.findById(ep, ws)!!
        assertEquals("https://hooks.example.com/moved", updated.url)
        assertEquals("moved", updated.description)
        assertEquals("second", updated.secret)
        assertEquals("first", updated.previousSecret)
        assertEquals(now.plusSeconds(60), updated.previousSecretExpiresAt)
    }

    @Test
    fun `update does not change enabled`() {
        val ws = newTenant("update-enabled-${unique()}")
        val ep = endpoint(ws)
        val read = endpoints.findById(ep, ws)!!
        endpoints.setEnabled(ep, ws, false)

        endpoints.update(read.copy(description = "edited"))

        val updated = endpoints.findById(ep, ws)!!
        assertEquals("edited", updated.description)
        assertFalse(updated.enabled)

        endpoints.setEnabled(ep, ws, true)
        endpoints.update(updated.copy(description = "again"))
        assertTrue(endpoints.findById(ep, ws)!!.enabled)
    }

    @Test
    fun `latestDelivered ignores test pings and other workspaces`() {
        val ws = newTenant("latest-${unique()}")
        val other = newTenant("latest-other-${unique()}")
        val ep = endpoint(ws)
        val theirs = endpoint(other)
        assertNull(deliveries.latestDelivered(ep, ws))

        deliver(ep, minutesAgo(30))
        deliver(ep, minutesAgo(20), WebhookDeliveryStatus.FAILED)
        deliver(ep, minutesAgo(1), eventType = WebhookEventType.TEST_PING)
        deliver(theirs, minutesAgo(2))

        assertEquals(minutesAgo(30), deliveries.latestDelivered(ep, ws))
        assertNull(deliveries.latestDelivered(ep, other))
        assertNull(deliveries.latestDelivered(theirs, ws))
    }

    private fun endpoint(
        ws: TenantId,
        secret: String = "s",
    ): Int =
        endpoints
            .save(
                WebhookEndpoint(
                    tenantId = ws,
                    url = "https://hooks.example.com/${unique()}",
                    secret = secret,
                    events = setOf(WebhookEventType.USER_CREATED),
                    createdAt = now,
                ),
            ).id!!

    @Suppress("LongParameterList")
    private fun deliver(
        endpointId: Int,
        at: Instant,
        status: WebhookDeliveryStatus = WebhookDeliveryStatus.DELIVERED,
        attempts: Int = 1,
        next: Instant? = null,
        eventType: WebhookEventType = WebhookEventType.USER_CREATED,
    ): WebhookDelivery =
        deliveries.save(
            WebhookDelivery(
                endpointId = endpointId,
                eventType = eventType,
                payload = "{}",
                status = status,
                attempts = attempts,
                nextAttemptAt = next,
                createdAt = at,
            ),
        )

    private fun minutesAgo(n: Long): Instant = now.minus(n, ChronoUnit.MINUTES)

    private fun unique() = UUID.randomUUID().toString().take(8)
}
