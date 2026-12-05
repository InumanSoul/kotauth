package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.ApplicationBackup
import com.kauth.domain.model.BackupExportV1
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.MAX_SESSIONS_PER_APP
import com.kauth.domain.model.PASSWORD_MIN_LENGTH_RANGE
import com.kauth.domain.model.ResourceServerBackup
import com.kauth.domain.model.SecurityConfigBackup
import com.kauth.domain.model.SocialProviderBackup
import com.kauth.domain.model.TenantBackup
import com.kauth.domain.util.duplicateScopes
import com.kauth.domain.util.isValidScopeToken
import com.kauth.domain.util.redirectUriProblem
import com.kauth.domain.util.validateResourceIdentifier

/**
 * What a backup holds that this version has a rule about. A backup is encrypted, so an operator can't
 * edit it: a value that would break at runtime is [refused] and the import stops, while a legacy value
 * an update keeps is imported as it is and listed in [kept].
 */
data class ImportCheck(
    val refused: List<String>,
    val kept: List<String>,
)

// Versions before v1.36 allowed a password minimum of 4, and the lockout limits and sessions per
// application had no upper bound before v1.27, so a real backup can carry any of those.
private const val LEGACY_PASSWORD_MIN_LENGTH = 4
private const val MISSING_REDIRECT_URI = "the authorization code grant has no redirect URI"

internal fun checkBackup(export: BackupExportV1): ImportCheck {
    val refused = mutableListOf<String>()
    val kept = mutableListOf<String>()
    checkWorkspace(export, refused, kept)
    export.applications.forEach { checkApplication(it, refused, kept) }
    export.resourceServers.forEach { checkResourceServer(it, refused, kept) }
    export.socialProviders.forEach { checkIdentityProvider(it, refused) }
    export.roles
        .filterNot { it.name.matches(ROLE_NAME_PATTERN) }
        .forEach { kept += "Role '${it.name}': the name has characters the current rules don't allow" }
    export.users
        .filterNot { looksLikeEmail(it.email) }
        .forEach { kept += "User '${it.username}': the email '${it.email}' is not a valid address" }
    return ImportCheck(refused, kept)
}

private fun checkWorkspace(
    export: BackupExportV1,
    refused: MutableList<String>,
    kept: MutableList<String>,
) {
    val tenant = export.tenant
    checkLifetimes(tenant, refused, kept)
    checkPasswordAndLockout(tenant.securityConfig, refused, kept)
    if (tenant.securityConfig.mfaPolicy !in MFA_POLICIES) {
        refused += "Workspace: the MFA policy '${tenant.securityConfig.mfaPolicy}' is not one of " +
            MFA_POLICIES.joinToString(", ")
    }
    tenant.maxConcurrentSessions?.let {
        when {
            it < MAX_SESSIONS_PER_APP.first ->
                refused += "Workspace: the limit of $it sessions per application is " +
                    "under ${MAX_SESSIONS_PER_APP.first}"
            it > MAX_SESSIONS_PER_APP.last ->
                kept += "Workspace: the limit of $it sessions per application is " +
                    "over the current maximum of ${MAX_SESSIONS_PER_APP.last}"
        }
    }
    if (tenant.smtp.port !in SMTP_PORT_RANGE) {
        refused += "Workspace: the SMTP port ${tenant.smtp.port} is outside ${SMTP_PORT_RANGE.first} to " +
            "${SMTP_PORT_RANGE.last}"
    }
}

private fun checkLifetimes(
    tenant: TenantBackup,
    refused: MutableList<String>,
    kept: MutableList<String>,
) {
    if (tenant.tokenExpirySeconds < MIN_ACCESS_TOKEN_SECONDS) {
        refused += "Workspace: the access token lifetime of ${tenant.tokenExpirySeconds} seconds is under " +
            "the $MIN_ACCESS_TOKEN_SECONDS second minimum"
    } else if (tenant.refreshTokenExpirySeconds <= tenant.tokenExpirySeconds) {
        kept += "Workspace: the refresh token lifetime (${tenant.refreshTokenExpirySeconds} seconds) is not " +
            "longer than the access token lifetime (${tenant.tokenExpirySeconds} seconds)"
    }
}

private fun checkPasswordAndLockout(
    security: SecurityConfigBackup,
    refused: MutableList<String>,
    kept: MutableList<String>,
) {
    val minLength = security.passwordMinLength
    when {
        minLength < LEGACY_PASSWORD_MIN_LENGTH || minLength > PASSWORD_MIN_LENGTH_RANGE.last ->
            refused += "Workspace: the password minimum length $minLength is outside " +
                "$LEGACY_PASSWORD_MIN_LENGTH to ${PASSWORD_MIN_LENGTH_RANGE.last}"
        minLength < PASSWORD_MIN_LENGTH_RANGE.first ->
            kept += "Workspace: password minimum length $minLength is under the current minimum of " +
                "${PASSWORD_MIN_LENGTH_RANGE.first}"
    }
    val attempts = security.lockoutMaxAttempts
    when {
        attempts < LOCKOUT_ATTEMPTS_RANGE.first ->
            refused += "Workspace: the lockout attempt limit $attempts is under ${LOCKOUT_ATTEMPTS_RANGE.first}"
        attempts > LOCKOUT_ATTEMPTS_RANGE.last ->
            kept += "Workspace: lockout attempt limit $attempts is over the current maximum of " +
                "${LOCKOUT_ATTEMPTS_RANGE.last}"
    }
    val minutes = security.lockoutDurationMinutes
    when {
        minutes < LOCKOUT_MINUTES_RANGE.first ->
            refused += "Workspace: the lockout duration of $minutes minutes is under ${LOCKOUT_MINUTES_RANGE.first}"
        minutes > LOCKOUT_MINUTES_RANGE.last ->
            kept += "Workspace: lockout duration of $minutes minutes is over the current maximum of " +
                "${LOCKOUT_MINUTES_RANGE.last}"
    }
}

private fun checkApplication(
    app: ApplicationBackup,
    refused: MutableList<String>,
    kept: MutableList<String>,
) {
    val label = "Application '${app.clientId}'"
    app.redirectUris.filter { redirectUriProblem(it) != null }.forEach {
        kept += "$label: redirect URI '$it' does not meet the current rules"
    }
    // Older backups carry no grants and take the defaults an upgrade would have given them.
    app.grantTypes?.let { values ->
        val grants = values.mapNotNull(GrantType::fromValue).toSet()
        grantProblem(AccessType.fromValue(app.accessType), grants)?.let { refused += "$label: $it" }
        redirectUriMissingProblem(grants, app.redirectUris, MISSING_REDIRECT_URI)?.let { kept += "$label: $it" }
    }
    app.tokenExpiryOverride?.takeIf { it !in TOKEN_EXPIRY_RANGE }?.let {
        refused += "$label: the access token lifetime of $it seconds is outside " +
            "${TOKEN_EXPIRY_RANGE.first} to ${TOKEN_EXPIRY_RANGE.last}"
    }
}

private fun checkResourceServer(
    server: ResourceServerBackup,
    refused: MutableList<String>,
    kept: MutableList<String>,
) {
    val label = "API '${server.identifier}'"
    validateResourceIdentifier(server.identifier)?.let { refused += "$label: $it" }
    server.scopes
        .filter { !isValidScopeToken(it) || it.length > MAX_SCOPE_LENGTH }
        .distinct()
        .forEach { kept += "$label: scope '$it' does not meet the current rules" }
    duplicateScopes(server.scopes).forEach { kept += "$label: scope '$it' is listed more than once" }
    if (server.scopes.size > MAX_SCOPES_PER_API) {
        kept += "$label: ${server.scopes.size} scopes, over the limit of $MAX_SCOPES_PER_API"
    }
}

private fun checkIdentityProvider(
    provider: SocialProviderBackup,
    refused: MutableList<String>,
) {
    val urls =
        listOf(
            Triple(provider.issuer, "issuer", MAX_ISSUER),
            Triple(provider.authorizationEndpoint, "authorization endpoint", MAX_ENDPOINT),
            Triple(provider.tokenEndpoint, "token endpoint", MAX_ENDPOINT),
            Triple(provider.jwksUri, "JWKS URI", MAX_ENDPOINT),
        )
    urls
        .mapNotNull { (value, field, max) -> identityProviderUrlProblem(value, field, max) }
        .forEach { refused += "Identity provider '${provider.provider}': $it" }
}
