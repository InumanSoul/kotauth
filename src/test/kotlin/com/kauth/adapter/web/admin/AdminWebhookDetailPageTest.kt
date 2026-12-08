package com.kauth.adapter.web.admin

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.port.WebhookSendResult
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The webhook endpoint page: header, deliveries, the expanded row, health, test events and retries. */
class AdminWebhookDetailPageTest : AuthenticationPageTestSupport() {
    private val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)

    private fun endpoint(
        tenantId: TenantId = workspaceId,
        description: String = "Billing hooks",
        enabled: Boolean = true,
    ): WebhookEndpoint =
        webhookEndpoints.add(
            WebhookEndpoint(
                tenantId = tenantId,
                url = "https://hooks.example.com/kotauth?token=abc",
                secret = "s3cret-value",
                events = setOf(WebhookEventType.USER_DELETED, WebhookEventType.USER_CREATED),
                description = description,
                enabled = enabled,
            ),
        )

    private fun delivery(
        endpoint: WebhookEndpoint,
        status: WebhookDeliveryStatus = WebhookDeliveryStatus.FAILED,
        attempts: Int = 3,
        http: Int? = 404,
        event: WebhookEventType = WebhookEventType.USER_CREATED,
        ageSeconds: Long = 60,
        snippet: String? = null,
    ): WebhookDelivery =
        webhookDeliveries.save(
            WebhookDelivery(
                endpointId = endpoint.id!!,
                eventType = event,
                payload = """{"event":"${event.value}"}""",
                status = status,
                attempts = attempts,
                lastAttemptAt = now.minusSeconds(ageSeconds),
                responseStatus = http,
                durationMs = 212,
                responseSnippet = snippet,
                createdAt = now.minusSeconds(ageSeconds),
            ),
        )

    private fun detailsTag(
        html: String,
        id: Int,
    ): String = Regex("""<details[^>]*id="delivery-$id"[^>]*>""").find(html)?.value ?: error("no row $id")

    @Test
    fun `renders name, badges, failing banner with all-same error text`() =
        adminTest { client ->
            val ep = endpoint()
            repeat(4) { delivery(ep, ageSeconds = 100L + it) }
            repeat(2) { delivery(ep, status = WebhookDeliveryStatus.DELIVERED, http = 200, ageSeconds = 200L + it) }

            val html = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            assertContains(html, "<h1")
            assertContains(html, "Billing hooks")
            assertContains(html, "https://hooks.example.com/kotauth?token=abc")
            assertContains(html, ">Enabled<")
            assertContains(html, ">Failing<")
            assertContains(
                html,
                "This endpoint failed 4 of its last 6 deliveries, all with 404 Not Found. " +
                    "Check that the URL is still right.",
            )
            assertContains(html, "2 delivered, 4 not")
            assertContains(html, """href="$ws/settings/webhooks"""")
            assertContains(html, "user.created")
            assertContains(html, "user.deleted")
            assertFalse(html.contains("s3cret-value"), "the secret stays masked")
            assertContains(html, "Events are dropped, not queued.")
        }

    @Test
    fun `an endpoint with no description is named by its origin`() =
        adminTest { client ->
            val ep = endpoint(description = "")

            val html = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            assertContains(html, "https://hooks.example.com<")
            assertContains(html, ">No deliveries yet<")
            assertContains(html, "No deliveries yet.")
        }

    @Test
    fun `filter failed shows only failed or retrying`() =
        adminTest { client ->
            val ep = endpoint()
            delivery(ep, status = WebhookDeliveryStatus.DELIVERED, http = 200, ageSeconds = 10)
            delivery(ep, ageSeconds = 20)
            delivery(ep, status = WebhookDeliveryStatus.PENDING, attempts = 1, http = 500, ageSeconds = 30)
            delivery(ep, status = WebhookDeliveryStatus.PENDING, attempts = 0, http = null, ageSeconds = 40)

            val all = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()
            assertContains(all, ">Delivered<")
            assertContains(all, ">Queued<")

            val failed = client.get("$ws/settings/webhooks/${ep.id}?f=failed").bodyAsText()
            assertContains(failed, ">Failed<")
            assertContains(failed, ">Retrying<")
            assertFalse(failed.contains(">Delivered<"))
            assertFalse(failed.contains(">Queued<"))
            assertContains(
                failed,
                """href="$ws/settings/webhooks/${ep.id}?f=failed" class="segmented__item" aria-current="true"""",
            )
        }

    @Test
    fun `an empty failed filter says No failed deliveries`() =
        adminTest { client ->
            val ep = endpoint()
            delivery(ep, status = WebhookDeliveryStatus.DELIVERED, http = 200)

            val html = client.get("$ws/settings/webhooks/${ep.id}?f=failed").bodyAsText()

            assertContains(html, "No failed deliveries.")
        }

    @Test
    fun `open param expands that delivery`() =
        adminTest { client ->
            val ep = endpoint()
            val first = delivery(ep, ageSeconds = 10)
            val second = delivery(ep, ageSeconds = 20)

            val html = client.get("$ws/settings/webhooks/${ep.id}?open=${second.id}").bodyAsText()

            assertContains(detailsTag(html, second.id!!), "open")
            assertFalse(detailsTag(html, first.id!!).contains("open"))
            assertContains(html, "404 Not Found in 212 ms. The URL answered, but no route matched.")
            assertContains(html, "None. All attempts were used.")
            assertContains(html, "3 of 3")
        }

    @Test
    fun `retry posts, adds an attempt and redirects with open`() =
        adminTest { client ->
            val ep = endpoint()
            val failed = delivery(ep)

            val response = client.post("$ws/settings/webhooks/${ep.id}/deliveries/${failed.id}/retry") {}

            assertEquals(HttpStatusCode.Found, response.status)
            assertContains(response.headers[HttpHeaders.Location]!!, "$ws/settings/webhooks/${ep.id}?open=${failed.id}")
            val after = webhookDeliveries.findById(failed.id!!)!!
            assertEquals(4, after.attempts)
            assertEquals(WebhookDeliveryStatus.DELIVERED, after.status)
            val audit = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_WEBHOOK_DELIVERY_RETRIED }
            assertEquals(failed.id.toString(), audit.details["deliveryId"])
            assertEquals(ep.id.toString(), audit.details["endpointId"])

            val html = client.get(response.headers[HttpHeaders.Location]!!).bodyAsText()
            assertContains(html, ">4<")
            assertContains(detailsTag(html, failed.id), "open")
        }

    @Test
    fun `retry from the failed view returns to the failed view`() =
        adminTest { client ->
            val ep = endpoint()
            val failed = delivery(ep)

            val response =
                client.post("$ws/settings/webhooks/${ep.id}/deliveries/${failed.id}/retry") { append("f", "failed") }

            assertEquals(
                "$ws/settings/webhooks/${ep.id}?f=failed&open=${failed.id}#delivery-${failed.id}",
                response.headers[HttpHeaders.Location],
            )
        }

    @Test
    fun `test from the failed view returns to the failed view`() =
        adminTest { client ->
            val ep = endpoint()

            val response = client.post("$ws/settings/webhooks/${ep.id}/test") { append("f", "failed") }

            assertEquals("$ws/settings/webhooks/${ep.id}?f=failed&sent=test", response.headers[HttpHeaders.Location])
        }

    @Test
    fun `the failed view posts its filter and the unfiltered view does not`() =
        adminTest { client ->
            val ep = endpoint()
            delivery(ep)

            val failed = client.get("$ws/settings/webhooks/${ep.id}?f=failed").bodyAsText()
            val all = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            assertContains(failed, """name="f" value="failed"""")
            assertFalse(all.contains("""name="f""""))
        }

    @Test
    fun `a delivery row reads as separate parts`() =
        adminTest { client ->
            val ep = endpoint()
            delivery(ep, http = 500)

            val html = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            assertContains(html, """<span class="sr-only">, </span><span class="wh-mono">user.created</span>""")
            assertContains(html, """<span class="sr-only">, HTTP </span><span class="wh-mono">500</span>""")
            assertContains(html, """<span class="sr-only">, attempt </span><span>3 of 3</span>""")
        }

    @Test
    fun `last success older than the newest deliveries is shown`() =
        adminTest { client ->
            val ep = endpoint()
            delivery(ep, status = WebhookDeliveryStatus.DELIVERED, http = 200, ageSeconds = 100_000)
            repeat(60) { delivery(ep, ageSeconds = 10L + it) }

            val html = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            val lastSuccess = html.substringAfter("Last success").substringBefore("Last error")
            assertContains(lastSuccess, "<time")
            assertFalse(lastSuccess.contains("Never"))
        }

    @Test
    fun `retry on a delivered row redirects back without an attempt or audit`() =
        adminTest { client ->
            val ep = endpoint()
            val delivered = delivery(ep, status = WebhookDeliveryStatus.DELIVERED, http = 200, attempts = 1)

            val response = client.post("$ws/settings/webhooks/${ep.id}/deliveries/${delivered.id}/retry") {}

            assertEquals(HttpStatusCode.Found, response.status)
            assertContains(response.headers[HttpHeaders.Location]!!, "?open=${delivered.id}")
            assertEquals(1, webhookDeliveries.findById(delivered.id!!)!!.attempts)
            assertTrue(auditLogPort.events.none { it.eventType == AuditEventType.ADMIN_WEBHOOK_DELIVERY_RETRIED })
        }

    @Test
    fun `retry that loses its claim redirects with open and audits nothing`() =
        adminTest { client ->
            val ep = endpoint()
            val failed = delivery(ep)
            webhookDeliveries.claimsLost = true

            val response = client.post("$ws/settings/webhooks/${ep.id}/deliveries/${failed.id}/retry") {}

            assertEquals(HttpStatusCode.Found, response.status)
            assertContains(response.headers[HttpHeaders.Location]!!, "$ws/settings/webhooks/${ep.id}?open=${failed.id}")
            assertEquals(3, webhookDeliveries.findById(failed.id!!)!!.attempts)
            assertTrue(auditLogPort.events.none { it.eventType == AuditEventType.ADMIN_WEBHOOK_DELIVERY_RETRIED })
        }

    @Test
    fun `send test that loses its claim opens the ping and audits nothing`() =
        adminTest { client ->
            val ep = endpoint()
            webhookDeliveries.claimsLost = true

            val response = client.post("$ws/settings/webhooks/${ep.id}/test") {}

            assertEquals(HttpStatusCode.Found, response.status)
            val ping = webhookDeliveries.all().single()
            assertContains(response.headers[HttpHeaders.Location]!!, "$ws/settings/webhooks/${ep.id}?open=${ping.id}")
            assertFalse(response.headers[HttpHeaders.Location]!!.contains("sent=test"))
            assertTrue(auditLogPort.events.none { it.eventType == AuditEventType.ADMIN_WEBHOOK_TEST_SENT })
        }

    @Test
    fun `retry now is offered on failed rows only, not on delivered rows or test pings`() =
        adminTest { client ->
            val ep = endpoint()
            val failed = delivery(ep, ageSeconds = 10)
            val delivered = delivery(ep, status = WebhookDeliveryStatus.DELIVERED, http = 200, ageSeconds = 20)
            val ping = delivery(ep, event = WebhookEventType.TEST_PING, attempts = 1, ageSeconds = 30)

            val html = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            assertContains(html, "/deliveries/${failed.id}/retry")
            assertFalse(html.contains("/deliveries/${delivered.id}/retry"))
            assertFalse(html.contains("/deliveries/${ping.id}/retry"))
            assertContains(html, "None. Test events are sent once.")
        }

    @Test
    fun `send test records a test_ping row and the audit event, and health ignores it`() =
        adminTest { client ->
            val ep = endpoint()
            webhookSender.respondWith(WebhookSendResult(500, false, durationMs = 9))

            val response = client.post("$ws/settings/webhooks/${ep.id}/test") {}

            assertEquals(HttpStatusCode.Found, response.status)
            assertContains(response.headers[HttpHeaders.Location]!!, "$ws/settings/webhooks/${ep.id}?sent=test")
            val ping = webhookDeliveries.all().single()
            assertEquals(WebhookEventType.TEST_PING, ping.eventType)
            assertEquals(1, auditLogPort.events.count { it.eventType == AuditEventType.ADMIN_WEBHOOK_TEST_SENT })

            val html = client.get(response.headers[HttpHeaders.Location]!!).bodyAsText()
            assertContains(html, "Test event sent.")
            assertContains(html, "test.ping")
            assertContains(html, ">No deliveries yet<")
            assertFalse(html.contains(">Failing<") || html.contains(">Some failures<"))
        }

    @Test
    fun `a response body with markup renders as text`() =
        adminTest { client ->
            val ep = endpoint()
            delivery(ep, snippet = "<script>alert(1)</script>")

            val html = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            assertContains(html, "&lt;script&gt;alert(1)&lt;/script&gt;")
            assertFalse(html.contains("<script>alert(1)"))
        }

    @Test
    fun `ids from another workspace answer 404 on every webhook route`() =
        adminTest { client ->
            val mine = endpoint()
            val theirs = endpoint(tenantId = TenantId(3))
            val theirDelivery = delivery(theirs)
            val base = "$ws/settings/webhooks"

            assertEquals(HttpStatusCode.NotFound, client.get("$base/${theirs.id}").status)
            assertEquals(HttpStatusCode.NotFound, client.get("$base/999").status)
            assertEquals(HttpStatusCode.NotFound, client.post("$base/${theirs.id}/test") {}.status)
            assertEquals(
                HttpStatusCode.NotFound,
                client.post("$base/${theirs.id}/deliveries/${theirDelivery.id}/retry") {}.status,
            )
            assertEquals(
                HttpStatusCode.NotFound,
                client.post("$base/${mine.id}/deliveries/${theirDelivery.id}/retry") {}.status,
            )
            assertEquals(HttpStatusCode.NotFound, client.get("$base/${theirs.id}/edit").status)
            assertEquals(
                HttpStatusCode.NotFound,
                client
                    .post("$base/${theirs.id}/edit") {
                        append("url", "https://evil.example.com/")
                        append("events", "user.created")
                    }.status,
            )
            assertEquals(
                HttpStatusCode.NotFound,
                client.post("$base/${theirs.id}/toggle") { append("enabled", "false") }.status,
            )
            assertEquals(HttpStatusCode.NotFound, client.post("$base/${theirs.id}/regenerate-secret") {}.status)
            assertEquals(HttpStatusCode.NotFound, client.post("$base/${theirs.id}/delete") {}.status)
            val untouched = webhookEndpoints.findById(theirs.id!!)
            assertEquals(theirs, untouched)
            assertTrue(webhookSender.sent.isEmpty())
            assertTrue(auditLogPort.events.none { it.eventType.name.startsWith("ADMIN_WEBHOOK_") })
        }

    @Test
    fun `the header count is every delivery, whichever filter is on`() =
        adminTest { client ->
            val ep = endpoint()
            delivery(ep, status = WebhookDeliveryStatus.DELIVERED, http = 200, ageSeconds = 10)
            delivery(ep, status = WebhookDeliveryStatus.DELIVERED, http = 200, ageSeconds = 20)
            delivery(ep, ageSeconds = 30)

            val failed = client.get("$ws/settings/webhooks/${ep.id}?f=failed").bodyAsText()

            assertContains(failed, """Deliveries<span class="detail-card__count">3</span>""")
        }

    @Test
    fun `the More menu posts enabled=false to disable and enabled=true to enable`() =
        adminTest { client ->
            val on = endpoint()
            val off = endpoint(enabled = false)

            val onHtml = client.get("$ws/settings/webhooks/${on.id}").bodyAsText()
            val offHtml = client.get("$ws/settings/webhooks/${off.id}").bodyAsText()

            assertNotNull(toggleForm(onHtml, on.id!!, "false"), "Disable posts enabled=false")
            assertContains(toggleForm(onHtml, on.id, "false")!!, "Disable endpoint")
            assertNotNull(toggleForm(offHtml, off.id!!, "true"), "Enable posts enabled=true")
            assertContains(toggleForm(offHtml, off.id, "true")!!, "Enable endpoint")
        }

    private fun toggleForm(
        html: String,
        id: Int,
        enabled: String,
    ): String? =
        Regex(
            """<form action="$ws/settings/webhooks/$id/toggle"[^>]*>\s*""" +
                """<input type="hidden" name="enabled" value="$enabled">.*?</form>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(html)?.value

    @Test
    fun `toggle redirects to the detail page and records ENABLED or DISABLED`() =
        adminTest { client ->
            val ep = endpoint()

            val off = client.post("$ws/settings/webhooks/${ep.id}/toggle") { append("enabled", "false") }
            assertEquals(HttpStatusCode.Found, off.status)
            assertEquals("$ws/settings/webhooks/${ep.id}", off.headers[HttpHeaders.Location])
            assertFalse(webhookEndpoints.findById(ep.id!!)!!.enabled)

            val on = client.post("$ws/settings/webhooks/${ep.id}/toggle") { append("enabled", "true") }
            assertEquals("$ws/settings/webhooks/${ep.id}", on.headers[HttpHeaders.Location])
            assertTrue(webhookEndpoints.findById(ep.id)!!.enabled)

            assertEquals(
                listOf(AuditEventType.ADMIN_WEBHOOK_DISABLED, AuditEventType.ADMIN_WEBHOOK_ENABLED),
                auditLogPort.events.map { it.eventType },
            )
        }

    @Test
    fun `delete is confirmed in a disclosure, not a browser dialog`() =
        adminTest { client ->
            val ep = endpoint()

            val html = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            assertContains(html, "Delete this endpoint? Its delivery history is deleted too.")
            assertContains(html, """action="$ws/settings/webhooks/${ep.id}/delete"""")
            assertFalse(html.contains("data-confirm"))
        }

    @Test
    fun `delete removes the endpoint and its deliveries`() =
        adminTest { client ->
            val ep = endpoint()
            delivery(ep)

            val response = client.post("$ws/settings/webhooks/${ep.id}/delete") {}

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$ws/settings/webhooks", response.headers[HttpHeaders.Location])
            assertEquals(null, webhookEndpoints.findById(ep.id!!))
            assertEquals(0, webhookService.countFor(workspaceId, ep.id, failedOnly = false))
            assertEquals(1, auditLogPort.events.count { it.eventType == AuditEventType.ADMIN_WEBHOOK_DELETED })
            assertEquals(HttpStatusCode.NotFound, client.get("$ws/settings/webhooks/${ep.id}").status)
        }

    @Test
    fun `regenerating redirects and the secret shows once`() =
        adminTest { client ->
            val ep = endpoint()
            // The flash cookie is Secure, as the harness's base URL is https.
            val page = "https://localhost$ws/settings/webhooks/${ep.id}"

            val before = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()
            assertContains(before, "The current secret keeps working for 24 hours. Update your receiver before then.")
            assertContains(before, """action="$ws/settings/webhooks/${ep.id}/regenerate-secret"""")

            val response = client.post("$page/regenerate-secret") {}

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$ws/settings/webhooks/${ep.id}", response.headers[HttpHeaders.Location])
            val rotated = webhookEndpoints.findById(ep.id!!)!!
            assertEquals("s3cret-value", rotated.previousSecret)

            val shown = client.get(page)
            assertEquals("no-store", shown.headers[HttpHeaders.CacheControl])
            val html = shown.bodyAsText()
            assertContains(html, """data-copy="${rotated.secret}"""")
            assertContains(html, "New signing secret")
            assertFalse(html.contains("Webhook created."))
            assertContains(html, "X-KotAuth-Signature")
            assertFalse(html.contains(GENERIC_SECRET_HELP), "the HMAC help is said once, with the header")
            assertContains(html, "The previous secret also works until ")
            assertFalse(html.contains("s3cret-value"), "the old secret is never shown")

            val reloaded = client.get(page).bodyAsText()
            assertFalse(reloaded.contains(rotated.secret))
            assertContains(reloaded, "Signing secret, hidden")
            assertEquals(rotated.secret, webhookEndpoints.findById(ep.id!!)!!.secret, "nothing rotates again")
            assertEquals(
                1,
                auditLogPort.events.count { it.eventType == AuditEventType.ADMIN_WEBHOOK_SECRET_REGENERATED },
            )
        }

    @Test
    fun `a page without a fresh secret is not marked no-store`() =
        adminTest { client ->
            val ep = endpoint()

            val response = client.get("$ws/settings/webhooks/${ep.id}")

            assertEquals(null, response.headers[HttpHeaders.CacheControl])
            val html = response.bodyAsText()
            assertContains(html, "Signing secret, hidden")
            assertContains(html, GENERIC_SECRET_HELP)
        }

    @Test
    fun `the created flag without a secret flash shows no created note and no secret`() =
        adminTest { client ->
            val ep = endpoint()

            val html = client.get("$ws/settings/webhooks/${ep.id}?created=1").bodyAsText()

            assertFalse(html.contains("Webhook created."))
            assertFalse(html.contains("secret-card__new"))
            assertContains(html, "Signing secret, hidden")
        }

    @Test
    fun `a disabled endpoint shows Disabled and still offers Send test event`() =
        adminTest { client ->
            val ep = endpoint(enabled = false)

            val html = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            assertContains(html, ">Disabled<")
            assertContains(html, """action="$ws/settings/webhooks/${ep.id}/test"""")
            assertContains(html, "Send test event")
            assertContains(html, "Enable endpoint")
        }

    @Test
    fun `during a secret overlap the side card says until when the previous secret works`() =
        adminTest { client ->
            val ep = endpoint()
            webhookEndpoints.add(ep.copy(previousSecret = "old", previousSecretExpiresAt = now.plusSeconds(3600)))

            val html = client.get("$ws/settings/webhooks/${ep.id}").bodyAsText()

            assertContains(html, "The previous secret also works until ")
            assertNotNull(Regex("""until <time[^>]*datetime=""").find(html))
        }

    @Test
    fun `the list links each endpoint to its page`() =
        adminTest { client ->
            val ep = endpoint()

            val html = client.get("$ws/settings/webhooks").bodyAsText()

            assertContains(html, """href="$ws/settings/webhooks/${ep.id}"""")
        }

    private companion object {
        const val GENERIC_SECRET_HELP = "Each request body is signed with HMAC-SHA256."
    }
}
