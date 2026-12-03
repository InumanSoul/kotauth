package com.kauth.domain.service

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.BotCheckPatch
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeTenantRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BotCheckSettingsServiceTest {
    private val tenants = FakeTenantRepository()
    private val audit = FakeAuditLogPort()
    private val service = BotCheckSettingsService(tenants, audit)
    private val id = TenantId(1)

    private fun seed(botCheck: BotCheckConfig = BotCheckConfig()) =
        tenants.add(
            Tenant(
                id = id,
                slug = "acme",
                displayName = "Acme",
                issuerUrl = null,
                theme = TenantTheme.DEFAULT,
                botCheck = botCheck,
            ),
        )

    private fun stored() = tenants.findById(id)!!.botCheck

    @Test
    fun `turning the check on with both keys saves it and records an audit event`() {
        seed()

        val result = service.update(id, BotCheckPatch(enabled = true, siteKey = " site ", secretKey = "secret"))

        assertIs<AdminResult.Success<Tenant>>(result)
        assertEquals(BotCheckConfig(enabled = true, siteKey = "site", secretKey = "secret"), stored())
        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_BOT_CHECK_UPDATED, event.eventType)
        assertEquals("true", event.details["secretKeyChanged"])
        assertFalse(event.details.values.any { it.contains("secret") && it != "true" }, "no key in the audit trail")
    }

    @Test
    fun `turning the check on without keys is refused`() {
        seed()

        val result = service.update(id, BotCheckPatch(enabled = true, siteKey = "site"))

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
        assertEquals(BotCheckConfig(), stored())
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `a blank secret keeps the stored one`() {
        seed(BotCheckConfig(enabled = true, siteKey = "site", secretKey = "secret"))

        service.update(id, BotCheckPatch(secretKey = "  ", failOpen = true))

        assertEquals("secret", stored().secretKey)
        assertTrue(stored().failOpen)
        assertEquals("false", audit.events.single().details["secretKeyChanged"])
    }

    @Test
    fun `an empty site key clears it`() {
        seed(BotCheckConfig(siteKey = "site", secretKey = "secret"))

        service.update(id, BotCheckPatch(siteKey = ""))

        assertNull(stored().siteKey)
    }

    @Test
    fun `clearing the site key of an enabled check is refused`() {
        seed(BotCheckConfig(enabled = true, siteKey = "site", secretKey = "secret"))

        assertIs<AdminResult.Failure>(service.update(id, BotCheckPatch(siteKey = "")))
        assertEquals("site", stored().siteKey)
    }

    @Test
    fun `an over-long key is refused`() {
        seed()

        val result = service.update(id, BotCheckPatch(siteKey = "x".repeat(256)))

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
    }

    @Test
    fun `a patch that changes nothing writes nothing`() {
        seed(BotCheckConfig(siteKey = "site", secretKey = "secret"))

        assertIs<AdminResult.Success<Tenant>>(service.update(id, BotCheckPatch(siteKey = "site", secretKey = "")))
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `an unknown workspace is not found`() {
        val result = service.update(TenantId(99), BotCheckPatch(enabled = false))

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.NotFound>(result.error)
    }
}
