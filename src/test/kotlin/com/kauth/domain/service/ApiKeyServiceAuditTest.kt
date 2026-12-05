package com.kauth.domain.service

import com.kauth.domain.model.AdminActor
import com.kauth.domain.model.ApiKeyActor
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeTenantRepository
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiKeyServiceAuditTest {
    private val apiKeys = FakeApiKeyRepository()
    private val tenants = FakeTenantRepository()
    private val audit = FakeAuditLogPort()
    private val svc = ApiKeyService(apiKeys, tenants, audit)

    private val acme = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme", issuerUrl = null)
    private val other = Tenant(id = TenantId(2), slug = "other", displayName = "Other", issuerUrl = null)
    private val admin = AdminActor(UserId(7), "root", "10.0.0.1", "agent")
    private val keyActor = ApiKeyActor(9, "ci", "10.0.0.2", "curl")

    @BeforeTest
    fun setup() {
        apiKeys.clear()
        tenants.clear()
        audit.clear()
        tenants.add(acme)
        tenants.add(other)
    }

    private fun create(
        tenant: Tenant = acme,
        name: String = "Pipeline",
    ) = (
        svc.create(tenant.id, name, listOf(ApiScope.USERS_READ, ApiScope.USERS_WRITE), actor = admin)
            as ApiKeyResult.Success
    ).value

    @Test
    fun `create, revoke, delete and dialect change each record one event with the actor`() {
        val created = create()
        val id = created.apiKey.id!!
        assertIs<ApiKeyResult.Success<Unit>>(svc.updateScimDialect(id, acme.id, "okta", keyActor))
        assertIs<ApiKeyResult.Success<Unit>>(svc.revoke(id, acme.id, admin))
        assertIs<ApiKeyResult.Success<Unit>>(svc.delete(id, acme.id, keyActor))

        assertEquals(
            listOf(
                AuditEventType.ADMIN_API_KEY_CREATED,
                AuditEventType.ADMIN_API_KEY_UPDATED,
                AuditEventType.ADMIN_API_KEY_REVOKED,
                AuditEventType.ADMIN_API_KEY_DELETED,
            ),
            audit.events.map { it.eventType },
        )
        val (c, u, r, d) = audit.events
        assertEquals("root", c.details["adminUsername"])
        assertEquals("Pipeline", c.details["keyName"])
        assertEquals(id.toString(), c.details["keyId"])
        assertEquals(created.apiKey.keyPrefix, c.details["keyPrefix"])
        assertEquals(ApiScope.USERS_READ + "," + ApiScope.USERS_WRITE, c.details["scopes"])
        assertEquals("10.0.0.1", c.ipAddress)
        assertNull(c.userId)
        assertEquals("okta", u.details["scimDialect"])
        assertEquals("9", u.details["apiKeyId"])
        assertEquals("ci", u.details["apiKeyName"])
        assertEquals("Pipeline", u.details["keyName"])
        assertEquals("root", r.details["adminUsername"])
        assertEquals("curl", d.userAgent)
        audit.events.forEach { assertEquals(acme.id, it.tenantId) }
    }

    @Test
    fun `no event carries the raw key or its hash`() {
        val created = create()
        val id = created.apiKey.id!!
        svc.updateScimDialect(id, acme.id, "okta", admin)
        svc.revoke(id, acme.id, admin)
        svc.delete(id, acme.id, admin)

        val values = audit.events.flatMap { it.details.values + it.details.keys }
        assertTrue(audit.events.isNotEmpty())
        assertFalse(values.any { created.rawKey in it || created.apiKey.keyHash in it })
        assertFalse(values.any { it == created.rawKey || it == created.apiKey.keyHash })
    }

    @Test
    fun `a revoke for another workspace's key records nothing`() {
        val id = create(other).apiKey.id!!
        audit.clear()

        assertIs<ApiKeyResult.Failure>(svc.revoke(id, acme.id, admin))
        assertIs<ApiKeyResult.Failure>(svc.delete(id, acme.id, admin))
        assertIs<ApiKeyResult.Failure>(svc.updateScimDialect(id, acme.id, "okta", admin))
        assertIs<ApiKeyResult.Failure>(svc.revoke(9999, acme.id, admin))

        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `a rejected create records nothing`() {
        svc.create(acme.id, " ", listOf(ApiScope.USERS_READ), actor = admin)
        assertTrue(audit.events.isEmpty())
    }
}
