package com.kauth.adapter.web.admin

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.SessionId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogRepository
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.service.AdminResult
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
        call.respondSessionsPage(sessionRepository)
    }

    post("/sessions/{sessionId}/revoke") {
        val workspace = call.attributes[WorkspaceAttr]
        val sessionId =
            call.parameters.typedId("sessionId", ::SessionId)
                ?: return@post call.respond(HttpStatusCode.BadRequest)
        when (val result = adminUserService.sessions.revokeSession(workspace.id, sessionId, call.adminActor())) {
            is AdminResult.Success -> call.respondRedirect("/admin/workspaces/${workspace.slug}/sessions?saved=revoked")
            is AdminResult.Failure -> call.respond(HttpStatusCode.NotFound, result.error.message)
        }
    }

    post("/sessions/revoke-all") {
        val workspace = call.attributes[WorkspaceAttr]
        // The console session is a row in the master workspace, so only a master revoke-all could reach it.
        val keep =
            call.sessions
                .get<AdminSession>()
                ?.adminSessionId
                ?.let(::SessionId)
        adminUserService.sessions.revokeAllSessions(workspace.id, call.adminActor(), keepSessionId = keep)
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

/** The Sessions page: one page of the active sessions matching `?q=`, and the session limit card. */
internal suspend fun ApplicationCall.respondSessionsPage(
    sessionRepository: SessionRepository,
    status: HttpStatusCode = HttpStatusCode.OK,
    limitValue: String? = null,
    limitError: String? = null,
) {
    val session = sessions.get<AdminSession>()!!
    val workspace = attributes[WorkspaceAttr]
    val query =
        request.queryParameters["q"]
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    val totalActive = sessionRepository.countActiveByTenant(workspace.id)
    val matching = if (query == null) totalActive else sessionRepository.countActive(workspace.id, query)
    // Revoke all keeps the admin's own console session, which only the master workspace holds.
    val keptConsoleSession =
        session.adminSessionId
            ?.let { sessionRepository.findById(SessionId(it)) }
            ?.takeIf { it.isActive && it.tenantId == workspace.id }
    val totalPages = ((matching + SESSIONS_PAGE_SIZE - 1) / SESSIONS_PAGE_SIZE).coerceAtLeast(1)
    val page =
        (
            request.queryParameters["page"]
                ?.toIntOrNull()
                ?.coerceAtLeast(1) ?: 1
        ).coerceAtMost(totalPages)
    val rows =
        sessionRepository.searchActive(
            workspace.id,
            query,
            limit = SESSIONS_PAGE_SIZE,
            offset = (page - 1) * SESSIONS_PAGE_SIZE,
        )
    respondHtml(
        status,
        AdminView.activeSessionsPage(
            SessionsPage(
                workspace = workspace,
                rows = rows,
                query = query,
                totalActive = totalActive,
                revokeAllCount = if (keptConsoleSession != null) totalActive - 1 else totalActive,
                page = page,
                totalPages = totalPages,
                savedParam = request.queryParameters["saved"],
                limitValue = limitValue ?: workspace.maxConcurrentSessions?.toString().orEmpty(),
                limitError = limitError,
            ),
            attributes[WsPairsAttr],
            session.username,
        ),
    )
}
