package com.kauth.fakes

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.port.WebhookDeliveryRepository
import com.kauth.domain.port.WebhookEndpointRepository

/** [endpoints] scopes [recentForEndpoints] to a workspace, as the database's join does. */
class FakeWebhookDeliveryRepository(
    private val endpoints: WebhookEndpointRepository = FakeWebhookEndpointRepository(),
) : WebhookDeliveryRepository {
    var recentForEndpointsCalls = 0
        private set

    private val store = mutableMapOf<Int, WebhookDelivery>()
    private var nextId = 1

    fun clear() {
        store.clear()
        nextId = 1
    }

    fun all(): List<WebhookDelivery> = store.values.toList()

    override fun save(delivery: WebhookDelivery): WebhookDelivery {
        val d = delivery.copy(id = nextId++)
        store[d.id!!] = d
        return d
    }

    override fun update(delivery: WebhookDelivery) {
        delivery.id?.let { store[it] = delivery }
    }

    override fun findByEndpointId(
        endpointId: Int,
        limit: Int,
    ): List<WebhookDelivery> =
        store.values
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
        return store.values
            .filter { it.endpointId in mine }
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
        return store.values.sortedByDescending { it.createdAt }.take(limit)
    }

    override fun findById(id: Int): WebhookDelivery? = store[id]

    override fun findPending(limit: Int): List<WebhookDelivery> =
        store.values
            .filter { it.status == WebhookDeliveryStatus.PENDING }
            .sortedBy { it.createdAt }
            .take(limit)
}
