package com.kauth.adapter.email

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.infrastructure.EnglishOnlyTranslation
import org.slf4j.LoggerFactory
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmtpEmailAdapterRedactionTest {
    @Test
    fun `addresses are redacted from a delivery error`() {
        assertEquals(
            "550 5.1.1 [redacted]: Recipient address rejected; nested: [redacted] unknown",
            redactAddresses(
                "550 5.1.1 <alice.o'neil+otp@mail.acme.test>: Recipient address rejected; nested: bob@x.io unknown",
            ),
        )
        assertEquals(
            "Couldn't connect to host, port: smtp.acme.test, 25",
            redactAddresses("Couldn't connect to host, port: smtp.acme.test, 25"),
        )
    }

    @Test
    fun `a rejected recipient never reaches the logs or the thrown error`() {
        val server = rejectingSmtpServer()
        val tenant =
            Tenant(
                id = TenantId(1),
                slug = "acme",
                displayName = "Acme",
                issuerUrl = "https://acme.example.com",
                smtpHost = "127.0.0.1",
                smtpPort = server.localPort,
                smtpFromAddress = "noreply@acme.test",
                smtpTlsEnabled = false,
                smtpEnabled = true,
            )
        val logger = LoggerFactory.getLogger(SmtpEmailAdapter::class.java) as Logger
        val previousLevel = logger.level
        logger.level = ch.qos.logback.classic.Level.DEBUG
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)

        val error =
            try {
                assertFailsWith<EmailDeliveryException> {
                    SmtpEmailAdapter(EnglishOnlyTranslation()).sendTestEmail("alice@customer.test", "Acme", tenant)
                }
            } finally {
                logger.detachAppender(appender)
                logger.level = previousLevel
                server.close()
            }

        assertFalse(error.message.orEmpty().contains("alice@customer.test"), error.message)
        assertTrue(error.message.orEmpty().contains("550"), "the SMTP reply code is kept: ${error.message}")
        assertNull(error.cause, "the original exception carries the address")
        val logged = appender.list.joinToString("\n") { it.formattedMessage + (it.throwableProxy?.message ?: "") }
        assertTrue(logged.contains("SMTP send FAILED"), logged)
        assertTrue(logged.contains("tenant=acme"), logged)
        assertFalse(logged.contains("alice@customer.test"), logged)
    }

    /** Accepts one session and rejects RCPT TO the way Postfix does, echoing the address back. */
    private fun rejectingSmtpServer(): ServerSocket {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    val out = socket.getOutputStream().bufferedWriter()

                    fun reply(line: String) {
                        out.write("$line\r\n")
                        out.flush()
                    }
                    reply("220 fake ESMTP")
                    while (true) {
                        val line = input.readLine() ?: break
                        val cmd = line.uppercase()
                        when {
                            cmd.startsWith("EHLO") || cmd.startsWith("HELO") -> reply("250 fake")
                            cmd.startsWith("MAIL FROM") -> reply("250 2.1.0 Ok")
                            cmd.startsWith("RCPT TO") -> {
                                val address = line.substringAfter("<").substringBefore(">")
                                reply("550 5.1.1 <$address>: Recipient address rejected: User unknown")
                            }
                            cmd.startsWith("RSET") -> reply("250 2.0.0 Ok")
                            cmd.startsWith("QUIT") -> {
                                reply("221 2.0.0 Bye")
                                break
                            }
                            else -> reply("502 5.5.2 Error: command not recognized")
                        }
                    }
                }
            }
        }
        return server
    }
}
