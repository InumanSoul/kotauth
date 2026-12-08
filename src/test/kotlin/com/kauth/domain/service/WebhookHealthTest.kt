package com.kauth.domain.service

import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookDeliveryStatus.DELIVERED
import com.kauth.domain.model.WebhookDeliveryStatus.FAILED
import com.kauth.domain.model.WebhookDeliveryStatus.PENDING
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.WebhookSendError
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class WebhookHealthTest {
    private val now = Instant.parse("2026-12-08T12:00:00Z")

    @Test
    fun `3 of 6 not delivered is failing and 1 is some failures`() {
        val failing = WebhookHealth.summarize(list(FAILED, FAILED, PENDING1, DELIVERED, DELIVERED, DELIVERED))
        assertEquals(WebhookHealthState.FAILING, failing.state)
        assertEquals(3, failing.notDelivered)
        assertEquals(3, failing.delivered)
        assertEquals(6, failing.total)

        val some = WebhookHealth.summarize(list(DELIVERED, FAILED, DELIVERED, DELIVERED, DELIVERED, DELIVERED))
        assertEquals(WebhookHealthState.SOME_FAILURES, some.state)
        assertEquals(1, some.notDelivered)
    }

    @Test
    fun `all delivered is healthy`() {
        assertEquals(WebhookHealthState.HEALTHY, WebhookHealth.summarize(list(DELIVERED, DELIVERED)).state)
    }

    @Test
    fun `no deliveries is NO_DELIVERIES`() {
        val s = WebhookHealth.summarize(emptyList())
        assertEquals(WebhookHealthState.NO_DELIVERIES, s.state)
        assertEquals(0, s.total)
        assertNull(s.lastSuccessAt)
        assertNull(s.lastError)
    }

    @Test
    fun `test ping deliveries are ignored`() {
        val pings = (1..5).map { d(FAILED, 1, it.toLong(), WebhookEventType.TEST_PING) }
        assertEquals(WebhookHealthState.NO_DELIVERIES, WebhookHealth.summarize(pings).state)

        val mixed = WebhookHealth.summarize(pings + list(DELIVERED))
        assertEquals(WebhookHealthState.HEALTHY, mixed.state)
        assertEquals(1, mixed.total)
        assertNull(mixed.lastError)
    }

    @Test
    fun `test pings are dropped before the window is cut`() {
        val pings = (0L..5L).map { d(FAILED, 1, it, WebhookEventType.TEST_PING) }
        val real = (6L..11L).map { d(FAILED, 1, it) }

        val s = WebhookHealth.summarize(pings + real)

        assertEquals(6, s.total)
        assertEquals(6, s.notDelivered)
        assertEquals(real.first(), s.lastError)
    }

    @Test
    fun `a delivery dropped because the endpoint was disabled is not a failure`() {
        val dropped = (0L..2L).map { d(FAILED, 1, it).copy(error = WebhookSendError.ENDPOINT_DISABLED) }
        val s = WebhookHealth.summarize(dropped + list(DELIVERED))

        assertEquals(0, s.notDelivered)
        assertEquals(4, s.total)
        assertEquals(WebhookHealthState.HEALTHY, s.state)
        assertNull(s.lastError)
        assertFalse(WebhookHealth.notDelivered(dropped.first()))
    }

    @Test
    fun `a fresh pending delivery counts as neither`() {
        val s = WebhookHealth.summarize(list(PENDING0))
        assertEquals(0, s.delivered)
        assertEquals(0, s.notDelivered)
        assertEquals(1, s.total)
        assertEquals(WebhookHealthState.HEALTHY, s.state)
    }

    @Test
    fun `only the newest RECENT deliveries count`() {
        val s = WebhookHealth.summarize(list(DELIVERED, DELIVERED, DELIVERED, DELIVERED, DELIVERED, DELIVERED, FAILED))
        assertEquals(6, s.total)
        assertEquals(WebhookHealthState.HEALTHY, s.state)
    }

    @Test
    fun `last success and last error are the newest of each`() {
        val list = list(FAILED, DELIVERED, FAILED, DELIVERED)
        val s = WebhookHealth.summarize(list)
        assertEquals(list[0], s.lastError)
        assertEquals(list[1].lastAttemptAt, s.lastSuccessAt)
    }

    @Test
    fun `last success falls back to created at`() {
        val delivered = d(DELIVERED, 1, 5).copy(lastAttemptAt = null)
        assertEquals(delivered.createdAt, WebhookHealth.summarize(listOf(delivered)).lastSuccessAt)
    }

    private fun list(vararg kinds: Any): List<WebhookDelivery> =
        kinds.mapIndexed { i, k ->
            when (k) {
                PENDING0 -> d(PENDING, 0, i.toLong())
                PENDING1 -> d(PENDING, 1, i.toLong())
                else -> d(k as WebhookDeliveryStatus, 1, i.toLong())
            }
        }

    private fun d(
        status: WebhookDeliveryStatus,
        attempts: Int,
        minutesAgo: Long,
        type: WebhookEventType = WebhookEventType.USER_CREATED,
    ): WebhookDelivery {
        val at = now.minusSeconds(minutesAgo * 60)
        return WebhookDelivery(
            id = minutesAgo.toInt(),
            endpointId = 1,
            eventType = type,
            payload = "{}",
            status = status,
            attempts = attempts,
            lastAttemptAt = at,
            createdAt = at,
        )
    }

    private companion object {
        const val PENDING0 = "pending-fresh"
        const val PENDING1 = "pending-retrying"
    }
}
