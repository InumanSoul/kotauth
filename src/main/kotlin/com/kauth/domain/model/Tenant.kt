package com.kauth.domain.model

/**
 * Core domain entity representing an isolated tenant (Authorization Server).
 *
 * A Tenant owns its own user directory, clients, roles, and token settings.
 * Nothing crosses tenant boundaries — users from Tenant A cannot authenticate
 * against Tenant B's clients.
 *
 * The 'master' tenant is reserved for platform administrators who manage
 * other tenants via the admin console.
 */
data class Tenant(
    val id: TenantId,
    val slug: String,
    val displayName: String,
    val issuerUrl: String?,
    /** The workspace's own origin, e.g. `https://auth.product.com`; null serves it on the instance origin. */
    val publicBaseUrl: String? = null,
    val tokenExpirySeconds: Long = 3600L,
    val refreshTokenExpirySeconds: Long = 86400L,
    val registrationEnabled: Boolean = true,
    val emailVerificationRequired: Boolean = false,
    /** How sign-up, invite and profile forms ask for a name. */
    val nameFormat: NameFormat = NameFormat.FULL_NAME,
    val securityConfig: SecurityConfig = SecurityConfig(),
    val theme: TenantTheme = TenantTheme.DEFAULT,
    // SMTP fields
    // smtp_password is stored AES-256-GCM encrypted in the DB (see EncryptionService).
    // This field holds the decrypted value at runtime — never persist the raw password.
    val smtpHost: String? = null,
    val smtpPort: Int = 587,
    val smtpUsername: String? = null,
    val smtpPassword: String? = null,
    val smtpFromAddress: String? = null,
    val smtpFromName: String? = null,
    val smtpTlsEnabled: Boolean = true,
    val smtpEnabled: Boolean = false,
    // Session policy
    // Active sessions a user may hold in one application; null = unlimited.
    val maxConcurrentSessions: Int? = null,
    // Portal UI configuration (loaded from workspace_portal_config via LEFT JOIN)
    val portalConfig: PortalConfig = PortalConfig(),
    // Per-tenant transactional email branding; null means inherit defaults.
    val emailBranding: TenantEmailBranding? = null,
    val passkeysEnabled: Boolean = true,
    /** The register page's bot check; its secret key is stored encrypted, like the SMTP password. */
    val botCheck: BotCheckConfig = BotCheckConfig(),
) {
    /** The origin end users and relying parties reach this workspace on. */
    fun publicOrigin(instanceBaseUrl: String): String = publicBaseUrl ?: instanceBaseUrl.trimEnd('/')

    /** `{origin}/t/{slug}`: the prefix of every workspace-facing URL. */
    fun publicPrefix(instanceBaseUrl: String): String = "${publicOrigin(instanceBaseUrl)}/t/$slug"

    /** True for the built-in platform-admin tenant. */
    val isMaster: Boolean get() = slug == MASTER_SLUG

    // Backward-compatible accessors — delegate to securityConfig so existing call sites need no changes.
    val passwordPolicyMinLength: Int get() = securityConfig.passwordMinLength
    val passwordPolicyRequireSpecial: Boolean get() = securityConfig.passwordRequireSpecial
    val passwordPolicyHistoryCount: Int get() = securityConfig.passwordHistoryCount
    val passwordPolicyMaxAgeDays: Int get() = securityConfig.passwordMaxAgeDays
    val passwordPolicyRequireUppercase: Boolean get() = securityConfig.passwordRequireUppercase
    val passwordPolicyRequireNumber: Boolean get() = securityConfig.passwordRequireNumber
    val passwordPolicyBlacklistEnabled: Boolean get() = securityConfig.passwordBlacklistEnabled
    val mfaPolicy: String get() = securityConfig.mfaPolicy

    /** True when SMTP is fully configured and enabled for this tenant. */
    val isSmtpReady: Boolean
        get() = smtpEnabled && !smtpHost.isNullOrBlank() && !smtpFromAddress.isNullOrBlank()

    companion object {
        const val MASTER_SLUG = "master"
    }
}

/** Bounds for [Tenant.maxConcurrentSessions] when set. */
val MAX_SESSIONS_PER_APP = 1..100

/** An absolute link to a page of [tenant], or "" when no origin is known to build it on. */
fun workspacePageUrl(
    tenant: Tenant,
    instanceBaseUrl: String,
    path: String,
): String =
    if (tenant.publicBaseUrl == null &&
        instanceBaseUrl.isBlank()
    ) {
        ""
    } else {
        tenant.publicPrefix(instanceBaseUrl) + path
    }
