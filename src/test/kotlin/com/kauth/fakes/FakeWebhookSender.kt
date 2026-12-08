package com.kauth.fakes

import com.kauth.domain.port.WebhookRequest
import com.kauth.domain.port.WebhookSendResult
import com.kauth.domain.port.WebhookSenderPort
import kotlinx.coroutines.CompletableDeferred

/**
 * Records every outbound webhook instead of sending it, and lets a test choose the outcome.
 *
 * Before the [WebhookSenderPort] extraction the transport was inside `WebhookService`, so a test
 * could only observe delivery rows — never the request itself, its headers, or its signature.
 */
class FakeWebhookSender(
    private var nextResult: WebhookSendResult = WebhookSendResult(200, true, durationMs = 1),
) : WebhookSenderPort {
    val sent = mutableListOf<WebhookRequest>()

    /** Outcome returned for every subsequent call. */
    fun respondWith(result: WebhookSendResult) {
        nextResult = result
    }

    /** Outcome chosen per call, by attempt index (0-based); falls back to [nextResult]. */
    var resultsByAttempt: List<WebhookSendResult> = emptyList()

    /** When set, each [post] is recorded and then waits for it, so a test can act while a request is in flight. */
    var gate: CompletableDeferred<Unit>? = null

    /** Reason returned by [refusalFor]; null accepts every URL. */
    var refusal: String? = null

    override fun refusalFor(url: String): String? = refusal

    override suspend fun post(request: WebhookRequest): WebhookSendResult {
        val index = sent.size
        sent += request
        gate?.await()
        return resultsByAttempt.getOrNull(index) ?: nextResult
    }

    fun clear() {
        sent.clear()
        resultsByAttempt = emptyList()
        refusal = null
        gate = null
        nextResult = WebhookSendResult(200, true, durationMs = 1)
    }
}
