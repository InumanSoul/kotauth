package com.kauth.adapter.persistence

import com.kauth.domain.model.AdminActor
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.Session
import com.kauth.domain.model.SessionId
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.AdminSessionService
import com.kauth.fakes.FakeAuditLogPort
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Sessions page's search and revoke-all, run against the fake and against Postgres, so the
 * in-memory match and the joined SQL agree on what each query finds.
 */
abstract class SessionSearchContract {
    protected abstract val sessions: SessionRepository
    protected abstract val users: UserRepository
    protected abstract val apps: ApplicationRepository

    /** A new, empty workspace in this implementation's world. */
    protected abstract fun newTenant(slug: String): TenantId

    private fun unique() = UUID.randomUUID().toString().take(8)

    private fun user(
        tenantId: TenantId,
        username: String,
        email: String = "$username@example.com",
    ): UserId =
        users
            .save(
                User(tenantId = tenantId, username = username, email = email, fullName = username, passwordHash = "x"),
            ).id!!

    private fun app(
        tenantId: TenantId,
        name: String,
    ): ApplicationId =
        apps
            .create(
                tenantId = tenantId,
                clientId = "client-${unique()}",
                name = name,
                description = null,
                accessType = "public",
                redirectUris = listOf("https://app.example.com/cb"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
                clientSecretHash = null,
                audience = null,
            ).id

    private fun session(
        tenantId: TenantId,
        userId: UserId?,
        clientId: ApplicationId?,
        ip: String? = "198.51.100.7",
        createdAt: Instant = Instant.now(),
        expiresAt: Instant = Instant.now().plusSeconds(3600),
        impersonatorSessionId: SessionId? = null,
    ): Session =
        sessions.save(
            Session(
                tenantId = tenantId,
                userId = userId,
                clientId = clientId,
                accessTokenHash = "at-${UUID.randomUUID()}",
                refreshTokenHash = null,
                ipAddress = ip,
                createdAt = createdAt,
                expiresAt = expiresAt,
                impersonatorSessionId = impersonatorSessionId,
            ),
        )

    private fun ids(
        tenantId: TenantId,
        query: String?,
    ): Set<SessionId> =
        sessions
            .searchActive(tenantId, query, limit = 100, offset = 0)
            .mapNotNull { it.session.id }
            .toSet()

    @Test
    fun `a search matches the username, email, application name and IP address, ignoring case`() {
        val tenant = newTenant("search-${unique()}")
        val ada = user(tenant, "ada.lovelace", email = "countess@analytical.test")
        val grace = user(tenant, "grace", email = "grace@navy.test")
        val ledger = app(tenant, "Ledger Portal")
        val other = app(tenant, "Billing")
        val byName = session(tenant, ada, other, ip = "10.0.0.1")
        val byApp = session(tenant, grace, ledger, ip = "10.0.0.2")
        val byIp = session(tenant, grace, other, ip = "203.0.113.99")

        assertEquals(setOf(byName.id), ids(tenant, "LOVELACE"))
        assertEquals(setOf(byName.id), ids(tenant, "Analytical"))
        assertEquals(setOf(byApp.id), ids(tenant, "ledger"))
        assertEquals(setOf(byIp.id), ids(tenant, "113.99"))
        assertEquals(setOf(byName.id, byApp.id, byIp.id), ids(tenant, null))
        assertEquals(setOf(byName.id, byApp.id, byIp.id), ids(tenant, "  "), "a blank query is no filter")
        assertTrue(ids(tenant, "nobody").isEmpty())
    }

    @Test
    fun `a row carries the names the page shows`() {
        val tenant = newTenant("names-${unique()}")
        val ada = user(tenant, "ada", email = "ada@example.com")
        val portal = app(tenant, "Portal")
        session(tenant, ada, portal)
        session(tenant, null, null, ip = null)

        val rows = sessions.searchActive(tenant, null, limit = 10, offset = 0)

        val signedIn = rows.single { it.session.userId == ada }
        assertEquals("ada", signedIn.username)
        assertEquals("ada@example.com", signedIn.email)
        assertEquals("Portal", signedIn.applicationName)
        val machine = rows.single { it.session.userId == null }
        assertNull(machine.username)
        assertNull(machine.applicationName)
    }

    @Test
    fun `a search never returns another workspace's sessions`() {
        val tenant = newTenant("mine-${unique()}")
        val elsewhere = newTenant("theirs-${unique()}")
        val mine = session(tenant, user(tenant, "shared-name-${unique()}"), null)
        session(elsewhere, user(elsewhere, "shared-name-${unique()}"), app(elsewhere, "Shared app"))

        assertEquals(setOf(mine.id), ids(tenant, "shared"))
        assertEquals(1, sessions.countActive(tenant, "shared"))
        assertEquals(1, sessions.countActive(tenant, null))
    }

    @Test
    fun `revoked and expired sessions are not active`() {
        val tenant = newTenant("ended-${unique()}")
        val ada = user(tenant, "ada-${unique()}")
        val live = session(tenant, ada, null)
        val revoked = session(tenant, ada, null)
        sessions.revoke(revoked.id!!)
        session(
            tenant,
            ada,
            null,
            createdAt = Instant.now().minusSeconds(7200),
            expiresAt = Instant.now().minusSeconds(60),
        )

        assertEquals(setOf(live.id), ids(tenant, "ada"))
        assertEquals(1, sessions.countActive(tenant, "ada"))
    }

    @Test
    fun `the count matches the list across pages, newest first`() {
        val tenant = newTenant("pages-${unique()}")
        val ada = user(tenant, "ada-${unique()}")
        val base = Instant.now().minusSeconds(600)
        val created = (0 until 5).map { session(tenant, ada, null, createdAt = base.plusSeconds(it * 10L)) }
        session(tenant, user(tenant, "grace"), null)

        assertEquals(5, sessions.countActive(tenant, "ada"))
        assertEquals(6, sessions.countActive(tenant, null))
        val first = sessions.searchActive(tenant, "ada", limit = 2, offset = 0).map { it.session.id }
        val rest = sessions.searchActive(tenant, "ada", limit = 10, offset = 2).map { it.session.id }
        assertEquals(created.reversed().map { it.id }, first + rest)
    }

    @Test
    fun `percent and underscore are matched literally`() {
        val tenant = newTenant("literal-${unique()}")
        val plain = session(tenant, user(tenant, "plainname"), null)
        val underscored = session(tenant, user(tenant, "under_score"), null)

        assertEquals(setOf(underscored.id), ids(tenant, "_"))
        assertTrue(ids(tenant, "%").isEmpty())
        assertEquals(setOf(plain.id), ids(tenant, "plain"))
    }

    @Test
    fun `revoke all keeps the excepted session and counts the rest`() {
        val tenant = newTenant("revoke-${unique()}")
        val ada = user(tenant, "ada-${unique()}")
        val kept = session(tenant, ada, null)
        val gone = session(tenant, ada, null)

        val revoked = sessions.revokeAllForTenant(tenant, Instant.now(), exceptSessionId = kept.id)

        assertEquals(1, revoked)
        assertNull(assertNotNull(sessions.findById(kept.id!!)).revokedAt)
        assertNotNull(assertNotNull(sessions.findById(gone.id!!)).revokedAt)
    }

    @Test
    fun `revoke all leaves expired sessions alone and the audited count leaves them out`() {
        val tenant = newTenant("expired-${unique()}")
        val ada = user(tenant, "ada-${unique()}")
        val live = session(tenant, ada, null)
        val expired =
            session(
                tenant,
                ada,
                null,
                createdAt = Instant.now().minusSeconds(7200),
                expiresAt = Instant.now().minusSeconds(60),
            )
        val auditLog = FakeAuditLogPort()

        val result =
            AdminSessionService(sessions, auditLog)
                .revokeAllSessions(tenant, AdminActor(UserId(1), "admin"), keepSessionId = null)

        assertEquals(AdminResult.Success(1), result)
        assertEquals("1", auditLog.events.single().details["sessionsRevoked"])
        assertNotNull(assertNotNull(sessions.findById(live.id!!)).revokedAt)
        assertNull(assertNotNull(sessions.findById(expired.id!!)).revokedAt, "an expired session is not stamped")
    }

    @Test
    fun `revoke all on master also ends the impersonation sessions those admins started`() {
        val master = newTenant("master-${unique()}")
        val workspace = newTenant("ws-${unique()}")
        val admin = user(master, "admin-${unique()}")
        val target = user(workspace, "target-${unique()}")
        val adminSession = session(master, admin, null)
        val impersonation = session(workspace, target, null, impersonatorSessionId = adminSession.id)

        val revoked = sessions.revokeAllForTenant(master, Instant.now(), exceptSessionId = null)

        assertEquals(1, revoked, "the cascaded impersonation row is not counted")
        assertNotNull(assertNotNull(sessions.findById(adminSession.id!!)).revokedAt)
        assertNotNull(assertNotNull(sessions.findById(impersonation.id!!)).revokedAt)
    }

    @Test
    fun `active session users counts distinct users, excluding revoked and expired sessions`() {
        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val tenant = newTenant("signed-in-${unique()}")
        val (alice, bob, carol, dave, erin) = listOf("alice", "bob", "carol", "dave", "erin").map { user(tenant, it) }
        session(tenant, alice, null, expiresAt = now.plusSeconds(600))
        session(tenant, alice, null, expiresAt = now.plusSeconds(900))
        session(tenant, bob, null, expiresAt = now.plusSeconds(120))
        val revoked = session(tenant, carol, null, expiresAt = now.plusSeconds(600))
        sessions.revoke(revoked.id!!, now.minusSeconds(60))
        session(tenant, dave, null, expiresAt = now.minusSeconds(1))
        session(tenant, erin, null, expiresAt = now)
        session(tenant, null, app(tenant, "Machine"), expiresAt = now.plusSeconds(600))
        val other = newTenant("signed-in-other-${unique()}")
        session(other, user(other, "alice"), null, expiresAt = now.plusSeconds(600))
        session(other, user(other, "frank"), null, expiresAt = now.plusSeconds(600))

        assertEquals(2, sessions.activeSessionUsers(tenant, now))
        assertEquals(1, sessions.activeSessionUsers(tenant, now.plusSeconds(700)), "only alice's later session is left")
        assertEquals(2, sessions.activeSessionUsers(other, now))
        assertEquals(0, sessions.activeSessionUsers(newTenant("signed-in-none-${unique()}"), now))
    }

    @Test
    fun `revoking an admin's sessions also ends every impersonation they started, and nobody else's`() {
        val master = newTenant("master-${unique()}")
        val workspace = newTenant("ws-${unique()}")
        val admin = user(master, "admin-${unique()}")
        val other = user(master, "other-${unique()}")
        val target = user(workspace, "target-${unique()}")
        val first = session(workspace, target, null, impersonatorSessionId = session(master, admin, null).id)
        val second = session(workspace, target, null, impersonatorSessionId = session(master, admin, null).id)
        val unrelated = session(workspace, target, null, impersonatorSessionId = session(master, other, null).id)

        sessions.revokeAllForUser(master, admin, Instant.now())

        assertNotNull(assertNotNull(sessions.findById(first.id!!)).revokedAt)
        assertNotNull(assertNotNull(sessions.findById(second.id!!)).revokedAt)
        assertNull(assertNotNull(sessions.findById(unrelated.id!!)).revokedAt)
    }
}
