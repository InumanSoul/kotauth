package com.kauth.domain.service

import com.kauth.domain.model.ApiKey
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.by
import com.kauth.domain.port.ApiKeyRepository
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.util.SecureTokens
import com.kauth.domain.util.sha256Hex
import java.time.Instant

/**
 * Domain service — API key lifecycle management.
 *
 * Responsibilities:
 *   - Generate new keys (raw value returned once, hash stored)
 *   - Validate incoming keys on every REST request
 *   - Revoke / delete keys via admin console
 *
 * Key format: `kauth_<tenantSlug>_<32-random-bytes-base64url>`
 *   Example:   `kauth_acme_4wQk2n8...`
 *
 * Verification is O(1): SHA-256 hash lookup by indexed column.
 * No bcrypt — key entropy (256 bits) makes timing attacks infeasible,
 * and SHA-256 is fast enough not to require rate-limiting at the hash level.
 */
class ApiKeyService(
    private val apiKeyRepository: ApiKeyRepository,
    private val tenantRepository: TenantRepository,
    private val auditLog: AuditLogPort? = null,
) {
    // =========================================================================
    // Key generation
    // =========================================================================

    /**
     * Creates a new API key for [tenantId].
     *
     * @param name      Human-readable label (e.g. "CI pipeline").
     * @param scopes    List of [ApiScope] strings. Unknown scopes are silently dropped.
     * @param expiresAt Optional absolute expiry — null means the key never expires.
     * @param scimDialect Wire dialect for the SCIM surface. The registry of dialect ids lives in
     *        the web adapter, so the caller resolves the id and this service stores what it is
     *        handed; blank falls back to [ApiKey.DEFAULT_SCIM_DIALECT].
     *
     * @return [ApiKeyResult.Created] with the persisted [ApiKey] and the one-time [rawKey].
     *         The [rawKey] is never stored — the caller MUST surface it to the user immediately.
     */
    fun create(
        tenantId: TenantId,
        name: String,
        scopes: List<String>,
        expiresAt: Instant? = null,
        scimDialect: String = ApiKey.DEFAULT_SCIM_DIALECT,
        actor: AuditActor? = null,
    ): ApiKeyResult<CreatedApiKey> {
        if (name.isBlank()) {
            return ApiKeyResult.Failure(ApiKeyError.Validation("API key name is required."))
        }
        if (name.length > 128) {
            return ApiKeyResult.Failure(ApiKeyError.Validation("API key name must be 128 characters or fewer."))
        }

        val tenant =
            tenantRepository.findById(tenantId)
                ?: return ApiKeyResult.Failure(ApiKeyError.NotFound("Tenant ${tenantId.value} not found."))

        // Validate and filter scopes
        val validScopes = scopes.filter { it in ApiScope.ALL }
        if (validScopes.isEmpty()) {
            return ApiKeyResult.Failure(ApiKeyError.Validation("At least one valid scope is required."))
        }

        // Names are unique per tenant (`uq_api_keys_tenant_name`). Refuse a collision here so a
        // duplicate surfaces as a validation error instead of a database constraint exception
        // turning the request into an unhandled 500.
        val trimmedName = name.trim()
        apiKeyRepository.findByTenantAndName(tenantId, trimmedName)?.let {
            return ApiKeyResult.Failure(
                ApiKeyError.Validation(
                    "An API key named \"$trimmedName\" already exists in this workspace.",
                ),
            )
        }

        // Build raw key: kauth_<slug>_<32 random bytes base64url, no padding>
        val rawKey = "kauth_${tenant.slug}_${SecureTokens.randomBase64Url(32)}"

        val hash = sha256Hex(rawKey)
        val prefix = rawKey.take(16) // e.g. "kauth_acme_4wQk2" — enough to identify in UI

        val saved =
            apiKeyRepository.save(
                ApiKey(
                    tenantId = tenantId,
                    name = trimmedName,
                    keyPrefix = prefix,
                    keyHash = hash,
                    scopes = validScopes,
                    expiresAt = expiresAt,
                    enabled = true,
                    scimDialect = scimDialect.trim().ifBlank { ApiKey.DEFAULT_SCIM_DIALECT },
                ),
            )

        record(
            AuditEventType.ADMIN_API_KEY_CREATED,
            saved,
            actor,
            mapOf("scopes" to saved.scopes.joinToString(",")),
        )
        return ApiKeyResult.Success(CreatedApiKey(apiKey = saved, rawKey = rawKey))
    }

    // =========================================================================
    // Key validation (called on every authenticated API request)
    // =========================================================================

    /**
     * Validates a raw Bearer token as an API key for [expectedTenantId].
     *
     * Checks:
     *   1. Key exists by hash
     *   2. Belongs to the correct tenant
     *   3. Is enabled
     *   4. Has not expired
     *
     * Updates [ApiKey.lastUsedAt] on success (best-effort, non-transactional).
     *
     * @return The validated [ApiKey] on success, or null on any failure.
     */
    fun validate(
        rawKey: String,
        expectedTenantId: TenantId,
    ): ApiKey? {
        val hash = sha256Hex(rawKey)
        val apiKey = apiKeyRepository.findByHash(hash) ?: return null

        if (apiKey.tenantId != expectedTenantId) return null
        if (!apiKey.enabled) return null
        if (apiKey.expiresAt != null && apiKey.expiresAt.isBefore(Instant.now())) return null

        // Best-effort touch — don't block the request if this fails
        runCatching { apiKeyRepository.touchLastUsed(apiKey.id!!, Instant.now()) }

        return apiKey
    }

    // =========================================================================
    // Admin operations
    // =========================================================================

    fun listForTenant(tenantId: TenantId): List<ApiKey> = apiKeyRepository.findByTenantId(tenantId)

    fun findById(
        id: Int,
        tenantId: TenantId,
    ): ApiKey? = apiKeyRepository.findById(id, tenantId)

    /**
     * Corrects the SCIM wire dialect on an existing key.
     *
     * The dialect registry lives in the web adapter, so the caller resolves the id first and this
     * service stores what it is handed — the same contract as [create]. Nothing else on the key
     * moves: key material, scopes, expiry, and the enabled flag each carry their own decision.
     */
    fun updateScimDialect(
        id: Int,
        tenantId: TenantId,
        scimDialect: String,
        actor: AuditActor? = null,
    ): ApiKeyResult<Unit> {
        val existing =
            apiKeyRepository.findById(id, tenantId)
                ?: return ApiKeyResult.Failure(ApiKeyError.NotFound("API key not found."))
        val dialect = scimDialect.trim().ifBlank { ApiKey.DEFAULT_SCIM_DIALECT }
        apiKeyRepository.updateScimDialect(id, tenantId, dialect)
        record(AuditEventType.ADMIN_API_KEY_UPDATED, existing, actor, mapOf("scimDialect" to dialect))
        return ApiKeyResult.Success(Unit)
    }

    fun revoke(
        id: Int,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): ApiKeyResult<Unit> {
        val existing =
            apiKeyRepository.findById(id, tenantId)
                ?: return ApiKeyResult.Failure(ApiKeyError.NotFound("API key not found."))
        apiKeyRepository.revoke(id, tenantId)
        record(AuditEventType.ADMIN_API_KEY_REVOKED, existing, actor)
        return ApiKeyResult.Success(Unit)
    }

    fun delete(
        id: Int,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): ApiKeyResult<Unit> {
        val existing =
            apiKeyRepository.findById(id, tenantId)
                ?: return ApiKeyResult.Failure(ApiKeyError.NotFound("API key not found."))
        apiKeyRepository.delete(id, tenantId)
        record(AuditEventType.ADMIN_API_KEY_DELETED, existing, actor)
        return ApiKeyResult.Success(Unit)
    }

    // The subject key goes under key*, apart from the calling key's apiKey* actor details.
    // Never put the raw key or its hash in details; the prefix is already shown in the console.
    private fun subjectDetails(key: ApiKey): Map<String, String> =
        mapOf("keyId" to key.id.toString(), "keyName" to key.name, "keyPrefix" to key.keyPrefix)

    private fun record(
        type: AuditEventType,
        key: ApiKey,
        actor: AuditActor?,
        extra: Map<String, String> = emptyMap(),
    ) {
        auditLog?.record(
            AuditEvent(
                tenantId = key.tenantId,
                userId = null,
                clientId = null,
                eventType = type,
                ipAddress = null,
                userAgent = null,
                details = subjectDetails(key) + extra,
            ).by(actor),
        )
    }
}

// =============================================================================
// Result types
// =============================================================================

/**
 * Carries both the persisted [ApiKey] and the one-time plaintext [rawKey].
 * Surface [rawKey] to the user immediately — it cannot be recovered later.
 */
data class CreatedApiKey(
    val apiKey: ApiKey,
    val rawKey: String,
)

sealed class ApiKeyResult<out T> {
    data class Success<T>(
        val value: T,
    ) : ApiKeyResult<T>()

    data class Failure(
        val error: ApiKeyError,
    ) : ApiKeyResult<Nothing>()
}

sealed class ApiKeyError(
    val message: String,
) {
    class NotFound(
        message: String,
    ) : ApiKeyError(message)

    class Validation(
        message: String,
    ) : ApiKeyError(message)
}
