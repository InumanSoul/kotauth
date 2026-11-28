package com.kauth.fakes

import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.port.TenantRepository
import java.time.Instant

/**
 * In-memory TenantRepository for unit tests.
 * Thread-safety is not a concern here — tests run single-threaded.
 */
class FakeTenantRepository :
    TenantRepository,
    SnapshotableFake {
    private val store = mutableMapOf<Int, Tenant>()
    private val deleted = mutableMapOf<Int, Instant>()
    private var nextId = 1

    /** When [id] was soft-deleted, or null while it is live. */
    fun deletedAt(id: TenantId): Instant? = deleted[id.value]

    fun save(tenant: Tenant): Tenant = add(tenant)

    fun add(tenant: Tenant): Tenant {
        val nextIdValue = if (tenant.id.value == 0) nextId++ else tenant.id.value
        val t = if (tenant.id.value == 0) tenant.copy(id = TenantId(nextIdValue)) else tenant
        store[t.id.value] = t
        // Like a database sequence, never hand out an id a seeded row already holds.
        nextId = maxOf(nextId, t.id.value + 1)
        return t
    }

    override fun snapshot(): FakeRestore {
        val storeCopy = store.toMap()
        val deletedCopy = deleted.toMap()
        val nextIdCopy = nextId
        return FakeRestore {
            store.clear()
            store.putAll(storeCopy)
            deleted.clear()
            deleted.putAll(deletedCopy)
            nextId = nextIdCopy
        }
    }

    fun clear() {
        store.clear()
        deleted.clear()
        nextId = 1
    }

    // Like the Postgres adapter: reads skip deleted workspaces, existsBySlug keeps their slugs taken.
    private fun live() = store.values.filter { it.id.value !in deleted }

    override fun findBySlug(slug: String) = live().find { it.slug == slug }

    override fun findById(id: TenantId) = store[id.value]?.takeIf { id.value !in deleted }

    override fun existsBySlug(slug: String) = store.values.any { it.slug == slug }

    override fun findAll(): List<Tenant> = live()

    override fun findDeletedSlugs(): Set<String> =
        store.values
            .filter { it.id.value in deleted }
            .map { it.slug }
            .toSet()

    override fun softDelete(
        id: TenantId,
        deletedAt: Instant,
    ): Boolean {
        if (id.value !in store || id.value in deleted) return false
        deleted[id.value] = deletedAt
        return true
    }

    override fun create(
        slug: String,
        displayName: String,
        issuerUrl: String?,
        registrationEnabled: Boolean,
        emailVerificationRequired: Boolean,
    ): Tenant {
        val t =
            Tenant(
                id = TenantId(nextId++),
                slug = slug,
                displayName = displayName,
                issuerUrl = issuerUrl,
                registrationEnabled = registrationEnabled,
                emailVerificationRequired = emailVerificationRequired,
            )
        store[t.id.value] = t
        return t
    }

    override fun update(tenant: Tenant): Tenant {
        store[tenant.id.value] = tenant
        return tenant
    }
}
