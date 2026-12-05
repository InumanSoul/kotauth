package com.kauth.domain.service

import com.kauth.domain.model.AdminActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.SessionId
import com.kauth.domain.model.TenantId
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.SessionRepository

/** An administrator revoking sessions in a workspace, each change recorded with who made it. */
class AdminSessionService(
    private val sessionRepository: SessionRepository,
    private val auditLog: AuditLogPort,
) {
    /**
     * Revokes one session in [tenantId]. A session that is missing or belongs to another workspace
     * is not found; one already revoked is left as it is.
     */
    fun revokeSession(
        tenantId: TenantId,
        sessionId: SessionId,
        actor: AdminActor,
    ): AdminResult<Unit> {
        val session =
            sessionRepository.findById(sessionId)?.takeIf { it.tenantId == tenantId }
                ?: return AdminResult.Failure(AdminError.NotFound("Session not found."))
        if (session.isRevoked) return AdminResult.Success(Unit)
        sessionRepository.revoke(sessionId)
        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = session.userId,
                clientId = session.clientId,
                eventType = AuditEventType.ADMIN_SESSION_REVOKED,
                ipAddress = actor.ipAddress,
                userAgent = actor.userAgent,
                details = actor.auditDetails + ("sessionId" to sessionId.value.toString()),
            ),
        )
        return AdminResult.Success(Unit)
    }

    /**
     * Revokes every session in [tenantId] except [keepSessionId], the acting admin's console
     * session, which only the master workspace holds. Returns how many were revoked.
     */
    fun revokeAllSessions(
        tenantId: TenantId,
        actor: AdminActor,
        keepSessionId: SessionId?,
    ): AdminResult<Int> {
        val count = sessionRepository.revokeAllForTenant(tenantId, exceptSessionId = keepSessionId)
        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_SESSIONS_REVOKED_ALL,
                ipAddress = actor.ipAddress,
                userAgent = actor.userAgent,
                details = actor.auditDetails + ("sessionsRevoked" to count.toString()),
            ),
        )
        return AdminResult.Success(count)
    }
}
