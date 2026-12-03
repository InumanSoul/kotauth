package com.kauth.adapter.botcheck

import com.kauth.domain.port.BotCheckExpectation
import com.kauth.domain.port.BotVerdict
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs against a local Siteverify stand-in; never Cloudflare. */
class TurnstileBotVerifierTest {
    private var status = 200
    private var body = """{"success":true}"""
    private var delayMillis = 0L
    private val received = mutableListOf<Map<String, String>>()

    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/siteverify") { exchange ->
                val form =
                    exchange.requestBody
                        .readBytes()
                        .decodeToString()
                        .split("&")
                        .filter { it.isNotEmpty() }
                        .associate {
                            val (k, v) = it.split("=", limit = 2)
                            k to URLDecoder.decode(v, Charsets.UTF_8)
                        }
                received += form
                if (delayMillis > 0) Thread.sleep(delayMillis)
                val bytes = body.toByteArray()
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }

    private val verifier =
        TurnstileBotVerifier(
            timeout = Duration.ofMillis(500),
            siteverifyUrl = "http://127.0.0.1:${server.address.port}/siteverify",
        )

    private val expected =
        BotCheckExpectation(hostnames = setOf("auth.acme.com", "kauth.internal"), action = "register")

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun `a successful answer is human, and the form carries secret, token and address`() {
        assertEquals(BotVerdict.HUMAN, verifier.verify("sec&ret", "tok en", "203.0.113.7"))
        assertEquals(
            mapOf("secret" to "sec&ret", "response" to "tok en", "remoteip" to "203.0.113.7"),
            received.single(),
        )
    }

    @Test
    fun `no address leaves remoteip out`() {
        verifier.verify("secret", "tok", null)
        assertTrue("remoteip" !in received.single())
    }

    @Test
    fun `a refused token is rejected`() {
        body = """{"success":false,"error-codes":["invalid-input-response"]}"""
        assertEquals(BotVerdict.REJECTED, verifier.verify("secret", "tok", null))
    }

    @Test
    fun `a wrong secret key is the operator's problem, never the visitor's`() {
        body = """{"success":false,"error-codes":["invalid-input-secret"]}"""
        assertEquals(BotVerdict.MISCONFIGURED, verifier.verify("secret", "tok", null))
    }

    @Test
    fun `the provider's own internal error is unavailable`() {
        body = """{"success":false,"error-codes":["internal-error"]}"""
        assertEquals(BotVerdict.UNAVAILABLE, verifier.verify("secret", "tok", null))
    }

    @Test
    fun `a server error or throttling is unavailable`() {
        status = 502
        assertEquals(BotVerdict.UNAVAILABLE, verifier.verify("secret", "tok", null))
        status = 429
        assertEquals(BotVerdict.UNAVAILABLE, verifier.verify("secret", "tok", null))
    }

    @Test
    fun `any other refusal of the request itself is misconfigured, not unavailable`() {
        status = 403
        assertEquals(BotVerdict.MISCONFIGURED, verifier.verify("secret", "tok", null))
        status = 404
        assertEquals(BotVerdict.MISCONFIGURED, verifier.verify("secret", "tok", null))
    }

    @Test
    fun `a token solved on another site is rejected`() {
        body = """{"success":true,"hostname":"evil.example","action":"register"}"""
        assertEquals(BotVerdict.REJECTED, verifier.verify("secret", "tok", null, expected))
    }

    @Test
    fun `a token solved for another action is rejected`() {
        body = """{"success":true,"hostname":"auth.acme.com","action":"login"}"""
        assertEquals(BotVerdict.REJECTED, verifier.verify("secret", "tok", null, expected))
    }

    @Test
    fun `a token solved on one of the workspace's hosts for the register form is human`() {
        body = """{"success":true,"hostname":"Auth.Acme.com","action":"register"}"""
        assertEquals(BotVerdict.HUMAN, verifier.verify("secret", "tok", null, expected))
    }

    @Test
    fun `Cloudflare's published test secrets skip the host and action checks`() {
        body = """{"success":true,"hostname":"example.com","action":""}"""
        assertEquals(BotVerdict.HUMAN, verifier.verify("1x0000000000000000000000000000000AA", "tok", null, expected))
    }

    @Test
    fun `an unreadable body is unavailable`() {
        body = "<html>oops</html>"
        assertEquals(BotVerdict.UNAVAILABLE, verifier.verify("secret", "tok", null))
    }

    @Test
    fun `a slow provider times out as unavailable`() {
        delayMillis = 2_000
        assertEquals(BotVerdict.UNAVAILABLE, verifier.verify("secret", "tok", null))
    }

    @Test
    fun `an unreachable provider is unavailable`() {
        val closed = TurnstileBotVerifier(siteverifyUrl = "http://127.0.0.1:1/siteverify")
        assertEquals(BotVerdict.UNAVAILABLE, closed.verify("secret", "tok", null))
    }

    @Test
    fun `an over-long token is rejected without a request`() {
        assertEquals(BotVerdict.REJECTED, verifier.verify("secret", "x".repeat(2049), null))
        assertTrue(received.isEmpty())
    }
}
