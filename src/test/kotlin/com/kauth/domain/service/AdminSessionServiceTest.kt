package com.kauth.domain.service

import com.kauth.domain.model.AdminActor
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Session
import com.kauth.domain.model.SessionId
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeSessionRepository
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Revoking sessions from the console: scoped to the workspace, and recorded with who did it. */
class AdminSessionServiceTest {
    private val sessions = FakeSessionRepository()
    private val auditLog = FakeAuditLogPort()

    private val svc = AdminSessionService(sessions, auditLog)

    private val master = TenantId(1)
    private val acme = TenantId(2)
    private val other = TenantId(3)
    private val actor = AdminActor(UserId(1), "admin", ipAddress = "192.0.2.10", userAgent = "test-agent")

    private fun session(
        tenantId: TenantId,
        userId: Int? = 7,
        clientId: Int? = 3,
    ): Session =
        sessions.save(
            Session(
                tenantId = tenantId,
                userId = userId?.let(::UserId),
                clientId = clientId?.let(::ApplicationId),
                accessTokenHash = "at-${Instant.now().toEpochMilli()}-${sessions.all().size}",
                refreshTokenHash = null,
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )

    @Test
    fun `a session from another workspace is not found, stays active and leaves no event`() {
        val theirs = session(other)

        val result = svc.revokeSession(acme, theirs.id!!, actor)

        assertIs<AdminResult.Failure>(result)
        assertIs<AdminError.NotFound>(result.error)
        assertTrue(sessions.findById(theirs.id)!!.isActive)
        assertTrue(auditLog.events.isEmpty())
    }

    @Test
    fun `a missing session is not found`() {
        val result = svc.revokeSession(acme, SessionId(999), actor)

        assertIs<AdminError.NotFound>((result as AdminResult.Failure).error)
        assertTrue(auditLog.events.isEmpty())
    }

    @Test
    fun `a revoke records one event with the session's user and client and the acting admin`() {
        val mine = session(acme, userId = 7, clientId = 3)

        val result = svc.revokeSession(acme, mine.id!!, actor)

        assertIs<AdminResult.Success<Unit>>(result)
        assertNotNull(sessions.findById(mine.id)!!.revokedAt)
        val event = auditLog.events.single()
        assertEquals(AuditEventType.ADMIN_SESSION_REVOKED, event.eventType)
        assertEquals(acme, event.tenantId)
        assertEquals(UserId(7), event.userId)
        assertEquals(ApplicationId(3), event.clientId)
        assertEquals("192.0.2.10", event.ipAddress)
        assertEquals("test-agent", event.userAgent)
        assertEquals("1", event.details["adminUserId"])
        assertEquals("admin", event.details["adminUsername"])
        assertEquals(mine.id.value.toString(), event.details["sessionId"])
    }

    @Test
    fun `revoking an already revoked session changes nothing and records nothing`() {
        val mine = session(acme)
        sessions.revoke(mine.id!!)

        val result = svc.revokeSession(acme, mine.id, actor)

        assertIs<AdminResult.Success<Unit>>(result)
        assertTrue(auditLog.events.isEmpty())
    }

    @Test
    fun `revoke all keeps the acting admin's console session and records the actor and count`() {
        val console = session(master, userId = 1, clientId = null)
        val colleague = session(master, userId = 2, clientId = null)
        val elsewhere = session(acme)

        val result = svc.revokeAllSessions(master, actor, keepSessionId = console.id)

        assertEquals(1, (result as AdminResult.Success).value)
        assertNull(sessions.findById(console.id!!)!!.revokedAt, "the admin stays signed in to the console")
        assertNotNull(sessions.findById(colleague.id!!)!!.revokedAt)
        assertTrue(sessions.findById(elsewhere.id!!)!!.isActive, "other workspaces are untouched")
        val event = auditLog.events.single()
        assertEquals(AuditEventType.ADMIN_SESSIONS_REVOKED_ALL, event.eventType)
        assertEquals(master, event.tenantId)
        assertEquals("1", event.details["sessionsRevoked"])
        assertEquals("admin", event.details["adminUsername"])
        assertEquals("1", event.details["adminUserId"])
    }

    @Test
    fun `revoke all in another workspace revokes every session there`() {
        val console = session(master, userId = 1, clientId = null)
        val a = session(acme)
        val b = session(acme)

        val result = svc.revokeAllSessions(acme, actor, keepSessionId = console.id)

        assertEquals(2, (result as AdminResult.Success).value)
        assertNotNull(sessions.findById(a.id!!)!!.revokedAt)
        assertNotNull(sessions.findById(b.id!!)!!.revokedAt)
        assertTrue(sessions.findById(console.id!!)!!.isActive)
    }
}
