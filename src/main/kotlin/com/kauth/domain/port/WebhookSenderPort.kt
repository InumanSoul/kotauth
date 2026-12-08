package com.kauth.domain.port

import com.kauth.domain.model.WebhookSendError

/**
 * Delivers one webhook request to an operator-supplied URL.
 *
 * The transport lives behind this port so the domain does not open sockets. `WebhookService`
 * decides *what* to send — payload envelope, HMAC signature, retry schedule — and this decides
 * *how* it travels.
 *
 * The URL comes from an operator and is therefore untrusted: an implementation is the right
 * place for SSRF defence (refusing loopback, link-local and private ranges, capping redirects)
 * and for timeouts, none of which the domain can express.
 *
 * Implementations must not throw. A transport failure is a delivery outcome, not an exception —
 * `WebhookService` records it and schedules a retry.
 */
interface WebhookSenderPort {
    suspend fun post(request: WebhookRequest): WebhookSendResult

    /** Null when the transport may call [url], otherwise a reason fit to show the operator. */
    fun refusalFor(url: String): String? = null
}

/**
 * One outbound webhook. [headers] already carries the signature and event headers the domain
 * computed; the sender adds only transport concerns such as `Content-Length`.
 */
data class WebhookRequest(
    val url: String,
    val payload: String,
    val headers: Map<String, String>,
)

/**
 * @param httpStatus the response code, or null when the request never produced one.
 * @param success true only for a 2xx. Anything else, including a transport failure, is a retry.
 * @param durationMs how long the attempt took, response body read included.
 * @param responseSnippet the start of the response body, control characters other than newline and tab removed.
 * @param error why there was no response; null whenever [httpStatus] is set.
 */
data class WebhookSendResult(
    val httpStatus: Int?,
    val success: Boolean,
    val durationMs: Int = 0,
    val responseSnippet: String? = null,
    val error: WebhookSendError? = null,
)
