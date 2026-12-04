package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.port.ImageRefusal
import com.kauth.domain.port.ThemeRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAssetStore
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeImageProcessor
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import com.kauth.fakes.FakeTransactionRunner
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrandingAssetServiceTest {
    private val acme = TenantId(1)
    private val other = TenantId(2)
    private val tenants =
        FakeTenantRepository().apply {
            add(
                Tenant(
                    id = acme,
                    slug = "acme",
                    displayName = "Acme",
                    issuerUrl = null,
                    securityConfig = SecurityConfig(),
                ),
            )
            add(
                Tenant(
                    id = other,
                    slug = "other",
                    displayName = "Other",
                    issuerUrl = null,
                    securityConfig = SecurityConfig(),
                ),
            )
        }
    private val themes = FakeThemeRepository()
    private val apps = FakeApplicationRepository()
    private val assets = FakeAssetStore()
    private val images = FakeImageProcessor()
    private val auditLog = FakeAuditLogPort()

    private fun workspaceSettings(themeRepository: ThemeRepository = themes) =
        WorkspaceSettingsService(
            tenantRepository = tenants,
            auditLog = auditLog,
            themeRepository = themeRepository,
            assetStore = assets,
        )

    private val applications =
        ApplicationManagementService(apps, tenants, FakePasswordHasher(), auditLog, assetStore = assets)

    private fun service(settings: WorkspaceSettingsService = workspaceSettings()) =
        BrandingAssetService(
            assetStore = assets,
            imageProcessor = images,
            tenantRepository = tenants,
            applicationRepository = apps,
            workspaceSettingsService = settings,
            applicationManagementService = applications,
            transactionRunner = FakeTransactionRunner(assets),
            auditLog = auditLog,
        )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun createApp(tenantId: TenantId): ApplicationId {
        val created =
            applications.createApplication(
                tenantId = tenantId,
                clientId = "app-${tenantId.value}",
                name = "App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://app.example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
            )
        return assertIs<AdminResult.Success<CreatedApplication>>(created).value.application.id
    }

    @Test
    fun `an upload points the logo at the asset path and stores one LOGO row`() {
        val bytes = byteArrayOf(1, 2, 3)

        val result = service().uploadWorkspaceImage("acme", AssetSlot.LOGO, bytes)

        val path = assertIs<AdminResult.Success<String>>(result).value
        assertEquals("/t/acme/assets/${sha256(bytes)}.png", path)
        assertEquals(path, themes.findByTenantId(acme)?.logoUrl)
        val stored = assets.listForTenant(acme)
        assertEquals(1, stored.size)
        assertEquals(AssetSlot.LOGO, stored.single().slot)
    }

    @Test
    fun `uploading again replaces the row with the new bytes`() {
        val svc = service()
        svc.uploadWorkspaceImage("acme", AssetSlot.LOGO, byteArrayOf(1))
        val second = byteArrayOf(2)

        val path = assertIs<AdminResult.Success<String>>(svc.uploadWorkspaceImage("acme", AssetSlot.LOGO, second)).value

        val stored = assets.listForTenant(acme)
        assertEquals(1, stored.size)
        assertEquals(sha256(second), stored.single().sha256)
        assertEquals(path, themes.findByTenantId(acme)?.logoUrl)
    }

    @Test
    fun `saving the theme with a typed https logo URL deletes the LOGO row`() {
        val settings = workspaceSettings()
        service(settings).uploadWorkspaceImage("acme", AssetSlot.LOGO, byteArrayOf(1))
        val theme = themes.findByTenantId(acme)!!

        val saved = settings.updateTheme("acme", theme.copy(logoUrl = "https://cdn.example.com/logo.png"))

        assertIs<AdminResult.Success<TenantTheme>>(saved)
        assertNull(assets.findCurrent(acme, AssetSlot.LOGO, null))
    }

    @Test
    fun `saving the theme unchanged keeps the row`() {
        val settings = workspaceSettings()
        service(settings).uploadWorkspaceImage("acme", AssetSlot.LOGO, byteArrayOf(1))

        assertIs<AdminResult.Success<TenantTheme>>(settings.updateTheme("acme", themes.findByTenantId(acme)!!))

        assertNotNull(assets.findCurrent(acme, AssetSlot.LOGO, null))
    }

    @Test
    fun `removing a workspace image clears the URL and deletes the row`() {
        val svc = service()
        svc.uploadWorkspaceImage("acme", AssetSlot.FAVICON, byteArrayOf(1))

        assertIs<AdminResult.Success<Unit>>(svc.removeWorkspaceImage("acme", AssetSlot.FAVICON))

        assertNull(themes.findByTenantId(acme)?.faviconUrl)
        assertNull(assets.findCurrent(acme, AssetSlot.FAVICON, null))
        assertTrue(auditLog.hasEvent(AuditEventType.BRANDING_IMAGE_REMOVED))
    }

    @Test
    fun `an app icon is not uploaded as a workspace image`() {
        val result = service().uploadWorkspaceImage("acme", AssetSlot.APP_ICON, byteArrayOf(1))

        assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertTrue(assets.listForTenant(acme).isEmpty())
    }

    @Test
    fun `an app icon upload sets the application's icon URL`() {
        val appId = createApp(acme)
        val bytes = byteArrayOf(4, 5)

        val result = service().uploadApplicationIcon(acme, appId, bytes)

        val path = assertIs<AdminResult.Success<String>>(result).value
        assertEquals("/t/acme/assets/${sha256(bytes)}.png", path)
        assertEquals(path, apps.findById(appId)?.iconUrl)
        assertEquals(appId, assets.findCurrent(acme, AssetSlot.APP_ICON, appId)?.applicationId)
    }

    @Test
    fun `removing an app icon clears the URL and deletes the row`() {
        val appId = createApp(acme)
        val svc = service()
        svc.uploadApplicationIcon(acme, appId, byteArrayOf(4))

        assertIs<AdminResult.Success<Unit>>(svc.removeApplicationIcon(acme, appId))

        assertNull(apps.findById(appId)?.iconUrl)
        assertNull(assets.findCurrent(acme, AssetSlot.APP_ICON, appId))
    }

    @Test
    fun `an application from another workspace is not found and nothing is stored`() {
        val foreignApp = createApp(other)

        val result = service().uploadApplicationIcon(acme, foreignApp, byteArrayOf(1))

        assertIs<AdminError.NotFound>(assertIs<AdminResult.Failure>(result).error)
        assertTrue(assets.listForTenant(acme).isEmpty())
        assertTrue(assets.listForTenant(other).isEmpty())
        assertNull(apps.findById(foreignApp)?.iconUrl)
    }

    @Test
    fun `a refused image is a validation failure with its message and nothing is stored`() {
        images.refusal = ImageRefusal.TOO_MANY_PIXELS

        val result = service().uploadWorkspaceImage("acme", AssetSlot.LOGIN_BACKGROUND, byteArrayOf(1))

        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals("This image is too large. Use one under 40 megapixels.", error.message)
        assertTrue(assets.listForTenant(acme).isEmpty())
        assertNull(themes.findByTenantId(acme)?.loginBackgroundUrl)
    }

    @Test
    fun `every refusal maps to its message`() {
        val svc = service()
        assertEquals("Upload a PNG, JPEG or WebP image.", svc.refusalMessage(ImageRefusal.UNSUPPORTED_TYPE))
        assertEquals(
            "This image is too large. Use one under 40 megapixels.",
            svc.refusalMessage(ImageRefusal.TOO_MANY_PIXELS),
        )
        assertEquals(
            "We couldn't read this image. Try saving it as PNG or JPEG.",
            svc.refusalMessage(ImageRefusal.UNREADABLE),
        )
    }

    @Test
    fun `an upload records BRANDING_IMAGE_UPLOADED with the slot`() {
        service().uploadWorkspaceImage("acme", AssetSlot.LOGO, byteArrayOf(1))

        val event = auditLog.events.single { it.eventType == AuditEventType.BRANDING_IMAGE_UPLOADED }
        assertEquals("LOGO", event.details["slot"])
        assertEquals(acme, event.tenantId)
    }

    @Test
    fun `when the URL update fails the new row is rolled back`() {
        val failing =
            object : ThemeRepository {
                override fun findByTenantId(tenantId: TenantId): TenantTheme? = null

                override fun upsert(
                    tenantId: TenantId,
                    theme: TenantTheme,
                ): TenantTheme = throw IllegalStateException("database is down")
            }
        val svc = service(workspaceSettings(themeRepository = failing))

        assertFailsWith<IllegalStateException> { svc.uploadWorkspaceImage("acme", AssetSlot.LOGO, byteArrayOf(1)) }

        assertTrue(assets.listForTenant(acme).isEmpty())
        assertTrue(auditLog.events.none { it.eventType == AuditEventType.BRANDING_IMAGE_UPLOADED })
    }

    @Test
    fun `the logo field set to the favicon's current path is refused and both rows survive`() {
        val settings = workspaceSettings()
        val svc = service(settings)
        val logo =
            assertIs<AdminResult.Success<String>>(svc.uploadWorkspaceImage("acme", AssetSlot.LOGO, byteArrayOf(1)))
        val favicon =
            assertIs<AdminResult.Success<String>>(svc.uploadWorkspaceImage("acme", AssetSlot.FAVICON, byteArrayOf(2)))
        val theme = themes.findByTenantId(acme)!!

        val result = settings.updateTheme("acme", theme.copy(logoUrl = favicon.value))

        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals("Upload the image to this slot.", error.message)
        assertEquals(logo.value, themes.findByTenantId(acme)?.logoUrl)
        assertNotNull(assets.findCurrent(acme, AssetSlot.LOGO, null))
        assertNotNull(assets.findCurrent(acme, AssetSlot.FAVICON, null))
    }

    @Test
    fun `when the URL update is refused the previous row survives and the URL is unchanged`() {
        val settings = workspaceSettings()
        val svc = service(settings)
        val first =
            assertIs<AdminResult.Success<String>>(svc.uploadWorkspaceImage("acme", AssetSlot.LOGO, byteArrayOf(1)))
        val before = assets.findCurrent(acme, AssetSlot.LOGO, null)
        // A stored value the theme validation now refuses makes the next setUrl fail.
        themes.upsert(acme, themes.findByTenantId(acme)!!.copy(accentColor = "not-a-colour"))

        val result = svc.uploadWorkspaceImage("acme", AssetSlot.LOGO, byteArrayOf(9))

        assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals(before, assets.findCurrent(acme, AssetSlot.LOGO, null))
        assertEquals(1, assets.listForTenant(acme).size)
        assertEquals(first.value, themes.findByTenantId(acme)?.logoUrl)
    }

    @Test
    fun `deleting an application releases its icon row`() {
        val appId = createApp(acme)
        service().uploadApplicationIcon(acme, appId, byteArrayOf(4))

        assertIs<AdminResult.Success<Unit>>(applications.deleteApplication(appId, acme))

        assertNull(assets.findCurrent(acme, AssetSlot.APP_ICON, appId))
    }
}
