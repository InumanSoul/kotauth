package com.kauth.adapter.web.admin

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.service.WebhookActionResult
import com.kauth.domain.service.WebhookEndpointResult
import com.kauth.domain.service.WebhookEndpointService
import com.kauth.domain.service.WebhookHealth
import com.kauth.domain.service.WebhookResult
import com.kauth.domain.service.WebhookSecretResult
import com.kauth.domain.service.WebhookService
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.html.respondHtml
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import java.time.Instant

@Suppress("LongMethod")
fun Route.adminWebhookRoutes(
    webhookService: WebhookService,
    webhookEndpointService: WebhookEndpointService,
) {
    get("/settings/webhooks") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val wsPairs = call.attributes[WsPairsAttr]
        val endpoints = webhookEndpointService.list(workspace.id)
        val health = webhookService.healthFor(workspace.id, endpoints.mapNotNull { it.id })
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.webhooksListPage(workspace, endpoints, health, wsPairs, session.username),
        )
    }

    get("/settings/webhooks/new") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val wsPairs = call.attributes[WsPairsAttr]
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.createWebhookPage(workspace, wsPairs, session.username),
        )
    }

    post("/settings/webhooks") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val wsPairs = call.attributes[WsPairsAttr]
        val svc = webhookEndpointService

        val params = call.receiveParameters()
        val url = params["url"]?.trim() ?: ""
        val description = params["description"]?.trim() ?: ""
        val events = subscribableEvents(params)

        when (val result = svc.create(workspace.id, url, events, description, call.adminActor())) {
            is WebhookResult.Success -> {
                val endpoints = svc.list(workspace.id)
                // The one response that carries the plaintext secret must never be cached.
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondHtml(
                    HttpStatusCode.OK,
                    AdminView.webhooksListPage(
                        workspace,
                        endpoints,
                        webhookService.healthFor(workspace.id, endpoints.mapNotNull { it.id }),
                        wsPairs,
                        session.username,
                        newSecret = result.plaintextSecret,
                    ),
                )
            }
            is WebhookResult.Failure -> {
                call.respondHtml(
                    HttpStatusCode.UnprocessableEntity,
                    AdminView.createWebhookPage(
                        workspace,
                        wsPairs,
                        session.username,
                        error = result.error,
                    ),
                )
            }
        }
    }

    webhookEndpointRoutes(webhookService, webhookEndpointService)
    webhookEndpointChangeRoutes(webhookService, webhookEndpointService)
}

/** The endpoint page and its actions: a test event and a manual retry. Every id is looked up in the workspace. */
private fun Route.webhookEndpointRoutes(
    webhookService: WebhookService,
    webhookEndpointService: WebhookEndpointService,
) {
    get("/settings/webhooks/{endpointId}") {
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@get call.respond(HttpStatusCode.NotFound)
        call.respondHtml(HttpStatusCode.OK, AdminView.webhookDetailPage(call.detailPage(webhookService, endpoint)))
    }

    post("/settings/webhooks/{endpointId}/test") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@post call.respond(HttpStatusCode.NotFound)
        val page = "/admin/workspaces/${workspace.slug}/settings/webhooks/${endpoint.id}"
        when (val result = webhookService.sendTest(workspace.id, endpoint.id!!)) {
            is WebhookActionResult.Done -> {
                webhookEndpointService.recordAction(
                    workspace.id,
                    endpoint,
                    AuditEventType.ADMIN_WEBHOOK_TEST_SENT,
                    call.adminActor(),
                )
                call.respondRedirect("$page?sent=test")
            }
            is WebhookActionResult.InFlight -> {
                val id = result.delivery.id
                call.respondRedirect("$page?open=$id#delivery-$id")
            }
            WebhookActionResult.NotFound -> call.respond(HttpStatusCode.NotFound)
            WebhookActionResult.NotRetryable -> call.respondRedirect(page)
        }
    }

    post("/settings/webhooks/{endpointId}/deliveries/{deliveryId}/retry") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@post call.respond(HttpStatusCode.NotFound)
        val deliveryId =
            call.parameters["deliveryId"]?.toIntOrNull()
                ?: return@post call.respond(HttpStatusCode.NotFound)
        val opened =
            "/admin/workspaces/${workspace.slug}/settings/webhooks/${endpoint.id}" +
                "?open=$deliveryId#delivery-$deliveryId"
        when (webhookService.retryNow(workspace.id, endpoint.id!!, deliveryId)) {
            is WebhookActionResult.Done -> {
                webhookEndpointService.recordAction(
                    workspace.id,
                    endpoint,
                    AuditEventType.ADMIN_WEBHOOK_DELIVERY_RETRIED,
                    call.adminActor(),
                    mapOf("deliveryId" to deliveryId.toString()),
                )
                call.respondRedirect(opened)
            }
            WebhookActionResult.NotFound -> call.respond(HttpStatusCode.NotFound)
            WebhookActionResult.NotRetryable, is WebhookActionResult.InFlight -> call.respondRedirect(opened)
        }
    }
}

/** Edit, enable or disable, delete and regenerate the secret. Every id is looked up in the workspace. */
private fun Route.webhookEndpointChangeRoutes(
    webhookService: WebhookService,
    webhookEndpointService: WebhookEndpointService,
) {
    get("/settings/webhooks/{endpointId}/edit") {
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@get call.respond(HttpStatusCode.NotFound)
        call.respondHtml(HttpStatusCode.OK, AdminView.webhookEditPage(call.editPage(endpoint)))
    }

    post("/settings/webhooks/{endpointId}/edit") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@post call.respond(HttpStatusCode.NotFound)
        val params = call.receiveParameters()
        val url = params["url"]?.trim().orEmpty()
        val description = params["description"]?.trim().orEmpty()
        val events = subscribableEvents(params)
        val result =
            webhookEndpointService.update(workspace.id, endpoint.id!!, url, events, description, call.adminActor())
        when (result) {
            is WebhookEndpointResult.Success ->
                call.respondRedirect("/admin/workspaces/${workspace.slug}/settings/webhooks/${endpoint.id}")
            WebhookEndpointResult.NotFound -> call.respond(HttpStatusCode.NotFound)
            is WebhookEndpointResult.Invalid ->
                call.respondHtml(
                    HttpStatusCode.UnprocessableEntity,
                    AdminView.webhookEditPage(
                        call.editPage(endpoint).copy(
                            url = url,
                            description = description,
                            events = events,
                            error = result.error,
                        ),
                    ),
                )
        }
    }

    post("/settings/webhooks/{endpointId}/toggle") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpointId =
            call.parameters["endpointId"]?.toIntOrNull()
                ?: return@post call.respond(HttpStatusCode.NotFound)
        val enabled = call.receiveParameters()["enabled"] == "true"
        when (webhookEndpointService.setEnabled(workspace.id, endpointId, enabled, call.adminActor())) {
            WebhookEndpointResult.NotFound -> call.respond(HttpStatusCode.NotFound)
            else -> call.respondRedirect("/admin/workspaces/${workspace.slug}/settings/webhooks/$endpointId")
        }
    }

    post("/settings/webhooks/{endpointId}/delete") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpointId =
            call.parameters["endpointId"]?.toIntOrNull()
                ?: return@post call.respond(HttpStatusCode.NotFound)
        when (webhookEndpointService.delete(workspace.id, endpointId, call.adminActor())) {
            WebhookEndpointResult.NotFound -> call.respond(HttpStatusCode.NotFound)
            else -> call.respondRedirect("/admin/workspaces/${workspace.slug}/settings/webhooks")
        }
    }

    // Answers with the page itself, not a redirect: the new secret is in this response and nowhere else.
    post("/settings/webhooks/{endpointId}/regenerate-secret") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpointId =
            call.parameters["endpointId"]?.toIntOrNull()
                ?: return@post call.respond(HttpStatusCode.NotFound)
        when (val result = webhookEndpointService.regenerateSecret(workspace.id, endpointId, call.adminActor())) {
            WebhookSecretResult.NotFound -> call.respond(HttpStatusCode.NotFound)
            is WebhookSecretResult.Success -> {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondHtml(
                    HttpStatusCode.OK,
                    AdminView.webhookDetailPage(
                        call.detailPage(webhookService, result.endpoint).copy(newSecret = result.plaintextSecret),
                    ),
                )
            }
        }
    }
}

/** The posted `events`, keeping only those an endpoint can subscribe to. */
private fun subscribableEvents(params: Parameters): Set<WebhookEventType> =
    params
        .getAll("events")
        ?.mapNotNull { name -> WebhookEventType.fromValue(name)?.takeIf { it.subscribable } }
        ?.toSet()
        .orEmpty()

private fun ApplicationCall.editPage(endpoint: WebhookEndpoint): WebhookEditPage =
    WebhookEditPage(
        workspace = attributes[WorkspaceAttr],
        endpoint = endpoint,
        allWorkspaces = attributes[WsPairsAttr],
        loggedInAs = sessions.get<AdminSession>()!!.username,
    )

/** The endpoint page for this request's filter and opened row. */
private fun ApplicationCall.detailPage(
    webhookService: WebhookService,
    endpoint: WebhookEndpoint,
): WebhookDetailPage {
    val workspace = attributes[WorkspaceAttr]
    val endpointId = endpoint.id!!
    val failedOnly = request.queryParameters["f"] == "failed"
    val deliveries = webhookService.deliveriesFor(workspace.id, endpointId, failedOnly)
    val recent = webhookService.recentFor(workspace.id, endpointId)
    val total = webhookService.countFor(workspace.id, endpointId, failedOnly)
    return WebhookDetailPage(
        workspace = workspace,
        endpoint = endpoint,
        deliveries = deliveries,
        total = total,
        allTotal = if (failedOnly) webhookService.countFor(workspace.id, endpointId, false) else total,
        failedOnly = failedOnly,
        recent = recent,
        lastSuccessAt =
            lastSuccessAt(recent) {
                if (failedOnly) webhookService.deliveriesFor(workspace.id, endpointId, false) else deliveries
            },
        openId = request.queryParameters["open"]?.toIntOrNull(),
        testSent = request.queryParameters["sent"] == "test",
        now = Instant.now(),
        allWorkspaces = attributes[WsPairsAttr],
        loggedInAs = sessions.get<AdminSession>()!!.username,
    )
}

/** The `{endpointId}` endpoint, when it belongs to the workspace. */
private fun ApplicationCall.endpointIn(service: WebhookEndpointService): WebhookEndpoint? =
    parameters["endpointId"]?.toIntOrNull()?.let { service.find(attributes[WorkspaceAttr].id, it) }

/**
 * The newest success: from the health window, or, when all of that window failed, from the newest page of
 * deliveries ([newest], read only then). Null only when neither holds one.
 */
private fun lastSuccessAt(
    recent: List<WebhookDelivery>,
    newest: () -> List<WebhookDelivery>,
): Instant? {
    WebhookHealth.summarize(recent).lastSuccessAt?.let { return it }
    if (recent.size < WebhookHealth.RECENT) return null
    return newest()
        .firstOrNull { it.status == WebhookDeliveryStatus.DELIVERED && it.eventType.subscribable }
        ?.let { it.lastAttemptAt ?: it.createdAt }
}
