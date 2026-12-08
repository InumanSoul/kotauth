package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.port.WebhookDeliveryRepository
import com.kauth.domain.port.WebhookEndpointRepository
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [WebhookDeliveryRepository.recentForEndpoints], run against the fake and against Postgres. */
abstract class RecentWebhookDeliveriesContract {
    protected abstract val endpoints: WebhookEndpointRepository
    protected abstract val deliveries: WebhookDeliveryRepository

    /** A new, empty workspace in this implementation's world. */
    protected abstract fun newTenant(slug: String): TenantId

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)

    @Test
    fun `each endpoint gets its newest deliveries, newest first, up to perEndpoint`() {
        val ws = newTenant("recent-${unique()}")
        val busy = endpoint(ws)
        val quiet = endpoint(ws)
        val busyIds = (1..8).map { deliver(busy, minutesAgo(it.toLong())).id }
        val quietIds = (1..2).map { deliver(quiet, minutesAgo(it.toLong())).id }

        val recent = deliveries.recentForEndpoints(ws, listOf(busy, quiet), perEndpoint = 6)

        assertEquals(setOf(busy, quiet), recent.keys)
        assertEquals(busyIds.take(6), recent.getValue(busy).map { it.id })
        assertEquals(quietIds, recent.getValue(quiet).map { it.id })
    }

    @Test
    fun `deliveries at the same instant put the later recorded first`() {
        val ws = newTenant("recent-tie-${unique()}")
        val ep = endpoint(ws)
        val first = deliver(ep, minutesAgo(1))
        val second = deliver(ep, minutesAgo(1))
        deliver(ep, minutesAgo(2))

        val recent = deliveries.recentForEndpoints(ws, listOf(ep), perEndpoint = 2)

        assertEquals(listOf(second.id, first.id), recent.getValue(ep).map { it.id })
    }

    @Test
    fun `the delivery keeps its status and attempts`() {
        val ws = newTenant("recent-fields-${unique()}")
        val ep = endpoint(ws)
        deliver(ep, minutesAgo(1), WebhookDeliveryStatus.FAILED, attempts = 3)

        val only = deliveries.recentForEndpoints(ws, listOf(ep)).getValue(ep).single()

        assertEquals(WebhookDeliveryStatus.FAILED, only.status)
        assertEquals(3, only.attempts)
        assertEquals(ep, only.endpointId)
        assertEquals(minutesAgo(1), only.createdAt)
    }

    @Test
    fun `another workspace's endpoint returns nothing even when its id is passed in`() {
        val ws = newTenant("recent-mine-${unique()}")
        val mine = endpoint(ws)
        deliver(mine, minutesAgo(1))
        val other = newTenant("recent-theirs-${unique()}")
        val theirs = endpoint(other)
        deliver(theirs, minutesAgo(1))

        val recent = deliveries.recentForEndpoints(ws, listOf(mine, theirs))

        assertEquals(setOf(mine), recent.keys)
        assertEquals(setOf(theirs), deliveries.recentForEndpoints(other, listOf(mine, theirs)).keys)
    }

    @Test
    fun `an endpoint with no deliveries, or no endpoints at all, has no entry`() {
        val ws = newTenant("recent-empty-${unique()}")
        val silent = endpoint(ws)

        assertTrue(deliveries.recentForEndpoints(ws, listOf(silent)).isEmpty())
        assertTrue(deliveries.recentForEndpoints(ws, emptyList()).isEmpty())
    }

    @Test
    fun `asking for no deliveries per endpoint returns none`() {
        val ws = newTenant("recent-zero-${unique()}")
        val ep = endpoint(ws)
        deliver(ep, minutesAgo(1))

        assertTrue(deliveries.recentForEndpoints(ws, listOf(ep), perEndpoint = 0).isEmpty())
        assertTrue(deliveries.recentForEndpoints(ws, listOf(ep), perEndpoint = -1).isEmpty())
    }

    private fun endpoint(ws: TenantId): Int =
        endpoints
            .save(
                WebhookEndpoint(
                    tenantId = ws,
                    url = "https://hooks.example.com/${unique()}",
                    secret = "s",
                    events = setOf(WebhookEventType.USER_CREATED),
                    createdAt = now,
                ),
            ).id!!

    private fun deliver(
        endpointId: Int,
        at: Instant,
        status: WebhookDeliveryStatus = WebhookDeliveryStatus.DELIVERED,
        attempts: Int = 1,
    ): WebhookDelivery =
        deliveries.save(
            WebhookDelivery(
                endpointId = endpointId,
                eventType = WebhookEventType.USER_CREATED,
                payload = "{}",
                status = status,
                attempts = attempts,
                createdAt = at,
            ),
        )

    private fun minutesAgo(n: Long): Instant = now.minus(n, ChronoUnit.MINUTES)

    private fun unique() = UUID.randomUUID().toString().take(8)
}
