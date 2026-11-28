package com.kauth.domain.service

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Session
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTransactionRunner
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkspaceDeletionServiceTest {
    private val tenants = FakeTenantRepository()
    private val sessions = FakeSessionRepository()
    private val audit = FakeAuditLogPort()
    private val now = Instant.parse("2026-11-28T10:00:00Z")
    private val deletedHooks = mutableListOf<String>()

    private val master = Tenant(TenantId(1), Tenant.MASTER_SLUG, "Master", issuerUrl = null)
    private val acme = Tenant(TenantId(2), "acme", "Acme", issuerUrl = null)
    private val other = Tenant(TenantId(3), "other", "Other", issuerUrl = null)

    private val service =
        WorkspaceDeletionService(
            tenantRepository = tenants,
            sessionRepository = sessions,
            auditLog = audit,
            transactionRunner = FakeTransactionRunner.passThrough(),
            clock = Clock.fixed(now, ZoneOffset.UTC),
            onDeleted = { deletedHooks += it.slug },
        )

    private val console = WorkspaceDeletionService.Actor(via = "console", userId = UserId(7), ipAddress = "203.0.113.4")

    @BeforeTest
    fun setup() {
        tenants.clear()
        sessions.clear()
        audit.clear()
        deletedHooks.clear()
        tenants.add(master)
        tenants.add(acme)
        tenants.add(other)
    }

    private fun session(
        tenant: Tenant,
        token: String,
    ) = sessions.save(
        Session(
            tenantId = tenant.id,
            userId = UserId(10),
            clientId = null,
            accessTokenHash = "at-$token",
            refreshTokenHash = "rt-$token",
            expiresAt = Instant.now().plusSeconds(3600),
            refreshExpiresAt = Instant.now().plusSeconds(86400),
        ),
    )

    @Test
    fun `a deleted workspace no longer resolves but keeps its slug reserved`() {
        val result = service.delete("acme", "acme", console)

        assertIs<AdminResult.Success<WorkspaceDeletionService.Deleted>>(result)
        assertNull(tenants.findBySlug("acme"))
        assertNull(tenants.findById(acme.id))
        assertEquals(listOf("master", "other"), tenants.findAll().map { it.slug })
        assertTrue(tenants.existsBySlug("acme"), "the slug must stay taken so no one reuses the issuer")
        assertEquals(now, tenants.deletedAt(acme.id))
    }

    @Test
    fun `its sessions and refresh tokens are revoked and no other workspace's`() {
        session(acme, "a1")
        session(acme, "a2")
        session(other, "o1")

        val result = service.delete("acme", "acme", console) as AdminResult.Success

        assertEquals(2, result.value.sessionsRevoked)
        assertNull(sessions.findActiveByRefreshTokenHash("rt-a1"))
        assertNull(sessions.findActiveByRefreshTokenHash("rt-a2"))
        assertNotNull(sessions.findActiveByRefreshTokenHash("rt-o1"))
    }

    @Test
    fun `the event goes to the master workspace's log with who did it`() {
        service.delete("acme", "acme", console)

        val event = audit.events.single { it.eventType == AuditEventType.ADMIN_TENANT_DELETED }
        assertEquals(master.id, event.tenantId, "the deleted workspace's own chain is left untouched")
        assertEquals(UserId(7), event.userId)
        assertEquals("203.0.113.4", event.ipAddress)
        assertEquals("acme", event.details["slug"])
        assertEquals("2", event.details["tenantId"])
        assertEquals("console", event.details["via"])
        assertEquals(now, event.createdAt)
        assertEquals(listOf("acme"), deletedHooks)
    }

    @Test
    fun `master cannot be deleted`() {
        val result = service.delete("master", "master", console)

        assertIs<AdminError.Validation>((result as AdminResult.Failure).error)
        assertNotNull(tenants.findBySlug("master"))
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `a confirmation that does not repeat the slug deletes nothing`() {
        for (confirm in listOf(null, "", "ACME", "acme ", "other")) {
            val result = service.delete("acme", confirm, console)
            assertIs<AdminError.Validation>((result as AdminResult.Failure).error, "confirm=$confirm")
        }
        assertNotNull(tenants.findBySlug("acme"))
        assertTrue(audit.events.isEmpty())
        assertTrue(deletedHooks.isEmpty())
    }

    @Test
    fun `an unknown or already deleted workspace answers not found`() {
        assertIs<AdminError.NotFound>((service.delete("nope", "nope", console) as AdminResult.Failure).error)

        service.delete("acme", "acme", console)
        val again = service.delete("acme", "acme", console)

        assertIs<AdminError.NotFound>((again as AdminResult.Failure).error)
        assertEquals(1, audit.countOf(AuditEventType.ADMIN_TENANT_DELETED))
    }

    @Test
    fun `a workspace cannot be created again on a deleted slug`() {
        service.delete("acme", "acme", console)

        val created = WorkspaceSettingsService(tenants, audit).createWorkspace("acme", "Acme again", issuerUrl = null)

        assertIs<AdminError.Conflict>((created as AdminResult.Failure).error)
    }
}
