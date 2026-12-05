package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeTenantRepository
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApplicationManagementServiceTest {
    private lateinit var applicationRepo: FakeApplicationRepository
    private lateinit var tenantRepo: FakeTenantRepository
    private lateinit var auditLog: FakeAuditLogPort
    private lateinit var passwordHasher: FakePasswordHasher
    private lateinit var service: ApplicationManagementService

    private val tenantId = TenantId(1)

    @BeforeTest
    fun setup() {
        applicationRepo = FakeApplicationRepository()
        tenantRepo = FakeTenantRepository()
        auditLog = FakeAuditLogPort()
        passwordHasher = FakePasswordHasher()
        service = ApplicationManagementService(applicationRepo, tenantRepo, passwordHasher, auditLog)
    }

    @Test
    fun `createApplication returns Success and persists when inputs are valid`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "my-app",
                name = "My App",
                description = "A test app",
                accessType = "public",
                redirectUris = listOf("https://example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.fromValue("public")),
            )

        assertIs<AdminResult.Success<CreatedApplication>>(result)
        assertEquals("my-app", result.value.application.clientId)
        val persisted = applicationRepo.findByClientId(tenantId, "my-app")
        assertEquals("My App", persisted?.name)
    }

    @Test
    fun `createApplication rejects blank clientId with 'Client ID is required'`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "",
                name = "My App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.fromValue("public")),
            )

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
        assertEquals("Client ID is required.", result.error.message)
    }

    @Test
    fun `createApplication rejects clientId with uppercase or symbols`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "My_App!",
                name = "My App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.fromValue("public")),
            )

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
        assertEquals(
            "Client ID may only contain lowercase letters, numbers, and hyphens.",
            result.error.message,
        )
    }

    @Test
    fun `createApplication rejects blank name`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "my-app",
                name = "",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.fromValue("public")),
            )

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
        assertEquals("Name is required.", result.error.message)
    }

    @Test
    fun `createApplication rejects empty redirectUris`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "my-app",
                name = "My App",
                description = null,
                accessType = "public",
                redirectUris = emptyList(),
                grantTypes = GrantType.defaultsFor(AccessType.fromValue("public")),
            )

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
        assertEquals(
            "At least one redirect URI is required. The authorization code flow needs a registered URI to bind to.",
            result.error.message,
        )
    }

    @Test
    fun `createApplication rejects duplicate clientId with Conflict error`() {
        applicationRepo.create(
            tenantId = tenantId,
            clientId = "my-app",
            name = "Existing App",
            description = null,
            accessType = "public",
            redirectUris = listOf("https://example.com/cb"),
            grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
            clientSecretHash = null,
            audience = null,
        )

        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "my-app",
                name = "My App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.fromValue("public")),
            )

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Conflict>(result.error)
        assertEquals("Client ID 'my-app' already exists.", result.error.message)
    }

    @Test
    fun `createApplication emits ADMIN_CLIENT_CREATED audit event on success`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "my-app",
                name = "My App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.fromValue("public")),
            )

        assertIs<AdminResult.Success<CreatedApplication>>(result)
        assertEquals(1, auditLog.countOf(AuditEventType.ADMIN_CLIENT_CREATED))
        val event = auditLog.events.first { it.eventType == AuditEventType.ADMIN_CLIENT_CREATED }
        assertEquals(tenantId, event.tenantId)
        assertEquals(result.value.application.id, event.clientId)
        assertEquals("my-app", event.details["clientId"])
    }

    @Test
    fun `deleteApplication returns Success and calls softDelete`() {
        val app =
            applicationRepo.create(
                tenantId = tenantId,
                clientId = "my-app",
                name = "My App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/cb"),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                clientSecretHash = null,
                audience = null,
            )

        val result = service.deleteApplication(app.id, tenantId)

        assertIs<AdminResult.Success<Unit>>(result)
        assertEquals(null, applicationRepo.findById(app.id))
    }

    @Test
    fun `deleteApplication returns NotFound for unknown appId`() {
        val result = service.deleteApplication(ApplicationId(99999), tenantId)

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.NotFound>(result.error)
    }

    @Test
    fun `deleteApplication returns NotFound when appId belongs to a different tenant`() {
        val app =
            applicationRepo.create(
                tenantId = tenantId,
                clientId = "my-app",
                name = "My App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/cb"),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                clientSecretHash = null,
                audience = null,
            )
        val otherTenantId = TenantId(2)

        val result = service.deleteApplication(app.id, otherTenantId)

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.NotFound>(result.error)
    }

    @Test
    fun `deleteApplication emits ADMIN_CLIENT_DELETED audit event on success`() {
        val app =
            applicationRepo.create(
                tenantId = tenantId,
                clientId = "my-app",
                name = "My App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/cb"),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                clientSecretHash = null,
                audience = null,
            )

        val result = service.deleteApplication(app.id, tenantId)

        assertIs<AdminResult.Success<Unit>>(result)
        assertEquals(1, auditLog.countOf(AuditEventType.ADMIN_CLIENT_DELETED))
        val event = auditLog.events.first { it.eventType == AuditEventType.ADMIN_CLIENT_DELETED }
        assertEquals(tenantId, event.tenantId)
        assertEquals(app.id, event.clientId)
        assertEquals("my-app", event.details["clientId"])
    }

    @Test
    fun `createApplication allows an M2M client with no redirect URIs`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "erp-caller",
                name = "ERP Caller",
                description = null,
                accessType = "confidential",
                redirectUris = emptyList(),
                grantTypes = setOf(GrantType.CLIENT_CREDENTIALS),
            )

        assertIs<AdminResult.Success<CreatedApplication>>(result)
        assertEquals(emptyList(), result.value.application.redirectUris)
    }

    @Test
    fun `createApplication still requires a redirect URI for the authorization code grant`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "web-app",
                name = "Web App",
                description = null,
                accessType = "confidential",
                redirectUris = emptyList(),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
            )

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
    }

    @Test
    fun `createApplication rejects client credentials on a public client`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "spa",
                name = "SPA",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/cb"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE, GrantType.CLIENT_CREDENTIALS),
            )

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
    }

    @Test
    fun `createApplication rejects an empty grant set on a confidential client`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "no-grants",
                name = "No Grants",
                description = null,
                accessType = "confidential",
                redirectUris = listOf("https://example.com/cb"),
                grantTypes = emptySet(),
            )

        assertIs<AdminResult.Failure>(result)
    }

    @Test
    fun `createApplication accepts an empty grant set on a bearer only client`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "api-only",
                name = "API Only",
                description = null,
                accessType = "bearer_only",
                redirectUris = emptyList(),
                grantTypes = emptySet(),
            )

        assertIs<AdminResult.Success<CreatedApplication>>(result)
    }

    @Test
    fun `createApplication rejects a bearer only client with grants selected`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "bearer-with-grants",
                name = "Bearer With Grants",
                description = null,
                accessType = "bearer_only",
                redirectUris = emptyList(),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
            )

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Validation>(result.error)
    }

    @Test
    fun `createApplication issues a client secret for a confidential client`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "erp-caller",
                name = "ERP Caller",
                description = null,
                accessType = "confidential",
                redirectUris = emptyList(),
                grantTypes = setOf(GrantType.CLIENT_CREDENTIALS),
            )

        assertIs<AdminResult.Success<CreatedApplication>>(result)
        val secret = result.value.plaintextSecret
        assertNotNull(secret)
        assertTrue(secret.isNotBlank())
        assertNotNull(applicationRepo.findClientSecretHash(result.value.application.id))
    }

    @Test
    fun `createApplication issues no secret for a public client`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "spa",
                name = "SPA",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://example.com/cb"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
            )

        assertIs<AdminResult.Success<CreatedApplication>>(result)
        assertNull(result.value.plaintextSecret)
        assertNull(applicationRepo.findClientSecretHash(result.value.application.id))
    }

    // ----- per-client access-token lifetime -----

    private fun m2mApp(): ApplicationId {
        val created =
            service.createApplication(
                tenantId = tenantId,
                clientId = "worker",
                name = "Worker",
                description = null,
                accessType = "confidential",
                redirectUris = emptyList(),
                grantTypes = setOf(GrantType.CLIENT_CREDENTIALS),
            )
        return assertIs<AdminResult.Success<CreatedApplication>>(created).value.application.id
    }

    @Test
    fun `updateApplication sets, keeps and clears the token lifetime`() {
        val id = m2mApp()

        assertIs<AdminResult.Success<*>>(service.updateApplication(id, tenantId, tokenExpiryOverride = 900))
        assertEquals(900, applicationRepo.findById(id)?.tokenExpiryOverride)

        assertIs<AdminResult.Success<*>>(service.updateApplication(id, tenantId, name = "Renamed"))
        assertEquals(900, applicationRepo.findById(id)?.tokenExpiryOverride)

        assertIs<AdminResult.Success<*>>(service.updateApplication(id, tenantId, tokenExpiryOverride = 0))
        assertNull(applicationRepo.findById(id)?.tokenExpiryOverride)
    }

    @Test
    fun `updateApplication refuses a token lifetime outside 60 to 86400 seconds`() {
        val id = m2mApp()
        listOf(-1, 59, 86_401).forEach { value ->
            val result = service.updateApplication(id, tenantId, tokenExpiryOverride = value)
            assertIs<AdminResult.Failure>(result, "value $value")
            assertIs<AdminError.Validation>(result.error)
        }
        assertNull(applicationRepo.findById(id)?.tokenExpiryOverride)
        listOf(60, 86_400).forEach { value ->
            assertIs<AdminResult.Success<*>>(service.updateApplication(id, tenantId, tokenExpiryOverride = value))
        }
    }

    // ----- sign-in branding -----

    @Test
    fun `createApplication stores the sign-in tagline and brand colour, trimmed`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "cobalto",
                name = "Cobalto",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://cobalto.example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                loginTagline = "  Your plant, in order  ",
                brandColor = " #0A6EBD ",
            )

        val app = assertIs<AdminResult.Success<CreatedApplication>>(result).value.application
        assertEquals("Your plant, in order", app.loginTagline)
        assertEquals("#0A6EBD", app.brandColor)
    }

    @Test
    fun `createApplication refuses a brand colour that is not hex`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "cobalto",
                name = "Cobalto",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://cobalto.example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                brandColor = "red;background:url(x)",
            )

        assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertNull(applicationRepo.findByClientId(tenantId, "cobalto"))
    }

    @Test
    fun `updateApplication refuses a workspace asset path the application does not hold`() {
        tenantRepo.add(acmeTenant())
        val id = m2mApp()
        val path = "/t/acme/assets/${"c".repeat(64)}.png"

        val result = service.updateApplication(id, tenantId, iconUrl = path)

        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals("Upload the image to this slot.", error.message)
        assertNull(applicationRepo.findById(id)?.iconUrl)
    }

    @Test
    fun `createApplication refuses an asset path as the icon`() {
        tenantRepo.add(acmeTenant())

        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "copycat",
                name = "Copycat",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://copycat.example.com/callback"),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                iconUrl = "/t/acme/assets/${"c".repeat(64)}.png",
            )

        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals("Upload the image to this slot.", error.message)
        assertNull(applicationRepo.findByClientId(tenantId, "copycat"))
    }

    @Test
    fun `updateApplication sets, keeps and clears the sign-in branding`() {
        val id = m2mApp()

        val set = service.updateApplication(id, tenantId, loginTagline = "Invoices", brandColor = "#fc0")
        assertIs<AdminResult.Success<*>>(set)
        assertEquals("Invoices", applicationRepo.findById(id)?.loginTagline)
        assertEquals("#fc0", applicationRepo.findById(id)?.brandColor)

        assertIs<AdminResult.Success<*>>(service.updateApplication(id, tenantId, name = "Renamed"))
        assertEquals("Invoices", applicationRepo.findById(id)?.loginTagline)
        assertEquals("#fc0", applicationRepo.findById(id)?.brandColor)

        assertIs<AdminResult.Success<*>>(service.updateApplication(id, tenantId, loginTagline = "", brandColor = " "))
        assertNull(applicationRepo.findById(id)?.loginTagline)
        assertNull(applicationRepo.findById(id)?.brandColor)
    }

    @Test
    fun `updateApplication refuses a bad brand colour or an over-long tagline and keeps the stored values`() {
        val id = m2mApp()
        service.updateApplication(id, tenantId, loginTagline = "Invoices", brandColor = "#123456")

        listOf("123456", "#12345", "#GGGGGG", "rgb(1,2,3)").forEach { color ->
            val result = service.updateApplication(id, tenantId, brandColor = color)
            assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error, "colour $color")
        }
        val longTagline = service.updateApplication(id, tenantId, loginTagline = "x".repeat(201))
        assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(longTagline).error)

        assertEquals("Invoices", applicationRepo.findById(id)?.loginTagline)
        assertEquals("#123456", applicationRepo.findById(id)?.brandColor)
        assertIs<AdminResult.Success<*>>(service.updateApplication(id, tenantId, loginTagline = "x".repeat(200)))
    }

    @Test
    fun `updateApplication refuses an icon asset path from another workspace`() {
        tenantRepo.add(acmeTenant())
        val id = m2mApp()

        val result = service.updateApplication(id, tenantId, iconUrl = "/t/other/assets/${"c".repeat(64)}.png")

        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals("Use an image uploaded to this workspace.", error.message)
        assertNull(applicationRepo.findById(id)?.iconUrl)
    }

    @Test
    fun `updateApplication refuses a non-http icon URL and names the upload alternative`() {
        tenantRepo.add(acmeTenant())
        val id = m2mApp()

        val result = service.updateApplication(id, tenantId, iconUrl = "ftp://cdn.example.com/icon.png")

        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals("Icon URL must be an http or https URL or an uploaded image.", error.message)
    }

    private fun acmeTenant() =
        Tenant(id = tenantId, slug = "acme", displayName = "Acme", issuerUrl = null, securityConfig = SecurityConfig())

    @Test
    fun `updateApplication treats the echoed absolute icon URL as unchanged and keeps the upload`() {
        val assets = com.kauth.fakes.FakeAssetStore()
        val tenant =
            com.kauth.domain.model.Tenant(
                id = tenantId,
                slug = "acme",
                displayName = "Acme",
                issuerUrl = null,
            )
        tenantRepo.add(tenant)
        val svc =
            ApplicationManagementService(
                applicationRepo,
                tenantRepo,
                passwordHasher,
                auditLog,
                assetStore = assets,
                instanceBaseUrl = "https://id.example.com",
            )
        val app =
            applicationRepo.create(
                tenantId = tenantId,
                clientId = "echo",
                name = "Echo",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://x/cb"),
                grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                clientSecretHash = null,
                audience = null,
            )
        val hash = "c".repeat(64)
        val path = "/t/acme/assets/$hash.png"
        assets.replace(
            com.kauth.domain.model.Asset(
                tenantId = tenantId,
                applicationId = app.id,
                slot = com.kauth.domain.model.AssetSlot.APP_ICON,
                format = com.kauth.domain.model.AssetFormat.PNG,
                sha256 = hash,
                bytes = byteArrayOf(1),
                width = 1,
                height = 1,
                createdAt = java.time.Instant.now(),
            ),
        )
        assertIs<AdminResult.Success<*>>(svc.updateApplication(app.id, tenantId, iconUrl = path))

        val result = svc.updateApplication(app.id, tenantId, iconUrl = "https://id.example.com$path")

        assertTrue(result is AdminResult.Success)
        assertEquals(path, applicationRepo.findById(app.id)!!.iconUrl)
        assertTrue(assets.findCurrent(tenantId, com.kauth.domain.model.AssetSlot.APP_ICON, app.id) != null)
    }

    @Test
    fun `createApplication refuses a plain http redirect URI to a non-loopback host`() {
        val result =
            service.createApplication(
                tenantId = tenantId,
                clientId = "web",
                name = "Web",
                description = null,
                accessType = "public",
                redirectUris = listOf("http://app.example.com/cb"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
            )

        assertIs<AdminResult.Failure>(result)
        assertTrue(result.error.message.contains(com.kauth.domain.util.REDIRECT_URI_SCHEME_RULE))
        assertNull(applicationRepo.findByClientId(tenantId, "web"))
    }

    @Test
    fun `updateApplication checks only the redirect URIs it adds`() {
        val app =
            applicationRepo.create(
                tenantId = tenantId,
                clientId = "legacy",
                name = "Legacy",
                description = null,
                accessType = "public",
                redirectUris = listOf("http://legacy.example.com/cb"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
                clientSecretHash = null,
                audience = null,
            )

        val kept = service.updateApplication(app.id, tenantId, name = "Legacy app")
        val added =
            service.updateApplication(
                app.id,
                tenantId,
                redirectUris = listOf("http://legacy.example.com/cb", "http://other.example.com/cb"),
            )

        assertIs<AdminResult.Success<*>>(kept)
        assertIs<AdminResult.Failure>(added)
        assertEquals(1, auditLog.countOf(AuditEventType.ADMIN_CLIENT_UPDATED))
    }

    @Test
    fun `deleteApplication refuses a built-in application`() {
        val portal =
            applicationRepo.create(
                tenantId = tenantId,
                clientId = "kotauth-portal",
                name = "Portal",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://auth.example.com/t/acme/account/callback"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
                clientSecretHash = null,
                audience = null,
            )

        val result = service.deleteApplication(portal.id, tenantId)

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.Conflict>(result.error)
        assertNotNull(applicationRepo.findById(portal.id))
        assertEquals(0, auditLog.countOf(AuditEventType.ADMIN_CLIENT_DELETED))
    }

    @Test
    fun `createApplication refuses the built-in client IDs`() {
        listOf("kotauth-portal", "kotauth-admin").forEach { clientId ->
            val result =
                service.createApplication(
                    tenantId = tenantId,
                    clientId = clientId,
                    name = "Imposter",
                    description = null,
                    accessType = "public",
                    redirectUris = listOf("https://app.example.com/cb"),
                    grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
                )

            assertIs<AdminResult.Failure>(result)
            assertIs<AdminError.Conflict>(result.error)
            assertNull(applicationRepo.findByClientId(tenantId, clientId))
        }
    }
}
