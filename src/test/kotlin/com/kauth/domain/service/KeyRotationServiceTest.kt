package com.kauth.domain.service

import com.kauth.domain.model.AdminActor
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantKey
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeTenantKeyRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private val ACTOR = AdminActor(UserId(1), "root", "10.0.0.1", "ua")

class KeyRotationServiceTest {
    private val tenants = FakeTenantRepository()
    private val keys = FakeTenantKeyRepository()
    private val tokens = FakeTokenPort()
    private val auditLog = FakeAuditLogPort()

    private val svc =
        KeyRotationService(
            tenantKeyRepository = keys,
            tenantRepository = tenants,
            tokenPort = tokens,
            auditLog = auditLog,
        )

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
        )

    private val activeKey =
        TenantKey(
            tenantId = TenantId(1),
            keyId = "acme-original",
            publicKeyPem = "fake-pub",
            privateKeyPem = "fake-priv",
            enabled = true,
            active = true,
        )

    @BeforeTest
    fun setup() {
        tenants.clear()
        keys.clear()
        auditLog.clear()
        tokens.reset()
        tenants.add(tenant)
        keys.add(activeKey)
    }

    // =========================================================================
    // rotate
    // =========================================================================

    @Test
    fun `rotate succeeds and returns new key`() {
        val result = svc.rotate(TenantId(1), ACTOR)
        assertIs<AdminResult.Success<TenantKey>>(result)
        assertTrue(result.value.active)
        assertTrue(result.value.keyId.startsWith("acme-"))
        assertTrue(result.value.keyId != "acme-original")
    }

    @Test
    fun `rotate demotes old key to verification only`() {
        svc.rotate(TenantId(1), ACTOR)
        val oldKey = keys.findByKeyId(TenantId(1), "acme-original")
        assertNotNull(oldKey)
        assertTrue(oldKey.enabled, "Old key should remain enabled for JWKS")
        assertFalse(oldKey.active, "Old key should no longer be the active signing key")
    }

    @Test
    fun `rotate invalidates signing key cache`() {
        svc.rotate(TenantId(1), ACTOR)
        assertEquals(TenantId(1), tokens.cacheInvalidatedForTenant)
    }

    @Test
    fun `rotate records ADMIN_KEY_ROTATED audit event`() {
        svc.rotate(TenantId(1), ACTOR)
        assertTrue(auditLog.hasEvent(AuditEventType.ADMIN_KEY_ROTATED))
    }

    @Test
    fun `rotate fails when tenant not found`() {
        val result = svc.rotate(TenantId(999), ACTOR)
        assertIs<AdminResult.Failure>(result)
    }

    @Test
    fun `rotate fails when no active key exists`() {
        keys.clear()
        keys.add(activeKey.copy(active = false))
        val result = svc.rotate(TenantId(1), ACTOR)
        assertIs<AdminResult.Failure>(result)
    }

    // =========================================================================
    // retireKey
    // =========================================================================

    @Test
    fun `retireKey succeeds for non-active enabled key`() {
        // First rotate so we have an old key to retire
        svc.rotate(TenantId(1), ACTOR)
        val result = svc.retireKey(TenantId(1), "acme-original", ACTOR)
        assertIs<AdminResult.Success<Unit>>(result)
        val retired = keys.findByKeyId(TenantId(1), "acme-original")
        assertNotNull(retired)
        assertFalse(retired.enabled, "Retired key should be disabled")
    }

    @Test
    fun `retireKey fails for active key`() {
        val result = svc.retireKey(TenantId(1), "acme-original", ACTOR)
        assertIs<AdminResult.Failure>(result)
    }

    @Test
    fun `retireKey fails for unknown key`() {
        val result = svc.retireKey(TenantId(1), "nonexistent", ACTOR)
        assertIs<AdminResult.Failure>(result)
    }

    @Test
    fun `retireKey records ADMIN_KEY_RETIRED audit event`() {
        svc.rotate(TenantId(1), ACTOR)
        svc.retireKey(TenantId(1), "acme-original", ACTOR)
        assertTrue(auditLog.hasEvent(AuditEventType.ADMIN_KEY_RETIRED))
        assertEquals("root", auditLog.events.last().details["adminUsername"])
    }

    // =========================================================================
    // Cross-tenant isolation
    // =========================================================================

    @Test
    fun `rotate does not affect keys belonging to a different tenant`() {
        val tenant2 =
            Tenant(id = TenantId(2), slug = "beta", displayName = "Beta Corp", issuerUrl = null)
        tenants.add(tenant2)
        keys.add(
            TenantKey(
                tenantId = TenantId(2),
                keyId = "beta-original",
                publicKeyPem = "pub2",
                privateKeyPem = "priv2",
                enabled = true,
                active = true,
            ),
        )
        svc.rotate(TenantId(1), ACTOR)
        val t2Key = keys.findActiveKey(TenantId(2))
        assertNotNull(t2Key)
        assertEquals("beta-original", t2Key.keyId, "Tenant 2's key should be unaffected")
        assertTrue(t2Key.active)
    }

    @Test
    fun `retireKey from tenant A cannot retire tenant B key`() {
        val tenant2 =
            Tenant(id = TenantId(2), slug = "beta", displayName = "Beta Corp", issuerUrl = null)
        tenants.add(tenant2)
        keys.add(
            TenantKey(
                tenantId = TenantId(2),
                keyId = "beta-key",
                publicKeyPem = "pub2",
                privateKeyPem = "priv2",
                enabled = true,
                active = false,
            ),
        )
        val result = svc.retireKey(TenantId(1), "beta-key", ACTOR)
        assertIs<AdminResult.Failure>(result)
    }

    // =========================================================================
    // Multiple rotations
    // =========================================================================

    @Test
    fun `multiple sequential rotations result in exactly one active key`() {
        svc.rotate(TenantId(1), ACTOR)
        svc.rotate(TenantId(1), ACTOR)
        val allKeys = keys.all().filter { it.tenantId == TenantId(1) }
        val activeKeys = allKeys.filter { it.active }
        assertEquals(1, activeKeys.size, "Only one key should be active after two rotations")
        assertEquals(3, allKeys.size, "Should have original + 2 rotated keys")
    }
}
