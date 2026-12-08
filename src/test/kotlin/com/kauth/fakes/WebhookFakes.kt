package com.kauth.fakes

import com.kauth.domain.service.WebhookEndpointService
import com.kauth.domain.service.WebhookService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** A webhook delivery service over in-memory fakes, for harnesses that mount the admin routes. */
fun fakeWebhookService(endpoints: FakeWebhookEndpointRepository = FakeWebhookEndpointRepository()): WebhookService =
    WebhookService(
        endpointRepository = endpoints,
        deliveryRepository = FakeWebhookDeliveryRepository(endpoints),
        sender = FakeWebhookSender(),
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

/** A webhook endpoint service over in-memory fakes, for harnesses that mount the admin routes. */
fun fakeWebhookEndpointService(
    endpoints: FakeWebhookEndpointRepository = FakeWebhookEndpointRepository(),
): WebhookEndpointService = WebhookEndpointService(endpoints, FakeAuditLogPort(), FakeWebhookSender())
