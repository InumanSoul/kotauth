package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.WebhookSendError
import com.kauth.domain.service.WebhookHealth
import com.kauth.domain.service.WebhookService
import io.ktor.http.HttpStatusCode
import java.time.Duration
import java.time.Instant

/** What a delivery's Result column says, and its badge. */
enum class DeliveryResult(
    val label: String,
    val badge: String,
) {
    DELIVERED(EnglishStrings.WEBHOOK_RESULT_DELIVERED, "badge--active"),
    RETRYING(EnglishStrings.WEBHOOK_RESULT_RETRYING, "badge--warn"),
    QUEUED(EnglishStrings.WEBHOOK_RESULT_QUEUED, "badge--muted"),
    FAILED(EnglishStrings.WEBHOOK_RESULT_FAILED, "badge--danger"),
}

/** The lines the endpoint detail page shows for a delivery, as plain text. */
object WebhookDeliveryText {
    private const val MAX = WebhookService.MAX_ATTEMPTS
    private val REASONS: Map<Int, String> = HttpStatusCode.allStatusCodes.associate { it.value to it.description }

    fun result(d: WebhookDelivery): DeliveryResult =
        when {
            d.status == WebhookDeliveryStatus.DELIVERED -> DeliveryResult.DELIVERED
            d.status == WebhookDeliveryStatus.FAILED -> DeliveryResult.FAILED
            d.attempts > 0 -> DeliveryResult.RETRYING
            else -> DeliveryResult.QUEUED
        }

    fun attempts(d: WebhookDelivery): String =
        if (d.attempts > MAX) {
            d.attempts.toString()
        } else {
            EnglishStrings.WEBHOOK_ATTEMPTS_OF.replace("{n}", d.attempts.toString()).replace("{max}", MAX.toString())
        }

    /** Failed or retrying, and not a test ping: what the service will take another attempt at. */
    fun canRetry(d: WebhookDelivery): Boolean =
        d.eventType.subscribable && result(d).let { it == DeliveryResult.FAILED || it == DeliveryResult.RETRYING }

    /** "{code} {reason} in {ms} ms." and a hint, or why there was no response. */
    fun response(d: WebhookDelivery): String {
        val code = d.responseStatus
        return when {
            d.attempts == 0 -> EnglishStrings.WEBHOOK_NOT_TRIED
            code != null -> listOfNotNull(statusLine(code, d.durationMs), hint(code)).joinToString(" ")
            d.error != null -> noResponse(d.error)
            else -> EnglishStrings.WEBHOOK_NO_DETAILS
        }
    }

    /** The first sentence of [response], for the Health card. */
    fun lastError(d: WebhookDelivery): String =
        response(d).let { line -> line.indexOf(". ").let { if (it < 0) line else line.substring(0, it + 1) } }

    fun nextAttempt(
        d: WebhookDelivery,
        now: Instant,
    ): String {
        val next = d.nextAttemptAt
        return when {
            d.status == WebhookDeliveryStatus.DELIVERED -> EnglishStrings.WEBHOOK_NEXT_NOT_NEEDED
            d.status == WebhookDeliveryStatus.FAILED && d.eventType == WebhookEventType.TEST_PING ->
                EnglishStrings.WEBHOOK_NEXT_TEST_ONCE
            d.status == WebhookDeliveryStatus.FAILED && d.error == WebhookSendError.ENDPOINT_DISABLED ->
                EnglishStrings.WEBHOOK_NEXT_DISABLED
            d.status == WebhookDeliveryStatus.FAILED -> EnglishStrings.WEBHOOK_NEXT_ALL_USED
            next == null && d.attempts == 0 -> EnglishStrings.WEBHOOK_NEXT_QUEUED
            next == null -> withAttempt(EnglishStrings.WEBHOOK_NEXT_SOON, d.attempts + 1)
            else -> inMinutes(Duration.between(now, next), d.attempts + 1)
        }
    }

    /** The banner over a FAILING endpoint; null when it is not failing. [recent] is newest first. */
    fun failingBanner(recent: List<WebhookDelivery>): String? {
        val window = recent.filter { it.eventType != WebhookEventType.TEST_PING }.take(WebhookHealth.RECENT)
        val failures = window.filter(WebhookHealth::notDelivered)
        if (failures.size < WebhookHealth.FAILING) return null
        val same = failures.map { it.responseStatus ?: it.error }.distinct().size == 1
        val template = if (same) EnglishStrings.WEBHOOK_FAILING_ALL else EnglishStrings.WEBHOOK_FAILING_MOST_RECENT
        val first =
            template
                .replace("{bad}", failures.size.toString())
                .replace("{total}", window.size.toString())
                .replace("{error}", failureLabel(failures.first()))
        return "$first ${EnglishStrings.WEBHOOK_FAILING_CHECK}"
    }

    private fun failureLabel(d: WebhookDelivery): String =
        d.responseStatus?.let(::statusText)
            ?: when (d.error) {
                WebhookSendError.TIMEOUT -> EnglishStrings.WEBHOOK_ERROR_TIMEOUT
                WebhookSendError.CONNECTION_FAILED -> EnglishStrings.WEBHOOK_ERROR_CONNECTION
                WebhookSendError.ADDRESS_REFUSED -> EnglishStrings.WEBHOOK_ERROR_ADDRESS
                WebhookSendError.TLS -> EnglishStrings.WEBHOOK_ERROR_TLS
                WebhookSendError.ENDPOINT_DISABLED -> EnglishStrings.WEBHOOK_ERROR_DISABLED
                WebhookSendError.OTHER, null -> EnglishStrings.WEBHOOK_ERROR_OTHER
            }

    private fun statusText(code: Int): String = REASONS[code]?.let { "$code $it" } ?: code.toString()

    private fun statusLine(
        code: Int,
        ms: Int?,
    ): String =
        if (ms == null) {
            EnglishStrings.WEBHOOK_RESPONSE_UNTIMED.replace("{status}", statusText(code))
        } else {
            EnglishStrings.WEBHOOK_RESPONSE_TIMED.replace("{status}", statusText(code)).replace("{ms}", ms.toString())
        }

    @Suppress("MagicNumber") // HTTP status classes
    private fun hint(code: Int): String? =
        when (code) {
            404 -> EnglishStrings.WEBHOOK_HINT_NOT_FOUND
            401, 403 -> EnglishStrings.WEBHOOK_HINT_REFUSED
            in 500..599 -> EnglishStrings.WEBHOOK_HINT_SERVER_ERROR
            in 400..499 -> EnglishStrings.WEBHOOK_HINT_REJECTED
            else -> null
        }

    private fun noResponse(error: WebhookSendError): String =
        when (error) {
            WebhookSendError.TIMEOUT -> EnglishStrings.WEBHOOK_NO_RESPONSE_TIMEOUT
            WebhookSendError.CONNECTION_FAILED -> EnglishStrings.WEBHOOK_NO_RESPONSE_CONNECTION
            WebhookSendError.ADDRESS_REFUSED -> EnglishStrings.WEBHOOK_NOT_SENT_ADDRESS
            WebhookSendError.TLS -> EnglishStrings.WEBHOOK_NO_RESPONSE_TLS
            WebhookSendError.OTHER -> EnglishStrings.WEBHOOK_NO_RESPONSE
            WebhookSendError.ENDPOINT_DISABLED -> EnglishStrings.WEBHOOK_NOT_SENT_DISABLED
        }

    // Whole minutes, rounded up, never below one.
    private fun inMinutes(
        wait: Duration,
        attempt: Int,
    ): String {
        val minutes = maxOf(1L, (wait.seconds + SECONDS_PER_MINUTE - 1).floorDiv(SECONDS_PER_MINUTE))
        val template =
            if (minutes == 1L) EnglishStrings.WEBHOOK_NEXT_IN_ONE_MINUTE else EnglishStrings.WEBHOOK_NEXT_IN_MINUTES
        return withAttempt(template.replace("{n}", minutes.toString()), attempt)
    }

    private fun withAttempt(
        template: String,
        attempt: Int,
    ): String = template.replace("{k}", attempt.toString()).replace("{max}", MAX.toString())

    private const val SECONDS_PER_MINUTE = 60L
}
