package com.kauth.adapter.web.admin

import com.kauth.domain.model.SessionId
import com.kauth.domain.port.AuditLogFilter
import com.kauth.domain.port.AuditLogSearch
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
import java.time.Instant

fun Route.adminSessionAuditRoutes(
    sessionRepository: SessionRepository,
    auditLogSearch: AuditLogSearch?,
    adminUserService: com.kauth.domain.service.AdminUserService,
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

    if (auditLogSearch != null) {
        get("/logs") { call.respondLogsPage(auditLogSearch) }
    }
}

/** The Logs page: one page of the events in `?range=` matching `?c=` and `?q=`, repeated ones grouped. */
internal suspend fun ApplicationCall.respondLogsPage(
    search: AuditLogSearch,
    now: Instant = Instant.now(),
) {
    val session = sessions.get<AdminSession>()!!
    val workspace = attributes[WorkspaceAttr]
    val tab = LogsTab.fromParam(request.queryParameters["c"])
    val range = LogsRange.fromParam(request.queryParameters["range"])
    val query =
        request.queryParameters["q"]
            ?.trim()
            ?.take(LOGS_QUERY_MAX)
            ?.takeIf { it.isNotEmpty() }
    val filter = AuditLogFilter(category = tab.category, search = query, since = now.minus(range.window))
    val total = search.count(workspace.id, filter)
    val totalPages = ((total + LOGS_PAGE_SIZE - 1) / LOGS_PAGE_SIZE).toInt().coerceAtLeast(1)
    val page =
        (
            request.queryParameters["page"]
                ?.toIntOrNull()
                ?.coerceAtLeast(1) ?: 1
        ).coerceAtMost(totalPages)
    val entries = search.search(workspace.id, filter, limit = LOGS_PAGE_SIZE, offset = (page - 1) * LOGS_PAGE_SIZE)
    respondHtml(
        HttpStatusCode.OK,
        AdminView.auditLogPage(
            LogsPage(workspace, groupConsecutive(entries), tab, query, range, page, totalPages),
            attributes[WsPairsAttr],
            session.username,
        ),
    )
}

private const val LOGS_QUERY_MAX = 200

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
