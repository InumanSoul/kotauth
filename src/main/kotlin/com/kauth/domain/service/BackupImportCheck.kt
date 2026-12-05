@file:Suppress("ktlint:standard:filename", "MatchingDeclarationName")

package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.ApplicationBackup
import com.kauth.domain.model.BOT_CHECK_KEY_MAX_LENGTH
import com.kauth.domain.model.BackupExportV1
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.MAX_SESSIONS_PER_APP
import com.kauth.domain.model.PASSWORD_MIN_LENGTH_RANGE
import com.kauth.domain.model.ResourceServerBackup
import com.kauth.domain.model.SocialProviderBackup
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

private val SMTP_PORT_RANGE = 1..65_535
private const val MISSING_REDIRECT_URI = "an authorization code application needs a redirect URI"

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

@Suppress("CyclomaticComplexMethod")
private fun checkWorkspace(
    export: BackupExportV1,
    refused: MutableList<String>,
    kept: MutableList<String>,
) {
    val tenant = export.tenant
    val security = tenant.securityConfig
    if (tenant.tokenExpirySeconds < MIN_ACCESS_TOKEN_SECONDS) {
        refused += "Workspace: the access token lifetime of ${tenant.tokenExpirySeconds} seconds is under " +
            "the $MIN_ACCESS_TOKEN_SECONDS second minimum"
    } else if (tenant.refreshTokenExpirySeconds <= tenant.tokenExpirySeconds) {
        kept += "Workspace: the refresh token lifetime (${tenant.refreshTokenExpirySeconds} seconds) is not " +
            "longer than the access token lifetime (${tenant.tokenExpirySeconds} seconds)"
    }
    if (security.passwordMinLength !in PASSWORD_MIN_LENGTH_RANGE) {
        refused += "Workspace: the password minimum length ${security.passwordMinLength} is outside " +
            "${PASSWORD_MIN_LENGTH_RANGE.first} to ${PASSWORD_MIN_LENGTH_RANGE.last}"
    }
    if (security.mfaPolicy !in MFA_POLICIES) {
        refused += "Workspace: the MFA policy '${security.mfaPolicy}' is not one of ${MFA_POLICIES.joinToString(", ")}"
    }
    if (security.lockoutMaxAttempts !in LOCKOUT_ATTEMPTS_RANGE) {
        refused += "Workspace: the lockout attempt limit ${security.lockoutMaxAttempts} is outside " +
            "${LOCKOUT_ATTEMPTS_RANGE.first} to ${LOCKOUT_ATTEMPTS_RANGE.last}"
    }
    if (security.lockoutDurationMinutes !in LOCKOUT_MINUTES_RANGE) {
        refused += "Workspace: the lockout duration of ${security.lockoutDurationMinutes} minutes is outside " +
            "${LOCKOUT_MINUTES_RANGE.first} to ${LOCKOUT_MINUTES_RANGE.last}"
    }
    tenant.maxConcurrentSessions?.takeIf { it !in MAX_SESSIONS_PER_APP }?.let {
        refused += "Workspace: the limit of $it sessions per application is outside " +
            "${MAX_SESSIONS_PER_APP.first} to ${MAX_SESSIONS_PER_APP.last}"
    }
    if (tenant.smtp.port !in SMTP_PORT_RANGE) {
        refused += "Workspace: the SMTP port ${tenant.smtp.port} is outside ${SMTP_PORT_RANGE.first} to " +
            "${SMTP_PORT_RANGE.last}"
    }
    if ((tenant.botCheck?.siteKey?.length ?: 0) > BOT_CHECK_KEY_MAX_LENGTH) {
        refused += "Workspace: the bot check site key is over $BOT_CHECK_KEY_MAX_LENGTH characters"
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
        grantProblem(AccessType.fromValue(app.accessType), grants, app.redirectUris, MISSING_REDIRECT_URI)
            ?.let { refused += "$label: $it" }
    }
    app.tokenExpiryOverride?.takeIf { it !in TOKEN_EXPIRY_RANGE }?.let {
        refused += "$label: the access token lifetime of $it seconds is outside " +
            "${TOKEN_EXPIRY_RANGE.first} to ${TOKEN_EXPIRY_RANGE.last}"
    }
    if ((app.audience?.length ?: 0) > MAX_AUDIENCE_LENGTH) {
        refused += "$label: the token audience is over $MAX_AUDIENCE_LENGTH characters"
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
