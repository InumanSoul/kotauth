package com.kauth.domain.port

import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import java.time.Instant

/**
 * Port (outbound) — defines what the domain needs from tenant persistence.
 *
 * A soft-deleted workspace ([softDelete]) is invisible to [findBySlug], [findById] and [findAll],
 * so every route that resolves a workspace answers 404 for it. [existsBySlug] still counts it:
 * its slug stays reserved, and no later workspace can take over its issuer.
 */
interface TenantRepository {
    fun findBySlug(slug: String): Tenant?

    fun findById(id: TenantId): Tenant?

    /** True when any workspace, deleted or not, holds [slug]. */
    fun existsBySlug(slug: String): Boolean

    fun findAll(): List<Tenant>

    /** Slugs of the soft-deleted workspaces: what [findBySlug] hides but [existsBySlug] still counts. */
    fun findDeletedSlugs(): Set<String>

    /**
     * Marks the workspace deleted at [deletedAt]. Its rows, audit log included, are kept.
     * Returns false when no live workspace has [id].
     */
    fun softDelete(
        id: TenantId,
        deletedAt: Instant,
    ): Boolean

    fun create(
        slug: String,
        displayName: String,
        issuerUrl: String? = null,
        registrationEnabled: Boolean = true,
        emailVerificationRequired: Boolean = false,
    ): Tenant

    /** Persists all mutable fields. Slug and id are immutable. */
    fun update(tenant: Tenant): Tenant
}
