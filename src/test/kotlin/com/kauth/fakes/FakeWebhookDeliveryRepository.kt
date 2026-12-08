package com.kauth.fakes

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.port.WebhookDeliveryRepository
import com.kauth.domain.port.WebhookEndpointRepository
import java.time.Instant

/**
 * [endpoints] scopes the tenant-aware reads to a workspace, as the database's join does. Every access goes through
 * the lock so tests can race writes, claims and reads.
 */
class FakeWebhookDeliveryRepository(
    private val endpoints: WebhookEndpointRepository = FakeWebhookEndpointRepository(),
) : WebhookDeliveryRepository {
    var recentForEndpointsCalls = 0
        private set

    /** When true, every [claimAttempt] loses, as if another worker had already taken the attempt. */
    @Volatile
    var claimsLost = false

    private val store = mutableMapOf<Int, WebhookDelivery>()
    private var nextId = 1

    @Synchronized
    fun clear() {
        store.clear()
        nextId = 1
        claimsLost = false
    }

    fun all(): List<WebhookDelivery> = snapshot()

    @Synchronized
    override fun save(delivery: WebhookDelivery): WebhookDelivery {
        val d = delivery.copy(id = nextId++)
        store[d.id!!] = d
        return d
    }

    @Synchronized
    override fun update(delivery: WebhookDelivery) {
        delivery.id?.let { store[it] = delivery }
    }

    @Synchronized
    override fun recordOutcome(delivery: WebhookDelivery): Boolean {
        val id = delivery.id ?: return false
        if (store[id]?.attempts != delivery.attempts) return false
        store[id] = delivery
        return true
    }

    override fun findByEndpointId(
        endpointId: Int,
        limit: Int,
    ): List<WebhookDelivery> =
        snapshot()
            .filter { it.endpointId == endpointId }
            .sortedByDescending { it.createdAt }
            .take(limit)

    override fun recentForEndpoints(
        tenantId: TenantId,
        endpointIds: List<Int>,
        perEndpoint: Int,
    ): Map<Int, List<WebhookDelivery>> {
        recentForEndpointsCalls++
        if (endpointIds.isEmpty() || perEndpoint <= 0) return emptyMap()
        val mine = endpointIds.filter { endpoints.findById(it, tenantId) != null }.toSet()
        return snapshot()
            .filter { it.endpointId in mine && it.eventType != WebhookEventType.TEST_PING }
            .sortedWith(compareByDescending<WebhookDelivery> { it.createdAt }.thenByDescending { it.id })
            .groupBy { it.endpointId }
            .mapValues { (_, newestFirst) -> newestFirst.take(perEndpoint) }
    }

    override fun findByTenantId(
        tenantId: TenantId,
        limit: Int,
    ): List<WebhookDelivery> {
        // In production this joins on endpoint.tenantId — here we need the endpoint repo
        // For simplicity, return all deliveries (tests scope by endpointId anyway)
        return snapshot().sortedByDescending { it.createdAt }.take(limit)
    }

    @Synchronized
    override fun findById(id: Int): WebhookDelivery? = store[id]

    override fun findPending(limit: Int): List<WebhookDelivery> =
        snapshot()
            .filter { it.status == WebhookDeliveryStatus.PENDING }
            .sortedBy { it.createdAt }
            .take(limit)

    override fun findById(
        id: Int,
        tenantId: TenantId,
    ): WebhookDelivery? = findById(id)?.takeIf { endpoints.findById(it.endpointId, tenantId) != null }

    @Synchronized
    override fun claimAttempt(
        id: Int,
        expectedAttempts: Int,
        now: Instant,
        leaseUntil: Instant,
    ): Boolean {
        if (claimsLost) return false
        val d = store[id] ?: return false
        if (d.attempts != expectedAttempts || d.status == WebhookDeliveryStatus.DELIVERED) return false
        store[id] = d.copy(attempts = d.attempts + 1, lastAttemptAt = now, nextAttemptAt = leaseUntil)
        return true
    }

    override fun findDue(
        now: Instant,
        limit: Int,
    ): List<WebhookDelivery> =
        snapshot()
            .filter { it.status == WebhookDeliveryStatus.PENDING }
            .filter { d -> d.nextAttemptAt?.let { !it.isAfter(now) } ?: (d.attempts == 0) }
            .sortedWith(compareBy<WebhookDelivery> { it.createdAt }.thenBy { it.id })
            .take(limit)

    override fun findForEndpoint(
        tenantId: TenantId,
        endpointId: Int,
        failedOnly: Boolean,
        limit: Int,
    ): List<WebhookDelivery> = forEndpoint(tenantId, endpointId, failedOnly).take(limit)

    override fun countForEndpoint(
        tenantId: TenantId,
        endpointId: Int,
        failedOnly: Boolean,
    ): Int = forEndpoint(tenantId, endpointId, failedOnly).size

    @Synchronized
    override fun purgeOlderThan(cutoff: Instant): Int {
        val old = store.values.filter { it.createdAt.isBefore(cutoff) }.map { it.id!! }
        old.forEach { store.remove(it) }
        return old.size
    }

    private fun forEndpoint(
        tenantId: TenantId,
        endpointId: Int,
        failedOnly: Boolean,
    ): List<WebhookDelivery> {
        if (endpoints.findById(endpointId, tenantId) == null) return emptyList()
        return snapshot()
            .filter { it.endpointId == endpointId }
            .filter { !failedOnly || it.failedOrRetrying() }
            .sortedWith(compareByDescending<WebhookDelivery> { it.createdAt }.thenByDescending { it.id })
    }

    private fun WebhookDelivery.failedOrRetrying() =
        status == WebhookDeliveryStatus.FAILED || (status == WebhookDeliveryStatus.PENDING && attempts > 0)

    @Synchronized
    private fun snapshot(): List<WebhookDelivery> = store.values.toList()
}
