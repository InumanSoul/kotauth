package com.kauth.adapter.persistence

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventSets
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Session
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.FailureBurst
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WorkspaceOverviewQuery
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Overview's figures, run against the fake and against Postgres. */
abstract class WorkspaceOverviewQueryContract {
    protected abstract val users: UserRepository
    protected abstract val sessions: SessionRepository
    protected abstract val query: WorkspaceOverviewQuery

    /** A new, empty workspace in this implementation's world. */
    protected abstract fun newTenant(slug: String): TenantId

    /** Appends [event] with its own time, as the audit writer would. */
    protected abstract fun seed(event: AuditEvent)

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
    private val since = now.minus(24, ChronoUnit.HOURS)
    private val window = Duration.ofMinutes(5)

    @Test
    fun `sign-in counts use the domain sets and the window`() {
        val ws = newTenant("overview-counts-${unique()}")
        val alice = user(ws, "alice")
        repeat(3) { seed(event(ws, AuditEventType.SESSION_CREATED, alice, "10.0.0.1", hoursAgo(it + 1L))) }
        seed(event(ws, AuditEventType.SESSION_CREATED, alice, "10.0.0.1", since.minusSeconds(1)))
        seed(event(ws, AuditEventType.SESSION_CREATED, alice, "10.0.0.1", since))
        AuditEventSets.SIGN_IN_FAILURE.forEach { seed(event(ws, it, alice, "10.0.0.2", hoursAgo(2))) }
        seed(event(ws, AuditEventType.LOGIN_FAILED, alice, "10.0.0.2", since.minus(1, ChronoUnit.HOURS)))
        // Neither set: a first factor alone is not a completed sign-in, nor is a token a failure.
        seed(event(ws, AuditEventType.LOGIN_SUCCESS, alice, "10.0.0.1", hoursAgo(1)))
        seed(event(ws, AuditEventType.TOKEN_ISSUED, alice, "10.0.0.1", hoursAgo(1)))
        val foreign = newTenant("overview-counts-other-${unique()}")
        seed(event(foreign, AuditEventType.SESSION_CREATED, null, "10.0.0.1", hoursAgo(1)))
        seed(event(foreign, AuditEventType.LOGIN_FAILED, null, "10.0.0.1", hoursAgo(1)))

        val counts = query.signInCounts(ws, since)

        assertEquals(4L, counts.completed, "three in the window and one exactly at its start")
        assertEquals(AuditEventSets.SIGN_IN_FAILURE.size.toLong(), counts.failed)
        assertEquals(1L, query.signInCounts(foreign, since).completed)
        assertEquals(0L, query.signInCounts(newTenant("overview-empty-${unique()}"), since).failed)
    }

    @Test
    fun `ten failures for one user within exactly 5 minutes is a burst of 10`() {
        val ws = newTenant("overview-burst-${unique()}")
        val alice = user(ws, "alice")
        val start = hoursAgo(3)
        val times = spread(start, window, 10)
        times.forEach { seed(event(ws, AuditEventType.LOGIN_FAILED, alice, "10.0.0.1", it)) }

        assertEquals(FailureBurst("alice", isIp = false, count = 10, endedAt = times.last()), burst(ws))
        assertNull(query.worstFailureBurst(ws, since, window, 11))
    }

    @Test
    fun `nine failures within 5 minutes is no burst`() {
        val ws = newTenant("overview-nine-${unique()}")
        val alice = user(ws, "alice")
        spread(hoursAgo(3), window, 9).forEach { seed(event(ws, AuditEventType.MFA_CHALLENGE_FAILED, alice, "ip", it)) }

        assertNull(burst(ws))
        assertEquals(9, query.worstFailureBurst(ws, since, window, 9)?.count)
    }

    @Test
    fun `ten failures spread over 5 minutes and 1 second is no burst`() {
        val ws = newTenant("overview-spread-${unique()}")
        val alice = user(ws, "alice")
        val times = spread(hoursAgo(3), window.plusSeconds(1), 10)
        times.forEach { seed(event(ws, AuditEventType.LOGIN_FAILED, alice, "10.0.0.1", it)) }

        assertNull(burst(ws))
        val nine = query.worstFailureBurst(ws, since, window, 9)
        assertEquals(9, nine?.count)
        assertEquals(times.last(), nine?.endedAt, "the later of the two nines")
    }

    @Test
    fun `ten failures spread over 6 minutes is no burst`() {
        val ws = newTenant("overview-six-${unique()}")
        val alice = user(ws, "alice")
        spread(hoursAgo(3), Duration.ofMinutes(6), 10).forEach {
            seed(event(ws, AuditEventType.LOGIN_FAILED, alice, "10.0.0.1", it))
        }

        assertNull(burst(ws))
    }

    @Test
    fun `failures before since never count`() {
        val ws = newTenant("overview-since-${unique()}")
        val alice = user(ws, "alice")
        spread(since.minus(Duration.ofMinutes(2)), window, 10).forEach {
            seed(event(ws, AuditEventType.LOGIN_FAILED, alice, "10.0.0.1", it))
        }

        assertNull(burst(ws))
    }

    @Test
    fun `bursts by IP are found when the user is null`() {
        val ws = newTenant("overview-ip-${unique()}")
        val alice = user(ws, "alice")
        val times = spread(hoursAgo(4), Duration.ofMinutes(1), 10)
        times.forEach { seed(event(ws, AuditEventType.LOGIN_RATE_LIMITED, null, "198.51.100.7", it)) }
        // The same address with a known user is that user's, not the address's.
        spread(hoursAgo(4), Duration.ofMinutes(1), 5).forEach {
            seed(event(ws, AuditEventType.LOGIN_FAILED, alice, "198.51.100.7", it))
        }

        assertEquals(FailureBurst("198.51.100.7", isIp = true, count = 10, endedAt = times.last()), burst(ws))
    }

    @Test
    fun `the worst burst wins, and its endedAt is the last failure in it`() {
        val ws = newTenant("overview-worst-${unique()}")
        val alice = user(ws, "alice")
        val bob = user(ws, "bob")
        val aliceTimes = spread(hoursAgo(2), window, 10)
        aliceTimes.forEach { seed(event(ws, AuditEventType.LOGIN_FAILED, alice, "10.0.0.1", it)) }
        val bobTimes = spread(hoursAgo(10), Duration.ofMinutes(4), 12)
        bobTimes.forEach { seed(event(ws, AuditEventType.PASSKEY_AUTH_FAILED, bob, "10.0.0.2", it)) }
        // A later lone failure is bob's last, but not the last of his burst.
        seed(event(ws, AuditEventType.LOGIN_FAILED, bob, "10.0.0.2", hoursAgo(1)))

        assertEquals(FailureBurst("bob", isIp = false, count = 12, endedAt = bobTimes.last()), burst(ws))

        // On a tie, the burst that ended later wins.
        val carol = user(ws, "carol")
        val carolTimes = spread(hoursAgo(5), window, 12)
        carolTimes.forEach { seed(event(ws, AuditEventType.EMAIL_OTP_REJECTED, carol, "10.0.0.3", it)) }
        assertEquals(FailureBurst("carol", isIp = false, count = 12, endedAt = carolTimes.last()), burst(ws))
    }

    @Test
    fun `another workspace's failures never count`() {
        val ws = newTenant("overview-tenant-${unique()}")
        val alice = user(ws, "alice")
        val foreign = newTenant("overview-tenant-other-${unique()}")
        val foreignAlice = user(foreign, "alice")
        val times = spread(hoursAgo(1), Duration.ofMinutes(1), 5)
        times.forEach {
            seed(event(ws, AuditEventType.LOGIN_FAILED, alice, "198.51.100.7", it))
            seed(event(ws, AuditEventType.LOGIN_FAILED, null, "203.0.113.9", it))
        }
        // The same username and addresses in the other workspace would make bursts of 10 here.
        times.forEach {
            seed(event(foreign, AuditEventType.LOGIN_FAILED, foreignAlice, "198.51.100.7", it))
            seed(event(foreign, AuditEventType.LOGIN_FAILED, null, "203.0.113.9", it))
            seed(event(foreign, AuditEventType.SESSION_CREATED, foreignAlice, "198.51.100.7", it))
        }

        assertNull(burst(ws))
        assertEquals(5, query.worstFailureBurst(ws, since, window, 1)?.count)
        val counts = query.signInCounts(ws, since)
        assertEquals(0L, counts.completed)
        assertEquals(10L, counts.failed)
        assertEquals(5, burst(foreign, min = 5)?.count)
    }

    @Test
    fun `a failure naming another workspace's user is reported by its IP`() {
        val ws = newTenant("overview-cross-${unique()}")
        val foreign = newTenant("overview-cross-other-${unique()}")
        val foreignAlice = user(foreign, "alice")
        val times = spread(hoursAgo(1), Duration.ofMinutes(1), 10)
        times.forEach { seed(event(ws, AuditEventType.LOGIN_FAILED, foreignAlice, "10.0.0.9", it)) }

        assertEquals(FailureBurst("10.0.0.9", isIp = true, count = 10, endedAt = times.last()), burst(ws))
    }

    @Test
    fun `active session users counts distinct users, excluding revoked and expired sessions`() {
        val ws = newTenant("overview-sessions-${unique()}")
        val alice = user(ws, "alice")
        val bob = user(ws, "bob")
        val carol = user(ws, "carol")
        val dave = user(ws, "dave")
        val erin = user(ws, "erin")
        session(ws, alice, expiresAt = now.plusSeconds(600))
        session(ws, alice, expiresAt = now.plusSeconds(900))
        session(ws, bob, expiresAt = now.plusSeconds(1))
        session(ws, carol, expiresAt = now.plusSeconds(600), revokedAt = now.minusSeconds(60))
        session(ws, dave, expiresAt = now.minusSeconds(1))
        session(ws, erin, expiresAt = now)
        session(ws, null, expiresAt = now.plusSeconds(600)) // client credentials
        val foreign = newTenant("overview-sessions-other-${unique()}")
        session(foreign, user(foreign, "alice"), expiresAt = now.plusSeconds(600))
        session(foreign, user(foreign, "frank"), expiresAt = now.plusSeconds(600))

        assertEquals(2, query.activeSessionUsers(ws, now))
        assertEquals(1, query.activeSessionUsers(ws, now.plusSeconds(700)), "only alice's later session is left")
        assertEquals(2, query.activeSessionUsers(foreign, now))
        assertEquals(0, query.activeSessionUsers(newTenant("overview-none-${unique()}"), now))
    }

    // ---- seed ----

    private fun burst(
        ws: TenantId,
        min: Int = 10,
    ): FailureBurst? = query.worstFailureBurst(ws, since, window, min)

    /** [n] instants from [start] to exactly [start] + [span], evenly apart at the database's precision. */
    private fun spread(
        start: Instant,
        span: Duration,
        n: Int,
    ): List<Instant> =
        (0 until n).map { start.plus(span.multipliedBy(it.toLong()).dividedBy(n - 1L)).truncatedTo(ChronoUnit.MICROS) }

    private fun hoursAgo(h: Long) = now.minus(h, ChronoUnit.HOURS)

    private fun event(
        ws: TenantId,
        type: AuditEventType,
        user: UserId?,
        ip: String,
        at: Instant,
    ) = AuditEvent(ws, user, null, type, ip, "agent", emptyMap(), at)

    private fun session(
        ws: TenantId,
        user: UserId?,
        expiresAt: Instant,
        revokedAt: Instant? = null,
    ) {
        sessions.save(
            Session(
                tenantId = ws,
                userId = user,
                clientId = null,
                accessTokenHash = UUID.randomUUID().toString().replace("-", ""),
                refreshTokenHash = null,
                createdAt = now.minusSeconds(3600),
                expiresAt = expiresAt,
                lastActivityAt = now.minusSeconds(3600),
                revokedAt = revokedAt,
            ),
        )
    }

    private fun user(
        ws: TenantId,
        username: String,
    ): UserId =
        users
            .save(
                User(
                    tenantId = ws,
                    username = username,
                    email = "$username-${ws.value}@example.test",
                    fullName = username,
                    passwordHash = "x",
                ),
            ).id!!

    private fun unique() = UUID.randomUUID().toString().take(8)
}
