package com.kauth.domain.service

import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.WebhookSendError
import java.time.Instant

enum class WebhookHealthState { NO_DELIVERIES, HEALTHY, SOME_FAILURES, FAILING }

/** What the newest deliveries say about an endpoint; [lastSuccessAt] and [lastError] come from the same window. */
data class WebhookHealthSummary(
    val state: WebhookHealthState,
    val delivered: Int,
    val notDelivered: Int,
    val total: Int,
    val lastSuccessAt: Instant?,
    val lastError: WebhookDelivery?,
)

/** The one rule for whether a webhook endpoint is healthy, shared by the Overview and the endpoint pages. */
object WebhookHealth {
    const val RECENT = 6
    const val FAILING = 3

    /** [recent] is newest first. Test pings never count, and drops to a disabled endpoint are not failures. */
    fun summarize(recent: List<WebhookDelivery>): WebhookHealthSummary {
        val window = recent.filter { it.eventType != WebhookEventType.TEST_PING }.take(RECENT)
        val bad = window.count(::notDelivered)
        val ok = window.filter { it.status == WebhookDeliveryStatus.DELIVERED }
        val state =
            when {
                window.isEmpty() -> WebhookHealthState.NO_DELIVERIES
                bad >= FAILING -> WebhookHealthState.FAILING
                bad > 0 -> WebhookHealthState.SOME_FAILURES
                else -> WebhookHealthState.HEALTHY
            }
        return WebhookHealthSummary(
            state = state,
            delivered = ok.size,
            notDelivered = bad,
            total = window.size,
            lastSuccessAt = ok.firstOrNull()?.let { it.lastAttemptAt ?: it.createdAt },
            lastError = window.firstOrNull(::notDelivered),
        )
    }

    // A fresh PENDING delivery has not been tried yet, and one dropped while the endpoint was disabled was never
    // sent, so neither says anything about the receiver.
    fun notDelivered(d: WebhookDelivery): Boolean =
        d.error != WebhookSendError.ENDPOINT_DISABLED &&
            (d.status == WebhookDeliveryStatus.FAILED || (d.status == WebhookDeliveryStatus.PENDING && d.attempts > 0))
}
