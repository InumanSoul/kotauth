package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnChallenge
import com.kauth.domain.model.WebAuthnChallengePurpose
import com.kauth.domain.model.WebAuthnChallengePurpose.SECOND_FACTOR
import com.kauth.domain.model.WebAuthnChallengePurpose.SIGN_IN
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WebAuthnChallengeRepository
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Single use of a held WebAuthn challenge, run against the fake and against Postgres. */
abstract class WebAuthnChallengeContract {
    protected abstract val challenges: WebAuthnChallengeRepository
    protected abstract val users: UserRepository

    /** A new, empty workspace in this implementation's world. */
    protected abstract fun newTenant(slug: String): TenantId

    private val now = Instant.parse("2026-12-04T12:00:00Z")

    private fun unique() = UUID.randomUUID().toString().take(8)

    private fun hash() =
        UUID
            .randomUUID()
            .toString()
            .replace("-", "")
            .repeat(2)

    private fun user(tenantId: TenantId): UserId {
        val name = "u-${unique()}"
        return users
            .save(
                User(
                    tenantId = tenantId,
                    username = name,
                    email = "$name@example.com",
                    fullName = name,
                    passwordHash = "x",
                ),
            ).id!!
    }

    private fun held(
        tenantId: TenantId,
        purpose: WebAuthnChallengePurpose = SIGN_IN,
        userId: UserId? = null,
        binding: String? = null,
        hash: String = hash(),
    ) = WebAuthnChallenge(hash, tenantId, purpose, userId, binding, """{"publicKey":{}}""", now.plusSeconds(300))
        .also(challenges::save)

    private fun WebAuthnChallenge.consumeAt(
        at: Instant = now,
        tenantId: TenantId = this.tenantId,
        purpose: WebAuthnChallengePurpose = this.purpose,
        userId: UserId? = this.userId,
        binding: String? = this.binding,
    ) = challenges.consume(challengeHash, tenantId, purpose, userId, binding, at)

    @Test
    fun `a held challenge is consumed once`() {
        val c = held(newTenant("one-${unique()}"))

        assertEquals(c, c.consumeAt())
        assertNull(c.consumeAt())
    }

    @Test
    fun `concurrent consumes of one challenge hand it to exactly one`() {
        val c = held(newTenant("race-${unique()}"))
        val gate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val results =
                (1..8).map {
                    pool.submit(
                        Callable {
                            gate.await()
                            c.consumeAt()
                        },
                    )
                }
            gate.countDown()
            assertEquals(1, results.count { it.get() != null })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `an expired challenge cannot be consumed`() {
        val c = held(newTenant("exp-${unique()}"))
        assertNull(c.consumeAt(at = c.expiresAt))
    }

    @Test
    fun `a challenge answers only its own workspace and purpose`() {
        val tenant = newTenant("scope-${unique()}")
        val c = held(tenant)

        assertNull(c.consumeAt(tenantId = newTenant("other-${unique()}")))
        assertNull(c.consumeAt(purpose = SECOND_FACTOR, userId = user(tenant), binding = "1"))
        assertNotNull(c.consumeAt(), "a refused consume leaves it for its rightful answer")
    }

    @Test
    fun `a second-factor challenge answers only its user and pending sign-in`() {
        val tenant = newTenant("mfa-${unique()}")
        val alice = user(tenant)
        val c = held(tenant, SECOND_FACTOR, alice, binding = "1733313600000")

        assertNull(c.consumeAt(userId = user(tenant)))
        assertNull(c.consumeAt(binding = "1733313600001"))
        assertNull(c.consumeAt(binding = null))
        assertNotNull(c.consumeAt())
    }

    @Test
    fun `cleanup removes only expired challenges`() {
        val tenant = newTenant("purge-${unique()}")
        val live = held(tenant)
        challenges.deleteExpired(now.minusSeconds(1))
        assertNotNull(live.consumeAt(), "unexpired challenges survive cleanup")

        val stale = held(tenant)
        assertEquals(true, challenges.deleteExpired(stale.expiresAt) >= 1)
        assertNull(stale.consumeAt(at = now))
    }
}
