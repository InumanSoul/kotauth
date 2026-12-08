package com.kauth.adapter.web.admin

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.service.WebhookActionResult
import com.kauth.domain.service.WebhookEndpointResult
import com.kauth.domain.service.WebhookEndpointService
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
    flash: FlashCookies,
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
                val endpointId = result.endpoint.id!!
                val purpose = webhookSecretFlash(workspace.slug, endpointId)
                flash.put(call, purpose, session.username, result.plaintextSecret)
                call.respondRedirect("/admin/workspaces/${workspace.slug}/settings/webhooks/$endpointId?created=1")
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

    webhookEndpointRoutes(webhookService, webhookEndpointService, flash)
    webhookRetryRoute(webhookService, webhookEndpointService)
    webhookEndpointChangeRoutes(webhookEndpointService, flash)
}

/** The endpoint page and its actions: a test event and a manual retry. Every id is looked up in the workspace. */
private fun Route.webhookEndpointRoutes(
    webhookService: WebhookService,
    webhookEndpointService: WebhookEndpointService,
    flash: FlashCookies,
) {
    get("/settings/webhooks/{endpointId}") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@get call.respond(HttpStatusCode.NotFound)
        val admin = call.sessions.get<AdminSession>()!!.username
        val newSecret = flash.take(call, webhookSecretFlash(workspace.slug, endpoint.id!!), admin)
        if (newSecret != null) call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.webhookDetailPage(
                call
                    .detailPage(webhookService, endpoint)
                    .copy(newSecret = newSecret, justCreated = newSecret != null && call.parameters["created"] == "1"),
            ),
        )
    }

    post("/settings/webhooks/{endpointId}/test") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@post call.respond(HttpStatusCode.NotFound)
        val page = "/admin/workspaces/${workspace.slug}/settings/webhooks/${endpoint.id}"
        val failedView = call.postedFailedView()
        when (val result = webhookService.sendTest(workspace.id, endpoint.id!!)) {
            is WebhookActionResult.Done -> {
                webhookEndpointService.recordAction(
                    workspace.id,
                    endpoint,
                    AuditEventType.ADMIN_WEBHOOK_TEST_SENT,
                    call.adminActor(),
                )
                call.respondRedirect(redirectTo(page, failedView, "sent=test"))
            }
            is WebhookActionResult.InFlight -> {
                val id = result.delivery.id
                call.respondRedirect(redirectTo(page, failedView, "open=$id") + "#delivery-$id")
            }
            WebhookActionResult.NotFound -> call.respond(HttpStatusCode.NotFound)
            WebhookActionResult.NotRetryable -> call.respondRedirect(redirectTo(page, failedView))
        }
    }
}

/** Manual retry of one delivery. Every id is looked up in the workspace. */
private fun Route.webhookRetryRoute(
    webhookService: WebhookService,
    webhookEndpointService: WebhookEndpointService,
) {
    post("/settings/webhooks/{endpointId}/deliveries/{deliveryId}/retry") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpoint = call.endpointIn(webhookEndpointService) ?: return@post call.respond(HttpStatusCode.NotFound)
        val deliveryId =
            call.parameters["deliveryId"]?.toIntOrNull()
                ?: return@post call.respond(HttpStatusCode.NotFound)
        val failedView = call.postedFailedView()
        val opened =
            redirectTo(
                "/admin/workspaces/${workspace.slug}/settings/webhooks/${endpoint.id}",
                failedView,
                "open=$deliveryId",
            ) + "#delivery-$deliveryId"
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
    webhookEndpointService: WebhookEndpointService,
    flash: FlashCookies,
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

    post("/settings/webhooks/{endpointId}/regenerate-secret") {
        val workspace = call.attributes[WorkspaceAttr]
        val endpointId =
            call.parameters["endpointId"]?.toIntOrNull()
                ?: return@post call.respond(HttpStatusCode.NotFound)
        when (val result = webhookEndpointService.regenerateSecret(workspace.id, endpointId, call.adminActor())) {
            WebhookSecretResult.NotFound -> call.respond(HttpStatusCode.NotFound)
            is WebhookSecretResult.Success -> {
                val admin = call.sessions.get<AdminSession>()!!.username
                flash.put(call, webhookSecretFlash(workspace.slug, endpointId), admin, result.plaintextSecret)
                call.respondRedirect("/admin/workspaces/${workspace.slug}/settings/webhooks/$endpointId")
            }
        }
    }
}

private const val FAILED_FILTER = "failed"

/** Whether the posted form came from the Failed view, so its redirect can return there. */
private suspend fun ApplicationCall.postedFailedView(): Boolean = receiveParameters()["f"] == FAILED_FILTER

/** [page] with [params], led by the Failed filter when [failedView]. */
private fun redirectTo(
    page: String,
    failedView: Boolean,
    vararg params: String,
): String {
    val query = (listOfNotNull("f=$FAILED_FILTER".takeIf { failedView }) + params).joinToString("&")
    return if (query.isEmpty()) page else "$page?$query"
}

private fun webhookSecretFlash(
    slug: String,
    endpointId: Int,
) = "webhook-secret:$slug/$endpointId"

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
    val failedOnly = request.queryParameters["f"] == FAILED_FILTER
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
        lastSuccessAt = webhookService.lastSuccessFor(workspace.id, endpointId),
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
