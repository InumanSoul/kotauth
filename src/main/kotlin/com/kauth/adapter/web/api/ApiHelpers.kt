package com.kauth.adapter.web.api

import com.kauth.domain.model.GroupId
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminError
import com.kauth.domain.service.ApiKeyError
import com.kauth.domain.service.AttributeResult
import com.kauth.domain.service.MAX_SCOPES_PER_API
import com.kauth.domain.service.MAX_SCOPE_LENGTH
import com.kauth.domain.service.ResourceServerError
import com.kauth.domain.service.WebAuthnError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.util.AttributeKey
import kotlinx.serialization.Serializable
import java.time.format.DateTimeFormatter

internal val ApiKeyAttr = AttributeKey<com.kauth.domain.model.ApiKey>("ApiKey")
internal val TenantIdAttr = AttributeKey<TenantId>("TenantId")

internal val isoFormatter: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

internal suspend fun requireScope(
    call: ApplicationCall,
    scope: String,
): Unit? {
    val key =
        call.attributes.getOrNull(ApiKeyAttr)
            ?: return call.respondProblem(
                HttpStatusCode.Unauthorized,
                "Unauthorized",
                "A valid API key is required.",
            )
    if (scope !in key.scopes) {
        call.respondProblem(
            HttpStatusCode.Forbidden,
            "Insufficient scope",
            "This API key does not have the '$scope' permission.",
        )
        return null
    }
    return Unit
}

internal suspend fun ApplicationCall.respondProblem(
    status: HttpStatusCode,
    title: String,
    detail: String,
) {
    response.headers.append(HttpHeaders.ContentType, "application/problem+json")
    respond(
        status,
        ProblemDetail(
            type = "https://kotauth.dev/errors/${status.value}",
            title = title,
            status = status.value,
            detail = detail,
        ),
    )
}

/** Responds 429 for a write request that exceeded the per-key/per-tenant write rate limit. */
internal suspend fun ApplicationCall.respondRateLimited(retryAfterSeconds: Long) {
    response.headers.append(HttpHeaders.ContentType, "application/problem+json")
    response.headers.append("Retry-After", retryAfterSeconds.toString())
    respond(
        HttpStatusCode.TooManyRequests,
        ProblemDetail(
            type = "https://kotauth.dev/errors/429",
            title = "Rate limit exceeded",
            status = HttpStatusCode.TooManyRequests.value,
            detail =
                "API write rate limit exceeded for this key in this workspace. " +
                    "Retry after $retryAfterSeconds seconds.",
        ),
    )
}

/** Responds 429 for a GET/HEAD/OPTIONS request that exceeded the per-key/per-tenant read rate limit. */
internal suspend fun ApplicationCall.respondReadRateLimited(retryAfterSeconds: Long) {
    response.headers.append(HttpHeaders.ContentType, "application/problem+json")
    response.headers.append("Retry-After", retryAfterSeconds.toString())
    respond(
        HttpStatusCode.TooManyRequests,
        ProblemDetail(
            type = "https://kotauth.dev/errors/429",
            title = "Rate limit exceeded",
            status = HttpStatusCode.TooManyRequests.value,
            detail =
                "API read rate limit exceeded for this key in this workspace. " +
                    "Retry after $retryAfterSeconds seconds.",
        ),
    )
}

/** Parses the `{userId}` path parameter, or replies 400 and invokes [bail] if it's missing/invalid. */
internal suspend inline fun ApplicationCall.parseUserIdOr(bail: () -> Nothing): UserId? {
    val raw = parameters["userId"]?.toIntOrNull()
    return if (raw == null) {
        respondProblem(HttpStatusCode.BadRequest, "Invalid user ID", "userId must be an integer.")
        bail()
    } else {
        UserId(raw)
    }
}

/** Parses the `{groupId}` path parameter, or replies 400 and invokes [bail] if it's missing/invalid. */
internal suspend inline fun ApplicationCall.parseGroupIdOr(bail: () -> Nothing): GroupId? {
    val raw = parameters["groupId"]?.toIntOrNull()
    return if (raw == null) {
        respondProblem(HttpStatusCode.BadRequest, "Invalid group ID", "groupId must be an integer.")
        bail()
    } else {
        GroupId(raw)
    }
}

internal suspend fun ApplicationCall.respondAdminError(error: AdminError): Unit =
    when (error) {
        is AdminError.NotFound -> respondProblem(HttpStatusCode.NotFound, "Not Found", error.message)
        is AdminError.Conflict -> respondProblem(HttpStatusCode.Conflict, "Conflict", error.message)
        is AdminError.Validation ->
            respondProblem(
                HttpStatusCode.UnprocessableEntity,
                "Validation Error",
                error.message,
            )
        AdminError.SmtpRequired, AdminError.NoMethodsEnabled ->
            respondProblem(HttpStatusCode.UnprocessableEntity, "Validation Error", error.message)
    }

/** Maps the terminal [AttributeResult] failure variants to Problem+JSON responses. */
internal suspend fun ApplicationCall.respondAttributeError(result: AttributeResult<*>): Unit =
    when (result) {
        is AttributeResult.Success<*> ->
            respondProblem(
                HttpStatusCode.InternalServerError,
                "Unexpected Success",
                "Internal error: respondAttributeError called with Success.",
            )
        is AttributeResult.NotFound ->
            respondProblem(
                HttpStatusCode.NotFound,
                "Not Found",
                "No ${result.resource} matched the request.",
            )
        is AttributeResult.ValidationError ->
            respondProblem(
                HttpStatusCode.UnprocessableEntity,
                "Validation Error",
                result.reason,
            )
        is AttributeResult.ReservedClaimName ->
            respondProblem(
                HttpStatusCode.BadRequest,
                "Reserved Claim Name",
                "The claim name '${result.claimName}' is reserved by OIDC/KotAuth and cannot be used. " +
                    "Use a custom prefix, e.g. 'custom:${result.claimName}'.",
            )
        is AttributeResult.DuplicateClaimName ->
            respondProblem(
                HttpStatusCode.Conflict,
                "Duplicate Claim Name",
                "Another attribute in this tenant already maps to claim name '${result.claimName}'.",
            )
        is AttributeResult.LimitReached ->
            respondProblem(
                HttpStatusCode.Conflict,
                "Mapper Limit Reached",
                "This tenant has reached the maximum of ${result.max} claim mappers.",
            )
    }

internal suspend fun ApplicationCall.respondResourceServerError(error: ResourceServerError): Unit =
    when (error) {
        is ResourceServerError.InvalidIdentifier ->
            respondProblem(HttpStatusCode.UnprocessableEntity, "Invalid identifier", error.reason)
        ResourceServerError.InvalidName ->
            respondProblem(HttpStatusCode.UnprocessableEntity, "Validation Error", "Name cannot be blank.")
        ResourceServerError.IdentifierAlreadyExists ->
            respondProblem(
                HttpStatusCode.Conflict,
                "Conflict",
                "A resource server with this identifier already exists.",
            )
        ResourceServerError.NotFound ->
            respondProblem(HttpStatusCode.NotFound, "Not Found", "Resource server not found.")
        is ResourceServerError.UndeclaredScope ->
            respondProblem(
                HttpStatusCode.UnprocessableEntity,
                "Validation Error",
                "Not declared by this resource server: ${error.scopes.sorted().joinToString(", ")}.",
            )
        is ResourceServerError.InvalidScopes ->
            respondProblem(HttpStatusCode.UnprocessableEntity, "Validation Error", error.describe())
        ResourceServerError.CrossTenant ->
            respondProblem(
                HttpStatusCode.UnprocessableEntity,
                "Cross-tenant",
                "Resource does not belong to this workspace.",
            )
    }

private fun ResourceServerError.InvalidScopes.describe(): String =
    listOfNotNull(
        invalid.takeIf { it.isNotEmpty() }?.let {
            "Not RFC 6749 scope tokens of at most $MAX_SCOPE_LENGTH characters: ${it.joinToString(", ")}."
        },
        duplicates.takeIf { it.isNotEmpty() }?.let { "Listed more than once: ${it.joinToString(", ")}." },
        "A resource server may list at most $MAX_SCOPES_PER_API scopes.".takeIf { tooMany },
    ).joinToString(" ")

internal suspend fun ApplicationCall.respondApiKeyError(error: ApiKeyError): Unit =
    when (error) {
        is ApiKeyError.NotFound -> respondProblem(HttpStatusCode.NotFound, "Not Found", error.message)
        is ApiKeyError.Validation ->
            respondProblem(HttpStatusCode.UnprocessableEntity, "Validation Error", error.message)
    }

/**
 * Maps [WebAuthnError] to Problem+JSON responses for the passkey admin API. The
 * last branch handles error variants that are only ever produced by the
 * auth-flow challenge/verify endpoints (never by list/revoke) — included so the
 * `when` stays exhaustive on the sealed hierarchy.
 */
internal suspend fun ApplicationCall.respondWebAuthnError(error: WebAuthnError): Unit =
    when (error) {
        WebAuthnError.CredentialNotFound ->
            respondProblem(HttpStatusCode.NotFound, "Not Found", "Passkey credential not found.")
        WebAuthnError.CannotRevokeLast ->
            respondProblem(
                HttpStatusCode.Conflict,
                "Cannot revoke last passkey",
                "This is the user's last passkey and password login is disabled. Enable password login " +
                    "or add another passkey before revoking this one.",
            )
        WebAuthnError.TenantMismatch ->
            respondProblem(HttpStatusCode.NotFound, "Not Found", "Passkey does not belong to this workspace.")
        WebAuthnError.TenantDisabled, WebAuthnError.PasskeysDisabledForTenant ->
            respondProblem(
                HttpStatusCode.UnprocessableEntity,
                "Passkeys disabled",
                "Passkeys are not enabled for this workspace.",
            )
        WebAuthnError.UserDisabled ->
            respondProblem(HttpStatusCode.UnprocessableEntity, "User disabled", "The user is not enabled.")
        WebAuthnError.InvalidChallenge,
        WebAuthnError.CounterReplayDetected,
        WebAuthnError.UserVerificationRequired,
        is WebAuthnError.VerificationFailed,
        is WebAuthnError.RateLimited,
        ->
            respondProblem(
                HttpStatusCode.UnprocessableEntity,
                "WebAuthn error",
                "Unexpected WebAuthn error. This endpoint doesn't produce challenge/auth flows.",
            )
    }

// -- Response envelope --------------------------------------------------------

@Serializable
data class ApiResponse<T>(
    val data: List<T>,
    val meta: ApiMeta,
)

@Serializable
data class ApiMeta(
    val total: Int,
    val offset: Int = 0,
    val limit: Int = 0,
)

@Serializable
data class ProblemDetail(
    val type: String,
    val title: String,
    val status: Int,
    val detail: String,
)

// -- Request bodies -----------------------------------------------------------

@Serializable data class CreateUserRequest(
    /** Omit or leave blank to have Kotauth generate one from the name and email. */
    val username: String? = null,
    val email: String,
    val fullName: String,
    val password: String,
    /** The user's `sub`. Omit to have Kotauth assign a random UUID. Fixed once set. */
    val subject: String? = null,
)

@Serializable data class UpdateUserRequest(
    val email: String? = null,
    val fullName: String? = null,
    val username: String? = null,
)

@Serializable data class CreateRoleRequest(
    val name: String,
    val description: String? = null,
    val scope: String? = "REALM",
)

@Serializable data class UpdateRoleRequest(
    val name: String,
    val description: String? = null,
)

@Serializable data class CreateGroupRequest(
    val name: String,
    val description: String? = null,
    val parentGroupId: Int? = null,
)

@Serializable data class UpdateGroupRequest(
    val name: String,
    val description: String? = null,
)

@Serializable data class CreateApplicationRequest(
    val clientId: String,
    val name: String,
    val description: String? = null,
    val accessType: String = "public",
    val redirectUris: List<String>,
    val grantTypes: List<String>? = null,
    val audience: String? = null,
    /** Show users a consent screen before this application signs them in. */
    val consentRequired: Boolean = true,
    val loginTagline: String? = null,
    val brandColor: String? = null,
    val launcherUrl: String? = null,
    val iconUrl: String? = null,
)

@Serializable data class UpdateApplicationRequest(
    val name: String? = null,
    val description: String? = null,
    val accessType: String? = null,
    val redirectUris: List<String>? = null,
    /** Omit to leave grants unchanged. Pass an explicit list — including `[]` — to replace them. */
    val grantTypes: List<String>? = null,
    val audience: String? = null,
    /** Access-token lifetime in seconds for this client. Omit to keep it; `0` clears it. */
    val tokenExpiryOverride: Int? = null,
    val consentRequired: Boolean? = null,
    /** Omit to keep it; an empty string clears it. Same for [brandColor], [launcherUrl] and [iconUrl]. */
    val loginTagline: String? = null,
    val brandColor: String? = null,
    val launcherUrl: String? = null,
    val iconUrl: String? = null,
)

@Serializable data class SetDefaultRolesRequest(
    val roleIds: List<Int>,
)

@Serializable data class UpsertUserAttributeRequest(
    val value: String,
)

/**
 * Invite a new user — no password up front. The user will receive an email
 * with an invite link and set their own password on first login.
 * Requires SMTP to be configured on the tenant.
 */
@Serializable data class InviteUserRequest(
    /** Omit or leave blank to have Kotauth generate one from the name and email. */
    val username: String? = null,
    val email: String,
    val fullName: String,
    /** The user's `sub`. Omit to have Kotauth assign a random UUID. Fixed once set. */
    val subject: String? = null,
    /** The application the user returns to after accepting. Omit to send them to the account portal. */
    val clientId: String? = null,
)

/** Optional body of `resend-invite`. Omit `clientId` to keep the application the previous invite named. */
@Serializable data class ResendInviteRequest(
    val clientId: String? = null,
)

/**
 * Response for admin-triggered temporary-password creation. The raw link is
 * returned exactly once — callers MUST treat it as a secret and never persist
 * or log it. Expires in 24 hours.
 */
@Serializable data class TemporaryPasswordResponse(
    /** Full `/t/{slug}/change-password?token=...` URL to share with the user. */
    val changePasswordUrl: String,
    /** ISO-8601 expiry timestamp (24 hours from issuance). */
    val expiresAt: String,
)

@Serializable data class UpsertClaimMapperRequest(
    val claimName: String,
    val includeInAccess: Boolean = true,
    val includeInId: Boolean = false,
)

@Serializable data class CreateWebhookRequest(
    val url: String,
    val description: String = "",
    val events: List<String>,
)

@Serializable data class CreateResourceServerRequest(
    val identifier: String,
    val name: String,
    val description: String? = null,
    val scopes: List<String> = emptyList(),
    /** Consent-screen text per declared scope. */
    val scopeDescriptions: Map<String, String> = emptyMap(),
)

@Serializable data class UpdateResourceServerRequest(
    val name: String,
    val description: String? = null,
    val scopes: List<String> = emptyList(),
    /** Omit to keep the descriptions of the scopes that remain. */
    val scopeDescriptions: Map<String, String>? = null,
)

@Serializable data class SetAuthorizedResourceServersRequest(
    val resourceServerIds: List<Int>,
)

@Serializable data class SetAllowedScopesRequest(
    val scopes: List<String>,
)

@Serializable data class AllowedScopesDto(
    val scopes: List<String>,
)

@Serializable data class CreateApiKeyRequest(
    val name: String,
    val scopes: List<String>,
    /** Optional ISO-8601 timestamp. Null = never expires. */
    val expiresAt: String? = null,
)

// -- Response DTOs ------------------------------------------------------------

@Serializable data class UserDto(
    val id: Int,
    /** The `sub` in this user's tokens: what a relying party stores. [id] is Kotauth's own key. */
    val subject: String,
    val username: String,
    val email: String,
    val fullName: String,
    val emailVerified: Boolean,
    val enabled: Boolean,
    val mfaEnabled: Boolean,
    val requiredActions: List<String>,
    val isLocked: Boolean,
    val createdAt: String? = null,
)

@Serializable data class RoleDto(
    val id: Int,
    val name: String,
    val description: String?,
    val scope: String,
    val tenantId: Int,
)

@Serializable data class GroupDto(
    val id: Int,
    val name: String,
    val description: String?,
    val parentGroupId: Int?,
    val tenantId: Int,
)

@Serializable data class ApplicationDto(
    val id: Int,
    val clientId: String,
    val name: String,
    val description: String?,
    val accessType: String,
    val enabled: Boolean,
    val redirectUris: List<String>,
    val grantTypes: List<String>,
    val audience: String? = null,
    val tokenExpiryOverride: Int? = null,
    val consentRequired: Boolean = false,
    val loginTagline: String? = null,
    val brandColor: String? = null,
    val launcherUrl: String? = null,
    val iconUrl: String? = null,
)

/**
 * Response body for `POST /applications`. `clientSecret` is the raw secret and
 * is returned exactly once, present only when `application.accessType ==
 * "confidential"`. Callers MUST persist it before the response is discarded;
 * there is no way to retrieve it again.
 */
@Serializable data class CreateApplicationResponse(
    val application: ApplicationDto,
    val clientSecret: String? = null,
)

/**
 * Response body for `POST /applications/{id}/regenerate-secret`. The
 * `clientSecret` field is the raw secret and is returned exactly once —
 * callers MUST persist it before the response is discarded; there is no way
 * to retrieve it again.
 */
@Serializable data class ClientSecretResponse(
    val clientSecret: String,
)

@Serializable data class SessionDto(
    val id: Int,
    val userId: Int?,
    val clientId: Int?,
    val scopes: String,
    val ipAddress: String?,
    val createdAt: String,
    val expiresAt: String,
)

@Serializable data class AuditEventDto(
    val eventType: String,
    val userId: Int?,
    val clientId: Int?,
    val ipAddress: String?,
    val createdAt: String,
    val details: Map<String, String>,
)

@Serializable data class UserAttributesDto(
    /** Flat key→value map. Empty if the user has no custom attributes. */
    val attributes: Map<String, String>,
)

@Serializable data class ClaimMapperDto(
    val attributeKey: String,
    val claimName: String,
    val includeInAccess: Boolean,
    val includeInId: Boolean,
)

@Serializable data class ClaimMappersDto(
    val mappers: List<ClaimMapperDto>,
)

/** Response for `POST /users/{id}/revoke-sessions` — count of sessions revoked (0 if the user had none). */
@Serializable data class RevokeSessionsResponse(
    val revoked: Int,
)

/**
 * Read-only workspace configuration: tenant metadata, enabled sign-in methods, security/password
 * policy, MFA policy, and magic-link/email-OTP limits. SMTP credentials are NEVER included — SMTP
 * is configured and inspected exclusively via the admin UI. Not editable via API in v1.21.0.
 */
@Serializable data class WorkspaceDto(
    val id: Int,
    val slug: String,
    val displayName: String,
    val issuerUrl: String? = null,
    val publicBaseUrl: String? = null,
    val tokenExpirySeconds: Long,
    val refreshTokenExpirySeconds: Long,
    val registrationEnabled: Boolean,
    val emailVerificationRequired: Boolean,
    val nameFormat: String,
    val passkeysEnabled: Boolean,
    val maxConcurrentSessions: Int? = null,
    val signInMethods: WorkspaceSignInMethodsDto,
    val passwordPolicy: WorkspacePasswordPolicyDto,
    val mfaPolicy: String,
    val lockoutMaxAttempts: Int,
    val lockoutDurationMinutes: Int,
    val magicLinkTtlMinutes: Int,
    val emailOtpSignupEnabled: Boolean,
    val emailOtpLockoutThreshold: Int,
    val corsAllowCredentials: Boolean,
    val portalLayout: String,
    val loginIdentifierMode: String,
    val usernameChangeEnabled: Boolean,
    val signInFlow: String,
    val defaultLocale: String? = null,
    // Whether the workspace can send email (delivery switched on and configured). Never the credentials.
    val emailDeliveryReady: Boolean,
    val botCheck: WorkspaceBotCheckDto,
)

/** The register page's bot check. The secret key is never returned; [secretKeySet] says whether one is stored. */
@Serializable data class WorkspaceBotCheckDto(
    val enabled: Boolean,
    val provider: String,
    val siteKey: String?,
    val secretKeySet: Boolean,
    val failOpen: Boolean,
)

@Serializable data class WorkspaceSignInMethodsDto(
    val password: Boolean,
    val passkey: Boolean,
    val magicLink: Boolean,
    val emailOtp: Boolean,
)

@Serializable data class WorkspacePasswordPolicyDto(
    val minLength: Int,
    val requireSpecial: Boolean,
    val requireUppercase: Boolean,
    val requireNumber: Boolean,
    val historyCount: Int,
    val maxAgeDays: Int,
    val blacklistEnabled: Boolean,
    val hibpCheckEnabled: Boolean,
)

@Serializable data class WebhookEndpointDto(
    val id: Int,
    val url: String,
    val description: String,
    val events: List<String>,
    val enabled: Boolean,
    val createdAt: String,
)

/**
 * Response for POST /webhooks. Contains the created endpoint metadata plus
 * the HMAC signing secret in plaintext. The secret is returned exactly
 * ONCE — the server stores it and uses it to sign delivery payloads;
 * clients that need to verify incoming webhooks must persist it now.
 */
@Serializable data class CreateWebhookResponse(
    val endpoint: WebhookEndpointDto,
    val secret: String,
)

@Serializable data class ResourceServerDto(
    val id: Int,
    val identifier: String,
    val name: String,
    val description: String? = null,
    val enabled: Boolean,
    val scopes: List<String>,
    val scopeDescriptions: Map<String, String> = emptyMap(),
    val createdAt: String,
)

/** One application a user allowed on the consent screen. */
@Serializable data class UserConsentDto(
    val applicationId: Int,
    val clientId: String,
    val applicationName: String,
    val scopes: List<String>,
    val createdAt: String,
    val updatedAt: String,
)

@Serializable data class ApiKeyDto(
    val id: Int,
    val name: String,
    val keyPrefix: String,
    val scopes: List<String>,
    val expiresAt: String? = null,
    val lastUsedAt: String? = null,
    val enabled: Boolean,
    val bootstrapName: String? = null,
    val createdAt: String,
)

/**
 * Response for POST /api-keys. The `rawKey` field is the plaintext value —
 * returned exactly ONCE. Persist it now; the server retains only a hash.
 */
@Serializable data class CreateApiKeyResponse(
    val apiKey: ApiKeyDto,
    val rawKey: String,
)

/**
 * Passkey credential summary. Deliberately excludes `publicKeyCose` (raw COSE
 * public-key bytes — internal), `signCounter` (WebAuthn replay-protection
 * state — internal), `tenantId`, and `userId` (redundant with URL context on
 * GET, internal for DELETE).
 */
@Serializable data class PasskeyDto(
    val id: Long,
    val credentialId: String,
    val name: String,
    /** AAGUID as UUID string, or null when the authenticator did not report one. */
    val aaguid: String? = null,
    val transports: List<String>,
    val backupEligible: Boolean,
    val backupState: Boolean,
    val createdAt: String,
    val lastUsedAt: String? = null,
)

// -- Domain → DTO mappers ----------------------------------------------------

internal fun com.kauth.domain.model.User.toApiDto() =
    UserDto(
        id = id!!.value,
        subject = tokenSubject,
        username = username,
        email = email,
        fullName = fullName,
        emailVerified = emailVerified,
        enabled = enabled,
        mfaEnabled = mfaEnabled,
        requiredActions = requiredActions.map { it.name },
        isLocked = lockedUntil?.isAfter(java.time.Instant.now()) == true,
        createdAt = createdAt?.let { isoFormatter.format(it) },
    )

internal fun com.kauth.domain.model.Role.toApiDto() =
    RoleDto(
        id = id!!.value,
        name = name,
        description = description,
        scope = scope.name,
        tenantId = tenantId.value,
    )

internal fun com.kauth.domain.model.Group.toApiDto() =
    GroupDto(
        id = id!!.value,
        name = name,
        description = description,
        parentGroupId = parentGroupId?.value,
        tenantId = tenantId.value,
    )

internal fun com.kauth.domain.model.Application.toApiDto() =
    ApplicationDto(
        id = id.value,
        clientId = clientId,
        name = name,
        description = description,
        accessType = accessType.name.lowercase(),
        enabled = enabled,
        redirectUris = redirectUris,
        grantTypes = grantTypes.map { it.value },
        audience = audience,
        tokenExpiryOverride = tokenExpiryOverride,
        consentRequired = consentRequired,
        loginTagline = loginTagline,
        brandColor = brandColor,
        launcherUrl = launcherUrl,
        iconUrl = iconUrl,
    )

internal fun com.kauth.domain.model.Session.toApiDto() =
    SessionDto(
        id = id!!.value,
        userId = userId?.value,
        clientId = clientId?.value,
        scopes = scopes,
        ipAddress = ipAddress,
        createdAt = isoFormatter.format(createdAt),
        expiresAt = isoFormatter.format(expiresAt),
    )

internal fun com.kauth.domain.model.AuditEvent.toApiDto() =
    AuditEventDto(
        eventType = eventType.name,
        userId = userId?.value,
        clientId = clientId?.value,
        ipAddress = ipAddress,
        createdAt = isoFormatter.format(createdAt),
        details = details,
    )

internal fun com.kauth.domain.model.TenantClaimMapper.toApiDto() =
    ClaimMapperDto(
        attributeKey = attributeKey,
        claimName = claimName,
        includeInAccess = includeInAccess,
        includeInId = includeInId,
    )

internal fun com.kauth.domain.model.WebhookEndpoint.toApiDto(): WebhookEndpointDto =
    WebhookEndpointDto(
        id = id!!,
        url = url,
        description = description,
        events = events.map { it.value }.sorted(),
        enabled = enabled,
        createdAt = isoFormatter.format(createdAt),
    )

internal fun com.kauth.domain.model.ResourceServer.toApiDto(): ResourceServerDto =
    ResourceServerDto(
        id = id!!.value,
        identifier = identifier,
        name = name,
        description = description,
        enabled = enabled,
        scopes = scopes,
        scopeDescriptions = scopeDescriptions,
        createdAt = isoFormatter.format(createdAt),
    )

internal fun com.kauth.domain.service.ConsentedApplication.toApiDto(): UserConsentDto =
    UserConsentDto(
        applicationId = application.id.value,
        clientId = application.clientId,
        applicationName = application.name,
        scopes = consent.scopes.sorted(),
        createdAt = isoFormatter.format(consent.createdAt),
        updatedAt = isoFormatter.format(consent.updatedAt),
    )

internal fun com.kauth.domain.model.ApiKey.toApiDto(): ApiKeyDto =
    ApiKeyDto(
        id = id!!,
        name = name,
        keyPrefix = keyPrefix,
        scopes = scopes,
        expiresAt = expiresAt?.let { isoFormatter.format(it) },
        lastUsedAt = lastUsedAt?.let { isoFormatter.format(it) },
        enabled = enabled,
        bootstrapName = bootstrapName,
        createdAt = isoFormatter.format(createdAt),
    )

internal fun com.kauth.domain.model.WebAuthnCredential.toApiDto(): PasskeyDto =
    PasskeyDto(
        id = id!!,
        credentialId = credentialId,
        name = name,
        aaguid = aaguid?.toString(),
        transports = transports,
        backupEligible = backupEligible,
        backupState = backupState,
        createdAt = isoFormatter.format(createdAt),
        lastUsedAt = lastUsedAt?.let { isoFormatter.format(it) },
    )

internal fun com.kauth.domain.model.Tenant.toWorkspaceApiDto(): WorkspaceDto {
    val sc = securityConfig
    return WorkspaceDto(
        id = id.value,
        slug = slug,
        displayName = displayName,
        issuerUrl = issuerUrl,
        publicBaseUrl = publicBaseUrl,
        tokenExpirySeconds = tokenExpirySeconds,
        refreshTokenExpirySeconds = refreshTokenExpirySeconds,
        registrationEnabled = registrationEnabled,
        emailVerificationRequired = emailVerificationRequired,
        nameFormat = nameFormat.name,
        passkeysEnabled = passkeysEnabled,
        maxConcurrentSessions = maxConcurrentSessions,
        signInMethods =
            WorkspaceSignInMethodsDto(
                password = sc.passwordLoginEnabled,
                passkey = passkeysEnabled,
                magicLink = sc.magicLinkEnabled,
                emailOtp = sc.emailOtpLoginEnabled,
            ),
        passwordPolicy =
            WorkspacePasswordPolicyDto(
                minLength = sc.passwordMinLength,
                requireSpecial = sc.passwordRequireSpecial,
                requireUppercase = sc.passwordRequireUppercase,
                requireNumber = sc.passwordRequireNumber,
                historyCount = sc.passwordHistoryCount,
                maxAgeDays = sc.passwordMaxAgeDays,
                blacklistEnabled = sc.passwordBlacklistEnabled,
                hibpCheckEnabled = sc.hibpCheckEnabled,
            ),
        mfaPolicy = sc.mfaPolicy,
        lockoutMaxAttempts = sc.lockoutMaxAttempts,
        lockoutDurationMinutes = sc.lockoutDurationMinutes,
        magicLinkTtlMinutes = sc.magicLinkTokenTtlMinutes,
        emailOtpSignupEnabled = sc.emailOtpSignupEnabled,
        emailOtpLockoutThreshold = sc.emailOtpLockoutThreshold,
        corsAllowCredentials = sc.corsAllowCredentials,
        portalLayout = portalConfig.layout.name,
        loginIdentifierMode = sc.loginIdentifierMode.name,
        usernameChangeEnabled = sc.usernameChangeEnabled,
        signInFlow = sc.signInFlow.name,
        defaultLocale = theme.defaultLocale,
        emailDeliveryReady = isSmtpReady,
        botCheck =
            WorkspaceBotCheckDto(
                enabled = botCheck.enabled,
                provider = botCheck.provider.name,
                siteKey = botCheck.siteKey,
                secretKeySet = !botCheck.secretKey.isNullOrBlank(),
                failOpen = botCheck.failOpen,
            ),
    )
}
