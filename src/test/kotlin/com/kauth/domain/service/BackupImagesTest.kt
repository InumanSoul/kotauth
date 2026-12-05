package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Asset
import com.kauth.domain.model.AssetFormat
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.BackupExportV1
import com.kauth.domain.model.EmailBrandingBackup
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.IMAGE_MAX_BYTES
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.assetPath
import com.kauth.domain.port.ImageRefusal
import com.kauth.domain.util.sha256Hex
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAssetStore
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakeImageProcessor
import com.kauth.fakes.FakePortalConfigRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeTenantClaimMapperRepository
import com.kauth.fakes.FakeTenantEmailBrandingRepository
import com.kauth.fakes.FakeTenantKeyRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import com.kauth.fakes.FakeTransactionRunner
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Uploaded images travel inside a backup and come back under the destination workspace's slug. */
class BackupImagesTest {
    private val sourceTenants = FakeTenantRepository()
    private val sourceApps = FakeApplicationRepository()
    private val sourceAssets = FakeAssetStore()

    private val destTenants = FakeTenantRepository()
    private val destApps = FakeApplicationRepository()
    private val destThemes = FakeThemeRepository()
    private val destAssets = FakeAssetStore()
    private val destEmailBranding = FakeTenantEmailBrandingRepository()
    private val destProcessor = FakeImageProcessor().apply { transform = { it + "-reprocessed".toByteArray() } }

    private val logoBytes = "logo-bytes".toByteArray()
    private val iconBytes = "icon-bytes".toByteArray()
    private lateinit var logoPath: String
    private lateinit var iconPath: String

    private fun exporter() =
        BackupExporterService(
            tenantRepository = sourceTenants,
            userRepository = FakeUserRepository(),
            applicationRepository = sourceApps,
            roleRepository = FakeRoleRepository(),
            groupRepository = FakeGroupRepository(),
            claimMapperRepository = FakeTenantClaimMapperRepository(),
            identityProviderRepository = FakeIdentityProviderRepository(),
            tenantKeyRepository = FakeTenantKeyRepository(),
            userAttributeRepository = FakeUserAttributeRepository(),
            auditLogRepository = null,
            assetStore = sourceAssets,
        )

    private fun importer() =
        BackupImporterService(
            tenantRepository = destTenants,
            userRepository = FakeUserRepository(),
            applicationRepository = destApps,
            roleRepository = FakeRoleRepository(),
            groupRepository = FakeGroupRepository(),
            claimMapperRepository = FakeTenantClaimMapperRepository(),
            identityProviderRepository = FakeIdentityProviderRepository(),
            tenantKeyRepository = FakeTenantKeyRepository(),
            themeRepository = destThemes,
            portalConfigRepository = FakePortalConfigRepository(),
            userAttributeRepository = FakeUserAttributeRepository(),
            emailBrandingRepository = destEmailBranding,
            auditLogPort = null,
            transactionRunner = FakeTransactionRunner(destTenants, destAssets),
            assetStore = destAssets,
            imageProcessor = destProcessor,
        )

    private fun asset(
        tenantId: TenantId,
        slot: AssetSlot,
        appId: ApplicationId?,
        bytes: ByteArray,
    ) = Asset(
        tenantId = tenantId,
        applicationId = appId,
        slot = slot,
        format = AssetFormat.PNG,
        sha256 = sha256Hex(bytes),
        bytes = bytes,
        width = 10,
        height = 10,
        createdAt = Instant.EPOCH,
    )

    @BeforeTest
    fun setup() {
        val tenant = sourceTenants.add(Tenant(id = TenantId(0), slug = "acme", displayName = "Acme", issuerUrl = null))
        val app =
            sourceApps.add(
                Application(
                    id = ApplicationId(0),
                    tenantId = tenant.id,
                    clientId = "acme-web",
                    name = "Acme Web",
                    description = null,
                    accessType = AccessType.PUBLIC,
                    enabled = true,
                    redirectUris = listOf("https://acme.example.com/cb"),
                    grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
                ),
            )
        val logo = sourceAssets.replace(asset(tenant.id, AssetSlot.LOGO, null, logoBytes))
        val icon = sourceAssets.replace(asset(tenant.id, AssetSlot.APP_ICON, app.id, iconBytes))
        logoPath = assetPath("acme", logo)
        iconPath = assetPath("acme", icon)
        sourceTenants.update(tenant.copy(theme = TenantTheme.DEFAULT.copy(logoUrl = logoPath)))
        sourceApps.add(app.copy(iconUrl = iconPath))
    }

    private fun exportAcme(): BackupExportV1 =
        assertIs<BackupResult.Success<BackupExportV1>>(
            exporter().export("acme", ExportOptions(), kotauthVersion = "test", currentSchemaVersion = 1),
        ).value

    private fun import(export: BackupExportV1) =
        importer().import(export, newSlug = "acme-new", currentSchemaVersion = 1)

    @Test
    fun `a logo and an app icon survive a round trip under the new slug`() {
        val summary = assertIs<BackupResult.Success<ImportSummary>>(import(exportAcme())).value
        val tenant = destTenants.findBySlug("acme-new")!!
        val app = destApps.findByTenantId(tenant.id).single()

        val logo = destAssets.findCurrent(tenant.id, AssetSlot.LOGO, null)!!
        val icon = destAssets.findCurrent(tenant.id, AssetSlot.APP_ICON, app.id)!!
        assertEquals(sha256Hex(logoBytes + "-reprocessed".toByteArray()), logo.sha256)
        assertEquals(sha256Hex(iconBytes + "-reprocessed".toByteArray()), icon.sha256)
        assertEquals("/t/acme-new/assets/${logo.sha256}.png", destThemes.findByTenantId(tenant.id)!!.logoUrl)
        assertEquals("/t/acme-new/assets/${icon.sha256}.png", app.iconUrl)
        assertTrue(summary.clearedImageUrls.isEmpty())
    }

    @Test
    fun `an asset path in the email logo is cleared on restore and noted`() {
        val export = exportAcme()
        val withEmailLogo =
            export.copy(
                tenant =
                    export.tenant.copy(
                        emailBranding = EmailBrandingBackup(brandName = "Acme", brandLogoUrl = logoPath),
                    ),
            )

        val summary = assertIs<BackupResult.Success<ImportSummary>>(import(withEmailLogo)).value
        val tenant = destTenants.findBySlug("acme-new")!!

        val branding = destEmailBranding.findByTenantId(tenant.id)!!
        assertNull(branding.brandLogoUrl)
        assertEquals("Acme", branding.brandName)
        assertEquals(listOf("email brandLogoUrl: $logoPath"), summary.clearedImageUrls)
    }

    @Test
    fun `a backup without images imports unchanged`() {
        val export = exportAcme()
        val plain =
            export.copy(
                tenant = export.tenant.copy(assets = emptyList(), theme = export.tenant.theme.copy(logoUrl = null)),
                applications = export.applications.map { it.copy(iconUrl = "https://cdn.example.com/i.png") },
            )

        val summary = assertIs<BackupResult.Success<ImportSummary>>(import(plain)).value
        val tenant = destTenants.findBySlug("acme-new")!!

        assertTrue(destAssets.listForTenant(tenant.id).isEmpty())
        assertNull(destThemes.findByTenantId(tenant.id)!!.logoUrl)
        assertEquals("https://cdn.example.com/i.png", destApps.findByTenantId(tenant.id).single().iconUrl)
        assertTrue(summary.clearedImageUrls.isEmpty())
    }

    @Test
    fun `a backup taken before images were exported still decodes`() {
        val json = Json { ignoreUnknownKeys = true }
        val encoded = json.encodeToJsonElement(BackupExportV1.serializer(), exportAcme()).jsonObject
        val tenantWithoutAssets = JsonObject(encoded.getValue("tenant").jsonObject - "assets")
        val legacy = JsonObject(encoded + ("tenant" to tenantWithoutAssets))

        val decoded = json.decodeFromString(BackupExportV1.serializer(), legacy.toString())

        assertTrue(decoded.tenant.assets.isEmpty())
    }

    @Test
    fun `an image whose bytes do not match its hash refuses the import, naming the slot`() {
        val export = exportAcme()
        val tampered =
            export.copy(
                tenant =
                    export.tenant.copy(
                        assets =
                            export.tenant.assets.map {
                                if (it.slot == AssetSlot.LOGO) it.copy(sha256 = "0".repeat(64)) else it
                            },
                    ),
            )

        assertRefusedAndRolledBack(tampered, "LOGO")
    }

    @Test
    fun `an image over the upload size limit refuses the import before decoding`() {
        val export = exportAcme()
        val oversized = "A".repeat(((IMAGE_MAX_BYTES + 2) / 3 * 4 + 4).toInt())
        val huge =
            export.copy(
                tenant =
                    export.tenant.copy(
                        assets =
                            export.tenant.assets.map {
                                if (it.slot == AssetSlot.LOGO) it.copy(dataBase64 = oversized) else it
                            },
                    ),
            )

        assertRefusedAndRolledBack(huge, "LOGO", "larger than")
    }

    @Test
    fun `a backup with two images for one workspace slot is refused`() {
        val export = exportAcme()
        val logo = export.tenant.assets.single { it.slot == AssetSlot.LOGO }
        val doubled = export.copy(tenant = export.tenant.copy(assets = export.tenant.assets + logo))

        assertRefusedAndRolledBack(doubled, "LOGO", "more than one")
    }

    @Test
    fun `a backup with two icons for one application is refused, naming the application`() {
        val export = exportAcme()
        val icon = export.tenant.assets.single { it.slot == AssetSlot.APP_ICON }
        val doubled = export.copy(tenant = export.tenant.copy(assets = export.tenant.assets + icon))

        assertRefusedAndRolledBack(doubled, "APP_ICON", "acme-web")
    }

    private fun assertRefusedAndRolledBack(
        export: BackupExportV1,
        vararg mentions: String,
    ) {
        val failure = assertIs<BackupResult.Failure>(import(export))
        mentions.forEach { assertTrue(failure.error.message.contains(it), failure.error.message) }
        assertNull(destTenants.findBySlug("acme-new"), "the refused import must not leave a workspace")
        assertTrue(destAssets.all().isEmpty(), "the refused import must not leave stored images")
    }

    @Test
    fun `an image that fails processing refuses the import`() {
        destProcessor.refusal = ImageRefusal.UNREADABLE

        assertRefusedAndRolledBack(exportAcme(), "LOGO")
    }

    @Test
    fun `a URL pointing at an image missing from the backup is cleared and noted`() {
        val export = exportAcme()
        val missing = export.copy(tenant = export.tenant.copy(assets = emptyList()))

        val summary = assertIs<BackupResult.Success<ImportSummary>>(import(missing)).value
        val tenant = destTenants.findBySlug("acme-new")!!

        assertNull(destThemes.findByTenantId(tenant.id)!!.logoUrl)
        assertNull(destApps.findByTenantId(tenant.id).single().iconUrl)
        assertEquals(2, summary.clearedImageUrls.size, summary.clearedImageUrls.toString())
        assertTrue(summary.clearedImageUrls.any { it.contains(logoPath) })
        assertTrue(summary.clearedImageUrls.any { it.contains("acme-web") && it.contains(iconPath) })
    }
}
