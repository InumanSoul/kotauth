package com.kauth.domain.port

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookEndpoint
import java.time.Instant

/**
 * Port — CRUD for webhook endpoint configuration.
 * Implemented by [PostgresWebhookEndpointRepository].
 */
interface WebhookEndpointRepository {
    /** Persists a new endpoint and returns it with the generated [id]. */
    fun save(endpoint: WebhookEndpoint): WebhookEndpoint

    /** Returns all endpoints for a tenant, ordered by [createdAt] DESC. */
    fun findByTenantId(tenantId: TenantId): List<WebhookEndpoint>

    /** Returns all *enabled* endpoints subscribed to [eventType] for [tenantId]. */
    fun findEnabledByTenantAndEvent(
        tenantId: TenantId,
        eventType: String,
    ): List<WebhookEndpoint>

    /** Returns a single endpoint scoped to its tenant. */
    fun findById(
        id: Int,
        tenantId: TenantId,
    ): WebhookEndpoint?

    /** Returns a single endpoint by ID without tenant scoping (for internal background jobs). */
    fun findById(id: Int): WebhookEndpoint?

    /** Replaces the mutable fields of an existing endpoint (url, events, description, enabled); never the secrets. */
    fun update(endpoint: WebhookEndpoint)

    /**
     * Makes [newSecret] the signing secret and keeps the current one as the previous secret until
     * [previousExpiresAt], replacing any older previous secret. False when no endpoint of [tenantId] has [id].
     */
    fun rotateSecret(
        id: Int,
        tenantId: TenantId,
        newSecret: String,
        previousExpiresAt: Instant,
    ): Boolean

    /** Forgets every previous secret whose overlap ended at or before [now]; returns how many endpoints changed. */
    fun clearExpiredPreviousSecrets(now: Instant): Int

    /** Permanently deletes an endpoint and cascades to its delivery records. */
    fun delete(
        id: Int,
        tenantId: TenantId,
    )

    /** Toggles the [enabled] flag — convenience for the admin UI toggle action. */
    fun setEnabled(
        id: Int,
        tenantId: TenantId,
        enabled: Boolean,
    )
}
