package com.kauth.adapter.web.admin

import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.WebhookSendError
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebhookDeliveryTextTest {
    private val now = Instant.parse("2026-12-08T12:00:00Z")

    private fun delivery(
        status: WebhookDeliveryStatus = WebhookDeliveryStatus.FAILED,
        attempts: Int = 1,
        http: Int? = null,
        ms: Int? = 212,
        error: WebhookSendError? = null,
        next: Instant? = null,
        event: WebhookEventType = WebhookEventType.USER_CREATED,
    ) = WebhookDelivery(
        id = 1,
        endpointId = 1,
        eventType = event,
        payload = "{}",
        status = status,
        attempts = attempts,
        lastAttemptAt = now.minusSeconds(60),
        responseStatus = http,
        durationMs = ms,
        error = error,
        nextAttemptAt = next,
        createdAt = now.minusSeconds(120),
    )

    private fun response(d: WebhookDelivery) = WebhookDeliveryText.response(d)

    @Test
    fun `a 2xx response has no hint`() {
        assertEquals(
            "200 OK in 180 ms.",
            response(delivery(status = WebhookDeliveryStatus.DELIVERED, http = 200, ms = 180)),
        )
    }

    @Test
    fun `a 404 says no route matched`() {
        assertEquals(
            "404 Not Found in 212 ms. The URL answered, but no route matched.",
            response(delivery(http = 404)),
        )
    }

    @Test
    fun `401 and 403 point at the secret`() {
        val hint = "The receiver refused the request. Check that it verifies with the current secret."
        assertEquals("401 Unauthorized in 212 ms. $hint", response(delivery(http = 401)))
        assertEquals("403 Forbidden in 212 ms. $hint", response(delivery(http = 403)))
    }

    @Test
    fun `5xx is the receiver's error and other 4xx a rejection`() {
        assertEquals(
            "503 Service Unavailable in 212 ms. The receiver had an error.",
            response(delivery(http = 503)),
        )
        assertEquals(
            "422 Unprocessable Entity in 212 ms. The receiver rejected the request.",
            response(delivery(http = 422)),
        )
    }

    @Test
    fun `an unknown status code shows the number alone`() {
        assertEquals("599 in 212 ms. The receiver had an error.", response(delivery(http = 599)))
    }

    @Test
    fun `no response is described by its error kind`() {
        val cases =
            mapOf(
                WebhookSendError.TIMEOUT to "No response: the request timed out.",
                WebhookSendError.CONNECTION_FAILED to "No response: the connection failed.",
                WebhookSendError.ADDRESS_REFUSED to "Not sent: the address is not allowed.",
                WebhookSendError.TLS to "No response: the TLS handshake failed.",
                WebhookSendError.OTHER to "No response.",
                WebhookSendError.ENDPOINT_DISABLED to "Not sent: the endpoint was disabled.",
            )
        cases.forEach { (error, text) -> assertEquals(text, response(delivery(error = error)), error.name) }
    }

    @Test
    fun `a delivery from before V88 renders without timing or body`() {
        val old = delivery(ms = null, http = null, error = null)
        assertEquals("No details recorded.", response(old))

        val oldWithStatus = delivery(ms = null, http = 404)
        val line = response(oldWithStatus)
        assertEquals("404 Not Found. The URL answered, but no route matched.", line)
        assertFalse(line.contains("null") || line.contains("0 ms"), line)
    }

    @Test
    fun `a delivery with no attempt yet was not tried`() {
        assertEquals(
            "Not tried yet.",
            response(delivery(status = WebhookDeliveryStatus.PENDING, attempts = 0, ms = null)),
        )
    }

    @Test
    fun `attempts read n of 3, and just n above 3`() {
        assertEquals("0 of 3", WebhookDeliveryText.attempts(delivery(attempts = 0)))
        assertEquals("2 of 3", WebhookDeliveryText.attempts(delivery(attempts = 2)))
        assertEquals("3 of 3", WebhookDeliveryText.attempts(delivery(attempts = 3)))
        assertEquals("4", WebhookDeliveryText.attempts(delivery(attempts = 4)))
    }

    @Test
    fun `a retrying delivery says when, rounded up and at least 1 minute`() {
        val retrying = { secondsAway: Long ->
            WebhookDeliveryText.nextAttempt(
                delivery(
                    status = WebhookDeliveryStatus.PENDING,
                    attempts = 2,
                    http = 500,
                    next = now.plusSeconds(secondsAway),
                ),
                now,
            )
        }
        assertEquals("In about 4 minutes (attempt 3 of 3)", retrying(181))
        assertEquals("In about 3 minutes (attempt 3 of 3)", retrying(180))
        assertEquals("In about 1 minute (attempt 3 of 3)", retrying(5))
        assertEquals("In about 1 minute (attempt 3 of 3)", retrying(-30))
    }

    @Test
    fun `a pending row with attempts and no next time is retrying soon, not waiting for its first attempt`() {
        assertEquals(
            "Soon (attempt 2 of 3)",
            WebhookDeliveryText.nextAttempt(delivery(status = WebhookDeliveryStatus.PENDING, attempts = 1), now),
        )
        assertEquals(
            "Waiting for the first attempt",
            WebhookDeliveryText.nextAttempt(
                delivery(status = WebhookDeliveryStatus.PENDING, attempts = 0, ms = null),
                now,
            ),
        )
    }

    @Test
    fun `next attempt for failed, test, disabled and delivered rows`() {
        assertEquals("None. All attempts were used.", WebhookDeliveryText.nextAttempt(delivery(attempts = 3), now))
        assertEquals(
            "None. Test events are sent once.",
            WebhookDeliveryText.nextAttempt(delivery(event = WebhookEventType.TEST_PING, http = 404), now),
        )
        assertEquals(
            "None. The endpoint was disabled.",
            WebhookDeliveryText.nextAttempt(delivery(error = WebhookSendError.ENDPOINT_DISABLED, ms = null), now),
        )
        assertEquals(
            "Not needed",
            WebhookDeliveryText.nextAttempt(delivery(status = WebhookDeliveryStatus.DELIVERED, http = 200), now),
        )
    }

    @Test
    fun `results map to Delivered, Retrying, Queued and Failed`() {
        assertEquals(
            DeliveryResult.DELIVERED,
            WebhookDeliveryText.result(delivery(status = WebhookDeliveryStatus.DELIVERED)),
        )
        assertEquals(
            DeliveryResult.RETRYING,
            WebhookDeliveryText.result(delivery(status = WebhookDeliveryStatus.PENDING)),
        )
        assertEquals(
            DeliveryResult.QUEUED,
            WebhookDeliveryText.result(delivery(status = WebhookDeliveryStatus.PENDING, attempts = 0)),
        )
        assertEquals(DeliveryResult.FAILED, WebhookDeliveryText.result(delivery()))
        assertEquals("Retrying", DeliveryResult.RETRYING.label)
    }

    @Test
    fun `retry is offered on failed and retrying rows, never on test pings or delivered ones`() {
        assertTrue(WebhookDeliveryText.canRetry(delivery()))
        assertTrue(WebhookDeliveryText.canRetry(delivery(status = WebhookDeliveryStatus.PENDING)))
        assertFalse(WebhookDeliveryText.canRetry(delivery(status = WebhookDeliveryStatus.PENDING, attempts = 0)))
        assertFalse(WebhookDeliveryText.canRetry(delivery(status = WebhookDeliveryStatus.DELIVERED)))
        assertFalse(WebhookDeliveryText.canRetry(delivery(event = WebhookEventType.TEST_PING)))
    }

    @Test
    fun `last error is the first sentence of the response line`() {
        assertEquals("404 Not Found in 212 ms.", WebhookDeliveryText.lastError(delivery(http = 404)))
        assertEquals(
            "No response: the request timed out.",
            WebhookDeliveryText.lastError(delivery(error = WebhookSendError.TIMEOUT)),
        )
    }

    @Test
    fun `the failing banner says all with when every failure matches`() {
        val recent = List(4) { delivery(http = 404) } + List(2) { delivery(status = WebhookDeliveryStatus.DELIVERED) }
        assertEquals(
            "This endpoint failed 4 of its last 6 deliveries, all with 404 Not Found. Check that the URL is still right.",
            WebhookDeliveryText.failingBanner(recent),
        )
    }

    @Test
    fun `the failing banner leaves out deliveries dropped while the endpoint was disabled`() {
        val dropped = List(3) { delivery(error = WebhookSendError.ENDPOINT_DISABLED, ms = null) }
        assertNull(WebhookDeliveryText.failingBanner(dropped))

        val recent = dropped + List(3) { delivery(http = 500) }
        assertEquals(
            "This endpoint failed 3 of its last 6 deliveries, all with 500 Internal Server Error. " +
                "Check that the URL is still right.",
            WebhookDeliveryText.failingBanner(recent),
        )
    }

    @Test
    fun `the failing banner names the newest failure when they differ`() {
        val recent =
            listOf(
                delivery(error = WebhookSendError.TIMEOUT),
                delivery(http = 500),
                delivery(http = 500),
            )
        assertEquals(
            "This endpoint failed 3 of its last 3 deliveries, most recently with a timeout. " +
                "Check that the URL is still right.",
            WebhookDeliveryText.failingBanner(recent),
        )
    }

    @Test
    fun `no banner unless failing, and test pings never count`() {
        assertNull(WebhookDeliveryText.failingBanner(List(2) { delivery(http = 404) }))
        assertNull(
            WebhookDeliveryText.failingBanner(List(3) { delivery(http = 404, event = WebhookEventType.TEST_PING) }),
        )
    }
}
