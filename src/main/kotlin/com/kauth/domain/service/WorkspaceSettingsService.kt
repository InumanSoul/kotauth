package com.kauth.domain.service

import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.EMAIL_LOGO_ASSET_MESSAGE
import com.kauth.domain.model.EMAIL_OTP_LOCKOUT_THRESHOLD
import com.kauth.domain.model.MAGIC_LINK_TTL_MINUTES
import com.kauth.domain.model.MAX_SESSIONS_PER_APP
import com.kauth.domain.model.PASSWORD_MIN_LENGTH_RANGE
import com.kauth.domain.model.PortalConfig
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.PublicBaseUrl
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantEmailBranding
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.WorkspaceSettingsUpdate
import com.kauth.domain.model.assetPath
import com.kauth.domain.model.assetPathRefusal
import com.kauth.domain.model.by
import com.kauth.domain.model.isAssetPath
import com.kauth.domain.port.AssetStore
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.CorsPort
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.PortalConfigRepository
import com.kauth.domain.port.TenantEmailBrandingRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.ThemeRepository
import com.kauth.domain.util.validateTenantTheme

class WorkspaceSettingsService(
    private val tenantRepository: TenantRepository,
    private val auditLog: AuditLogPort,
    private val themeRepository: ThemeRepository? = null,
    private val portalConfigRepository: PortalConfigRepository? = null,
    private val emailBrandingRepository: TenantEmailBrandingRepository? = null,
    private val corsPort: CorsPort? = null,
    // Re-registers redirect URIs (the portal client's) that live on the workspace's public origin.
    private val onPublicOriginChanged: (Tenant) -> Unit = {},
    private val assetStore: AssetStore? = null,
    private val identityProviderRepository: IdentityProviderRepository? = null,
) {
    fun createWorkspace(
        slug: String,
        displayName: String,
        issuerUrl: String?,
        registrationEnabled: Boolean = true,
        emailVerificationRequired: Boolean = false,
        actor: AuditActor? = null,
    ): AdminResult<Tenant> {
        if (slug.isBlank()) {
            return AdminResult.Failure(AdminError.Validation("Slug is required."))
        }
        if (!slug.matches(Regex("[a-z0-9-]+"))) {
            return AdminResult.Failure(
                AdminError.Validation("Slug may only contain lowercase letters, numbers, and hyphens."),
            )
        }
        if (slug == Tenant.MASTER_SLUG) {
            return AdminResult.Failure(AdminError.Validation("The slug 'master' is reserved."))
        }
        if (displayName.isBlank()) {
            return AdminResult.Failure(AdminError.Validation("Display name is required."))
        }
        if (tenantRepository.existsBySlug(slug)) {
            return AdminResult.Failure(AdminError.Conflict("A workspace with slug '$slug' already exists."))
        }
        val tenant =
            tenantRepository.create(slug, displayName, issuerUrl, registrationEnabled, emailVerificationRequired)
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_TENANT_CREATED,
                ipAddress = null,
                userAgent = null,
                details =
                    mapOf(
                        "slug" to slug,
                        "displayName" to displayName,
                        "registrationEnabled" to registrationEnabled.toString(),
                        "emailVerificationRequired" to emailVerificationRequired.toString(),
                    ),
            ).by(actor),
        )
        return AdminResult.Success(tenant)
    }

    /** [actor] is the console administrator making the change, recorded on its security events. */
    fun updateWorkspaceSettings(
        slug: String,
        update: WorkspaceSettingsUpdate,
        actor: AuditActor? = null,
    ): AdminResult<Tenant> {
        val tenant =
            tenantRepository.findBySlug(slug)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace '$slug' not found."))

        validateWorkspaceSettings(update, tenant)?.let { return AdminResult.Failure(it) }
        (update.publicBaseUrl?.takeIf { it.isNotBlank() }?.let(PublicBaseUrl::parse) as? PublicBaseUrl.Result.Invalid)
            ?.let { return AdminResult.Failure(AdminError.Validation(it.reason)) }

        val updated = applyWorkspaceSettings(tenant, update)
        val saved = tenantRepository.update(updated)
        if (saved.publicBaseUrl != tenant.publicBaseUrl) onPublicOriginChanged(saved)

        corsPort?.invalidate(slug)
        recordWorkspaceSettingsAudit(tenant, update, actor)

        return AdminResult.Success(saved)
    }

    fun updateTheme(
        slug: String,
        theme: TenantTheme,
        actor: AuditActor? = null,
    ): AdminResult<TenantTheme> {
        val repo =
            themeRepository
                ?: return AdminResult.Failure(AdminError.Validation("Theme repository not configured."))
        val tenant =
            tenantRepository.findBySlug(slug)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace '$slug' not found."))

        val sanitized =
            when (val checked = checkedTheme(tenant, theme, assetStore)) {
                is AdminResult.Failure -> return checked
                is AdminResult.Success -> checked.value
            }
        val saved = repo.upsert(tenant.id, sanitized)
        releaseReplacedImages(tenant, saved)

        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_TENANT_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("slug" to slug, "action" to "theme_updated"),
            ).by(actor),
        )

        return AdminResult.Success(saved)
    }

    /** The theme [updateTheme] would store for [theme], or the reason it would refuse it; nothing is saved. */
    fun checkTheme(
        slug: String,
        theme: TenantTheme,
    ): AdminResult<TenantTheme> {
        val tenant =
            tenantRepository.findBySlug(slug)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace '$slug' not found."))
        return checkedTheme(tenant, theme, assetStore)
    }

    /** Points one theme image field at [url] (null clears it), through [updateTheme]. */
    fun setThemeImage(
        slug: String,
        slot: AssetSlot,
        url: String?,
        actor: AuditActor? = null,
    ): AdminResult<TenantTheme> {
        if (slot !in WORKSPACE_IMAGE_SLOTS) {
            return AdminResult.Failure(AdminError.Validation(APP_ICON_NOT_WORKSPACE_IMAGE))
        }
        val tenant =
            tenantRepository.findBySlug(slug)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace '$slug' not found."))
        val current = themeRepository?.findByTenantId(tenant.id) ?: TenantTheme.DEFAULT
        val updated =
            when (slot) {
                AssetSlot.LOGO -> current.copy(logoUrl = url)
                AssetSlot.FAVICON -> current.copy(faviconUrl = url)
                else -> current.copy(loginBackgroundUrl = url)
            }
        return updateTheme(slug, updated, actor)
    }

    fun updateEmailBranding(
        slug: String,
        branding: TenantEmailBranding,
        actor: AuditActor? = null,
    ): AdminResult<TenantEmailBranding> {
        val repo = emailBrandingRepository ?: return AdminResult.Success(branding)
        val tenant =
            tenantRepository.findBySlug(slug)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace '$slug' not found."))

        val supportEmail = branding.supportEmail?.trim()?.takeIf { it.isNotBlank() }
        if (supportEmail != null && "@" !in supportEmail) {
            return AdminResult.Failure(AdminError.Validation("Support email must be a valid address."))
        }
        val color = branding.brandColorHex?.trim()?.takeIf { it.isNotBlank() }
        if (color != null && !color.matches(Regex("^#[0-9a-fA-F]{3,6}$"))) {
            return AdminResult.Failure(AdminError.Validation("Brand color must be a hex value like #1FBCFF."))
        }
        val logoUrl = branding.brandLogoUrl?.trim()?.takeIf { it.isNotBlank() }
        // Checked only on a change, so re-saving a value stored before this rule never fails.
        val storedLogoUrl = repo.findByTenantId(tenant.id)?.brandLogoUrl
        if (logoUrl != null && logoUrl != storedLogoUrl && isAssetPath(logoUrl)) {
            return AdminResult.Failure(AdminError.Validation(EMAIL_LOGO_ASSET_MESSAGE))
        }

        val sanitized =
            TenantEmailBranding(
                tenantId = tenant.id,
                brandName = branding.brandName?.trim()?.takeIf { it.isNotBlank() },
                brandColorHex = color,
                brandLogoUrl = logoUrl,
                supportEmail = supportEmail,
                fromDisplayName = branding.fromDisplayName?.trim()?.takeIf { it.isNotBlank() },
            )

        val saved = repo.upsert(sanitized)
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_TENANT_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("slug" to slug, "action" to "email_branding_updated"),
            ).by(actor),
        )
        return AdminResult.Success(saved)
    }

    fun updatePortalLayout(
        slug: String,
        layout: PortalLayout,
        actor: AuditActor? = null,
    ): AdminResult<PortalConfig> {
        val repo =
            portalConfigRepository
                ?: return AdminResult.Failure(AdminError.Validation("Portal config repository not configured."))
        val tenant =
            tenantRepository.findBySlug(slug)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace '$slug' not found."))

        val saved = repo.upsert(tenant.id, PortalConfig(layout = layout))

        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_TENANT_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("slug" to slug, "action" to "portal_layout_updated", "layout" to layout.name),
            ).by(actor),
        )

        return AdminResult.Success(saved)
    }

    private fun validateWorkspaceSettings(
        update: WorkspaceSettingsUpdate,
        tenant: Tenant,
    ): AdminError? {
        if (update.displayName.isBlank()) {
            return AdminError.Validation("Display name is required.")
        }
        validateLifetimes(update, tenant)?.let { return it }
        // NIST SP 800-63B's floor. Checked only on a change, so a workspace saved lower before keeps saving.
        val minLengthChanged = update.passwordPolicyMinLength != tenant.securityConfig.passwordMinLength
        if (minLengthChanged && update.passwordPolicyMinLength !in PASSWORD_MIN_LENGTH_RANGE) {
            return AdminError.Validation("Password minimum length must be between 8 and 128.")
        }
        if (update.mfaPolicy !in MFA_POLICIES) {
            return AdminError.Validation("MFA policy must be 'optional', 'required', or 'required_admins'.")
        }
        // Refused rather than coerced: a negative attempt count used to become 0, which turns lockout
        // off. Checked only on a change, so a value stored before these bounds still saves.
        val current = tenant.securityConfig
        if (update.lockoutMaxAttempts != current.lockoutMaxAttempts &&
            update.lockoutMaxAttempts !in LOCKOUT_ATTEMPTS_RANGE
        ) {
            return AdminError.Validation("Max failed attempts must be between 0 (lockout off) and 100.")
        }
        if (update.lockoutDurationMinutes != current.lockoutDurationMinutes &&
            update.lockoutDurationMinutes !in LOCKOUT_MINUTES_RANGE
        ) {
            return AdminError.Validation("Lockout duration must be between 1 and 1440 minutes.")
        }
        if (update.maxConcurrentSessions != tenant.maxConcurrentSessions &&
            update.maxConcurrentSessions != null &&
            update.maxConcurrentSessions !in MAX_SESSIONS_PER_APP
        ) {
            return AdminError.Validation(
                "Sessions per application must be between 1 and 100, or empty for no limit.",
            )
        }
        if (tenant.isMaster && !update.passwordLoginEnabled) {
            return AdminError.Validation("Password sign-in cannot be disabled on the master workspace.")
        }
        return validateSignInMethods(update, tenant)
    }

    // An enabled identity provider is a way to sign in, so it keeps a workspace with every
    // built-in method off valid.
    private fun validateSignInMethods(
        update: WorkspaceSettingsUpdate,
        tenant: Tenant,
    ): AdminError? {
        val current = tenant.securityConfig
        if (!update.passwordLoginEnabled) {
            if (!update.hasBuiltInSignInMethod && !hasEnabledIdentityProvider(tenant)) {
                return AdminError.NoMethodsEnabled
            }
            if (current.passwordLoginEnabled && !tenant.isSmtpReady) return AdminError.SmtpRequired
        }
        val turnsOnEmailMethod =
            (update.magicLinkEnabled && !current.magicLinkEnabled) ||
                (update.emailOtpLoginEnabled && !current.emailOtpLoginEnabled)
        if (turnsOnEmailMethod && !tenant.isSmtpReady) {
            return AdminError.Validation(
                "SMTP must be configured and enabled before turning on magic links or email codes.",
            )
        }
        return null
    }

    private fun hasEnabledIdentityProvider(tenant: Tenant): Boolean =
        identityProviderRepository?.findEnabledByTenant(tenant.id)?.isNotEmpty() == true

    private fun applyWorkspaceSettings(
        tenant: Tenant,
        update: WorkspaceSettingsUpdate,
    ): Tenant =
        tenant.copy(
            displayName = update.displayName.trim(),
            issuerUrl = update.issuerUrl?.trim()?.takeIf { it.isNotBlank() },
            publicBaseUrl =
                update.publicBaseUrl?.takeIf { it.isNotBlank() }?.let {
                    (PublicBaseUrl.parse(it) as PublicBaseUrl.Result.Valid).origin
                },
            tokenExpirySeconds = update.tokenExpirySeconds,
            refreshTokenExpirySeconds = update.refreshTokenExpirySeconds,
            registrationEnabled = update.registrationEnabled,
            emailVerificationRequired = update.emailVerificationRequired,
            nameFormat = update.nameFormat,
            securityConfig =
                tenant.securityConfig.copy(
                    passwordMinLength = update.passwordPolicyMinLength,
                    passwordRequireSpecial = update.passwordPolicyRequireSpecial,
                    passwordRequireUppercase = update.passwordPolicyRequireUppercase,
                    passwordRequireNumber = update.passwordPolicyRequireNumber,
                    passwordHistoryCount = update.passwordPolicyHistoryCount.coerceIn(0, 24),
                    passwordMaxAgeDays = update.passwordPolicyMaxAgeDays.coerceIn(0, 365),
                    passwordBlacklistEnabled = update.passwordPolicyBlacklistEnabled,
                    mfaPolicy = update.mfaPolicy,
                    lockoutMaxAttempts = update.lockoutMaxAttempts,
                    lockoutDurationMinutes = update.lockoutDurationMinutes,
                    corsAllowCredentials = update.corsAllowCredentials,
                    hibpCheckEnabled = update.hibpCheckEnabled,
                    magicLinkEnabled = update.magicLinkEnabled,
                    magicLinkTokenTtlMinutes = update.magicLinkTokenTtlMinutes.coerceIn(MAGIC_LINK_TTL_MINUTES),
                    passwordLoginEnabled = update.passwordLoginEnabled,
                    emailOtpSignupEnabled = update.emailOtpSignupEnabled,
                    emailOtpLockoutThreshold = update.emailOtpLockoutThreshold.coerceIn(EMAIL_OTP_LOCKOUT_THRESHOLD),
                    emailOtpLoginEnabled = update.emailOtpLoginEnabled,
                    loginIdentifierMode = update.loginIdentifierMode,
                    usernameChangeEnabled = update.usernameChangeEnabled,
                    signInFlow = update.signInFlow,
                ),
            passkeysEnabled = update.passkeysEnabled,
            maxConcurrentSessions = update.maxConcurrentSessions,
        )

    private fun recordWorkspaceSettingsAudit(
        before: Tenant,
        update: WorkspaceSettingsUpdate,
        actor: AuditActor?,
    ) {
        auditLog.record(
            AuditEvent(
                tenantId = before.id,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_TENANT_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("slug" to before.slug, "displayName" to update.displayName),
            ).by(actor),
        )

        if (before.securityConfig.passwordLoginEnabled != update.passwordLoginEnabled) {
            auditLog.record(
                AuditEvent(
                    tenantId = before.id,
                    userId = null,
                    clientId = null,
                    eventType = AuditEventType.ADMIN_SECURITY_CONFIG_UPDATED,
                    ipAddress = null,
                    userAgent = null,
                    details =
                        mapOf(
                            "field" to "passwordLoginEnabled",
                            "value" to update.passwordLoginEnabled.toString(),
                        ),
                ).by(actor),
            )
        }

        if (before.mfaPolicy != update.mfaPolicy) {
            auditLog.record(
                AuditEvent(
                    tenantId = before.id,
                    userId = null,
                    clientId = null,
                    eventType = AuditEventType.ADMIN_SECURITY_CONFIG_UPDATED,
                    ipAddress = null,
                    userAgent = null,
                    details = mapOf("field" to "mfaPolicy", "from" to before.mfaPolicy, "to" to update.mfaPolicy),
                ).by(actor),
            )
        }
    }

    // A slot's stored image is deleted once its URL field no longer points at it.
    private fun releaseReplacedImages(
        tenant: Tenant,
        theme: TenantTheme,
    ) {
        val store = assetStore ?: return
        WORKSPACE_IMAGE_SLOTS.forEach { slot ->
            val current = store.findCurrent(tenant.id, slot, null) ?: return@forEach
            if (theme.imageUrl(slot) != assetPath(tenant.slug, current)) store.deleteCurrent(tenant.id, slot, null)
        }
    }
}

internal const val MIN_ACCESS_TOKEN_SECONDS = 60L
internal val LOCKOUT_ATTEMPTS_RANGE = 0..100
internal val LOCKOUT_MINUTES_RANGE = 1..1440

/** Valid TCP port numbers, for the SMTP port. */
internal val SMTP_PORT_RANGE = 1..65_535

private val WORKSPACE_IMAGE_SLOTS = listOf(AssetSlot.LOGO, AssetSlot.FAVICON, AssetSlot.LOGIN_BACKGROUND)

const val APP_ICON_NOT_WORKSPACE_IMAGE = "Set an application's icon on that application's page."

/** The theme a save stores for [theme], or the reason it refuses it. */
private fun checkedTheme(
    tenant: Tenant,
    theme: TenantTheme,
    assetStore: AssetStore?,
): AdminResult<TenantTheme> {
    val sanitized = sanitizeTheme(theme)
    validateTenantTheme(sanitized)?.let { return AdminResult.Failure(AdminError.Validation(it)) }
    WORKSPACE_IMAGE_SLOTS
        .firstNotNullOfOrNull { slot ->
            assetPathRefusal(sanitized.imageUrl(slot), tenant.slug, assetStore?.findCurrent(tenant.id, slot, null))
        }?.let { return AdminResult.Failure(AdminError.Validation(it)) }
    return AdminResult.Success(sanitized)
}

private fun TenantTheme.imageUrl(slot: AssetSlot): String? =
    when (slot) {
        AssetSlot.LOGO -> logoUrl
        AssetSlot.FAVICON -> faviconUrl
        AssetSlot.LOGIN_BACKGROUND -> loginBackgroundUrl
        AssetSlot.APP_ICON -> null
    }

private fun sanitizeTheme(theme: TenantTheme): TenantTheme =
    TenantTheme(
        accentColor = theme.accentColor.trim().ifBlank { TenantTheme.DEFAULT.accentColor },
        accentHoverColor = theme.accentHoverColor.trim().ifBlank { TenantTheme.DEFAULT.accentHoverColor },
        accentForeground = theme.accentForeground.trim().ifBlank { TenantTheme.DEFAULT.accentForeground },
        bgDeep = theme.bgDeep.trim().ifBlank { TenantTheme.DEFAULT.bgDeep },
        surface = theme.surface.trim().ifBlank { TenantTheme.DEFAULT.surface },
        fontFamily = theme.fontFamily.trim().ifBlank { TenantTheme.DEFAULT.fontFamily },
        bgInput = theme.bgInput.trim().ifBlank { TenantTheme.DEFAULT.bgInput },
        borderColor = theme.borderColor.trim().ifBlank { TenantTheme.DEFAULT.borderColor },
        borderRadius = theme.borderRadius.trim().ifBlank { TenantTheme.DEFAULT.borderRadius },
        textPrimary = theme.textPrimary.trim().ifBlank { TenantTheme.DEFAULT.textPrimary },
        textMuted = theme.textMuted.trim().ifBlank { TenantTheme.DEFAULT.textMuted },
        logoUrl = theme.logoUrl?.trim()?.takeIf { it.isNotBlank() },
        faviconUrl = theme.faviconUrl?.trim()?.takeIf { it.isNotBlank() },
        defaultLocale =
            theme.defaultLocale
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotBlank() },
        loginLayout = theme.loginLayout,
        loginBackgroundUrl = theme.loginBackgroundUrl?.trim()?.takeIf { it.isNotBlank() },
        loginTagline = theme.loginTagline?.trim()?.takeIf { it.isNotBlank() },
        errorColor = theme.errorColor?.trim()?.takeIf { it.isNotBlank() },
        successColor = theme.successColor?.trim()?.takeIf { it.isNotBlank() },
        showSignInApp = theme.showSignInApp,
    )

private fun validateLifetimes(
    update: WorkspaceSettingsUpdate,
    tenant: Tenant,
): AdminError? {
    if (update.tokenExpirySeconds < MIN_ACCESS_TOKEN_SECONDS) {
        return AdminError.Validation("Token expiry must be at least 60 seconds.")
    }
    // Checked only when a lifetime changes, so a workspace stored with equal lifetimes still saves
    // its other settings; the General page refuses it on its own save.
    val lifetimesChanged =
        update.tokenExpirySeconds != tenant.tokenExpirySeconds ||
            update.refreshTokenExpirySeconds != tenant.refreshTokenExpirySeconds
    if (lifetimesChanged && update.refreshTokenExpirySeconds <= update.tokenExpirySeconds) {
        return AdminError.Validation("Refresh token expiry must be longer than the access token expiry.")
    }
    return null
}
