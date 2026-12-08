package com.kauth.adapter.web.admin

import com.kauth.adapter.web.assetRoutes
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.port.ThemeRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.server.application.install
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Encodes a small solid image with ImageIO; `format` is an ImageIO writer name such as "png" or "gif". */
internal fun testImage(
    format: String,
    width: Int = 40,
    height: Int = 20,
): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    g.color = Color(30, 120, 200)
    g.fillRect(0, 0, width, height)
    g.dispose()
    return ByteArrayOutputStream().also { ImageIO.write(image, format, it) }.toByteArray()
}

/** A JPEG signature followed by bytes no decoder can read. */
internal val CORRUPT_JPEG: ByteArray =
    byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(512) { 0x5A }

/** Posts [bytes] as the `image` file of a multipart form, the way the console's upload form does. */
internal suspend fun HttpClient.uploadImage(
    url: String,
    bytes: ByteArray,
    filename: String = "image.png",
): HttpResponse =
    post(url) {
        setBody(
            MultiPartFormDataContent(
                formData {
                    append(
                        "image",
                        bytes,
                        Headers.build { append(HttpHeaders.ContentDisposition, "filename=\"$filename\"") },
                    )
                },
            ),
        )
    }

/**
 * Production reads the theme back through the tenant row; the fakes keep them apart, so this
 * mirrors each saved theme onto the tenant the way the Postgres repositories do.
 */
internal class TenantSyncedThemeRepository(
    private val tenants: FakeTenantRepository,
    private val themes: FakeThemeRepository = FakeThemeRepository(),
) : ThemeRepository by themes {
    override fun upsert(
        tenantId: TenantId,
        theme: TenantTheme,
    ): TenantTheme {
        val saved = themes.upsert(tenantId, theme)
        tenants.findById(tenantId)?.let { tenants.add(it.copy(theme = saved)) }
        return saved
    }
}

/** One admin console wired with the real image processor and in-memory stores, for the upload route tests. */
internal class ImageUploadHarness(
    uploadsPerWindow: Int = 100,
    private val translationPort: com.kauth.domain.port.TranslationPort =
        com.kauth.infrastructure.EnglishOnlyTranslation(),
) {
    val tenantRepo = FakeTenantRepository()
    val userRepo = com.kauth.fakes.FakeUserRepository()
    val appRepo = com.kauth.fakes.FakeApplicationRepository()
    val sessionRepo = com.kauth.fakes.FakeSessionRepository()
    val auditLogPort = com.kauth.fakes.FakeAuditLogPort()
    val assetStore = com.kauth.fakes.FakeAssetStore()
    val themeRepo = TenantSyncedThemeRepository(tenantRepo)
    private val hasher = com.kauth.fakes.FakePasswordHasher()
    private val roleRepo = com.kauth.fakes.FakeRoleRepository()
    private val groupRepo = com.kauth.fakes.FakeGroupRepository()
    val uploadLimiter = com.kauth.infrastructure.InMemoryRateLimiter(uploadsPerWindow, 60)

    val acme = tenant(2, "acme")
    val other = tenant(3, "other")

    init {
        tenantRepo.add(tenant(1, "master"))
        tenantRepo.add(acme)
        tenantRepo.add(other)
    }

    val workspaceSettingsService =
        com.kauth.domain.service.WorkspaceSettingsService(
            tenantRepository = tenantRepo,
            auditLog = auditLogPort,
            themeRepository = themeRepo,
            emailBrandingRepository = com.kauth.fakes.FakeTenantEmailBrandingRepository(),
            assetStore = assetStore,
        )

    val applicationManagementService =
        com.kauth.domain.service.ApplicationManagementService(
            applicationRepository = appRepo,
            tenantRepository = tenantRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            assetStore = assetStore,
        )

    val brandingAssetService =
        com.kauth.domain.service.BrandingAssetService(
            assetStore = assetStore,
            imageProcessor = com.kauth.infrastructure.ImageIoImageProcessor(),
            tenantRepository = tenantRepo,
            applicationRepository = appRepo,
            workspaceSettingsService = workspaceSettingsService,
            applicationManagementService = applicationManagementService,
            transactionRunner = com.kauth.fakes.FakeTransactionRunner(assetStore),
            auditLog = auditLogPort,
        )

    fun createApp(
        tenant: com.kauth.domain.model.Tenant,
        clientId: String,
    ): com.kauth.domain.model.Application {
        val created =
            applicationManagementService.createApplication(
                tenantId = tenant.id,
                clientId = clientId,
                name = "Invoices",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://app.example.com/callback"),
                grantTypes =
                    com.kauth.domain.model.GrantType
                        .defaultsFor(com.kauth.domain.model.AccessType.PUBLIC),
            )
        return (created as com.kauth.domain.service.AdminResult.Success).value.application
    }

    fun install(application: io.ktor.server.application.Application) {
        val credentialFlowService =
            com.kauth.domain.service.CredentialFlowService(
                userRepository = userRepo,
                tenantRepository = tenantRepo,
                sessionRepository = sessionRepo,
                passwordHasher = hasher,
                auditLog = auditLogPort,
                evTokenRepo = com.kauth.fakes.FakeEmailVerificationTokenRepository(),
                prTokenRepo = com.kauth.fakes.FakePasswordResetTokenRepository(),
                emailPort = com.kauth.fakes.FakeEmailPort(),
                emailScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            )
        application.install(
            com.kauth.adapter.web.plugin
                .requestBodySizeLimitPlugin(2L * 1024 * 1024),
        )
        application.install(Sessions) {
            cookie<AdminSession>("KOTAUTH_ADMIN") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        application.routing {
            post("/test-admin-login") {
                call.sessions.set(AdminSession(userId = 1, tenantId = 1, username = "admin"))
                call.respondText("session set")
            }
            assetRoutes(tenantRepository = tenantRepo, assetStore = assetStore)
            adminRoutes(
                accountService =
                    com.kauth.domain.service.AdminAccountService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        auditLog = auditLogPort,
                        credentialFlowService = credentialFlowService,
                    ),
                workspaceSettingsService = workspaceSettingsService,
                adminUserService =
                    com.kauth.domain.service.AdminUserService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        sessionRepository = sessionRepo,
                        passwordHasher = hasher,
                        auditLog = auditLogPort,
                        credentialFlowService = credentialFlowService,
                        collisionCheck =
                            com.kauth.domain.service
                                .IdentifierCollisionCheck(userRepo),
                        usernameGenerator =
                            com.kauth.domain.service
                                .UsernameGenerator(userRepo),
                    ),
                applicationManagementService = applicationManagementService,
                roleGroupService =
                    com.kauth.domain.service.RoleGroupService(
                        roleRepository = roleRepo,
                        groupRepository = groupRepo,
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        applicationRepository = appRepo,
                        auditLog = auditLogPort,
                    ),
                appInfo =
                    com.kauth.adapter.web
                        .AppInfo(),
                tenantRepository = tenantRepo,
                applicationRepository = appRepo,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, appRepo),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                auditLogRepository = com.kauth.fakes.FakeAuditLogRepository(),
                keyProvisioningService = io.mockk.mockk(relaxed = true),
                encryptionService = com.kauth.infrastructure.EncryptionService("test-secret-key"),
                userAttributeService =
                    com.kauth.domain.service.UserAttributeService(
                        userAttributeRepository = com.kauth.fakes.FakeUserAttributeRepository(),
                        userRepository = userRepo,
                    ),
                claimMapperService =
                    com.kauth.infrastructure.CachingClaimMapperService(
                        mapperRepository = com.kauth.fakes.FakeTenantClaimMapperRepository(),
                    ),
                brandingAssetService = brandingAssetService,
                imageUploadRateLimiter = uploadLimiter,
                translationPort = translationPort,
            )
        }
    }

    private fun tenant(
        id: Int,
        slug: String,
    ) = com.kauth.domain.model.Tenant(
        id = TenantId(id),
        slug = slug,
        displayName = slug.replaceFirstChar { it.uppercase() },
        issuerUrl = null,
        theme = TenantTheme.DEFAULT,
    )
}

internal suspend fun HttpClient.loginAsAdmin() {
    post("/test-admin-login")
}
