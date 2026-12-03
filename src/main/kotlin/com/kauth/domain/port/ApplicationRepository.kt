package com.kauth.domain.port

import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.TenantId

/**
 * Port (outbound) — defines what the domain needs from application/client persistence.
 */
interface ApplicationRepository {
    fun findByTenantId(tenantId: TenantId): List<Application>

    fun findByClientId(
        tenantId: TenantId,
        clientId: String,
    ): Application?

    fun findById(id: ApplicationId): Application?

    fun existsByClientId(
        tenantId: TenantId,
        clientId: String,
    ): Boolean

    /** Returns the raw bcrypt hash of the client secret, or null if unset. */
    fun findClientSecretHash(clientPk: ApplicationId): String?

    /** Updates (or sets) the client's secret hash. */
    fun setClientSecretHash(
        clientPk: ApplicationId,
        secretHash: String,
    )

    fun create(
        tenantId: TenantId,
        clientId: String,
        name: String,
        description: String?,
        accessType: String,
        redirectUris: List<String>,
        grantTypes: Set<GrantType>,
        clientSecretHash: String?,
        audience: String?,
        consentRequired: Boolean = false,
        loginTagline: String? = null,
        brandColor: String? = null,
        launcherUrl: String? = null,
        iconUrl: String? = null,
    ): Application

    /** Updates mutable fields. clientId is immutable. */
    fun update(
        appId: ApplicationId,
        name: String,
        description: String?,
        accessType: String,
        redirectUris: List<String>,
        grantTypes: Set<GrantType>,
        launcherUrl: String? = null,
        iconUrl: String? = null,
        launcherVisible: Boolean = true,
        launcherDisplayOrder: Int = 0,
        audience: String? = null,
        // No default: this is a full replace, so a caller that forgot it would reset the override.
        tokenExpiryOverride: Int?,
        consentRequired: Boolean,
        // No defaults either, for the same reason: a forgotten argument would wipe the sign-in branding.
        loginTagline: String?,
        brandColor: String?,
    ): Application

    /** Enables or disables the application. */
    fun setEnabled(
        appId: ApplicationId,
        enabled: Boolean,
    )

    /**
     * Marks the application as soft-deleted. The row remains in place so
     * audit-log lookups by `client_id` continue to resolve. Returns `true`
     * if a row was actually flipped from active to deleted (idempotent for
     * already-deleted rows returns `false`).
     */
    fun softDelete(appId: ApplicationId): Boolean
}
