package com.kauth.adapter.webhook

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.kauth.domain.model.WebhookSendError
import com.kauth.domain.port.WebhookRequest
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KtorWebhookSenderTest {
    private lateinit var server: HttpServer
    private val hookHits = AtomicInteger()
    private val redirectTargetHits = AtomicInteger()
    private var lastBody: String? = null
    private var lastHeaders: Map<String, String> = emptyMap()

    private val base get() = "http://127.0.0.1:${server.address.port}"

    @BeforeTest
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/hook") { ex ->
            hookHits.incrementAndGet()
            lastBody = ex.requestBody.readBytes().decodeToString()
            lastHeaders = ex.requestHeaders.mapKeys { it.key.lowercase() }.mapValues { it.value.first() }
            ex.sendResponseHeaders(204, -1)
            ex.close()
        }
        server.createContext("/redirect") { ex ->
            ex.responseHeaders.add("Location", "$base/target")
            ex.sendResponseHeaders(307, -1)
            ex.close()
        }
        server.createContext("/target") { ex ->
            redirectTargetHits.incrementAndGet()
            ex.sendResponseHeaders(204, -1)
            ex.close()
        }
        server.createContext("/missing") { ex -> respond(ex, 404, "a".repeat(2000).toByteArray()) }
        server.createContext("/control") { ex -> respond(ex, 200, "ok\u0000\u001b[31m\n".toByteArray()) }
        server.createContext("/large") { ex ->
            ex.requestBody.readBytes()
            ex.sendResponseHeaders(500, LARGE_BODY_BYTES.toLong())
            try {
                val chunk = ByteArray(64 * 1024) { 'b'.code.toByte() }
                repeat(LARGE_BODY_BYTES / chunk.size) { ex.responseBody.write(chunk) }
            } catch (_: IOException) {
                // The sender hangs up once it has read enough.
            }
            ex.close()
        }
        server.createContext("/trickle") { ex ->
            ex.requestBody.readBytes()
            try {
                ex.sendResponseHeaders(200, TRICKLE_BYTES.toLong())
                repeat(TRICKLE_BYTES) {
                    ex.responseBody.write('t'.code)
                    ex.responseBody.flush()
                    Thread.sleep(100)
                }
            } catch (_: IOException) {
                // The sender gave up.
            }
            ex.close()
        }
        server.createContext("/slow") { ex ->
            ex.requestBody.readBytes()
            Thread.sleep(2_000)
            respond(ex, 204, ByteArray(0))
        }
        server.start()
    }

    @AfterTest
    fun stop() = server.stop(0)

    private fun respond(
        ex: HttpExchange,
        status: Int,
        body: ByteArray,
    ) {
        ex.requestBody.readBytes()
        try {
            ex.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.write(body)
        } catch (_: IOException) {
            // The client went away; nothing to do.
        }
        ex.close()
    }

    private fun request(path: String) = WebhookRequest("$base$path", "{}", mapOf("Content-Type" to "application/json"))

    @Test
    fun `a loopback target is never contacted by default`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = false))

        val result = runBlocking { sender.post(request("/hook")) }

        assertFalse(result.success)
        assertEquals(0, hookHits.get())
    }

    @Test
    fun `a loopback target is delivered to when private networks are allowed`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = true))

        val result = runBlocking { sender.post(request("/hook")) }

        assertTrue(result.success)
        assertEquals(1, hookHits.get())
    }

    @Test
    fun `a redirect is not followed`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = true))

        val result = runBlocking { sender.post(request("/redirect")) }

        assertFalse(result.success)
        assertEquals(307, result.httpStatus)
        assertEquals(0, redirectTargetHits.get())
    }

    @Test
    fun `the payload and the domain's headers arrive as sent`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = true))
        val request =
            WebhookRequest(
                "$base/hook",
                """{"event":"user.created"}""",
                mapOf(
                    "Content-Type" to "application/json; charset=utf-8",
                    "X-KotAuth-Event" to "user.created",
                    "X-KotAuth-Signature" to "sha256=abc",
                ),
            )

        val result = runBlocking { sender.post(request) }

        assertTrue(result.success)
        assertEquals("""{"event":"user.created"}""", lastBody)
        assertEquals("application/json; charset=utf-8", lastHeaders["content-type"])
        assertEquals("user.created", lastHeaders["x-kotauth-event"])
        assertEquals("sha256=abc", lastHeaders["x-kotauth-signature"])
    }

    @Test
    fun `the connection goes to the address the policy resolved`() {
        val policy = WebhookAddressPolicy(allowPrivateNetworks = true) { listOf(InetAddress.getByName("127.0.0.1")) }
        val sender = KtorWebhookSender(policy)

        val result =
            runBlocking {
                sender.post(
                    WebhookRequest("http://hooks.invalid:${server.address.port}/hook", "{}", emptyMap()),
                )
            }

        assertTrue(result.success)
        assertEquals(1, hookHits.get())
    }

    @Test
    fun `a host that turns internal after the endpoint was saved is not contacted`() {
        val answers = ArrayDeque(listOf("93.184.215.14", "127.0.0.1"))
        val policy =
            WebhookAddressPolicy(allowPrivateNetworks = false) { listOf(InetAddress.getByName(answers.removeFirst())) }
        val sender = KtorWebhookSender(policy)
        val url = "http://hooks.invalid:${server.address.port}/hook"

        val savedRefusal = sender.refusalFor(url)
        val result = runBlocking { sender.post(WebhookRequest(url, "{}", emptyMap())) }

        assertEquals(null, savedRefusal)
        assertFalse(result.success)
        assertEquals(0, hookHits.get())
    }

    @Test
    fun `records the time taken and the first 512 characters of the body`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = true))

        val result = runBlocking { sender.post(request("/missing")) }

        assertEquals(404, result.httpStatus)
        assertFalse(result.success)
        assertEquals("a".repeat(512), result.responseSnippet)
        assertEquals(512, result.responseSnippet!!.length)
        assertTrue(result.durationMs >= 0)
        assertNull(result.error)
    }

    @Test
    fun `strips control characters from the snippet`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = true))

        val result = runBlocking { sender.post(request("/control")) }

        assertEquals("ok[31m\n", result.responseSnippet)
    }

    @Test
    fun `reads at most 4 KB of a large body`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = true))

        val result = runBlocking { sender.post(request("/large")) }

        assertEquals(500, result.httpStatus)
        assertEquals("b".repeat(512), result.responseSnippet)
    }

    @Test
    fun `a refused address reports ADDRESS_REFUSED with no status`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = false))

        val result = runBlocking { sender.post(request("/hook")) }

        assertNull(result.httpStatus)
        assertFalse(result.success)
        assertEquals(WebhookSendError.ADDRESS_REFUSED, result.error)
        assertNull(result.responseSnippet)
        assertEquals(0, hookHits.get())
    }

    @Test
    fun `a socket timeout reports TIMEOUT`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = true), socketTimeoutMs = 200)

        val result = runBlocking { sender.post(request("/slow")) }

        assertNull(result.httpStatus)
        assertEquals(WebhookSendError.TIMEOUT, result.error)
    }

    @Test
    fun `a failed attempt logs the origin but never the path, query or exception text`() {
        val sender = KtorWebhookSender(WebhookAddressPolicy(allowPrivateNetworks = true), socketTimeoutMs = 200)
        val logger = LoggerFactory.getLogger(KtorWebhookSender::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)

        val result =
            try {
                runBlocking { sender.post(request("/slow?token=secret-token")) }
            } finally {
                logger.detachAppender(appender)
            }

        assertEquals(WebhookSendError.TIMEOUT, result.error)
        val logged = appender.list.joinToString("\n") { it.formattedMessage + (it.throwableProxy?.message ?: "") }
        assertTrue(logged.contains("origin=$base"), logged)
        assertFalse(logged.contains("secret-token"), logged)
        assertFalse(logged.contains("/slow"), logged)
    }

    @Test
    fun `a body trickled past the total limit reports TIMEOUT`() {
        // Each byte arrives well inside the socket timeout, so only the total limit can end the attempt.
        val sender =
            KtorWebhookSender(
                WebhookAddressPolicy(allowPrivateNetworks = true),
                socketTimeoutMs = 2_000,
                totalTimeoutMs = 500,
            )

        val result = runBlocking { sender.post(request("/trickle")) }

        assertNull(result.httpStatus)
        assertFalse(result.success)
        assertEquals(WebhookSendError.TIMEOUT, result.error)
        assertTrue(result.durationMs < 2_000, "took ${result.durationMs} ms")
    }

    private companion object {
        const val TRICKLE_BYTES = 100
        const val LARGE_BODY_BYTES = 10 * 1024 * 1024
    }
}
