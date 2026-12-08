package com.kauth.config

import com.kauth.adapter.botcheck.TurnstileBotVerifier
import com.kauth.adapter.email.SmtpEmailAdapter
import com.kauth.adapter.persistence.PostgresApiKeyRepository
import com.kauth.adapter.persistence.PostgresApplicationRepository
import com.kauth.adapter.persistence.PostgresAssetStore
import com.kauth.adapter.persistence.PostgresAuditLogAdapter
import com.kauth.adapter.persistence.PostgresAuditLogRepository
import com.kauth.adapter.persistence.PostgresAuditLogSearch
import com.kauth.adapter.persistence.PostgresAuthorizationCodeRepository
import com.kauth.adapter.persistence.PostgresCorsAdapter
import com.kauth.adapter.persistence.PostgresEmailOtpChallengeRepository
import com.kauth.adapter.persistence.PostgresEmailOtpLockoutRepository
import com.kauth.adapter.persistence.PostgresEmailVerificationTokenRepository
import com.kauth.adapter.persistence.PostgresGroupRepository
import com.kauth.adapter.persistence.PostgresIdentityProviderRepository
import com.kauth.adapter.persistence.PostgresMfaOverviewQuery
import com.kauth.adapter.persistence.PostgresMfaRepository
import com.kauth.adapter.persistence.PostgresPasswordPolicyAdapter
import com.kauth.adapter.persistence.PostgresPasswordResetTokenRepository
import com.kauth.adapter.persistence.PostgresPortalConfigRepository
import com.kauth.adapter.persistence.PostgresResourceServerRepository
import com.kauth.adapter.persistence.PostgresRoleRepository
import com.kauth.adapter.persistence.PostgresSessionRepository
import com.kauth.adapter.persistence.PostgresSocialAccountRepository
import com.kauth.adapter.persistence.PostgresTenantClaimMapperRepository
import com.kauth.adapter.persistence.PostgresTenantEmailBrandingRepository
import com.kauth.adapter.persistence.PostgresTenantKeyRepository
import com.kauth.adapter.persistence.PostgresTenantRepository
import com.kauth.adapter.persistence.PostgresThemeRepository
import com.kauth.adapter.persistence.PostgresUserAttributeRepository
import com.kauth.adapter.persistence.PostgresUserRepository
import com.kauth.adapter.persistence.PostgresWebAuthnChallengeRepository
import com.kauth.adapter.persistence.PostgresWebAuthnCredentialRepository
import com.kauth.adapter.persistence.PostgresWebhookDeliveryRepository
import com.kauth.adapter.persistence.PostgresWebhookEndpointRepository
import com.kauth.adapter.persistence.PostgresWorkspaceOverviewQuery
import com.kauth.adapter.social.GitHubOAuthAdapter
import com.kauth.adapter.social.GoogleOAuthAdapter
import com.kauth.adapter.social.HttpJwksAdapter
import com.kauth.adapter.social.HttpOidcDiscoveryAdapter
import com.kauth.adapter.social.JdkHttpFormPoster
import com.kauth.adapter.token.BcryptPasswordHasher
import com.kauth.adapter.token.JavaJwtVerifierAdapter
import com.kauth.adapter.token.JwtTokenAdapter
import com.kauth.adapter.web.auth.AuthPageKeys
import com.kauth.adapter.web.plugin.CorsOriginCache
import com.kauth.adapter.webauthn.YubicoCredentialRepositoryBridge
import com.kauth.adapter.webauthn.YubicoRelyingPartyAdapter
import com.kauth.adapter.webhook.KtorWebhookSender
import com.kauth.adapter.webhook.WebhookAddressPolicy
import com.kauth.domain.model.BrokeredReferenceHasher
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AssetStore
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.AuditLogRepository
import com.kauth.domain.port.AuditLogSearch
import com.kauth.domain.port.BackupEncryptionPort
import com.kauth.domain.port.EmailOtpChallengeRepository
import com.kauth.domain.port.GroupRepository
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.PortalConfigRepository
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.RelyingPartyAdapter
import com.kauth.domain.port.ResourceServerRepository
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.TenantEmailBrandingRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.ThemeRepository
import com.kauth.domain.port.TransactionRunner
import com.kauth.domain.port.TranslationPort
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WebAuthnCredentialRepository
import com.kauth.domain.service.AccountSelfService
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminUserService
import com.kauth.domain.service.ApiKeyBootstrapService
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.ApplicationManagementService
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.BackupExporterService
import com.kauth.domain.service.BackupImporterService
import com.kauth.domain.service.BotCheckService
import com.kauth.domain.service.BotCheckSettingsService
import com.kauth.domain.service.BrandingAssetService
import com.kauth.domain.service.CorsService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.EmailConfirmationService
import com.kauth.domain.service.EmailOtpService
import com.kauth.domain.service.FactorChangeNotifier
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.IdentityProviderProbeService
import com.kauth.domain.service.IdentityProviderService
import com.kauth.domain.service.ImpersonationService
import com.kauth.domain.service.JitProvisioningService
import com.kauth.domain.service.KeyRotationService
import com.kauth.domain.service.LauncherService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.OidcTokenValidator
import com.kauth.domain.service.PASSKEY_SECOND_FACTOR_START_LIMIT
import com.kauth.domain.service.PASSKEY_SECOND_FACTOR_START_WINDOW_SECONDS
import com.kauth.domain.service.PASSKEY_START_LIMIT_PER_MINUTE
import com.kauth.domain.service.RecoveryCodeLifecycle
import com.kauth.domain.service.ResourceServerService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.SecurityMethodsService
import com.kauth.domain.service.SocialLoginService
import com.kauth.domain.service.UserAttributeService
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.domain.service.UsernameGenerator
import com.kauth.domain.service.WebAuthnService
import com.kauth.domain.service.WebhookEndpointService
import com.kauth.domain.service.WebhookService
import com.kauth.domain.service.WorkspaceCreationService
import com.kauth.domain.service.WorkspaceDeletionService
import com.kauth.domain.service.WorkspaceOverviewService
import com.kauth.domain.service.WorkspacePatchService
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.infrastructure.AdminClientProvisioning
import com.kauth.infrastructure.AuditChainHasher
import com.kauth.infrastructure.BundleTranslation
import com.kauth.infrastructure.CachingClaimMapperService
import com.kauth.infrastructure.DemoSeedService
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.ExposedTransactionRunner
import com.kauth.infrastructure.FlywaySchemaHead
import com.kauth.infrastructure.ImageIoImageProcessor
import com.kauth.infrastructure.InMemoryRateLimiter
import com.kauth.infrastructure.KeyEncryptionMigration
import com.kauth.infrastructure.KeyProvisioningService
import com.kauth.infrastructure.Pbkdf2AesGcmBackupEncryption
import com.kauth.infrastructure.PortalClientProvisioning
import com.kauth.infrastructure.TenantProvisioner
import com.kauth.infrastructure.redis.RedisClientFactory
import com.kauth.infrastructure.redis.RedisClientHolder
import com.kauth.infrastructure.redis.RedisRateLimiter
import com.kauth.infrastructure.redis.RedisSessionRepository
import com.yubico.webauthn.RelyingParty
import com.yubico.webauthn.data.RelyingPartyIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Holds every service and repository needed by the Ktor module.
 * Built once at startup by [create], then passed into the server.
 *
 * ArrayInDataClass is suppressed: ByteArray session keys would use
 * reference equality in the auto-generated equals/hashCode, but this
 * container is never compared — it is a DI singleton.
 */
@Suppress("ArrayInDataClass")
data class ServiceGraph(
    val authService: AuthService,
    val oauthService: OAuthService,
    val accountService: AdminAccountService,
    val workspaceSettingsService: WorkspaceSettingsService,
    val resourceServerService: ResourceServerService,
    val adminUserService: AdminUserService,
    val applicationManagementService: ApplicationManagementService,
    val roleGroupService: RoleGroupService,
    val launcherService: LauncherService,
    val impersonationService: ImpersonationService,
    val credentialFlowService: CredentialFlowService,
    val accountSelfService: AccountSelfService,
    val mfaService: MfaService,
    val socialLoginService: SocialLoginService,
    val emailOtpService: EmailOtpService,
    val apiKeyService: ApiKeyService,
    val apiKeyBootstrapService: ApiKeyBootstrapService,
    val webhookService: WebhookService,
    val webhookEndpointService: WebhookEndpointService,
    val corsService: CorsService,
    val corsOriginCache: CorsOriginCache,
    val tenantRepository: TenantRepository,
    val applicationRepository: ApplicationRepository,
    val resourceServerRepository: ResourceServerRepository,
    val userRepository: UserRepository,
    val sessionRepository: SessionRepository,
    val auditLogRepository: AuditLogRepository,
    val auditLogSearch: AuditLogSearch,
    val workspaceOverviewService: WorkspaceOverviewService,
    val mfaRepository: MfaRepository,
    val roleRepository: RoleRepository,
    val groupRepository: GroupRepository,
    val identityProviderRepository: IdentityProviderRepository,
    val identityProviderService: IdentityProviderService,
    val identityProviderProbeService: IdentityProviderProbeService,
    val portalConfigRepository: PortalConfigRepository,
    val themeRepository: ThemeRepository,
    val emailBrandingRepository: TenantEmailBrandingRepository,
    val emailOtpChallengeRepository: EmailOtpChallengeRepository,
    val keyProvisioningService: KeyProvisioningService,
    val workspaceCreationService: WorkspaceCreationService,
    val workspaceDeletionService: WorkspaceDeletionService,
    val workspacePatchService: WorkspacePatchService,
    val portalClientProvisioning: PortalClientProvisioning,
    val workspaceHostCache: com.kauth.adapter.web.plugin.WorkspaceHostCache,
    val adminClientProvisioning: AdminClientProvisioning,
    val adminSessionKey: ByteArray,
    val loginRateLimiter: RateLimiterPort,
    val registerRateLimiter: RateLimiterPort,
    val tokenRateLimiter: RateLimiterPort,
    val mfaRateLimiter: RateLimiterPort,
    val otpEmailRateLimiter: RateLimiterPort,
    val otpIpRateLimiter: RateLimiterPort,
    val apiWriteRateLimiter: RateLimiterPort,
    val apiReadRateLimiter: RateLimiterPort,
    val portalSessionKey: ByteArray,
    val encryptionService: EncryptionService,
    val socialAccountRepository: PostgresSocialAccountRepository,
    val keyRotationService: KeyRotationService,
    val tenantKeyRepository: PostgresTenantKeyRepository,
    val userAttributeService: UserAttributeService,
    val claimMapperService: CachingClaimMapperService,
    val translationPort: TranslationPort,
    val redisClientHolder: RedisClientHolder?,
    val applicationScope: CoroutineScope,
    val backupExporterService: BackupExporterService,
    val backupImporterService: BackupImporterService,
    val backupEncryptionPort: BackupEncryptionPort,
    val auditLogPort: AuditLogPort,
    val webAuthnService: WebAuthnService,
    val linkedIdentityService: com.kauth.domain.service.LinkedIdentityService,
    val usernameChangeService: com.kauth.domain.service.UsernameChangeService,
    val botCheckService: BotCheckService,
    val emailConfirmationService: EmailConfirmationService,
    val botCheckSettingsService: BotCheckSettingsService,
    val consentService: com.kauth.domain.service.ConsentService,
    val webAuthnCredentialRepository: com.kauth.domain.port.WebAuthnCredentialRepository,
    val securityMethodsService: SecurityMethodsService,
    val passkeyRateLimiter: RateLimiterPort,
    val socialRateLimiter: RateLimiterPort,
    /** Flyway head V-number captured at startup; embedded in backup exports. */
    val flywaySchemaVersion: Int,
    val transactionRunner: TransactionRunner,
    val assetStore: AssetStore,
    val brandingAssetService: BrandingAssetService,
) {
    companion object {
        fun create(config: EnvironmentConfig): ServiceGraph {
            val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val encryptionService = EncryptionService(config.secretKey)

            // -- Redis client (optional) --------------------------------------
            // Constructed first so both session storage and rate limiters can
            // branch on the same holder. Without `KAUTH_REDIS_URL`, this stays
            // null and the storage falls back to PostgreSQL + InMemory.
            val redisClientHolder: RedisClientHolder? =
                config.redisUrl?.let { url ->
                    RedisClientFactory.create(
                        url = url,
                        username = config.redisUsername,
                        password = config.redisPassword,
                        connectTimeoutMs = config.redisTimeoutMs,
                        commandTimeoutMs = config.redisCommandTimeoutMs,
                    )
                }

            // -- Repositories -------------------------------------------------
            val userRepository = PostgresUserRepository()
            val tenantRepository = PostgresTenantRepository(encryptionService)
            val applicationRepository = PostgresApplicationRepository()
            val resourceServerRepository = PostgresResourceServerRepository()
            val tenantKeyRepository = PostgresTenantKeyRepository(encryptionService)
            val sessionRepository: SessionRepository =
                redisClientHolder?.let {
                    RedisSessionRepository(
                        it.commands,
                        userRepository = userRepository,
                        applicationRepository = applicationRepository,
                    )
                }
                    ?: PostgresSessionRepository()
            val authCodeRepository = PostgresAuthorizationCodeRepository()
            val auditLogRepository = PostgresAuditLogRepository()
            val auditLogSearch = PostgresAuditLogSearch()
            val workspaceOverviewQuery = PostgresWorkspaceOverviewQuery()
            val passwordHasher = BcryptPasswordHasher()
            val evTokenRepository = PostgresEmailVerificationTokenRepository()
            val prTokenRepository = PostgresPasswordResetTokenRepository()
            val roleRepository = PostgresRoleRepository()
            val groupRepository = PostgresGroupRepository()
            val breachedPasswordChecker = com.kauth.infrastructure.HibpBreachedPasswordAdapter()
            val passwordPolicyAdapter =
                PostgresPasswordPolicyAdapter(
                    passwordHasher = passwordHasher,
                    breachedPasswordChecker = breachedPasswordChecker,
                )
            val identityProviderRepository =
                PostgresIdentityProviderRepository(encryptionService)
            val socialAccountRepository = PostgresSocialAccountRepository()
            val portalConfigRepository = PostgresPortalConfigRepository()
            val themeRepository = PostgresThemeRepository()
            val assetStore = PostgresAssetStore()
            val emailBrandingRepository = PostgresTenantEmailBrandingRepository()
            val emailOtpChallengeRepository = PostgresEmailOtpChallengeRepository()
            val apiKeyRepository = PostgresApiKeyRepository()
            val webhookEndpointRepository = PostgresWebhookEndpointRepository()
            val webhookDeliveryRepository = PostgresWebhookDeliveryRepository()
            val mfaRepository = PostgresMfaRepository(encryptionService)
            val userAttributeRepository = PostgresUserAttributeRepository()
            val tenantClaimMapperRepository = PostgresTenantClaimMapperRepository()
            val corsOriginCache = CorsOriginCache(PostgresCorsAdapter())
            val corsService = CorsService(corsOriginCache)

            // -- Key provisioning ---------------------------------------------
            val keyProvisioning =
                KeyProvisioningService(tenantRepository, tenantKeyRepository)
            keyProvisioning.provisionMissingKeys()
            KeyEncryptionMigration(encryptionService).migrateIfNeeded()

            val portalClientProvisioning =
                PortalClientProvisioning(
                    tenantRepository = tenantRepository,
                    applicationRepository = applicationRepository,
                    baseUrl = config.baseUrl,
                )
            portalClientProvisioning.provisionRedirectUris()
            val workspaceHostCache =
                com.kauth.adapter.web.plugin
                    .WorkspaceHostCache(tenantRepository)

            val adminClientProvisioning =
                AdminClientProvisioning(
                    tenantRepository = tenantRepository,
                    applicationRepository = applicationRepository,
                    themeRepository = themeRepository,
                    baseUrl = config.baseUrl,
                )
            adminClientProvisioning.provision()

            // -- Token adapter ------------------------------------------------
            val tokenAdapter =
                JwtTokenAdapter(
                    baseUrl = config.baseUrl,
                    tenantKeyRepository = tenantKeyRepository,
                )

            // -- Webhook + audit adapter --------------------------------------
            val webhookSender =
                KtorWebhookSender(
                    WebhookAddressPolicy(allowPrivateNetworks = config.webhookAllowPrivateNetworks),
                )
            val webhookService =
                WebhookService(
                    endpointRepository = webhookEndpointRepository,
                    deliveryRepository = webhookDeliveryRepository,
                    sender = webhookSender,
                    scope = applicationScope,
                )
            val auditChainHasher = AuditChainHasher(config.secretKey)
            val auditLogAdapter =
                PostgresAuditLogAdapter(
                    webhookService = webhookService,
                    auditChainHasher = auditChainHasher,
                )
            val webhookEndpointService =
                WebhookEndpointService(
                    endpoints = webhookEndpointRepository,
                    auditLog = auditLogAdapter,
                    sender = webhookSender,
                )

            val translationPort: TranslationPort =
                config.i18nBundleDir
                    ?.let {
                        BundleTranslation(
                            java.nio.file.Paths
                                .get(it),
                        ).also { bundle -> bundle.warnMissing(AuthPageKeys.all, "auth pages") }
                    }
                    ?: EnglishOnlyTranslation()

            val emailAdapter = SmtpEmailAdapter(translationPort, instanceBaseUrl = config.baseUrl)
            val factorChangeNotifier =
                FactorChangeNotifier(
                    userRepository = userRepository,
                    tenantRepository = tenantRepository,
                    emailPort = emailAdapter,
                    emailScope = applicationScope,
                )

            fun buildRateLimiter(
                max: Int,
                windowSecs: Long,
                prefix: String,
                failOpen: Boolean = false,
            ): RateLimiterPort =
                redisClientHolder?.let {
                    RedisRateLimiter(
                        commands = it.commands,
                        maxRequests = max,
                        windowSeconds = windowSecs,
                        keyPrefix = prefix,
                        failOpen = failOpen,
                    )
                } ?: InMemoryRateLimiter(maxRequests = max, windowSeconds = windowSecs)

            val credentialFlowService =
                CredentialFlowService(
                    userRepository = userRepository,
                    tenantRepository = tenantRepository,
                    sessionRepository = sessionRepository,
                    passwordHasher = passwordHasher,
                    auditLog = auditLogAdapter,
                    evTokenRepo = evTokenRepository,
                    prTokenRepo = prTokenRepository,
                    emailPort = emailAdapter,
                    passwordPolicy = passwordPolicyAdapter,
                    emailScope = applicationScope,
                    applicationRepository = applicationRepository,
                    magicLinkAccountLimiter =
                        buildRateLimiter(
                            max = 3,
                            windowSecs = 900,
                            prefix = "magic_link_account",
                        ),
                )
            val accountSelfService =
                AccountSelfService(
                    userRepository = userRepository,
                    tenantRepository = tenantRepository,
                    sessionRepository = sessionRepository,
                    passwordHasher = passwordHasher,
                    auditLog = auditLogAdapter,
                    emailPort = emailAdapter,
                    passwordPolicy = passwordPolicyAdapter,
                    emailScope = applicationScope,
                    prTokenRepo = prTokenRepository,
                    evTokenRepo = evTokenRepository,
                    otpChallengeRepo = emailOtpChallengeRepository,
                )
            val identifierResolver = UserIdentifierResolver(userRepository)
            val identifierCollisionCheck = IdentifierCollisionCheck(userRepository)
            val authService =
                AuthService(
                    userRepository = userRepository,
                    tenantRepository = tenantRepository,
                    passwordHasher = passwordHasher,
                    auditLog = auditLogAdapter,
                    credentialFlowService = credentialFlowService,
                    passwordPolicy = passwordPolicyAdapter,
                    applicationRepository = applicationRepository,
                    roleRepository = roleRepository,
                    identifierResolver = identifierResolver,
                    collisionCheck = identifierCollisionCheck,
                )
            // -- User attributes + claim mapping ------------------------------
            val userAttributeService =
                UserAttributeService(
                    userAttributeRepository = userAttributeRepository,
                    userRepository = userRepository,
                )
            val claimMapperService =
                CachingClaimMapperService(
                    mapperRepository = tenantClaimMapperRepository,
                )

            val consentService =
                com.kauth.domain.service.ConsentService(
                    consents =
                        com.kauth.adapter.persistence
                            .PostgresConsentRepository(),
                    applications = applicationRepository,
                    sessions = sessionRepository,
                    users = userRepository,
                    auditLog = auditLogAdapter,
                    resourceServers = resourceServerRepository,
                )
            val oauthService =
                OAuthService(
                    tenantRepository = tenantRepository,
                    userRepository = userRepository,
                    applicationRepository = applicationRepository,
                    sessionRepository = sessionRepository,
                    authCodeRepository = authCodeRepository,
                    tokenPort = tokenAdapter,
                    passwordHasher = passwordHasher,
                    auditLog = auditLogAdapter,
                    resourceServerRepository = resourceServerRepository,
                    roleRepository = roleRepository,
                    userAttributeRepository = userAttributeRepository,
                    claimMappersFor = claimMapperService::list,
                    consentService = consentService,
                )
            val apiKeyBootstrapService =
                ApiKeyBootstrapService(apiKeyRepository, tenantRepository, auditLogAdapter)
            val accountService =
                AdminAccountService(
                    tenantRepository = tenantRepository,
                    userRepository = userRepository,
                    auditLog = auditLogAdapter,
                    credentialFlowService = credentialFlowService,
                )
            val applicationManagementService =
                ApplicationManagementService(
                    applicationRepository = applicationRepository,
                    tenantRepository = tenantRepository,
                    passwordHasher = passwordHasher,
                    auditLog = auditLogAdapter,
                    corsPort = corsOriginCache,
                    assetStore = assetStore,
                    instanceBaseUrl = config.baseUrl,
                )
            val usernameGenerator = UsernameGenerator(userRepository)
            val adminUserService =
                AdminUserService(
                    tenantRepository = tenantRepository,
                    userRepository = userRepository,
                    sessionRepository = sessionRepository,
                    passwordHasher = passwordHasher,
                    auditLog = auditLogAdapter,
                    credentialFlowService = credentialFlowService,
                    collisionCheck = identifierCollisionCheck,
                    usernameGenerator = usernameGenerator,
                    passwordPolicy = passwordPolicyAdapter,
                    emailPort = emailAdapter,
                    applicationRepository = applicationRepository,
                )
            val workspaceSettingsService =
                WorkspaceSettingsService(
                    tenantRepository = tenantRepository,
                    auditLog = auditLogAdapter,
                    themeRepository = themeRepository,
                    portalConfigRepository = portalConfigRepository,
                    emailBrandingRepository = emailBrandingRepository,
                    corsPort = corsOriginCache,
                    onPublicOriginChanged = {
                        portalClientProvisioning.provisionForTenant(it)
                        workspaceHostCache.invalidate()
                    },
                    assetStore = assetStore,
                    identityProviderRepository = identityProviderRepository,
                )
            val brandingAssetService =
                BrandingAssetService(
                    assetStore = assetStore,
                    imageProcessor = ImageIoImageProcessor(),
                    tenantRepository = tenantRepository,
                    applicationRepository = applicationRepository,
                    workspaceSettingsService = workspaceSettingsService,
                    applicationManagementService = applicationManagementService,
                    transactionRunner = ExposedTransactionRunner(),
                    auditLog = auditLogAdapter,
                )
            val resourceServerService = ResourceServerService(resourceServerRepository, auditLogAdapter)
            val roleGroupService =
                RoleGroupService(
                    roleRepository = roleRepository,
                    groupRepository = groupRepository,
                    tenantRepository = tenantRepository,
                    userRepository = userRepository,
                    applicationRepository = applicationRepository,
                    auditLog = auditLogAdapter,
                )
            val workspaceCreationService =
                WorkspaceCreationService(
                    workspaceSettingsService = workspaceSettingsService,
                    roleGroupService = roleGroupService,
                    tenantProvisioning =
                        TenantProvisioner(
                            keyProvisioning,
                            portalClientProvisioning,
                            apiKeyBootstrapService,
                        ),
                    transactionRunner = ExposedTransactionRunner(),
                )
            val workspaceDeletionService =
                WorkspaceDeletionService(
                    tenantRepository = tenantRepository,
                    sessionRepository = sessionRepository,
                    auditLog = auditLogAdapter,
                    transactionRunner = ExposedTransactionRunner(),
                    onDeleted = {
                        corsOriginCache.invalidate(it.slug)
                        workspaceHostCache.invalidate()
                    },
                )
            val botCheckSettingsService = BotCheckSettingsService(tenantRepository, auditLogAdapter)
            val workspacePatchService =
                WorkspacePatchService(
                    tenantRepository = tenantRepository,
                    workspaceSettingsService = workspaceSettingsService,
                    accountService = accountService,
                    botCheckSettingsService = botCheckSettingsService,
                    availableLocales = { translationPort.availableLocales },
                    transactionRunner = ExposedTransactionRunner(),
                )
            val launcherService =
                LauncherService(
                    applicationRepository = applicationRepository,
                    roleRepository = roleRepository,
                )
            val impersonationService =
                ImpersonationService(
                    userRepository = userRepository,
                    tenantRepository = tenantRepository,
                    sessionRepository = sessionRepository,
                    tokenPort = tokenAdapter,
                    auditLog = auditLogAdapter,
                )
            val webAuthnCredentialRepository: WebAuthnCredentialRepository = PostgresWebAuthnCredentialRepository()
            val recoveryCodeLifecycle =
                RecoveryCodeLifecycle(mfaRepository, passwordHasher, passkeys = webAuthnCredentialRepository)
            val mfaService =
                MfaService(
                    mfaRepository = mfaRepository,
                    userRepository = userRepository,
                    tenantRepository = tenantRepository,
                    passwordHasher = passwordHasher,
                    auditLog = auditLogAdapter,
                    factorChangeNotifier = factorChangeNotifier,
                    passkeys = webAuthnCredentialRepository,
                    overview = PostgresMfaOverviewQuery(),
                    recoveryCodes = recoveryCodeLifecycle,
                )
            val apiKeyService =
                ApiKeyService(
                    apiKeyRepository = apiKeyRepository,
                    tenantRepository = tenantRepository,
                    auditLog = auditLogAdapter,
                )
            // One discovery cache and one JWKS cache for every tenant's OIDC provider; the
            // adapters the resolver builds per request share them.
            val jwksPort = HttpJwksAdapter()
            val oidcDiscoveryPort = HttpOidcDiscoveryAdapter()
            val oidcTokenValidator =
                OidcTokenValidator(
                    jwks = jwksPort,
                    verifier = JavaJwtVerifierAdapter(),
                )
            // The admin probe shares the same two adapters the login flow resolves through, so a
            // discovery test reports what a sign-in would actually get, not a second opinion.
            val identityProviderProbeService =
                IdentityProviderProbeService(
                    discovery = oidcDiscoveryPort,
                    jwks = jwksPort,
                )
            val jitProvisioningService =
                JitProvisioningService(
                    userRepository = userRepository,
                    socialAccountRepository = socialAccountRepository,
                    auditLog = auditLogAdapter,
                    references = BrokeredReferenceHasher(config.secretKey),
                    applicationRepository = applicationRepository,
                    roleRepository = roleRepository,
                )
            val socialLoginService =
                SocialLoginService(
                    identityProviderRepository = identityProviderRepository,
                    socialAccountRepository = socialAccountRepository,
                    userRepository = userRepository,
                    tenantRepository = tenantRepository,
                    passwordHasher = passwordHasher,
                    auditLog = auditLogAdapter,
                    providerResolver =
                        TenantAwareSocialProviderResolver(
                            compiledIn =
                                mapOf(
                                    ProviderKey.GOOGLE to GoogleOAuthAdapter(),
                                    ProviderKey.GITHUB to GitHubOAuthAdapter(),
                                ),
                            identityProviders = identityProviderRepository,
                            discovery = oidcDiscoveryPort,
                            tokenValidator = oidcTokenValidator,
                            formPoster = JdkHttpFormPoster(),
                        ),
                    collisionCheck = identifierCollisionCheck,
                    applicationRepository = applicationRepository,
                    roleRepository = roleRepository,
                    jitProvisioning = jitProvisioningService,
                )

            // -- WebAuthn (passkeys) ------------------------------------------
            val rpHost = java.net.URI(config.baseUrl).host
            val yubicoRelyingParty: RelyingParty =
                RelyingParty
                    .builder()
                    .identity(
                        RelyingPartyIdentity
                            .builder()
                            .id(rpHost)
                            .name("Kotauth")
                            .build(),
                    ).credentialRepository(
                        YubicoCredentialRepositoryBridge(webAuthnCredentialRepository, config.secretKey),
                    ).origins(setOf(config.baseUrl))
                    .allowOriginPort(false)
                    .allowOriginSubdomain(false)
                    .build()
            val relyingPartyAdapter: RelyingPartyAdapter = YubicoRelyingPartyAdapter(yubicoRelyingParty)
            val webAuthnService =
                WebAuthnService(
                    credentialRepository = webAuthnCredentialRepository,
                    challenges = PostgresWebAuthnChallengeRepository(),
                    startLimiter =
                        buildRateLimiter(
                            max = PASSKEY_START_LIMIT_PER_MINUTE,
                            windowSecs = 60,
                            prefix = "passkey_start",
                        ),
                    secondFactorStartLimiter =
                        buildRateLimiter(
                            max = PASSKEY_SECOND_FACTOR_START_LIMIT,
                            windowSecs = PASSKEY_SECOND_FACTOR_START_WINDOW_SECONDS,
                            prefix = "passkey_2fa_start",
                        ),
                    userRepository = userRepository,
                    tenantRepository = tenantRepository,
                    relyingParty = relyingPartyAdapter,
                    secretKey = config.secretKey,
                    auditLog = auditLogAdapter,
                    factorChangeNotifier = factorChangeNotifier,
                    recoveryCodes = recoveryCodeLifecycle,
                )
            val linkedIdentityService =
                com.kauth.domain.service.LinkedIdentityService(
                    socialAccounts = socialAccountRepository,
                    users = userRepository,
                    tenants = tenantRepository,
                    identityProviders = identityProviderRepository,
                    passkeys = webAuthnCredentialRepository,
                    auditLog = auditLogAdapter,
                    factorChangeNotifier = factorChangeNotifier,
                )

            // -- Key rotation -------------------------------------------------
            val keyRotationService =
                KeyRotationService(
                    tenantKeyRepository = tenantKeyRepository,
                    tenantRepository = tenantRepository,
                    tokenPort = tokenAdapter,
                    auditLog = auditLogAdapter,
                )

            // -- Demo seed ----------------------------------------------------
            if (config.isDemoMode) {
                DemoSeedService(
                    tenantRepository = tenantRepository,
                    userRepository = userRepository,
                    applicationRepository = applicationRepository,
                    passwordHasher = passwordHasher,
                    keyProvisioningService = keyProvisioning,
                    portalClientProvisioning = portalClientProvisioning,
                    roleGroupService = roleGroupService,
                    roleRepository = roleRepository,
                    auditLog = auditLogAdapter,
                    webhookEndpointRepository = webhookEndpointRepository,
                    themeRepository = themeRepository,
                    baseUrl = config.baseUrl,
                ).seedIfEmpty()
            }

            // -- Rate limiters ------------------------------------------------

            val loginLimiter = buildRateLimiter(max = 5, windowSecs = 60, prefix = "login")
            val registerLimiter = buildRateLimiter(max = 3, windowSecs = 300, prefix = "register")
            val tokenLimiter = buildRateLimiter(max = 20, windowSecs = 60, prefix = "token")
            val mfaLimiter = buildRateLimiter(max = 5, windowSecs = 300, prefix = "mfa")
            val otpEmailLimiter = buildRateLimiter(max = 3, windowSecs = 900, prefix = "otp_email")
            val otpIpLimiter = buildRateLimiter(max = 10, windowSecs = 900, prefix = "otp_ip")
            val emailOtpService =
                EmailOtpService(
                    tenantRepository = tenantRepository,
                    userRepository = userRepository,
                    challengeRepository = emailOtpChallengeRepository,
                    lockoutRepository = PostgresEmailOtpLockoutRepository(),
                    applicationRepository = applicationRepository,
                    authorizationCodeRepository = authCodeRepository,
                    emailPort = emailAdapter,
                    auditLog = auditLogAdapter,
                    resourceServerRepository = resourceServerRepository,
                    roleRepository = roleRepository,
                    emailScope = applicationScope,
                    accountSendLimiter = buildRateLimiter(max = 3, windowSecs = 900, prefix = "otp_account"),
                )
            val passkeyAuthLimiter = buildRateLimiter(max = 10, windowSecs = 60, prefix = "passkey_auth")
            // Two requests per sign-in attempt, both of which reach an issuer over the network.
            val socialLoginLimiter = buildRateLimiter(max = 10, windowSecs = 60, prefix = "social_login")
            val botCheckService =
                BotCheckService(listOf(TurnstileBotVerifier()))
            val emailConfirmationService =
                EmailConfirmationService(
                    userRepository = userRepository,
                    credentialFlowService = credentialFlowService,
                    emailPort = emailAdapter,
                    auditLog = auditLogAdapter,
                    // One confirmation link per user every five minutes, however often they sign in.
                    linkLimiter = buildRateLimiter(max = 1, windowSecs = 300, prefix = "confirm_email"),
                    // Taken-email notices: three an hour per address.
                    noticeLimiter = buildRateLimiter(max = 3, windowSecs = 3600, prefix = "signup_notice"),
                    baseUrl = config.baseUrl,
                )
            val usernameChangeService =
                com.kauth.domain.service.UsernameChangeService(
                    users = userRepository,
                    tenants = tenantRepository,
                    auditLog = auditLogAdapter,
                    attemptLimiter = buildRateLimiter(max = 10, windowSecs = 3600, prefix = "username_change"),
                )
            val apiWriteLimiter = buildRateLimiter(max = 60, windowSecs = 60, prefix = "api_write")
            // Reads are throttled far more generously than writes (300/min vs 60/min) and, unlike
            // every other limiter here, fail OPEN on a Redis outage: a rate limiter guards against
            // abuse, not correctness, so an unthrottled read window is recoverable, while failing
            // closed would 429 every read across the admin UI, portal, and SCIM the instant Redis
            // is unreachable — coupling total read availability to a cache dependency. Do not copy
            // this default to any other limiter; every one of the above deliberately fails closed.
            val apiReadLimiter = buildRateLimiter(max = 300, windowSecs = 60, prefix = "api_read", failOpen = true)

            // -- Session keys (derived from KAUTH_SECRET_KEY) --------------------
            val portalSessionKey: ByteArray =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest("portal-session:${config.secretKey}".toByteArray(Charsets.UTF_8))

            val adminSessionKey: ByteArray =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest("admin-session:${config.secretKey}".toByteArray(Charsets.UTF_8))

            // -- Tenant backup/restore (v1.9.0) ------------------------------
            val backupEncryptionPort: BackupEncryptionPort = Pbkdf2AesGcmBackupEncryption()
            val backupTransactionRunner = ExposedTransactionRunner()
            val flywaySchemaVersion =
                FlywaySchemaHead.read(
                    DbConfig(
                        dbUrl = config.dbUrl,
                        dbUser = config.dbUser,
                        dbPassword = config.dbPassword,
                        dbPoolMaxSize = config.dbPoolMaxSize,
                        dbPoolMinIdle = config.dbPoolMinIdle,
                    ),
                )
            val backupExporterService =
                BackupExporterService(
                    tenantRepository = tenantRepository,
                    userRepository = userRepository,
                    applicationRepository = applicationRepository,
                    roleRepository = roleRepository,
                    groupRepository = groupRepository,
                    claimMapperRepository = tenantClaimMapperRepository,
                    identityProviderRepository = identityProviderRepository,
                    tenantKeyRepository = tenantKeyRepository,
                    userAttributeRepository = userAttributeRepository,
                    auditLogRepository = auditLogRepository,
                    resourceServerRepository = resourceServerRepository,
                    assetStore = assetStore,
                )
            val backupImporterService =
                BackupImporterService(
                    tenantRepository = tenantRepository,
                    userRepository = userRepository,
                    applicationRepository = applicationRepository,
                    roleRepository = roleRepository,
                    groupRepository = groupRepository,
                    claimMapperRepository = tenantClaimMapperRepository,
                    identityProviderRepository = identityProviderRepository,
                    tenantKeyRepository = tenantKeyRepository,
                    themeRepository = themeRepository,
                    portalConfigRepository = portalConfigRepository,
                    userAttributeRepository = userAttributeRepository,
                    emailBrandingRepository = emailBrandingRepository,
                    auditLogPort = auditLogAdapter,
                    transactionRunner = backupTransactionRunner,
                    resourceServerRepository = resourceServerRepository,
                    tenantProvisioning =
                        TenantProvisioner(
                            keyProvisioning,
                            portalClientProvisioning,
                            apiKeyBootstrapService,
                        ),
                    assetStore = assetStore,
                    imageProcessor = ImageIoImageProcessor(),
                )

            return ServiceGraph(
                authService = authService,
                oauthService = oauthService,
                accountService = accountService,
                workspaceSettingsService = workspaceSettingsService,
                resourceServerService = resourceServerService,
                adminUserService = adminUserService,
                applicationManagementService = applicationManagementService,
                roleGroupService = roleGroupService,
                launcherService = launcherService,
                impersonationService = impersonationService,
                credentialFlowService = credentialFlowService,
                accountSelfService = accountSelfService,
                mfaService = mfaService,
                socialLoginService = socialLoginService,
                emailOtpService = emailOtpService,
                apiKeyService = apiKeyService,
                apiKeyBootstrapService = apiKeyBootstrapService,
                webhookService = webhookService,
                webhookEndpointService = webhookEndpointService,
                corsService = corsService,
                corsOriginCache = corsOriginCache,
                tenantRepository = tenantRepository,
                applicationRepository = applicationRepository,
                resourceServerRepository = resourceServerRepository,
                userRepository = userRepository,
                sessionRepository = sessionRepository,
                auditLogRepository = auditLogRepository,
                auditLogSearch = auditLogSearch,
                workspaceOverviewService =
                    WorkspaceOverviewService(
                        users = userRepository,
                        applications = applicationRepository,
                        sessions = sessionRepository,
                        overviewQuery = workspaceOverviewQuery,
                        mfaOverview = PostgresMfaOverviewQuery(),
                        webhookEndpoints = webhookEndpointRepository,
                        webhookDeliveries = webhookDeliveryRepository,
                        auditLog = auditLogSearch,
                    ),
                mfaRepository = mfaRepository,
                roleRepository = roleRepository,
                groupRepository = groupRepository,
                identityProviderRepository = identityProviderRepository,
                identityProviderService = IdentityProviderService(identityProviderRepository, tenantRepository),
                identityProviderProbeService = identityProviderProbeService,
                portalConfigRepository = portalConfigRepository,
                themeRepository = themeRepository,
                emailBrandingRepository = emailBrandingRepository,
                emailOtpChallengeRepository = emailOtpChallengeRepository,
                keyProvisioningService = keyProvisioning,
                workspaceCreationService = workspaceCreationService,
                workspaceDeletionService = workspaceDeletionService,
                workspacePatchService = workspacePatchService,
                portalClientProvisioning = portalClientProvisioning,
                workspaceHostCache = workspaceHostCache,
                adminClientProvisioning = adminClientProvisioning,
                adminSessionKey = adminSessionKey,
                loginRateLimiter = loginLimiter,
                registerRateLimiter = registerLimiter,
                tokenRateLimiter = tokenLimiter,
                mfaRateLimiter = mfaLimiter,
                otpEmailRateLimiter = otpEmailLimiter,
                otpIpRateLimiter = otpIpLimiter,
                apiWriteRateLimiter = apiWriteLimiter,
                apiReadRateLimiter = apiReadLimiter,
                portalSessionKey = portalSessionKey,
                encryptionService = encryptionService,
                socialAccountRepository = socialAccountRepository,
                keyRotationService = keyRotationService,
                tenantKeyRepository = tenantKeyRepository,
                userAttributeService = userAttributeService,
                claimMapperService = claimMapperService,
                translationPort = translationPort,
                redisClientHolder = redisClientHolder,
                applicationScope = applicationScope,
                backupExporterService = backupExporterService,
                backupImporterService = backupImporterService,
                backupEncryptionPort = backupEncryptionPort,
                auditLogPort = auditLogAdapter,
                webAuthnService = webAuthnService,
                linkedIdentityService = linkedIdentityService,
                usernameChangeService = usernameChangeService,
                botCheckService = botCheckService,
                emailConfirmationService = emailConfirmationService,
                botCheckSettingsService = botCheckSettingsService,
                consentService = consentService,
                webAuthnCredentialRepository = webAuthnCredentialRepository,
                securityMethodsService =
                    SecurityMethodsService(
                        identityProviderRepository = identityProviderRepository,
                    ),
                passkeyRateLimiter = passkeyAuthLimiter,
                socialRateLimiter = socialLoginLimiter,
                flywaySchemaVersion = flywaySchemaVersion,
                transactionRunner = backupTransactionRunner,
                assetStore = assetStore,
                brandingAssetService = brandingAssetService,
            )
        }
    }
}
