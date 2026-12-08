package com.kauth.fakes

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.port.WebhookEndpointRepository
import java.time.Instant

class FakeWebhookEndpointRepository : WebhookEndpointRepository {
    private val store = mutableMapOf<Int, WebhookEndpoint>()
    private var nextId = 1

    /** Runs at the start of [update], to stand in for a change made between a caller's read and its write. */
    var beforeUpdate: (() -> Unit)? = null

    fun clear() {
        store.clear()
        nextId = 1
        beforeUpdate = null
    }

    fun add(endpoint: WebhookEndpoint): WebhookEndpoint {
        val e = if (endpoint.id == null) endpoint.copy(id = nextId++) else endpoint
        store[e.id!!] = e
        return e
    }

    override fun save(endpoint: WebhookEndpoint): WebhookEndpoint {
        val e = endpoint.copy(id = nextId++)
        store[e.id!!] = e
        return e
    }

    override fun findByTenantId(tenantId: TenantId): List<WebhookEndpoint> =
        store.values.filter { it.tenantId == tenantId }.sortedByDescending { it.createdAt }

    override fun findEnabledByTenantAndEvent(
        tenantId: TenantId,
        eventType: String,
    ): List<WebhookEndpoint> =
        store.values.filter {
            it.tenantId == tenantId && it.enabled && it.events.any { e -> e.value == eventType }
        }

    override fun findById(
        id: Int,
        tenantId: TenantId,
    ): WebhookEndpoint? = store[id]?.takeIf { it.tenantId == tenantId }

    override fun findById(id: Int): WebhookEndpoint? = store[id]

    override fun update(endpoint: WebhookEndpoint) {
        beforeUpdate?.invoke()
        val current = endpoint.id?.let { store[it] }?.takeIf { it.tenantId == endpoint.tenantId } ?: return
        store[current.id!!] =
            current.copy(
                url = endpoint.url,
                events = endpoint.events,
                description = endpoint.description,
            )
    }

    override fun delete(
        id: Int,
        tenantId: TenantId,
    ) {
        val ep = store[id]
        if (ep != null && ep.tenantId == tenantId) store.remove(id)
    }

    override fun setEnabled(
        id: Int,
        tenantId: TenantId,
        enabled: Boolean,
    ) {
        val ep = store[id]
        if (ep != null && ep.tenantId == tenantId) {
            store[id] = ep.copy(enabled = enabled)
        }
    }

    override fun clearExpiredPreviousSecrets(now: Instant): Int {
        val ended = store.values.filter { ep -> ep.previousSecretExpiresAt?.let { !it.isAfter(now) } == true }
        ended.forEach { store[it.id!!] = it.copy(previousSecret = null, previousSecretExpiresAt = null) }
        return ended.size
    }

    override fun rotateSecret(
        id: Int,
        tenantId: TenantId,
        newSecret: String,
        previousExpiresAt: Instant,
    ): Boolean {
        val ep = store[id]?.takeIf { it.tenantId == tenantId } ?: return false
        store[id] = ep.copy(secret = newSecret, previousSecret = ep.secret, previousSecretExpiresAt = previousExpiresAt)
        return true
    }
}
