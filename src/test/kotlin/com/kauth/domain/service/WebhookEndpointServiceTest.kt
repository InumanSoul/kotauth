package com.kauth.domain.service

import com.kauth.domain.model.AdminActor
import com.kauth.domain.model.AuditCategory
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.categories
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebhookEndpointServiceTest {
    private val endpoints = FakeWebhookEndpointRepository()
    private val audit = FakeAuditLogPort()
    private val sender = FakeWebhookSender()
    private var now: Instant = Instant.parse("2026-12-08T10:00:00Z")
    private val svc = WebhookEndpointService(endpoints, audit, sender, clock = { now })

    private val tenant = TenantId(1)
    private val other = TenantId(2)
    private val admin = AdminActor(UserId(7), "admin", ipAddress = "10.0.0.1", userAgent = "test")

    @BeforeTest
    fun setup() {
        endpoints.clear()
        audit.clear()
        sender.clear()
    }

    private fun created(
        url: String = "https://hooks.example.com/x",
        events: Set<WebhookEventType> = setOf(WebhookEventType.USER_CREATED),
        description: String = "Billing",
        tenantId: TenantId = tenant,
    ): WebhookResult.Success =
        assertIs<WebhookResult.Success>(svc.create(tenantId, url, events, description, actor = null)).also {
            audit.clear()
        }

    private fun AuditEvent.assertNoSecretIn(vararg secrets: String) =
        details.values.forEach { value -> secrets.forEach { assertFalse(it in value, "audit details leak $it") } }

    // -------------------------------------------------------------------------
    // create — validation (moved from WebhookService)
    // -------------------------------------------------------------------------

    @Test
    fun `create refuses a blank URL, a non-http scheme, an over-long URL and a refused address`() {
        val events = setOf(WebhookEventType.USER_CREATED)
        val blank = assertIs<WebhookResult.Failure>(svc.create(tenant, "  ", events, "", null))
        assertTrue("blank" in blank.error)
        val ftp = assertIs<WebhookResult.Failure>(svc.create(tenant, "ftp://example.com/h", events, "", null))
        assertTrue("http" in ftp.error)
        val long = "https://example.com/" + "a".repeat(2040)
        assertTrue("2048" in assertIs<WebhookResult.Failure>(svc.create(tenant, long, events, "", null)).error)
        sender.refusal = "The host resolves to a private address."
        val refused = assertIs<WebhookResult.Failure>(svc.create(tenant, "https://internal/h", events, "", null))
        assertEquals(sender.refusal, refused.error)

        assertTrue(endpoints.findByTenantId(tenant).isEmpty())
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `create returns the endpoint and a 64-hex plaintext secret`() {
        val result =
            svc.create(
                tenant,
                "http://localhost:8080/hook",
                setOf(WebhookEventType.USER_CREATED, WebhookEventType.USER_DELETED),
                "Test hook",
                null,
            )

        val success = assertIs<WebhookResult.Success>(result)
        assertNotNull(success.endpoint.id)
        assertEquals("Test hook", success.endpoint.description)
        assertTrue(success.endpoint.enabled)
        assertTrue(Regex("[0-9a-f]{64}").matches(success.plaintextSecret))
    }

    @Test
    fun `create records ADMIN_WEBHOOK_CREATED with host but not the full URL or secret`() {
        val result =
            svc.create(
                tenant,
                "https://user:pw@hooks.example.com/x?token=t",
                setOf(WebhookEventType.USER_CREATED),
                "Billing",
                admin,
            )
        val success = assertIs<WebhookResult.Success>(result)

        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_WEBHOOK_CREATED, event.eventType)
        assertEquals(tenant, event.tenantId)
        assertEquals("https://hooks.example.com", event.details["host"])
        assertEquals(success.endpoint.id.toString(), event.details["endpointId"])
        assertEquals("Billing", event.details["description"])
        assertEquals("admin", event.details["adminUsername"])
        assertEquals("10.0.0.1", event.ipAddress)
        event.assertNoSecretIn("pw", "token", success.plaintextSecret)
    }

    @Test
    fun `list and find are scoped to the workspace`() {
        val mine = created().endpoint
        created(tenantId = other)

        assertEquals(listOf(mine.id), svc.list(tenant).map { it.id })
        assertNotNull(svc.find(tenant, mine.id!!))
        assertNull(svc.find(other, mine.id))
    }

    // -------------------------------------------------------------------------
    // update
    // -------------------------------------------------------------------------

    @Test
    fun `update validates like create and records the changed events`() {
        val id = created().endpoint.id!!
        val events = setOf(WebhookEventType.LOGIN_FAILED, WebhookEventType.USER_DELETED)

        assertIs<WebhookEndpointResult.Invalid>(svc.update(tenant, id, " ", events, "x", admin))
        assertIs<WebhookEndpointResult.Invalid>(svc.update(tenant, id, "ftp://a.com/h", events, "x", admin))
        val long = "https://example.com/" + "a".repeat(2040)
        assertIs<WebhookEndpointResult.Invalid>(svc.update(tenant, id, long, events, "x", admin))
        sender.refusal = "Refused."
        val refused =
            assertIs<WebhookEndpointResult.Invalid>(svc.update(tenant, id, "https://b.com/h", events, "", admin))
        assertEquals("Refused.", refused.error)
        sender.refusal = null
        assertTrue(audit.events.isEmpty())

        val result = svc.update(tenant, id, "https://other.example.com:8443/new?k=v", events, "Renamed", admin)

        val updated = assertIs<WebhookEndpointResult.Success>(result).endpoint
        assertEquals("https://other.example.com:8443/new?k=v", updated.url)
        assertEquals(events, updated.events)
        assertEquals("Renamed", updated.description)
        assertEquals(updated, endpoints.findById(id, tenant)!!.copy(createdAt = updated.createdAt))
        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_WEBHOOK_UPDATED, event.eventType)
        assertEquals("https://other.example.com:8443", event.details["host"])
        assertEquals("Renamed", event.details["description"])
        assertEquals(id.toString(), event.details["endpointId"])
        assertEquals("login.failed,user.deleted", event.details["events"])
    }

    @Test
    fun `update with no events is Invalid`() {
        val id = created().endpoint.id!!

        val result = svc.update(tenant, id, "https://hooks.example.com/x", emptySet(), "", admin)

        assertEquals("Choose at least one event.", assertIs<WebhookEndpointResult.Invalid>(result).error)
        assertEquals(setOf(WebhookEventType.USER_CREATED), endpoints.findById(id, tenant)!!.events)
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `update keeps the secrets and the enabled flag`() {
        val before = created().endpoint
        svc.setEnabled(tenant, before.id!!, false, admin)

        svc.update(tenant, before.id, "https://hooks.example.com/y", before.events, "", admin)

        val after = endpoints.findById(before.id, tenant)!!
        assertEquals(before.secret, after.secret)
        assertFalse(after.enabled)
    }

    @Test
    fun `an edit leaves a concurrent disable alone`() {
        val before = created().endpoint
        endpoints.beforeUpdate = { endpoints.setEnabled(before.id!!, tenant, false) }

        val result = svc.update(tenant, before.id!!, "https://hooks.example.com/y", before.events, "Renamed", admin)

        assertIs<WebhookEndpointResult.Success>(result)
        val after = endpoints.findById(before.id, tenant)!!
        assertEquals("Renamed", after.description)
        assertFalse(after.enabled)
    }

    @Test
    fun `a 257-character description is refused`() {
        val events = setOf(WebhookEventType.USER_CREATED)
        val long = "d".repeat(257)

        val create = assertIs<WebhookResult.Failure>(svc.create(tenant, "https://hooks.example.com/x", events, long))
        assertEquals("Description must be 256 characters or fewer.", create.error)
        assertTrue(endpoints.findByTenantId(tenant).isEmpty())

        val ep = created().endpoint
        val update = assertIs<WebhookEndpointResult.Invalid>(svc.update(tenant, ep.id!!, ep.url, events, long, admin))
        assertEquals("Description must be 256 characters or fewer.", update.error)
        assertEquals("Billing", endpoints.findById(ep.id, tenant)!!.description)
        assertTrue(audit.events.isEmpty())
        assertIs<WebhookResult.Success>(svc.create(tenant, ep.url, events, "d".repeat(256)))
    }

    // -------------------------------------------------------------------------
    // setEnabled / delete
    // -------------------------------------------------------------------------

    @Test
    fun `setEnabled false records DISABLED and true records ENABLED`() {
        val id = created().endpoint.id!!

        val disabled = svc.setEnabled(tenant, id, false, admin)

        assertFalse(assertIs<WebhookEndpointResult.Success>(disabled).endpoint.enabled)
        assertFalse(endpoints.findById(id, tenant)!!.enabled)
        assertEquals(AuditEventType.ADMIN_WEBHOOK_DISABLED, audit.events.single().eventType)
        assertEquals("https://hooks.example.com", audit.events.single().details["host"])

        svc.setEnabled(tenant, id, true, admin)

        assertTrue(endpoints.findById(id, tenant)!!.enabled)
        assertEquals(AuditEventType.ADMIN_WEBHOOK_ENABLED, audit.events.last().eventType)
    }

    @Test
    fun `setEnabled to the current state changes and records nothing`() {
        val id = created().endpoint.id!!

        assertIs<WebhookEndpointResult.Success>(svc.setEnabled(tenant, id, true, admin))

        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `delete removes the endpoint and records DELETED`() {
        val endpoint = created().endpoint

        assertIs<WebhookEndpointResult.Success>(svc.delete(tenant, endpoint.id!!, admin))

        assertNull(endpoints.findById(endpoint.id, tenant))
        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_WEBHOOK_DELETED, event.eventType)
        assertEquals("Billing", event.details["description"])
        assertEquals("https://hooks.example.com", event.details["host"])
    }

    // -------------------------------------------------------------------------
    // regenerateSecret
    // -------------------------------------------------------------------------

    @Test
    fun `regenerateSecret keeps the old secret as previous for 24 h and records neither secret`() {
        val original = created()
        val id = original.endpoint.id!!

        val result = assertIs<WebhookSecretResult.Success>(svc.regenerateSecret(tenant, id, admin))

        assertTrue(Regex("[0-9a-f]{64}").matches(result.plaintextSecret))
        assertNotEquals(original.plaintextSecret, result.plaintextSecret)
        val stored = endpoints.findById(id, tenant)!!
        assertEquals(result.plaintextSecret, stored.secret)
        assertEquals(original.plaintextSecret, stored.previousSecret)
        assertEquals(now.plus(WebhookService.SECRET_OVERLAP), stored.previousSecretExpiresAt)
        assertEquals(Instant.parse("2026-12-09T10:00:00Z"), stored.previousSecretExpiresAt)
        assertEquals(stored, result.endpoint)

        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_WEBHOOK_SECRET_REGENERATED, event.eventType)
        assertEquals(id.toString(), event.details["endpointId"])
        assertEquals("admin", event.details["adminUsername"])
        event.assertNoSecretIn(original.plaintextSecret, result.plaintextSecret)
    }

    @Test
    fun `regenerating twice drops the oldest secret`() {
        val original = created()
        val id = original.endpoint.id!!
        val first = assertIs<WebhookSecretResult.Success>(svc.regenerateSecret(tenant, id, admin))
        now = now.plusSeconds(3600)

        val second = assertIs<WebhookSecretResult.Success>(svc.regenerateSecret(tenant, id, admin))

        val stored = endpoints.findById(id, tenant)!!
        assertEquals(second.plaintextSecret, stored.secret)
        assertEquals(first.plaintextSecret, stored.previousSecret)
        assertEquals(now.plus(WebhookService.SECRET_OVERLAP), stored.previousSecretExpiresAt)
        assertTrue(listOf(stored.secret, stored.previousSecret).none { it == original.plaintextSecret })
    }

    // -------------------------------------------------------------------------
    // Workspace scoping and recordAction
    // -------------------------------------------------------------------------

    @Test
    fun `every operation on another workspace's endpoint is NotFound and records nothing`() {
        val theirs = created(tenantId = other).endpoint
        val id = theirs.id!!
        val events = setOf(WebhookEventType.LOGIN_SUCCESS)

        assertEquals(WebhookEndpointResult.NotFound, svc.update(tenant, id, "https://a.com/h", events, "", admin))
        assertEquals(WebhookEndpointResult.NotFound, svc.setEnabled(tenant, id, false, admin))
        assertEquals(WebhookEndpointResult.NotFound, svc.delete(tenant, id, admin))
        assertEquals(WebhookSecretResult.NotFound, svc.regenerateSecret(tenant, id, admin))
        assertEquals(WebhookEndpointResult.NotFound, svc.update(tenant, 9999, "https://a.com/h", events, "", admin))

        assertEquals(theirs, endpoints.findById(id, other))
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `recordAction names the endpoint and adds the extra details`() {
        val endpoint = created(description = "").endpoint

        svc.recordAction(tenant, endpoint, AuditEventType.ADMIN_WEBHOOK_TEST_SENT, admin, mapOf("deliveryId" to "5"))

        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_WEBHOOK_TEST_SENT, event.eventType)
        assertEquals("5", event.details["deliveryId"])
        assertEquals("https://hooks.example.com", event.details["host"])
        assertFalse("description" in event.details, "a blank description is left out")
    }

    @Test
    fun `an endpoint whose URL has no parseable host is audited without a host`() {
        val endpoint = created(url = "https://my_hooks.example.com/x").endpoint

        svc.delete(tenant, endpoint.id!!, admin)

        assertFalse("host" in audit.events.single().details)
    }

    @Test
    fun `every webhook audit type is an admin change`() {
        listOf(
            AuditEventType.ADMIN_WEBHOOK_CREATED,
            AuditEventType.ADMIN_WEBHOOK_UPDATED,
            AuditEventType.ADMIN_WEBHOOK_ENABLED,
            AuditEventType.ADMIN_WEBHOOK_DISABLED,
            AuditEventType.ADMIN_WEBHOOK_DELETED,
            AuditEventType.ADMIN_WEBHOOK_SECRET_REGENERATED,
            AuditEventType.ADMIN_WEBHOOK_TEST_SENT,
            AuditEventType.ADMIN_WEBHOOK_DELIVERY_RETRIED,
        ).forEach { assertEquals(setOf(AuditCategory.ADMIN), it.categories, it.name) }
    }
}
