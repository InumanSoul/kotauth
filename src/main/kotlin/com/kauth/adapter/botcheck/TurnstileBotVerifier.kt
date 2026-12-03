package com.kauth.adapter.botcheck

import com.kauth.domain.model.BotCheckProvider
import com.kauth.domain.port.BotVerdict
import com.kauth.domain.port.BotVerifierPort
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration

/**
 * [BotVerifierPort] for Cloudflare Turnstile: POSTs the widget's token to Siteverify.
 * Anything but a readable answer within [timeout] is [BotVerdict.UNAVAILABLE].
 */
class TurnstileBotVerifier(
    private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(DEFAULT_TIMEOUT).build(),
    private val timeout: Duration = DEFAULT_TIMEOUT,
    private val siteverifyUrl: String = SITEVERIFY_URL,
) : BotVerifierPort {
    private val log = LoggerFactory.getLogger(javaClass)

    override val provider = BotCheckProvider.TURNSTILE

    override fun verify(
        secretKey: String,
        token: String,
        remoteIp: String?,
    ): BotVerdict {
        // Siteverify refuses longer tokens anyway; no need to send one.
        if (token.length > MAX_TOKEN_LENGTH) return BotVerdict.REJECTED
        return try {
            val form =
                buildList {
                    add("secret" to secretKey)
                    add("response" to token)
                    if (!remoteIp.isNullOrBlank()) add("remoteip" to remoteIp)
                }.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
            val request =
                HttpRequest
                    .newBuilder(URI.create(siteverifyUrl))
                    .timeout(timeout)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build()
            val response = httpClient.send(request, BodyHandlers.ofString())
            if (response.statusCode() != 200) {
                log.warn("Turnstile Siteverify answered HTTP {}", response.statusCode())
                return BotVerdict.UNAVAILABLE
            }
            verdictOf(Json.parseToJsonElement(response.body()).jsonObject)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            log.warn("Turnstile Siteverify interrupted: {}", e.message)
            BotVerdict.UNAVAILABLE
        } catch (e: Exception) {
            // The port must not throw: timeouts, connection failures and unreadable bodies alike.
            log.warn("Turnstile Siteverify failed: {}", e.javaClass.simpleName)
            BotVerdict.UNAVAILABLE
        }
    }

    private fun verdictOf(body: JsonObject): BotVerdict {
        if (body["success"]?.jsonPrimitive?.booleanOrNull == true) return BotVerdict.HUMAN
        val codes =
            body["error-codes"]
                ?.jsonArray
                ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                .orEmpty()
        return if (codes.any { it in OPERATOR_ERRORS }) {
            // The workspace's secret key is wrong: no person can pass until an operator fixes it.
            log.error("Turnstile refused the workspace's secret key: {}", codes)
            BotVerdict.UNAVAILABLE
        } else {
            BotVerdict.REJECTED
        }
    }

    companion object {
        const val SITEVERIFY_URL = "https://challenges.cloudflare.com/turnstile/v0/siteverify"
        private const val MAX_TOKEN_LENGTH = 2048
        private val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(5)
        private val OPERATOR_ERRORS = setOf("missing-input-secret", "invalid-input-secret", "internal-error")
    }
}
