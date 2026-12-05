package com.kauth.adapter.web.api

import com.kauth.adapter.web.admin.adminBackupRoutes
import com.kauth.adapter.web.admin.adminTenantRoutes
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.Application
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.BackupExporterService
import com.kauth.domain.service.BackupImporterService
import com.kauth.domain.service.ConsentService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentityProviderService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.ResourceServerService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.WebAuthnService
import com.kauth.domain.service.WebhookService
import com.kauth.domain.service.WorkspaceCreationService
import com.kauth.domain.service.WorkspaceDeletionService
import com.kauth.domain.service.WorkspacePatchService
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeConsentRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakePortalConfigRepository
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantClaimMapperRepository
import com.kauth.fakes.FakeTenantEmailBrandingRepository
import com.kauth.fakes.FakeTenantKeyRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import com.kauth.fakes.FakeTransactionRunner
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import com.kauth.infrastructure.ApiKeyPrincipal
import com.kauth.infrastructure.CachingClaimMapperService
import com.kauth.infrastructure.KeyProvisioningService
import com.kauth.infrastructure.Pbkdf2AesGcmBackupEncryption
import com.kauth.infrastructure.PortalClientProvisioning
import com.kauth.infrastructure.TenantProvisioner
import io.ktor.client.request.get
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Keeps `openapi/v1.yaml` honest: every REST route Kotauth mounts is documented, every documented
 * operation exists, and the scope table lists exactly [ApiScope.ALL]. Every optional service is
 * wired, so routes that mount only when their service is present are covered too.
 */
class OpenApiContractTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val apiKeyRepo = FakeApiKeyRepository()
    private val auditLogRepo = FakeAuditLogRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()
    private val claimMapperRepo = FakeTenantClaimMapperRepository()
    private val idpRepo = FakeIdentityProviderRepository()
    private val tenantKeys = FakeTenantKeyRepository()
    private val attrs = FakeUserAttributeRepository()
    private val resourceServers = FakeResourceServerRepository(appRepo)
    private val apiKeyService = ApiKeyService(apiKeyRepository = apiKeyRepo, tenantRepository = tenantRepo)

    private val credentialFlowService =
        CredentialFlowService(
            userRepository = userRepo,
            tenantRepository = tenantRepo,
            sessionRepository = sessionRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            evTokenRepo = FakeEmailVerificationTokenRepository(),
            prTokenRepo = FakePasswordResetTokenRepository(),
            emailPort = FakeEmailPort(),
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )
    private val adminService = AdminAccountService(tenantRepo, userRepo, auditLogPort, credentialFlowService)
    private val roleGroupService = RoleGroupService(roleRepo, groupRepo, tenantRepo, userRepo, appRepo, auditLogPort)
    private val workspaceSettings =
        WorkspaceSettingsService(tenantRepo, auditLogPort, themeRepository = FakeThemeRepository())

    private fun io.ktor.server.application.Application.mountEverything() {
        install(ContentNegotiation) { json() }
        install(Authentication) {
            bearer("api-key") { authenticate { creds -> ApiKeyPrincipal(rawToken = creds.token) } }
        }
        routing {
            apiRoutes(
                apiKeyService = apiKeyService,
                tenantRepository = tenantRepo,
                roleRepository = roleRepo,
                groupRepository = groupRepo,
                applicationRepository = appRepo,
                sessionRepository = sessionRepo,
                auditLogRepository = auditLogRepo,
                roleGroupService = roleGroupService,
                accountService = adminService,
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
                mfaService = MfaService(FakeMfaRepository(), userRepo, tenantRepo, hasher, auditLogPort),
                applicationManagementService =
                    com.kauth.domain.service
                        .ApplicationManagementService(appRepo, tenantRepo, hasher, auditLogPort),
                userAttributeService =
                    com.kauth.domain.service
                        .UserAttributeService(attrs, userRepo),
                claimMapperService = CachingClaimMapperService(mapperRepository = claimMapperRepo),
                emailOtpService = stubEmailOtpService(),
                otpEmailRateLimiter = AlwaysAllowLimiter(),
                otpIpRateLimiter = AlwaysAllowLimiter(),
                apiWriteRateLimiter = AlwaysAllowLimiter(),
                apiReadRateLimiter = AlwaysAllowLimiter(),
                webhookService =
                    WebhookService(
                        endpointRepository = FakeWebhookEndpointRepository(),
                        deliveryRepository = FakeWebhookDeliveryRepository(),
                        sender = FakeWebhookSender(),
                        scope = CoroutineScope(Dispatchers.Unconfined),
                    ),
                resourceServerService = ResourceServerService(resourceServers, auditLogPort),
                webAuthnService =
                    WebAuthnService(
                        recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(),
                        secondFactorStartLimiter =
                            com.kauth.infrastructure.InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60),
                        startLimiter =
                            com.kauth.infrastructure.InMemoryRateLimiter(
                                maxRequests = 1000,
                                windowSeconds = 60,
                            ),
                        challenges = com.kauth.fakes.FakeWebAuthnChallengeRepository(),
                        credentialRepository = FakeWebAuthnCredentialRepository(),
                        relyingParty = FakeRelyingPartyAdapter(),
                        secretKey = "test-secret-key-32chars-long-xxxx",
                        auditLog = FakeAuditLogPort(),
                        userRepository = userRepo,
                    ),
                webAuthnCredentialRepository = FakeWebAuthnCredentialRepository(),
                userRepository = userRepo,
                transactionRunner = FakeTransactionRunner.passThrough(),
                identityProviderService = IdentityProviderService(idpRepo, tenantRepo),
                workspacePatchService =
                    WorkspacePatchService(
                        tenantRepository = tenantRepo,
                        workspaceSettingsService = workspaceSettings,
                        accountService = adminService,
                        availableLocales = { setOf("en") },
                        transactionRunner = FakeTransactionRunner(tenantRepo),
                    ),
                consentService =
                    ConsentService(FakeConsentRepository(), appRepo, sessionRepo, userRepo, auditLogPort),
            )
            val provisioner =
                TenantProvisioner(
                    KeyProvisioningService(tenantRepo, tenantKeys),
                    PortalClientProvisioning(tenantRepo, appRepo, baseUrl = "https://auth.example"),
                )
            adminTenantRoutes(
                apiKeyService,
                tenantRepo,
                WorkspaceCreationService(
                    workspaceSettingsService = workspaceSettings,
                    roleGroupService = roleGroupService,
                    tenantProvisioning = provisioner,
                    transactionRunner = FakeTransactionRunner.passThrough(),
                ),
                WorkspaceDeletionService(tenantRepo, sessionRepo, auditLogPort, FakeTransactionRunner.passThrough()),
            )
            adminBackupRoutes(
                apiKeyService = apiKeyService,
                tenantRepository = tenantRepo,
                backupExporterService =
                    BackupExporterService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        applicationRepository = appRepo,
                        roleRepository = roleRepo,
                        groupRepository = groupRepo,
                        claimMapperRepository = claimMapperRepo,
                        identityProviderRepository = idpRepo,
                        tenantKeyRepository = tenantKeys,
                        userAttributeRepository = attrs,
                        auditLogRepository = auditLogRepo,
                        resourceServerRepository = resourceServers,
                    ),
                backupImporterService =
                    BackupImporterService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        applicationRepository = appRepo,
                        roleRepository = roleRepo,
                        groupRepository = groupRepo,
                        claimMapperRepository = claimMapperRepo,
                        identityProviderRepository = idpRepo,
                        tenantKeyRepository = tenantKeys,
                        themeRepository = FakeThemeRepository(),
                        portalConfigRepository = FakePortalConfigRepository(),
                        userAttributeRepository = attrs,
                        emailBrandingRepository = FakeTenantEmailBrandingRepository(),
                        auditLogPort = auditLogPort,
                        transactionRunner = FakeTransactionRunner(),
                        tenantProvisioning = provisioner,
                    ),
                backupEncryptionPort = Pbkdf2AesGcmBackupEncryption(),
                auditLogPort = auditLogPort,
                currentSchemaVersion = 1,
                kotauthVersion = "test",
                maxImportBodyBytes = 1024,
            )
        }
    }

    private fun walk(node: RoutingNode): List<RoutingNode> = listOf(node) + node.children.flatMap { walk(it) }

    /** `METHOD /full/path`, path parameters reduced to `{}` so their names don't matter. */
    private fun mountedOperations(): Set<String> {
        var operations = emptySet<String>()
        testApplication {
            application {
                mountEverything()
                operations =
                    walk(routing { })
                        .mapNotNull { node ->
                            val method = (node.selector as? HttpMethodRouteSelector)?.method ?: return@mapNotNull null
                            val path = node.toString().replace(Regex("""/\([^)]*\)"""), "").trimEnd('/')
                            "${method.value} ${normalize(path)}".takeIf { "/api/v1/" in path }
                        }.toSet()
            }
            startApplication()
        }
        return operations
    }

    private val spec: List<String> =
        OpenApiContractTest::class.java
            .getResource("/openapi/v1.yaml")!!
            .readText()
            .lines()

    /** Reads the `paths:` block by indentation: a path at 2 spaces, its servers and methods at 4. */
    private fun documentedOperations(): Set<String> {
        val defaultBase = serverPath(spec.first { it.trimStart().startsWith("- url:") })
        val paths = spec.dropWhile { it != "paths:" }.drop(1).takeWhile { it.isBlank() || it.startsWith(" ") }
        val operations = mutableSetOf<String>()
        var path: String? = null
        var base = defaultBase
        var methods = mutableListOf<String>()

        fun flush() {
            path?.let { p -> methods.forEach { operations += "$it ${normalize(base + p)}" } }
        }
        for ((i, line) in paths.withIndex()) {
            Regex("""^ {2}(/\S*):\s*$""").find(line)?.let {
                flush()
                path = it.groupValues[1]
                base = defaultBase
                methods = mutableListOf()
            }
            Regex("""^ {4}(get|post|put|patch|delete):""").find(line)?.let { methods += it.groupValues[1].uppercase() }
            if (line == "    servers:") base = serverPath(paths[i + 1])
        }
        flush()
        return operations
    }

    private fun serverPath(urlLine: String): String =
        urlLine
            .substringAfter("url:")
            .trim()
            .trim('"')
            .removePrefix("{baseUrl}")

    private fun normalize(path: String) = path.replace(Regex("""\{[^}]+}"""), "{}")

    @Test
    fun `every mounted REST route is documented and every documented operation is mounted`() {
        val mounted = mountedOperations()
        val documented = documentedOperations()

        assertTrue(mounted.size > 60, "the walk found too few routes to be the full API: $mounted")
        assertEquals(emptySet(), mounted - documented, "mounted but missing from openapi/v1.yaml")
        assertEquals(emptySet(), documented - mounted, "documented in openapi/v1.yaml but not mounted")
    }

    @Test
    fun `the scope table lists exactly the scopes a key can hold`() {
        val table =
            spec
                .mapNotNull { Regex("""^ {4}\| `([a-z_:-]+)`""").find(it)?.groupValues?.get(1) }
                .toSet()

        assertEquals(ApiScope.ALL.toSet(), table)
    }
}
