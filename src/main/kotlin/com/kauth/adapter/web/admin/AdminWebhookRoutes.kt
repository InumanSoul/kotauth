package com.kauth.adapter.web.admin

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.service.WebhookActionResult
import com.kauth.domain.service.WebhookEndpointService
import com.kauth.domain.service.WebhookHealth
import com.kauth.domain.service.WebhookResult
import com.kauth.domain.service.WebhookService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.html.respondHtml
import io.ktor.server.request.receiveParameters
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
        val deliveries = webhookService.recentDeliveries(workspace.id)
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.webhooksListPage(workspace, endpoints, deliveries, wsPairs, session.username),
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
        val events =
            params
                .getAll("events")
                ?.mapNotNull { name -> WebhookEventType.fromValue(name)?.takeIf { it.subscribable } }
                ?.toSet() ?: emptySet()

        when (val result = svc.create(workspace.id, url, events, description, call.adminActor())) {
            is WebhookResult.Success -> {
                val endpoints = svc.list(workspace.id)
                val deliveries = webhookService.recentDeliveries(workspace.id)
                call.respondHtml(
                    HttpStatusCode.OK,
                    AdminView.webhooksListPage(
                        workspace,
                        endpoints,
                        deliveries,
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

    post("/settings/webhooks/{endpointId}/toggle") {
        val workspace = call.attributes[WorkspaceAttr]
        val slug = workspace.slug
        val endpointId =
            call.parameters["endpointId"]?.toIntOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest)
        val params = call.receiveParameters()
        val enabled = params["enabled"] == "true"
        webhookEndpointService.setEnabled(workspace.id, endpointId, enabled, call.adminActor())
        call.respondRedirect("/admin/workspaces/$slug/settings/webhooks")
    }

    post("/settings/webhooks/{endpointId}/delete") {
        val workspace = call.attributes[WorkspaceAttr]
        val slug = workspace.slug
        val endpointId =
            call.parameters["endpointId"]?.toIntOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest)
        webhookEndpointService.delete(workspace.id, endpointId, call.adminActor())
        call.respondRedirect("/admin/workspaces/$slug/settings/webhooks")
    }

    webhookEndpointRoutes(webhookService, webhookEndpointService)
}

/** The endpoint page and its actions: a test event and a manual retry. Every id is looked up in the workspace. */
private fun Route.webhookEndpointRoutes(
    webhookService: WebhookService,
    webhookEndpointService: WebhookEndpointService,
) {
    get("/settings/webhooks/{endpointId}") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@get call.respond(HttpStatusCode.NotFound)
        val endpointId = endpoint.id!!
        val failedOnly = call.request.queryParameters["f"] == "failed"
        val deliveries = webhookService.deliveriesFor(workspace.id, endpointId, failedOnly)
        val recent = webhookService.recentFor(workspace.id, endpointId)
        val page =
            WebhookDetailPage(
                workspace = workspace,
                endpoint = endpoint,
                deliveries = deliveries,
                total = webhookService.countFor(workspace.id, endpointId, failedOnly),
                failedOnly = failedOnly,
                recent = recent,
                lastSuccessAt =
                    lastSuccessAt(recent) {
                        if (failedOnly) webhookService.deliveriesFor(workspace.id, endpointId, false) else deliveries
                    },
                openId = call.request.queryParameters["open"]?.toIntOrNull(),
                testSent = call.request.queryParameters["sent"] == "test",
                now = Instant.now(),
                allWorkspaces = call.attributes[WsPairsAttr],
                loggedInAs = session.username,
            )
        call.respondHtml(HttpStatusCode.OK, AdminView.webhookDetailPage(page))
    }

    post("/settings/webhooks/{endpointId}/test") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@post call.respond(HttpStatusCode.NotFound)
        val page = "/admin/workspaces/${workspace.slug}/settings/webhooks/${endpoint.id}"
        when (webhookService.sendTest(workspace.id, endpoint.id!!)) {
            is WebhookActionResult.Done -> {
                webhookEndpointService.recordAction(
                    workspace.id,
                    endpoint,
                    AuditEventType.ADMIN_WEBHOOK_TEST_SENT,
                    call.adminActor(),
                )
                call.respondRedirect("$page?sent=test")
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
            WebhookActionResult.NotRetryable -> call.respondRedirect(opened)
        }
    }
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
