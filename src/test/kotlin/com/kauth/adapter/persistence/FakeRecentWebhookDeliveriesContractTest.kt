package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository

/** [RecentWebhookDeliveriesContract] against the in-memory fakes used by every unit test. */
class FakeRecentWebhookDeliveriesContractTest : RecentWebhookDeliveriesContract() {
    override val endpoints = FakeWebhookEndpointRepository()
    override val deliveries = FakeWebhookDeliveryRepository(endpoints)

    private var nextTenant = 1

    override fun newTenant(slug: String): TenantId = TenantId(nextTenant++)
}
