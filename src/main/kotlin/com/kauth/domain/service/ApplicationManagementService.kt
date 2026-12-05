package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.FOREIGN_ASSET_MESSAGE
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.absoluteAssetUrl
import com.kauth.domain.model.assetPath
import com.kauth.domain.model.assetPathRefusal
import com.kauth.domain.model.by
import com.kauth.domain.model.isAssetPath
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AssetStore
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.CorsPort
import com.kauth.domain.port.PasswordHasher
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.util.SecureTokens
import com.kauth.domain.util.redirectUriProblem
import com.kauth.domain.util.validateSignInBranding

/** A newly created application plus its one-time plaintext secret, if one was issued. */
data class CreatedApplication(
    val application: Application,
    val plaintextSecret: String?,
)

/** Bounds for a per-client access-token lifetime: one minute to one day. */
internal val TOKEN_EXPIRY_RANGE = 60..86_400

/** The longest token audience an application may carry. */
internal const val MAX_AUDIENCE_LENGTH = 200

private const val CREATE_REDIRECT_URI_REQUIRED =
    "At least one redirect URI is required. The authorization code flow needs a registered URI to bind to."
private const val UPDATE_REDIRECT_URI_REQUIRED =
    "At least one redirect URI is required. The authorization code flow " +
        "(including email-OTP back-channel exchange) needs a registered URI to bind to."

private const val BUILT_IN_DELETE_REFUSAL = "Built in. Kotauth's own pages sign in with this application."

class ApplicationManagementService(
    private val applicationRepository: ApplicationRepository,
    private val tenantRepository: TenantRepository,
    private val passwordHasher: PasswordHasher,
    private val auditLog: AuditLogPort,
    private val corsPort: CorsPort? = null,
    private val assetStore: AssetStore? = null,
    // KAUTH_BASE_URL, to make an uploaded icon's path absolute for the REST API.
    private val instanceBaseUrl: String = "",
) {
    /** The icon as clients outside Kotauth see it: an uploaded image's path made absolute, other URLs unchanged. */
    fun publicIconUrl(app: Application): String? {
        val url = app.iconUrl?.takeIf { it.isNotBlank() } ?: return null
        val tenant = tenantRepository.findById(app.tenantId) ?: return url
        return absoluteAssetUrl(url, tenant, instanceBaseUrl)
    }

    // A client that GETs and PUTs an application back sends the absolute icon URL; that means "unchanged".
    private fun echoedIcon(
        sent: String?,
        app: Application,
    ): String? =
        if (sent != null &&
            sent.trim() == publicIconUrl(app) &&
            app.iconUrl?.let(::isAssetPath) == true
        ) {
            app.iconUrl
        } else {
            sent
        }

    fun createApplication(
        tenantId: TenantId,
        clientId: String,
        name: String,
        description: String?,
        accessType: String,
        redirectUris: List<String>,
        grantTypes: Set<GrantType>,
        audience: String? = null,
        // New applications ask for consent unless the operator turns it off; V74 left existing ones off.
        consentRequired: Boolean = true,
        loginTagline: String? = null,
        brandColor: String? = null,
        launcherUrl: String? = null,
        iconUrl: String? = null,
        actor: AuditActor? = null,
    ): AdminResult<CreatedApplication> {
        if (clientId.isBlank()) {
            return AdminResult.Failure(AdminError.Validation("Client ID is required."))
        }
        if (!clientId.matches(Regex("[a-z0-9-]+"))) {
            return AdminResult.Failure(
                AdminError.Validation("Client ID may only contain lowercase letters, numbers, and hyphens."),
            )
        }
        if (name.isBlank()) {
            return AdminResult.Failure(AdminError.Validation("Name is required."))
        }

        val resolvedAccessType = AccessType.fromValue(accessType)

        grantFailure(resolvedAccessType, grantTypes, redirectUris, CREATE_REDIRECT_URI_REQUIRED)?.let { return it }
        redirectUriFailure(redirectUris)?.let { return it }
        val trimmedAudience = audience?.trim()?.takeIf { it.isNotBlank() }
        if (trimmedAudience != null && trimmedAudience.length > MAX_AUDIENCE_LENGTH) {
            return AdminResult.Failure(AdminError.Validation("Token audience must be 200 characters or fewer."))
        }
        brandingFailure(loginTagline.trimmedOrNull(), brandColor.trimmedOrNull())?.let { return it }
        launcherFailure(launcherUrl.trimmedOrNull(), redirectUris)?.let { return it }
        // No icon row exists before the application does, so no asset path is its own yet.
        iconFailure(iconUrl.trimmedOrNull(), tenantId, appId = null)?.let { return it }
        if (ConsentService.isBuiltIn(clientId)) {
            return AdminResult.Failure(
                AdminError.Conflict("Client ID '$clientId' is reserved for a built-in application."),
            )
        }
        if (applicationRepository.existsByClientId(tenantId, clientId)) {
            return AdminResult.Failure(AdminError.Conflict("Client ID '$clientId' already exists."))
        }

        val secret = if (resolvedAccessType == AccessType.CONFIDENTIAL) SecureTokens.randomBase64Url(32) else null

        val created =
            applicationRepository.create(
                tenantId = tenantId,
                clientId = clientId,
                name = name,
                description = description,
                accessType = accessType,
                redirectUris = redirectUris,
                grantTypes = grantTypes,
                clientSecretHash = secret?.let { passwordHasher.hash(it) },
                audience = trimmedAudience,
                consentRequired = consentRequired,
                loginTagline = loginTagline.trimmedOrNull(),
                brandColor = brandColor.trimmedOrNull(),
                launcherUrl = launcherUrl.trimmedOrNull(),
                iconUrl = iconUrl.trimmedOrNull(),
            )

        invalidateCors(tenantId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = created.id,
                eventType = AuditEventType.ADMIN_CLIENT_CREATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("clientId" to created.clientId),
            ).by(actor),
        )

        return AdminResult.Success(CreatedApplication(created, secret))
    }

    /**
     * A null argument keeps the stored value. For [tokenExpiryOverride], 0 clears it; for the
     * string fields that may be absent, blank clears them.
     */
    @Suppress("CyclomaticComplexMethod")
    fun updateApplication(
        appId: ApplicationId,
        tenantId: TenantId,
        name: String? = null,
        description: String? = null,
        accessType: String? = null,
        redirectUris: List<String>? = null,
        grantTypes: Set<GrantType>? = null,
        launcherUrl: String? = null,
        iconUrl: String? = null,
        launcherVisible: Boolean? = null,
        launcherDisplayOrder: Int? = null,
        audience: String? = null,
        tokenExpiryOverride: Int? = null,
        consentRequired: Boolean? = null,
        loginTagline: String? = null,
        brandColor: String? = null,
        actor: AuditActor? = null,
    ): AdminResult<Application> {
        val app =
            applicationRepository.findById(appId)
                ?: return AdminResult.Failure(AdminError.NotFound("Application not found."))

        if (app.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Application not found in this workspace."))
        }

        val resolvedName = name?.trim() ?: app.name
        val resolvedDescription =
            if (description != null) description.trim().takeIf { it.isNotBlank() } else app.description
        val resolvedAccessType = accessType ?: app.accessType.value
        val resolvedRedirectUris = redirectUris ?: app.redirectUris
        val resolvedGrantTypes = grantTypes ?: app.grantTypes
        val resolvedLauncherUrl =
            if (launcherUrl != null) launcherUrl.trim().takeIf { it.isNotBlank() } else app.launcherUrl
        val resolvedIconUrl =
            echoedIcon(iconUrl, app).let { if (it != null) it.trim().takeIf { u -> u.isNotBlank() } else app.iconUrl }
        val resolvedLauncherVisible = launcherVisible ?: app.launcherVisible
        val resolvedLauncherDisplayOrder = launcherDisplayOrder ?: app.launcherDisplayOrder
        val resolvedAudience =
            if (audience != null) audience.trim().takeIf { it.isNotBlank() } else app.audience
        val resolvedTokenExpiry =
            if (tokenExpiryOverride != null) tokenExpiryOverride.takeIf { it != 0 } else app.tokenExpiryOverride
        val resolvedTagline = if (loginTagline != null) loginTagline.trimmedOrNull() else app.loginTagline
        val resolvedBrandColor = if (brandColor != null) brandColor.trimmedOrNull() else app.brandColor

        if (resolvedName.isBlank()) {
            return AdminResult.Failure(AdminError.Validation("Name is required."))
        }

        val resolvedAccessTypeEnum = AccessType.fromValue(resolvedAccessType)

        grantFailure(resolvedAccessTypeEnum, resolvedGrantTypes, resolvedRedirectUris, UPDATE_REDIRECT_URI_REQUIRED)
            ?.let { return it }
        // Only URIs this update adds: one registered before the rule existed must not block every later save.
        redirectUriFailure(resolvedRedirectUris - app.redirectUris.toSet())?.let { return it }
        if (resolvedAudience != null && resolvedAudience.length > MAX_AUDIENCE_LENGTH) {
            return AdminResult.Failure(AdminError.Validation("Token audience must be 200 characters or fewer."))
        }
        if (tokenExpiryOverride != null && resolvedTokenExpiry != null && resolvedTokenExpiry !in TOKEN_EXPIRY_RANGE) {
            return AdminResult.Failure(
                AdminError.Validation(
                    "Access token lifetime must be between ${TOKEN_EXPIRY_RANGE.first} and " +
                        "${TOKEN_EXPIRY_RANGE.last} seconds, or empty to use the workspace's.",
                ),
            )
        }

        launcherFailure(resolvedLauncherUrl, resolvedRedirectUris)?.let { return it }
        iconFailure(resolvedIconUrl, tenantId, appId)?.let { return it }
        brandingFailure(resolvedTagline, resolvedBrandColor)?.let { return it }

        val updated =
            applicationRepository.update(
                appId = appId,
                name = resolvedName,
                description = resolvedDescription,
                accessType = resolvedAccessType,
                redirectUris = resolvedRedirectUris,
                grantTypes = resolvedGrantTypes,
                launcherUrl = resolvedLauncherUrl,
                iconUrl = resolvedIconUrl,
                launcherVisible = resolvedLauncherVisible,
                launcherDisplayOrder = resolvedLauncherDisplayOrder,
                audience = resolvedAudience,
                tokenExpiryOverride = resolvedTokenExpiry,
                consentRequired = consentRequired ?: app.consentRequired,
                loginTagline = resolvedTagline,
                brandColor = resolvedBrandColor,
            )
        releaseReplacedIcon(tenantId, appId, updated.iconUrl)

        invalidateCors(tenantId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = appId,
                eventType = AuditEventType.ADMIN_CLIENT_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("clientId" to app.clientId),
            ).by(actor),
        )

        return AdminResult.Success(updated)
    }

    fun setApplicationEnabled(
        appId: ApplicationId,
        tenantId: TenantId,
        enabled: Boolean,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val app =
            applicationRepository.findById(appId)
                ?: return AdminResult.Failure(AdminError.NotFound("Application not found."))

        if (app.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Application not found in this workspace."))
        }

        applicationRepository.setEnabled(appId, enabled)
        invalidateCors(tenantId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = appId,
                eventType = if (enabled) AuditEventType.ADMIN_CLIENT_ENABLED else AuditEventType.ADMIN_CLIENT_DISABLED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("clientId" to app.clientId, "enabled" to enabled.toString()),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    fun regenerateClientSecret(
        appId: ApplicationId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<String> {
        val app =
            applicationRepository.findById(appId)
                ?: return AdminResult.Failure(AdminError.NotFound("Application not found."))

        if (app.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Application not found in this workspace."))
        }

        val secret = SecureTokens.randomBase64Url(32)
        applicationRepository.setClientSecretHash(appId, passwordHasher.hash(secret))

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = appId,
                eventType = AuditEventType.ADMIN_CLIENT_SECRET_REGENERATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("clientId" to app.clientId),
            ).by(actor),
        )

        return AdminResult.Success(secret)
    }

    fun deleteApplication(
        appId: ApplicationId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val app =
            applicationRepository.findById(appId)
                ?: return AdminResult.Failure(AdminError.NotFound("Application not found."))

        if (app.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Application not found in this workspace."))
        }
        deleteRefusal(
            app,
        )?.let { return AdminResult.Failure(AdminError.Conflict(it, ConflictKind.DEPENDENT_RESOURCES)) }

        val deleted = applicationRepository.softDelete(appId)
        if (!deleted) {
            // Race: another actor deleted it between findById and softDelete, OR
            // findById returned a row but the ID was already flipped elsewhere.
            // Treat as idempotent success — the caller's goal state is satisfied.
            return AdminResult.Success(Unit)
        }

        assetStore?.deleteCurrent(tenantId, AssetSlot.APP_ICON, appId)
        invalidateCors(tenantId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = appId,
                eventType = AuditEventType.ADMIN_CLIENT_DELETED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("clientId" to app.clientId),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    /** Why [app] can't be deleted, or null when it can. */
    fun deleteRefusal(app: Application): String? =
        BUILT_IN_DELETE_REFUSAL.takeIf { ConsentService.isBuiltIn(app.clientId) }

    private fun redirectUriFailure(uris: List<String>): AdminResult.Failure? =
        uris.firstNotNullOfOrNull(::redirectUriProblem)?.let { AdminResult.Failure(AdminError.Validation(it)) }

    /** The grant rules both create and update enforce; null when [grantTypes] fit [accessType]. */
    private fun grantFailure(
        accessType: AccessType,
        grantTypes: Set<GrantType>,
        redirectUris: List<String>,
        redirectUriRequired: String,
    ): AdminResult.Failure? =
        (
            grantProblem(accessType, grantTypes)
                ?: redirectUriMissingProblem(grantTypes, redirectUris, redirectUriRequired)
        )?.let { AdminResult.Failure(AdminError.Validation(it)) }

    /** A launcher URL must be http(s) and share an origin with one of the redirect URIs. */
    private fun launcherFailure(
        launcherUrl: String?,
        redirectUris: List<String>,
    ): AdminResult.Failure? {
        if (launcherUrl == null) return null
        val launcherOrigin =
            extractHttpOrigin(launcherUrl)
                ?: return AdminResult.Failure(AdminError.Validation("Launcher URL must be a valid http or https URL."))
        val redirectOrigins = redirectUris.mapNotNull(::extractHttpOrigin).toSet()
        if (redirectOrigins.isEmpty()) {
            return AdminResult.Failure(
                AdminError.Validation(
                    "Add at least one redirect URI on the same origin before setting a launcher URL.",
                ),
            )
        }
        if (launcherOrigin !in redirectOrigins) {
            return AdminResult.Failure(
                AdminError.Validation(
                    "Launcher URL origin '$launcherOrigin' must match one of the registered redirect URI origins.",
                ),
            )
        }
        return null
    }

    private fun iconFailure(
        iconUrl: String?,
        tenantId: TenantId,
        appId: ApplicationId?,
    ): AdminResult.Failure? {
        if (iconUrl == null) return null
        val problem =
            if (isAssetPath(iconUrl)) {
                val slug = tenantRepository.findById(tenantId)?.slug
                val current = appId?.let { assetStore?.findCurrent(tenantId, AssetSlot.APP_ICON, it) }
                if (slug == null) FOREIGN_ASSET_MESSAGE else assetPathRefusal(iconUrl, slug, current)
            } else if (extractHttpOrigin(iconUrl) == null) {
                "Icon URL must be an http or https URL or an uploaded image."
            } else {
                null
            }
        return problem?.let { AdminResult.Failure(AdminError.Validation(it)) }
    }

    // The application's stored icon is deleted once its icon URL no longer points at it.
    private fun releaseReplacedIcon(
        tenantId: TenantId,
        appId: ApplicationId,
        iconUrl: String?,
    ) {
        val store = assetStore ?: return
        val current = store.findCurrent(tenantId, AssetSlot.APP_ICON, appId) ?: return
        val slug = tenantRepository.findById(tenantId)?.slug ?: return
        if (iconUrl != assetPath(slug, current)) store.deleteCurrent(tenantId, AssetSlot.APP_ICON, appId)
    }

    private fun brandingFailure(
        loginTagline: String?,
        brandColor: String?,
    ): AdminResult.Failure? =
        validateSignInBranding(loginTagline, brandColor)?.let { AdminResult.Failure(AdminError.Validation(it)) }

    private fun String?.trimmedOrNull(): String? = this?.trim()?.takeIf { it.isNotBlank() }

    private fun invalidateCors(tenantId: TenantId) {
        val port = corsPort ?: return
        tenantRepository.findById(tenantId)?.slug?.let(port::invalidate)
    }

    private fun extractHttpOrigin(url: String): String? =
        try {
            val uri = java.net.URI(url)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host
            if (scheme != "http" && scheme != "https") {
                null
            } else if (host.isNullOrBlank()) {
                null
            } else {
                val port = if (uri.port != -1) ":${uri.port}" else ""
                "$scheme://$host$port"
            }
        } catch (_: Exception) {
            null
        }
}

/** Why [grantTypes] don't fit [accessType], or null when they do. */
internal fun grantProblem(
    accessType: AccessType,
    grantTypes: Set<GrantType>,
): String? =
    when {
        grantTypes.isEmpty() && accessType != AccessType.BEARER_ONLY ->
            "Select at least one grant type this application will use."
        accessType == AccessType.BEARER_ONLY && grantTypes.isNotEmpty() ->
            "Bearer-only applications validate tokens and never initiate a flow, so they " +
                "cannot be registered for any grant type. Clear the selected grants, or change " +
                "the access type to public or confidential."
        GrantType.CLIENT_CREDENTIALS in grantTypes && accessType != AccessType.CONFIDENTIAL ->
            "The client credentials grant requires a confidential application, " +
                "because it authenticates with a client secret."
        else -> null
    }

/** The authorization code grant needs a registered URI to bind to; [redirectUriRequired] is the message. */
internal fun redirectUriMissingProblem(
    grantTypes: Set<GrantType>,
    redirectUris: List<String>,
    redirectUriRequired: String,
): String? = redirectUriRequired.takeIf { GrantType.AUTHORIZATION_CODE in grantTypes && redirectUris.isEmpty() }
