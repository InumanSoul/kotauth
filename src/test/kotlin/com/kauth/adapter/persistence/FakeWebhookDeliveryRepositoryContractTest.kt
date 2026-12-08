package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository

/** [WebhookDeliveryRepositoryContract] against the in-memory fakes used by every unit test. */
class FakeWebhookDeliveryRepositoryContractTest : WebhookDeliveryRepositoryContract() {
    override val endpoints = FakeWebhookEndpointRepository()
    override val deliveries = FakeWebhookDeliveryRepository(endpoints)

    private var nextTenant = 1

    override fun newTenant(slug: String): TenantId = TenantId(nextTenant++)
}
