package com.kauth.adapter.webhook

import com.kauth.domain.model.WebhookSendError
import com.kauth.domain.model.webhookOrigin
import com.kauth.domain.port.WebhookRequest
import com.kauth.domain.port.WebhookSendResult
import com.kauth.domain.port.WebhookSenderPort
import io.ktor.client.HttpClient
import io.ktor.client.engine.apache5.Apache5
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.request.headers
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.hc.client5.http.DnsResolver
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import javax.net.ssl.SSLException
import kotlin.coroutines.cancellation.CancellationException
import io.ktor.client.network.sockets.SocketTimeoutException as KtorSocketTimeoutException

/**
 * Webhook transport over a non-blocking Ktor client (Apache5 engine).
 *
 * The engine resolves hosts through [addressPolicy], so the connection is made to exactly the
 * addresses the policy approved. Redirects are never followed: one could lead past that check.
 * [totalTimeoutMs] bounds a whole attempt, body read included, so it always ends well inside the
 * engine's claim lease; the socket timeout alone resets on every byte a slow receiver trickles.
 */
class KtorWebhookSender(
    private val addressPolicy: WebhookAddressPolicy,
    connectTimeoutMs: Long = 5_000,
    socketTimeoutMs: Int = 10_000,
    private val totalTimeoutMs: Long = 30_000,
) : WebhookSenderPort {
    private val log = LoggerFactory.getLogger(KtorWebhookSender::class.java)

    private val client =
        HttpClient(Apache5) {
            expectSuccess = false
            followRedirects = false
            engine {
                followRedirects = false
                connectTimeout = connectTimeoutMs
                socketTimeout = socketTimeoutMs
                dnsResolver = PolicyDnsResolver(addressPolicy)
            }
        }

    override fun refusalFor(url: String): String? = addressPolicy.refusalFor(url)

    override suspend fun post(request: WebhookRequest): WebhookSendResult {
        val started = System.nanoTime()
        return withTimeoutOrNull(totalTimeoutMs) { attempt(request, started) }
            ?: WebhookSendResult(null, false, elapsedMs(started), error = WebhookSendError.TIMEOUT).also {
                log.warn(
                    "Webhook HTTP error: origin={}: no complete response within {} ms",
                    webhookOrigin(request.url),
                    totalTimeoutMs,
                )
            }
    }

    private suspend fun attempt(
        request: WebhookRequest,
        started: Long,
    ): WebhookSendResult =
        try {
            val contentType = request.headers.entries.firstOrNull { it.key.equals(HttpHeaders.ContentType, true) }
            client
                .preparePost(request.url) {
                    headers {
                        request.headers
                            .filterKeys { !it.equals(HttpHeaders.ContentType, true) }
                            .forEach { (name, value) -> append(name, value) }
                    }
                    setBody(
                        TextContent(
                            request.payload,
                            contentType?.let { ContentType.parse(it.value) } ?: ContentType.Application.Json,
                        ),
                    )
                }.execute { response ->
                    val snippet = readSnippet(response)
                    val status = response.status.value
                    WebhookSendResult(status, status in 200..299, elapsedMs(started), snippet)
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A transport failure, a refused address included, is a delivery outcome: the caller
            // records it and retries. Exception messages can embed the full URL, so only its origin and the error
            // kind are logged, never the path, query, message text or payload.
            val kind = errorKind(e)
            log.warn(
                "Webhook HTTP error: origin={}: {} ({})",
                webhookOrigin(request.url),
                kind.value,
                e::class.simpleName,
            )
            WebhookSendResult(null, false, elapsedMs(started), error = kind)
        }

    /** The status has already arrived, so a body that breaks off mid-read keeps what was read. */
    private suspend fun readSnippet(response: HttpResponse): String? {
        val buffer = ByteArray(MAX_BODY_BYTES)
        var read = 0
        try {
            val channel = response.bodyAsChannel()
            while (read < MAX_BODY_BYTES) {
                val n = channel.readAvailable(buffer, read, MAX_BODY_BYTES - read)
                if (n < 0) break
                read += n
            }
        } catch (_: IOException) {
            // Keep the part that arrived.
        }
        return snippetOf(String(buffer, 0, read, Charsets.UTF_8))
    }

    private companion object {
        const val MAX_BODY_BYTES = 4096
        const val SNIPPET_CHARS = 512
        const val NANOS_PER_MILLI = 1_000_000L
        const val MAX_CAUSE_DEPTH = 8

        fun elapsedMs(started: Long): Int =
            ((System.nanoTime() - started) / NANOS_PER_MILLI).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

        fun snippetOf(body: String): String? {
            val clean = body.filter { it == '\n' || it == '\t' || !Character.isISOControl(it) }
            val cut = clean.take(SNIPPET_CHARS)
            val whole = if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
            return whole.ifEmpty { null }
        }

        fun errorKind(e: Throwable): WebhookSendError {
            val chain = generateSequence(e) { it.cause }.take(MAX_CAUSE_DEPTH).toList()
            return when {
                chain.any { it is AddressRefusedException } -> WebhookSendError.ADDRESS_REFUSED
                chain.any { it.isTimeout() } -> WebhookSendError.TIMEOUT
                chain.any { it is SSLException } -> WebhookSendError.TLS
                chain.any { it is IOException } -> WebhookSendError.CONNECTION_FAILED
                else -> WebhookSendError.OTHER
            }
        }

        fun Throwable.isTimeout(): Boolean =
            this is InterruptedIOException || this is ConnectTimeoutException || this is KtorSocketTimeoutException
    }
}

private class PolicyDnsResolver(
    private val policy: WebhookAddressPolicy,
) : DnsResolver {
    override fun resolve(host: String): Array<InetAddress> = policy.allowedAddresses(host).toTypedArray()

    override fun resolveCanonicalHostname(host: String): String = host
}
