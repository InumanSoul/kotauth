package com.kauth.adapter.web.admin

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.SessionId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogRepository
import com.kauth.domain.port.SessionRepository
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.html.respondHtml
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import java.time.Instant

fun Route.adminSessionAuditRoutes(
    sessionRepository: SessionRepository,
    auditLogRepository: AuditLogRepository,
    adminUserService: com.kauth.domain.service.AdminUserService,
    applicationRepository: ApplicationRepository,
) {
    // -------------------------------------------------------------------
    // Active sessions
    // -------------------------------------------------------------------

    get("/sessions") {
        call.respondSessionsPage(sessionRepository, adminUserService, applicationRepository)
    }

    post("/sessions/{sessionId}/revoke") {
        val workspace = call.attributes[WorkspaceAttr]
        val slug = workspace.slug
        val sessionId =
            call.parameters.typedId("sessionId", ::SessionId)
                ?: return@post call.respond(HttpStatusCode.BadRequest)
        sessionRepository.revoke(sessionId, Instant.now())
        call.respondRedirect("/admin/workspaces/$slug/sessions?saved=revoked")
    }

    post("/sessions/revoke-all") {
        val workspace = call.attributes[WorkspaceAttr]
        adminUserService.revokeAllSessions(workspace.id)
        call.respondRedirect("/admin/workspaces/${workspace.slug}/sessions?saved=revoked_all")
    }

    // -------------------------------------------------------------------
    // Audit log
    // -------------------------------------------------------------------

    get("/logs") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val page =
            call.request.queryParameters["page"]
                ?.toIntOrNull()
                ?.coerceAtLeast(1) ?: 1
        val eventTypeStr = call.request.queryParameters["event"]
        val eventType = eventTypeStr?.let { runCatching { AuditEventType.valueOf(it) }.getOrNull() }
        val pageSize = 20
        val offset = (page - 1) * pageSize
        val events =
            auditLogRepository.findByTenant(
                workspace.id,
                eventType,
                limit = pageSize,
                offset = offset,
            )
        val total = auditLogRepository.countByTenant(workspace.id, eventType)
        val auditUserIds = events.mapNotNull { it.userId }.distinct()
        val auditUserMap = resolveUsernames(auditUserIds, workspace.id, adminUserService)
        val auditClientIds = events.mapNotNull { it.clientId }.distinct()
        val auditClientMap = resolveClientNames(auditClientIds, applicationRepository)
        val auditClientLinks = resolveClientLinks(auditClientIds, applicationRepository)
        val wsPairs = call.attributes[WsPairsAttr]
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.auditLogPage(
                workspace,
                events,
                wsPairs,
                session.username,
                page = page,
                totalPages = ((total + pageSize - 1) / pageSize).toInt(),
                eventTypeFilter = eventTypeStr,
                userMap = auditUserMap,
                clientMap = auditClientMap,
                clientLinks = auditClientLinks,
            ),
        )
    }
}

/** The Sessions page: the most recent active sessions and the session limit card. */
internal suspend fun ApplicationCall.respondSessionsPage(
    sessionRepository: SessionRepository,
    adminUserService: com.kauth.domain.service.AdminUserService,
    applicationRepository: ApplicationRepository,
    status: HttpStatusCode = HttpStatusCode.OK,
    limitValue: String? = null,
    limitError: String? = null,
) {
    val session = sessions.get<AdminSession>()!!
    val workspace = attributes[WorkspaceAttr]
    val sessionsLimit = 100
    val totalCount = sessionRepository.countActiveByTenant(workspace.id)
    val active = sessionRepository.findActiveByTenant(workspace.id, limit = sessionsLimit)
    val userMap = resolveUsernames(active.mapNotNull { it.userId }.distinct(), workspace.id, adminUserService)
    val clientMap = resolveClientNames(active.mapNotNull { it.clientId }.distinct(), applicationRepository)
    respondHtml(
        status,
        AdminView.activeSessionsPage(
            workspace,
            active,
            attributes[WsPairsAttr],
            session.username,
            userMap,
            clientMap,
            savedParam = request.queryParameters["saved"],
            totalCount = totalCount,
            limitValue = limitValue ?: workspace.maxConcurrentSessions?.toString().orEmpty(),
            limitError = limitError,
        ),
    )
}
