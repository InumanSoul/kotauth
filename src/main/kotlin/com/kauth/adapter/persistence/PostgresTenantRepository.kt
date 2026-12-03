package com.kauth.adapter.persistence

import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.BotCheckProvider
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.PortalConfig
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.SignInFlow
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantEmailBranding
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.port.EncryptionPort
import com.kauth.domain.port.TenantRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.ZoneOffset

/**
 * Persistence adapter — implements TenantRepository using PostgreSQL + Exposed.
 *
 * Reads compose the full [Tenant] aggregate via LEFT JOINs to workspace_theme
 * and workspace_portal_config. Theme and portal config are separate tables but
 * exposed as composed value objects on [Tenant] to keep all existing call sites
 * working without changes.
 *
 * Writes only touch the tenants table — theme updates go through ThemeRepository
 * and portal config through PortalConfigRepository.
 *
 * SMTP password is encrypted/decrypted transparently using [EncryptionPort].
 *
 * Reads skip soft-deleted workspaces (`deleted_at IS NOT NULL`); [existsBySlug] does not, so a
 * deleted workspace's slug stays reserved.
 */
class PostgresTenantRepository(
    private val encryptionService: EncryptionPort,
) : TenantRepository {
    private val log = LoggerFactory.getLogger(PostgresTenantRepository::class.java)

    private val tenantJoined =
        TenantsTable
            .join(
                WorkspaceThemeTable,
                JoinType.LEFT,
                onColumn = TenantsTable.id,
                otherColumn = WorkspaceThemeTable.tenantId,
            ).join(
                WorkspacePortalConfigTable,
                JoinType.LEFT,
                onColumn = TenantsTable.id,
                otherColumn = WorkspacePortalConfigTable.tenantId,
            ).join(
                TenantSecurityConfigTable,
                JoinType.LEFT,
                onColumn = TenantsTable.id,
                otherColumn = TenantSecurityConfigTable.tenantId,
            ).join(
                TenantEmailBrandingTable,
                JoinType.LEFT,
                onColumn = TenantsTable.id,
                otherColumn = TenantEmailBrandingTable.tenantId,
            )

    override fun findBySlug(slug: String): Tenant? =
        transaction {
            tenantJoined
                .selectAll()
                .where { (TenantsTable.slug eq slug) and TenantsTable.deletedAt.isNull() }
                .map { it.toTenant() }
                .singleOrNull()
        }

    override fun existsBySlug(slug: String): Boolean =
        transaction {
            TenantsTable
                .selectAll()
                .where { TenantsTable.slug eq slug }
                .count() > 0
        }

    override fun findAll(): List<Tenant> =
        transaction {
            tenantJoined
                .selectAll()
                .where { TenantsTable.deletedAt.isNull() }
                .orderBy(TenantsTable.id)
                .map { it.toTenant() }
        }

    override fun findDeletedSlugs(): Set<String> =
        transaction {
            TenantsTable
                .select(TenantsTable.slug)
                .where { TenantsTable.deletedAt.isNotNull() }
                .map { it[TenantsTable.slug] }
                .toSet()
        }

    override fun findById(id: TenantId): Tenant? =
        transaction {
            tenantJoined
                .selectAll()
                .where { (TenantsTable.id eq id.value) and TenantsTable.deletedAt.isNull() }
                .map { it.toTenant() }
                .singleOrNull()
        }

    override fun softDelete(
        id: TenantId,
        deletedAt: Instant,
    ): Boolean =
        transaction {
            TenantsTable.update({ (TenantsTable.id eq id.value) and TenantsTable.deletedAt.isNull() }) {
                it[TenantsTable.deletedAt] = deletedAt.atOffset(ZoneOffset.UTC)
            } > 0
        }

    private fun UpdateBuilder<*>.writeSecurityConfig(sc: SecurityConfig) {
        this[TenantSecurityConfigTable.passwordMinLength] = sc.passwordMinLength
        this[TenantSecurityConfigTable.passwordRequireSpecial] = sc.passwordRequireSpecial
        this[TenantSecurityConfigTable.passwordRequireUppercase] = sc.passwordRequireUppercase
        this[TenantSecurityConfigTable.passwordRequireNumber] = sc.passwordRequireNumber
        this[TenantSecurityConfigTable.passwordHistoryCount] = sc.passwordHistoryCount
        this[TenantSecurityConfigTable.passwordMaxAgeDays] = sc.passwordMaxAgeDays
        this[TenantSecurityConfigTable.passwordBlacklistEnabled] = sc.passwordBlacklistEnabled
        this[TenantSecurityConfigTable.mfaPolicy] = sc.mfaPolicy
        this[TenantSecurityConfigTable.lockoutMaxAttempts] = sc.lockoutMaxAttempts
        this[TenantSecurityConfigTable.lockoutDurationMinutes] = sc.lockoutDurationMinutes
        this[TenantSecurityConfigTable.corsAllowCredentials] = sc.corsAllowCredentials
        this[TenantSecurityConfigTable.hibpCheckEnabled] = sc.hibpCheckEnabled
        this[TenantSecurityConfigTable.magicLinkEnabled] = sc.magicLinkEnabled
        this[TenantSecurityConfigTable.magicLinkTokenTtlMinutes] = sc.magicLinkTokenTtlMinutes
        this[TenantSecurityConfigTable.passwordLoginEnabled] = sc.passwordLoginEnabled
        this[TenantSecurityConfigTable.emailOtpSignupEnabled] = sc.emailOtpSignupEnabled
        this[TenantSecurityConfigTable.emailOtpLockoutThreshold] = sc.emailOtpLockoutThreshold
        this[TenantSecurityConfigTable.emailOtpLoginEnabled] = sc.emailOtpLoginEnabled
        this[TenantSecurityConfigTable.usernameChangeEnabled] = sc.usernameChangeEnabled
        this[TenantSecurityConfigTable.signInFlow] = sc.signInFlow.name
        this[TenantSecurityConfigTable.loginIdentifierMode] = sc.loginIdentifierMode.name
    }

    override fun update(tenant: Tenant): Tenant =
        transaction {
            val encryptedPassword: String? =
                tenant.smtpPassword?.let { encryptionService.encrypt(it) }

            TenantsTable.update({ TenantsTable.id eq tenant.id.value }) {
                it[displayName] = tenant.displayName
                it[issuerUrl] = tenant.issuerUrl
                it[publicBaseUrl] = tenant.publicBaseUrl
                it[tokenExpirySeconds] = tenant.tokenExpirySeconds.toInt()
                it[refreshTokenExpirySeconds] = tenant.refreshTokenExpirySeconds.toInt()
                it[registrationEnabled] = tenant.registrationEnabled
                it[emailVerificationRequired] = tenant.emailVerificationRequired
                it[nameFormat] = tenant.nameFormat.name
                it[smtpHost] = tenant.smtpHost
                it[smtpPort] = tenant.smtpPort
                it[smtpUsername] = tenant.smtpUsername
                it[smtpPassword] = encryptedPassword
                it[smtpFromAddress] = tenant.smtpFromAddress
                it[smtpFromName] = tenant.smtpFromName
                it[smtpTlsEnabled] = tenant.smtpTlsEnabled
                it[smtpEnabled] = tenant.smtpEnabled
                it[maxConcurrentSessions] = tenant.maxConcurrentSessions
                it[passkeysEnabled] = tenant.passkeysEnabled
                it[botCheckEnabled] = tenant.botCheck.enabled
                it[botCheckProvider] = tenant.botCheck.provider.name
                it[botCheckSiteKey] = tenant.botCheck.siteKey
                // An unreadable secret stays as stored, for an operator to recover or replace.
                if (!tenant.botCheck.secretUnreadable) {
                    it[botCheckSecretKey] = tenant.botCheck.secretKey?.let { s -> encryptionService.encrypt(s) }
                }
                it[botCheckFailOpen] = tenant.botCheck.failOpen
            }
            // Upsert: update if exists, insert if the row was never created
            val updatedRows =
                TenantSecurityConfigTable.update({
                    TenantSecurityConfigTable.tenantId eq tenant.id.value
                }) { it.writeSecurityConfig(tenant.securityConfig) }
            if (updatedRows == 0) {
                TenantSecurityConfigTable.insert {
                    it[tenantId] = tenant.id.value
                    it.writeSecurityConfig(tenant.securityConfig)
                }
            }
            tenantJoined
                .selectAll()
                .where { TenantsTable.id eq tenant.id.value }
                .single()
                .toTenant()
        }

    override fun create(
        slug: String,
        displayName: String,
        issuerUrl: String?,
        registrationEnabled: Boolean,
        emailVerificationRequired: Boolean,
    ): Tenant =
        transaction {
            val insertedId =
                TenantsTable.insert {
                    it[TenantsTable.slug] = slug
                    it[TenantsTable.displayName] = displayName
                    it[TenantsTable.issuerUrl] = issuerUrl
                    it[TenantsTable.registrationEnabled] = registrationEnabled
                    it[TenantsTable.emailVerificationRequired] = emailVerificationRequired
                } get TenantsTable.id

            // Create default security config row for the new tenant
            TenantSecurityConfigTable.insert {
                it[tenantId] = insertedId
            }

            tenantJoined
                .selectAll()
                .where { TenantsTable.id eq insertedId }
                .single()
                .toTenant()
        }

    private fun ResultRow.toTenant(): Tenant {
        val encryptedPw = this[TenantsTable.smtpPassword]
        val decryptedPw = encryptedPw?.let { encryptionService.decrypt(it) }
        val storedBotSecret = this[TenantsTable.botCheckSecretKey]
        val botCheckSecret = storedBotSecret?.let { encryptionService.decrypt(it) }
        val botCheckSecretUnreadable = storedBotSecret != null && botCheckSecret == null
        if (botCheckSecretUnreadable) {
            log.error(
                "Bot check secret for workspace {} can't be decrypted; sign-ups are refused",
                this[TenantsTable.slug],
            )
        }

        return Tenant(
            id = TenantId(this[TenantsTable.id]),
            slug = this[TenantsTable.slug],
            displayName = this[TenantsTable.displayName],
            issuerUrl = this[TenantsTable.issuerUrl],
            publicBaseUrl = this[TenantsTable.publicBaseUrl],
            tokenExpirySeconds = this[TenantsTable.tokenExpirySeconds].toLong(),
            refreshTokenExpirySeconds = this[TenantsTable.refreshTokenExpirySeconds].toLong(),
            registrationEnabled = this[TenantsTable.registrationEnabled],
            emailVerificationRequired = this[TenantsTable.emailVerificationRequired],
            nameFormat = NameFormat.fromStorage(this[TenantsTable.nameFormat]),
            securityConfig = toSecurityConfig(),
            theme = toTheme(),
            smtpHost = this[TenantsTable.smtpHost],
            smtpPort = this[TenantsTable.smtpPort],
            smtpUsername = this[TenantsTable.smtpUsername],
            smtpPassword = decryptedPw,
            smtpFromAddress = this[TenantsTable.smtpFromAddress],
            smtpFromName = this[TenantsTable.smtpFromName],
            smtpTlsEnabled = this[TenantsTable.smtpTlsEnabled],
            smtpEnabled = this[TenantsTable.smtpEnabled],
            maxConcurrentSessions = this[TenantsTable.maxConcurrentSessions],
            portalConfig = toPortalConfig(),
            emailBranding = toEmailBranding(),
            passkeysEnabled = this[TenantsTable.passkeysEnabled],
            botCheck =
                BotCheckConfig(
                    enabled = this[TenantsTable.botCheckEnabled],
                    provider = BotCheckProvider.fromStorage(this[TenantsTable.botCheckProvider]),
                    siteKey = this[TenantsTable.botCheckSiteKey],
                    secretKey = botCheckSecret,
                    secretUnreadable = botCheckSecretUnreadable,
                    failOpen = this[TenantsTable.botCheckFailOpen],
                ),
        )
    }

    private fun ResultRow.toSecurityConfig(): SecurityConfig {
        // When there is no row in tenant_security_config yet (LEFT JOIN returns null),
        // fall back to the defaults defined on SecurityConfig.
        getOrNull(TenantSecurityConfigTable.lockoutMaxAttempts) ?: return SecurityConfig()
        return SecurityConfig(
            passwordMinLength = this[TenantSecurityConfigTable.passwordMinLength],
            passwordRequireSpecial = this[TenantSecurityConfigTable.passwordRequireSpecial],
            passwordRequireUppercase = this[TenantSecurityConfigTable.passwordRequireUppercase],
            passwordRequireNumber = this[TenantSecurityConfigTable.passwordRequireNumber],
            passwordHistoryCount = this[TenantSecurityConfigTable.passwordHistoryCount],
            passwordMaxAgeDays = this[TenantSecurityConfigTable.passwordMaxAgeDays],
            passwordBlacklistEnabled = this[TenantSecurityConfigTable.passwordBlacklistEnabled],
            mfaPolicy = this[TenantSecurityConfigTable.mfaPolicy],
            lockoutMaxAttempts = this[TenantSecurityConfigTable.lockoutMaxAttempts],
            lockoutDurationMinutes = this[TenantSecurityConfigTable.lockoutDurationMinutes],
            corsAllowCredentials = this[TenantSecurityConfigTable.corsAllowCredentials],
            hibpCheckEnabled = this[TenantSecurityConfigTable.hibpCheckEnabled],
            magicLinkEnabled = this[TenantSecurityConfigTable.magicLinkEnabled],
            magicLinkTokenTtlMinutes = this[TenantSecurityConfigTable.magicLinkTokenTtlMinutes],
            passwordLoginEnabled = this[TenantSecurityConfigTable.passwordLoginEnabled],
            emailOtpSignupEnabled = this[TenantSecurityConfigTable.emailOtpSignupEnabled],
            emailOtpLockoutThreshold = this[TenantSecurityConfigTable.emailOtpLockoutThreshold],
            emailOtpLoginEnabled = this[TenantSecurityConfigTable.emailOtpLoginEnabled],
            usernameChangeEnabled = this[TenantSecurityConfigTable.usernameChangeEnabled],
            signInFlow = SignInFlow.fromStorage(this[TenantSecurityConfigTable.signInFlow]),
            loginIdentifierMode =
                LoginIdentifierMode.fromStorage(this[TenantSecurityConfigTable.loginIdentifierMode]),
        )
    }

    private fun ResultRow.toEmailBranding(): TenantEmailBranding? {
        val id = getOrNull(TenantEmailBrandingTable.id) ?: return null
        return TenantEmailBranding(
            id = id,
            tenantId = TenantId(this[TenantEmailBrandingTable.tenantId]),
            brandName = this[TenantEmailBrandingTable.brandName],
            brandColorHex = this[TenantEmailBrandingTable.brandColorHex],
            brandLogoUrl = this[TenantEmailBrandingTable.brandLogoUrl],
            supportEmail = this[TenantEmailBrandingTable.supportEmail],
            fromDisplayName = this[TenantEmailBrandingTable.fromDisplayName],
        )
    }

    private fun ResultRow.toTheme(): TenantTheme {
        val accent = getOrNull(WorkspaceThemeTable.accentColor) ?: return TenantTheme.DEFAULT
        return TenantTheme(
            accentColor = accent,
            accentHoverColor = this[WorkspaceThemeTable.accentHover],
            accentForeground = this[WorkspaceThemeTable.accentForeground],
            bgDeep = this[WorkspaceThemeTable.bgDeep],
            surface = this[WorkspaceThemeTable.surface],
            fontFamily = this[WorkspaceThemeTable.fontFamily],
            bgInput = this[WorkspaceThemeTable.bgInput],
            borderColor = this[WorkspaceThemeTable.borderColor],
            borderRadius = this[WorkspaceThemeTable.borderRadius],
            textPrimary = this[WorkspaceThemeTable.textPrimary],
            textMuted = this[WorkspaceThemeTable.textMuted],
            logoUrl = this[WorkspaceThemeTable.logoUrl],
            faviconUrl = this[WorkspaceThemeTable.faviconUrl],
            defaultLocale = this[WorkspaceThemeTable.defaultLocale],
            loginLayout =
                runCatching { LoginLayout.valueOf(this[WorkspaceThemeTable.loginLayout]) }
                    .getOrDefault(LoginLayout.CENTERED),
            loginBackgroundUrl = this[WorkspaceThemeTable.loginBackgroundUrl],
            loginTagline = this[WorkspaceThemeTable.loginTagline],
            errorColor = this[WorkspaceThemeTable.errorColor],
            successColor = this[WorkspaceThemeTable.successColor],
            showSignInApp = this[WorkspaceThemeTable.showSignInApp],
        )
    }

    private fun ResultRow.toPortalConfig(): PortalConfig {
        val layoutStr = getOrNull(WorkspacePortalConfigTable.layout) ?: return PortalConfig()
        return PortalConfig(
            layout =
                runCatching {
                    PortalLayout.valueOf(layoutStr)
                }.getOrDefault(PortalLayout.SIDEBAR),
        )
    }
}
