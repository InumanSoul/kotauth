package com.kauth.adapter.web.admin

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The webhook endpoint's edit page: URL, description and events. */
class AdminWebhookEditPageTest : AuthenticationPageTestSupport() {
    private fun endpoint(): WebhookEndpoint =
        webhookEndpoints.add(
            WebhookEndpoint(
                tenantId = workspaceId,
                url = "https://hooks.example.com/kotauth",
                secret = "s3cret-value",
                events = setOf(WebhookEventType.USER_CREATED),
                description = "Billing hooks",
            ),
        )

    @Test
    fun `edit shows the current values with the subscribed events checked`() =
        adminTest { client ->
            val ep = endpoint()

            val html = client.get("$ws/settings/webhooks/${ep.id}/edit").bodyAsText()

            assertEquals(HttpStatusCode.OK, client.get("$ws/settings/webhooks/${ep.id}/edit").status)
            assertContains(inputTag(html, "url"), """value="https://hooks.example.com/kotauth"""")
            assertContains(inputTag(html, "description"), """value="Billing hooks"""")
            assertContains(inputTag(html, "events", "user.created"), "checked")
            assertFalse(inputTag(html, "events", "user.deleted").contains("checked"))
            assertContains(html, """action="$ws/settings/webhooks/${ep.id}/edit"""")
            assertFalse(html.contains("s3cret-value"))
        }

    @Test
    fun `edit saves and redirects to detail`() =
        adminTest { client ->
            val ep = endpoint()

            val response =
                client.post("$ws/settings/webhooks/${ep.id}/edit") {
                    append("url", "https://other.example.com/hook")
                    append("description", "Renamed")
                    append("events", "user.deleted")
                    append("events", "login.success")
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$ws/settings/webhooks/${ep.id}", response.headers[HttpHeaders.Location])
            val saved = webhookEndpoints.findById(ep.id!!)!!
            assertEquals("https://other.example.com/hook", saved.url)
            assertEquals("Renamed", saved.description)
            assertEquals(setOf(WebhookEventType.USER_DELETED, WebhookEventType.LOGIN_SUCCESS), saved.events)
            assertEquals("s3cret-value", saved.secret)
            assertEquals(1, auditLogPort.events.count { it.eventType == AuditEventType.ADMIN_WEBHOOK_UPDATED })
        }

    @Test
    fun `edit with a private address is 422 and keeps typed values`() =
        adminTest { client ->
            val ep = endpoint()
            webhookSender.refusal = "The address is private."

            val response =
                client.post("$ws/settings/webhooks/${ep.id}/edit") {
                    append("url", "http://10.0.0.5/hook")
                    append("description", "Typed description")
                    append("events", "user.deleted")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, "The address is private.")
            assertContains(inputTag(html, "url"), """value="http://10.0.0.5/hook"""")
            assertContains(inputTag(html, "description"), """value="Typed description"""")
            assertContains(inputTag(html, "events", "user.deleted"), "checked")
            assertFalse(inputTag(html, "events", "user.created").contains("checked"))
            assertEquals("https://hooks.example.com/kotauth", webhookEndpoints.findById(ep.id!!)!!.url)
        }

    @Test
    fun `a 257-character description is refused on edit`() =
        adminTest { client ->
            val ep = endpoint()

            val response =
                client.post("$ws/settings/webhooks/${ep.id}/edit") {
                    append("url", "https://hooks.example.com/kotauth")
                    append("description", "d".repeat(257))
                    append("events", "user.created")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), "Description must be 256 characters or fewer.")
            assertEquals("Billing hooks", webhookEndpoints.findById(ep.id!!)!!.description)
        }

    @Test
    fun `edit with no events is 422`() =
        adminTest { client ->
            val ep = endpoint()

            val response =
                client.post("$ws/settings/webhooks/${ep.id}/edit") {
                    append("url", "https://hooks.example.com/kotauth")
                    append("description", "")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), "Choose at least one event.")
        }

    @Test
    fun `edit offers no test_ping checkbox and ignores a posted one`() =
        adminTest { client ->
            val ep = endpoint()

            val html = client.get("$ws/settings/webhooks/${ep.id}/edit").bodyAsText()
            assertFalse(html.contains("""value="test.ping""""))

            client.post("$ws/settings/webhooks/${ep.id}/edit") {
                append("url", "https://hooks.example.com/kotauth")
                append("events", "test.ping")
                append("events", "user.created")
            }
            assertEquals(setOf(WebhookEventType.USER_CREATED), webhookEndpoints.findById(ep.id!!)!!.events)
        }
}
