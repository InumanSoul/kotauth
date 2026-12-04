package com.kauth.domain.service

import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantEmailBranding
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeTenantEmailBrandingRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class WorkspaceSettingsServiceThemeTest {
    private val tenants = FakeTenantRepository()
    private val themes = FakeThemeRepository()
    private val auditLog = FakeAuditLogPort()

    private val svc =
        WorkspaceSettingsService(
            tenantRepository = tenants,
            auditLog = auditLog,
            themeRepository = themes,
        )

    @BeforeTest
    fun setup() {
        tenants.clear()
        themes.clear()
        auditLog.clear()
        tenants.add(
            Tenant(
                id = TenantId(1),
                slug = "acme",
                displayName = "Acme",
                issuerUrl = null,
                securityConfig = SecurityConfig(),
            ),
        )
    }

    @Test
    fun `updateTheme rejects malicious color`() {
        val result = svc.updateTheme("acme", TenantTheme.DEFAULT.copy(accentColor = "#fff; injection }"))
        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
    }

    @Test
    fun `updateTheme rejects malicious fontFamily`() {
        val result = svc.updateTheme("acme", TenantTheme.DEFAULT.copy(fontFamily = "Inter}; expression()"))
        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
    }

    @Test
    fun `updateTheme rejects malicious borderRadius`() {
        val result = svc.updateTheme("acme", TenantTheme.DEFAULT.copy(borderRadius = "8px; evil"))
        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
    }

    @Test
    fun `updateTheme rejects javascript scheme in logoUrl`() {
        val result = svc.updateTheme("acme", TenantTheme.DEFAULT.copy(logoUrl = "javascript:alert(1)"))
        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
    }

    @Test
    fun `updateTheme accepts a valid theme and persists it`() {
        val theme =
            TenantTheme.DEFAULT.copy(
                accentColor = "#0A6EBD",
                logoUrl = "https://cdn.example.com/logo.svg",
                defaultLocale = "en-US",
            )
        val result = svc.updateTheme("acme", theme)
        assertIs<AdminResult.Success<TenantTheme>>(result)
        assertEquals("#0A6EBD", result.value.accentColor)
    }

    @Test
    fun `updateTheme refuses an asset path from another workspace in any image field`() {
        val foreign = "/t/other/assets/${"a".repeat(64)}.png"
        listOf(
            TenantTheme.DEFAULT.copy(logoUrl = foreign),
            TenantTheme.DEFAULT.copy(faviconUrl = foreign),
            TenantTheme.DEFAULT.copy(loginBackgroundUrl = foreign),
        ).forEach { theme ->
            val result = svc.updateTheme("acme", theme)
            val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
            assertEquals("Use an image uploaded to this workspace.", error.message)
        }
    }

    @Test
    fun `updateTheme refuses a typed asset path of this workspace that no slot holds`() {
        val own = "/t/acme/assets/${"a".repeat(64)}.png"

        val result = svc.updateTheme("acme", TenantTheme.DEFAULT.copy(logoUrl = own))

        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals("Upload the image to this slot.", error.message)
        assertNull(themes.findByTenantId(TenantId(1)))
    }

    @Test
    fun `updateEmailBranding refuses an asset path as the email logo`() {
        val emailBranding = FakeTenantEmailBrandingRepository()
        val service =
            WorkspaceSettingsService(tenants, auditLog, themes, emailBrandingRepository = emailBranding)
        val logo = "/t/acme/assets/${"a".repeat(64)}.png"

        val result =
            service.updateEmailBranding(
                "acme",
                TenantEmailBranding(tenantId = TenantId(1), brandLogoUrl = logo),
            )

        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals("Leave this empty to use the uploaded workspace logo.", error.message)
        assertNull(emailBranding.findByTenantId(TenantId(1)))
        val https = TenantEmailBranding(tenantId = TenantId(1), brandLogoUrl = "https://cdn.example.com/mail-logo.png")
        assertIs<AdminResult.Success<TenantEmailBranding>>(service.updateEmailBranding("acme", https))
    }

    @Test
    fun `updateEmailBranding keeps a stored asset path on an unchanged save but refuses changing to one`() {
        val emailBranding = FakeTenantEmailBrandingRepository()
        val service =
            WorkspaceSettingsService(tenants, auditLog, themes, emailBrandingRepository = emailBranding)
        val stored = "/t/acme/assets/${"a".repeat(64)}.png"
        emailBranding.upsert(TenantEmailBranding(tenantId = TenantId(1), brandLogoUrl = stored))

        val unchanged =
            service.updateEmailBranding(
                "acme",
                TenantEmailBranding(tenantId = TenantId(1), brandLogoUrl = stored, supportEmail = "help@acme.test"),
            )
        assertIs<AdminResult.Success<TenantEmailBranding>>(unchanged)
        assertEquals(stored, emailBranding.findByTenantId(TenantId(1))?.brandLogoUrl)

        val other = "/t/acme/assets/${"b".repeat(64)}.png"
        val changed =
            service.updateEmailBranding("acme", TenantEmailBranding(tenantId = TenantId(1), brandLogoUrl = other))
        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(changed).error)
        assertEquals("Leave this empty to use the uploaded workspace logo.", error.message)
        assertEquals(stored, emailBranding.findByTenantId(TenantId(1))?.brandLogoUrl)
    }
}
