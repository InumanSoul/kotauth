package com.kauth.domain.service

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.WebhookSendError
import com.kauth.domain.model.webhookOrigin
import com.kauth.domain.port.WebhookDeliveryRepository
import com.kauth.domain.port.WebhookEndpointRepository
import com.kauth.domain.port.WebhookRequest
import com.kauth.domain.port.WebhookSendResult
import com.kauth.domain.port.WebhookSenderPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Webhook delivery service.
 *
 * Responsibilities:
 *   1. Fan out an event to all enabled, subscribed endpoints for a tenant.
 *   2. Sign each payload with HMAC-SHA256 (`X-KotAuth-Signature: sha256=<hex>`), adding the previous secret's
 *      signature while a rotation overlap lasts.
 *   3. Attempt delivery asynchronously using a background coroutine scope.
 *   4. Retry on failure: immediate → 5 min → 30 min (3 attempts max); an operator can add attempts by hand.
 *
 * Every attempt first claims the delivery (attempts must still be what the caller read), so the in-process
 * follow-up, the due sweep and a manual retry can race and only one of them sends.
 *
 * Thread safety: [dispatch] is safe to call from any thread. The coroutine
 * scope is daemon-like — it does not prevent JVM shutdown.
 *
 * Failure policy: a failed delivery after all retries is marked FAILED and
 * left in the database for operator inspection. It does not affect the auth
 * flow in any way.
 */
class WebhookService(
    private val endpointRepository: WebhookEndpointRepository,
    private val deliveryRepository: WebhookDeliveryRepository,
    private val sender: WebhookSenderPort,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Instant = Instant::now,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        const val MAX_ATTEMPTS = 3

        /** Deliveries older than this are deleted by the hourly cleanup. */
        val RETENTION: Duration = Duration.ofDays(30)

        /** How long a replaced secret keeps signing deliveries after a regenerate. */
        val SECRET_OVERLAP: Duration = Duration.ofHours(24)

        // Wait before attempt n+1, indexed by the attempts already made: immediate, 5 min, 30 min.
        private val RETRY_DELAYS: List<Duration> = listOf(Duration.ZERO, Duration.ofMinutes(5), Duration.ofMinutes(30))

        // How long a claimed attempt keeps its delivery out of the sweep; outlives the sender's timeouts.
        private val CLAIM_LEASE: Duration = Duration.ofMinutes(5)

        private val ENDPOINT_UNAVAILABLE =
            WebhookSendResult(null, false, durationMs = 0, error = WebhookSendError.ENDPOINT_DISABLED)

        private val TEST_UNFINISHED = WebhookSendResult(null, false, durationMs = 0, error = WebhookSendError.OTHER)
    }

    // ==========================================================================
    // Public API
    // ==========================================================================

    /**
     * Fan out [eventType] to all enabled, subscribed endpoints for [tenantId].
     *
     * Builds the payload JSON, persists a [WebhookDelivery] record per endpoint,
     * then fires each delivery asynchronously. Returns immediately — callers are
     * never blocked by webhook delivery. A non-subscribable event (the test ping) is never fanned out.
     *
     * @param tenantId    The tenant whose endpoints should receive this event.
     * @param eventType   One of the [WebhookEvent] constants (e.g. "user.created").
     * @param payloadData Key-value pairs to include in the `data` object of the payload.
     */
    fun dispatch(
        tenantId: TenantId,
        eventType: WebhookEventType,
        payloadData: Map<String, Any?> = emptyMap(),
    ) {
        if (!eventType.subscribable) return
        val endpoints =
            try {
                endpointRepository.findEnabledByTenantAndEvent(tenantId, eventType.value)
            } catch (e: Exception) {
                log.error(
                    "Webhook dispatch: failed to query endpoints for tenant=${tenantId.value} event=$eventType",
                    e,
                )
                return
            }

        if (endpoints.isEmpty()) return

        val payload = buildPayload(eventType.value, payloadData)

        endpoints.forEach { endpoint ->
            val delivery =
                try {
                    deliveryRepository.save(
                        WebhookDelivery(
                            endpointId = endpoint.id!!,
                            eventType = eventType,
                            payload = payload,
                        ),
                    )
                } catch (e: Exception) {
                    log.error("Webhook dispatch: failed to persist delivery record for endpoint=${endpoint.id}", e)
                    return@forEach
                }

            scope.launch {
                attemptAutomatically(delivery)
            }
        }
    }

    /**
     * Makes one more attempt at a failed or retrying delivery now, and waits for its outcome. The attempt count
     * is never reset, so a delivery can pass [MAX_ATTEMPTS]; a failure below it schedules the normal next delay.
     * A delivered delivery and a test ping are [WebhookActionResult.NotRetryable]; an attempt that lost the claim to
     * another one is [WebhookActionResult.InFlight].
     */
    suspend fun retryNow(
        tenantId: TenantId,
        endpointId: Int,
        deliveryId: Int,
    ): WebhookActionResult {
        val endpoint = endpointRepository.findById(endpointId, tenantId) ?: return WebhookActionResult.NotFound
        val delivery =
            deliveryRepository.findById(deliveryId, tenantId)?.takeIf { it.endpointId == endpointId }
                ?: return WebhookActionResult.NotFound
        if (delivery.status == WebhookDeliveryStatus.DELIVERED || !delivery.eventType.subscribable) {
            return WebhookActionResult.NotRetryable
        }
        return attemptByHand(delivery, endpoint)
    }

    /**
     * Sends one `test.ping` to the endpoint, even when it is disabled, and waits for its outcome. It is recorded
     * with the endpoint's deliveries but never retried.
     */
    suspend fun sendTest(
        tenantId: TenantId,
        endpointId: Int,
    ): WebhookActionResult {
        val endpoint = endpointRepository.findById(endpointId, tenantId) ?: return WebhookActionResult.NotFound
        val delivery =
            deliveryRepository.save(
                WebhookDelivery(
                    endpointId = endpointId,
                    eventType = WebhookEventType.TEST_PING,
                    payload = buildPayload(WebhookEventType.TEST_PING.value, mapOf("endpointId" to endpointId)),
                ),
            )
        return attemptByHand(delivery, endpoint)
    }

    private suspend fun attemptByHand(
        delivery: WebhookDelivery,
        endpoint: WebhookEndpoint,
    ): WebhookActionResult =
        attemptDelivery(delivery) { endpoint }?.let { WebhookActionResult.Done(it) }
            ?: WebhookActionResult.InFlight(latest(delivery))

    /** Deletes deliveries created more than [RETENTION] before [now]; returns how many went. */
    fun purgeOldDeliveries(now: Instant = clock()): Int = deliveryRepository.purgeOlderThan(now.minus(RETENTION))

    /** Forgets the previous secrets whose overlap ended at [now]; returns how many endpoints changed. */
    fun clearExpiredSecrets(now: Instant = clock()): Int = endpointRepository.clearExpiredPreviousSecrets(now)

    /** One endpoint's deliveries, newest first; [failedOnly] keeps the failed and retrying ones. */
    fun deliveriesFor(
        tenantId: TenantId,
        endpointId: Int,
        failedOnly: Boolean,
        limit: Int = 50,
    ): List<WebhookDelivery> = deliveryRepository.findForEndpoint(tenantId, endpointId, failedOnly, limit)

    fun countFor(
        tenantId: TenantId,
        endpointId: Int,
        failedOnly: Boolean,
    ): Int = deliveryRepository.countForEndpoint(tenantId, endpointId, failedOnly)

    /** The endpoint's newest deliveries that count toward its health (no test pings), newest first. */
    fun recentFor(
        tenantId: TenantId,
        endpointId: Int,
    ): List<WebhookDelivery> =
        deliveryRepository.recentForEndpoints(tenantId, listOf(endpointId), WebhookHealth.RECENT)[endpointId].orEmpty()

    /** When the endpoint last delivered an event, however long ago; null if it never has. */
    fun lastSuccessFor(
        tenantId: TenantId,
        endpointId: Int,
    ): Instant? = deliveryRepository.latestDelivered(endpointId, tenantId)

    /** Each endpoint's health from its newest deliveries, test pings left out, in one read. */
    fun healthFor(
        tenantId: TenantId,
        endpointIds: List<Int>,
    ): Map<Int, WebhookHealthState> {
        val recent = deliveryRepository.recentForEndpoints(tenantId, endpointIds, WebhookHealth.RECENT)
        return endpointIds.associateWith { WebhookHealth.summarize(recent[it].orEmpty()).state }
    }

    /**
     * Attempts the pending deliveries that are due at [now]: scheduled retries whose time has come, and ones
     * whose attempt never ran or whose claim lapsed (for example across a restart). A due test ping is one whose
     * single send never finished; it is marked failed without sending, since test events are sent once.
     */
    fun retrySweep(
        now: Instant = clock(),
        maxDeliveries: Int = 50,
    ) {
        val found = deliveryRepository.findDue(now, maxDeliveries)
        val (due, orphanedTests) = found.partition { it.eventType.subscribable }
        orphanedTests.forEach(::failUnsentTest)
        if (due.isEmpty()) return
        log.info("Webhook recovery sweep: found {} pending deliveries", due.size)
        for (delivery in due) {
            scope.launch {
                attemptAutomatically(delivery)
            }
        }
    }

    /**
     * The `X-KotAuth-Signature` value for [payload]: the current secret's signature, then the previous secret's
     * while [now] is before its expiry.
     */
    internal fun signatureHeader(
        endpoint: WebhookEndpoint,
        payload: String,
        now: Instant,
    ): String {
        val current = computeSignature(endpoint.secret, payload)
        val previous = endpoint.previousSecret
        val expiresAt = endpoint.previousSecretExpiresAt
        return if (previous != null && expiresAt != null && now.isBefore(expiresAt)) {
            "$current,${computeSignature(previous, payload)}"
        } else {
            current
        }
    }

    // ==========================================================================
    // Delivery machinery (internal)
    // ==========================================================================

    /**
     * A scheduled or swept attempt. It re-reads the endpoint after the claim, so a rotated secret is used and a
     * disabled or deleted endpoint gets nothing: the delivery fails with [WebhookSendError.ENDPOINT_DISABLED].
     */
    private suspend fun attemptAutomatically(delivery: WebhookDelivery): WebhookDelivery? =
        attemptDelivery(delivery) { endpointRepository.findById(delivery.endpointId)?.takeIf { it.enabled } }

    /**
     * Claims the next attempt of [delivery], resolves its endpoint, sends it and records the outcome. Returns the
     * updated delivery; the stored one when a later claim superseded this attempt before its outcome was written;
     * or null when another worker had already taken this attempt. A null endpoint counts as a
     * refused attempt: nothing is sent and the delivery fails.
     */
    private suspend fun attemptDelivery(
        delivery: WebhookDelivery,
        resolveEndpoint: () -> WebhookEndpoint?,
    ): WebhookDelivery? {
        val id = delivery.id ?: return null
        val attemptedAt = clock()
        if (!deliveryRepository.claimAttempt(id, delivery.attempts, attemptedAt, attemptedAt.plus(CLAIM_LEASE))) {
            log.debug("Webhook attempt skipped: delivery={} was already claimed", id)
            return null
        }

        val endpoint = resolveEndpoint()
        if (endpoint == null) {
            val refused = delivery.withOutcome(ENDPOINT_UNAVAILABLE, attemptedAt).copy(durationMs = null)
            if (!record(refused)) return latest(delivery)
            log.info(
                "Webhook attempt not sent: delivery={} endpoint={} is disabled or deleted",
                id,
                delivery.endpointId,
            )
            return refused
        }

        val result = sendRequest(endpoint, delivery, attemptedAt)
        val updated = delivery.withOutcome(result, attemptedAt)
        if (!record(updated)) return latest(delivery)

        when {
            updated.status == WebhookDeliveryStatus.DELIVERED ->
                log.debug(
                    "Webhook delivered: endpoint=${endpoint.id} " +
                        "origin=${webhookOrigin(endpoint.url)} event=${delivery.eventType} status=${result.httpStatus}",
                )
            updated.nextAttemptAt == null ->
                log.warn(
                    "Webhook delivery FAILED permanently: endpoint=${endpoint.id} " +
                        "origin=${webhookOrigin(endpoint.url)} event=${delivery.eventType} " +
                        "attempts=${updated.attempts}",
                )
            else -> scheduleFollowUp(updated, updated.nextAttemptAt)
        }
        return updated
    }

    /** Claims a test ping left pending and records it failed with nothing sent. */
    private fun failUnsentTest(delivery: WebhookDelivery) {
        val id = delivery.id ?: return
        val attemptedAt = clock()
        if (!deliveryRepository.claimAttempt(id, delivery.attempts, attemptedAt, attemptedAt.plus(CLAIM_LEASE))) return
        if (record(delivery.withOutcome(TEST_UNFINISHED, attemptedAt).copy(durationMs = null))) {
            log.info("Webhook test event not resent: delivery={} never finished its send", id)
        }
    }

    /**
     * Writes [delivery]'s outcome unless a later claim has taken over, in which case this attempt's result is
     * stale and dropped (false). A database error is logged and treated as written, as before.
     */
    private fun record(delivery: WebhookDelivery): Boolean =
        try {
            deliveryRepository.recordOutcome(delivery).also { written ->
                if (!written) log.info("Webhook outcome dropped: delivery={} was claimed again", delivery.id)
            }
        } catch (e: Exception) {
            log.error("Webhook: failed to persist delivery update for id=${delivery.id}", e)
            true
        }

    /** The outcome of the attempt made at [attemptedAt], which claimed attempt number `attempts + 1`. */
    private fun WebhookDelivery.withOutcome(
        result: WebhookSendResult,
        attemptedAt: Instant,
    ): WebhookDelivery {
        val made = attempts + 1
        val retry =
            !result.success &&
                eventType.subscribable &&
                made < MAX_ATTEMPTS &&
                result.error != WebhookSendError.ENDPOINT_DISABLED
        return copy(
            status =
                when {
                    result.success -> WebhookDeliveryStatus.DELIVERED
                    retry -> WebhookDeliveryStatus.PENDING
                    else -> WebhookDeliveryStatus.FAILED
                },
            attempts = made,
            lastAttemptAt = attemptedAt,
            responseStatus = result.httpStatus,
            durationMs = result.durationMs,
            responseSnippet = result.responseSnippet,
            error = result.error,
            nextAttemptAt = if (retry) attemptedAt.plus(RETRY_DELAYS[made]) else null,
        )
    }

    /** Attempts [delivery] again at [at]. */
    private fun scheduleFollowUp(
        delivery: WebhookDelivery,
        at: Instant,
    ) {
        scope.launch {
            val waitMs = Duration.between(clock(), at).toMillis()
            if (waitMs > 0) delay(waitMs)
            attemptAutomatically(delivery)
        }
    }

    private fun latest(delivery: WebhookDelivery): WebhookDelivery =
        delivery.id?.let { deliveryRepository.findById(it) } ?: delivery

    /**
     * Sends one attempt through [WebhookSenderPort]; a 2xx is success, anything else — including a transport
     * failure — is a failed attempt.
     *
     * The signature and event headers are computed here because they are domain concerns; the
     * port only carries them.
     */
    private suspend fun sendRequest(
        endpoint: WebhookEndpoint,
        delivery: WebhookDelivery,
        now: Instant,
    ): WebhookSendResult =
        sender.post(
            WebhookRequest(
                url = endpoint.url,
                payload = delivery.payload,
                headers =
                    mapOf(
                        "Content-Type" to "application/json; charset=utf-8",
                        "User-Agent" to "KotAuth-Webhook/1.0",
                        "X-KotAuth-Event" to delivery.eventType.value,
                        "X-KotAuth-Signature" to signatureHeader(endpoint, delivery.payload, now),
                    ),
            ),
        )

    // ==========================================================================
    // Helpers
    // ==========================================================================

    /**
     * Builds the standard JSON payload envelope:
     * ```json
     * {
     *   "event": "user.created",
     *   "timestamp": "2026-03-17T12:00:00Z",
     *   "data": { ... }
     * }
     * ```
     * Using string concatenation avoids a JSON library dependency in the domain layer.
     */
    private fun buildPayload(
        eventType: String,
        data: Map<String, Any?>,
    ): String {
        val dataJson =
            data.entries.joinToString(",", "{", "}") { (k, v) ->
                val escaped = k.replace("\"", "\\\"")
                val value =
                    when (v) {
                        null -> "null"
                        is Boolean -> v.toString()
                        is Number -> v.toString()
                        else -> "\"${v.toString().replace("\\", "\\\\").replace("\"", "\\\"")}\""
                    }
                "\"$escaped\":$value"
            }
        val ts = clock().toString()
        return """{"event":"$eventType","timestamp":"$ts","data":$dataJson}"""
    }

    /**
     * Computes `sha256=<hex>` HMAC-SHA256 signature for the given [payload].
     * Receivers verify this against the shared secret using the same algorithm.
     */
    private fun computeSignature(
        secret: String,
        payload: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val hex =
            mac
                .doFinal(payload.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        return "sha256=$hex"
    }
}

// =============================================================================
// Result types
// =============================================================================

/** The outcome of an operator action on a delivery: a manual retry or a test event. */
sealed interface WebhookActionResult {
    data class Done(
        val delivery: WebhookDelivery,
    ) : WebhookActionResult

    /** Another attempt held the claim, so this one sent nothing; [delivery] is as stored. */
    data class InFlight(
        val delivery: WebhookDelivery,
    ) : WebhookActionResult

    /** The endpoint or delivery is not in the workspace, or the delivery is not the endpoint's. */
    data object NotFound : WebhookActionResult

    /** The delivery already succeeded, or is a test ping, which is never retried. */
    data object NotRetryable : WebhookActionResult
}
