package com.kauth.adapter.persistence

import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaEnrollmentId
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.FailedTotpAttempt
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.UserRepository
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Single use of each TOTP time step, run against the fake and against Postgres. */
abstract class MfaRepositoryContract {
    protected abstract val mfa: MfaRepository
    protected abstract val users: UserRepository

    /** A new, empty workspace in this implementation's world. */
    protected abstract fun newTenant(slug: String): TenantId

    private fun unique() = UUID.randomUUID().toString().take(8)

    private fun enrollment(): MfaEnrollment {
        val tenantId = newTenant("mfa-${unique()}")
        val name = "u-${unique()}"
        val userId =
            users
                .save(
                    User(
                        tenantId = tenantId,
                        username = name,
                        email = "$name@example.test",
                        fullName = name,
                        passwordHash = "x",
                    ),
                ).id!!
        return mfa.saveEnrollment(MfaEnrollment(userId = userId, tenantId = tenantId, secret = "s", verified = true))
    }

    private fun MfaEnrollment.claim(
        step: Long,
        at: Instant = now,
    ) = mfa.claimTotpStep(MfaEnrollmentId(id!!), step, at)

    private fun stepOf(userId: UserId) = mfa.findEnrollmentByUserId(userId)?.lastUsedStep

    @Test
    fun `claimTotpStep wins once per step and refuses an older step`() {
        val e = enrollment()

        assertTrue(e.claim(100))
        assertFalse(e.claim(100))
        assertFalse(e.claim(99))
        assertEquals(100, stepOf(e.userId))
        assertTrue(e.claim(101))
        assertEquals(101, stepOf(e.userId))
    }

    @Test
    fun `claimTotpStep claims only its own enrollment`() {
        val mine = enrollment()
        val theirs = enrollment()

        assertTrue(mine.claim(100))
        assertTrue(theirs.claim(100))
        assertFalse(mfa.claimTotpStep(MfaEnrollmentId(Int.MAX_VALUE), 100, now))
    }

    @Test
    fun `concurrent claims of one step hand it to exactly one`() {
        val e = enrollment()
        val gate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val results =
                (1..8).map {
                    pool.submit(
                        Callable {
                            gate.await()
                            e.claim(100)
                        },
                    )
                }
            gate.countDown()
            assertEquals(1, results.count { it.get() })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `updateEnrollment never moves the claimed step`() {
        val e = enrollment()
        assertTrue(e.claim(100))

        // A write built from a copy read before the claim carries the old step.
        mfa.updateEnrollment(e.copy(failedMfaAttempts = 1, lastUsedStep = null))
        mfa.updateEnrollment(e.copy(failedMfaAttempts = 2, lastUsedStep = 500))

        val stored = mfa.findEnrollmentByUserId(e.userId)!!
        assertEquals(100, stored.lastUsedStep)
        assertEquals(2, stored.failedMfaAttempts)
    }

    private val now = Instant.parse("2026-12-08T12:00:00Z")
    private val lockUntil = now.plusSeconds(900)

    private fun MfaEnrollment.fail(at: Instant = now) =
        mfa.recordFailedTotpAttempt(MfaEnrollmentId(id!!), MAX, at, at.plusSeconds(900))

    private fun MfaEnrollment.stored() = mfa.findEnrollmentByUserId(userId)!!

    @Test
    fun `failed attempts count up and lock on the threshold`() {
        val e = enrollment()

        repeat(MAX - 1) { assertEquals(FailedTotpAttempt.COUNTED, e.fail()) }
        assertEquals(MAX - 1, e.stored().failedMfaAttempts)
        assertNull(e.stored().mfaLockedUntil)

        assertEquals(FailedTotpAttempt.LOCKED, e.fail())
        assertEquals(0, e.stored().failedMfaAttempts)
        assertEquals(lockUntil, e.stored().mfaLockedUntil)

        // While locked a failure changes nothing, so it can't push the lock out or clear it.
        assertEquals(FailedTotpAttempt.ALREADY_LOCKED, e.fail(now.plusSeconds(60)))
        assertEquals(0, e.stored().failedMfaAttempts)
        assertEquals(lockUntil, e.stored().mfaLockedUntil)
    }

    @Test
    fun `a failure after the lock has run out counts from one and clears it`() {
        val e = enrollment()
        repeat(MAX) { e.fail() }

        assertEquals(FailedTotpAttempt.COUNTED, e.fail(lockUntil))
        assertEquals(1, e.stored().failedMfaAttempts)
        assertNull(e.stored().mfaLockedUntil)
    }

    @Test
    fun `resetFailedTotpAttempts clears the count and the lock`() {
        val e = enrollment()
        repeat(MAX - 1) { e.fail() }
        mfa.resetFailedTotpAttempts(MfaEnrollmentId(e.id!!))
        assertEquals(0, e.stored().failedMfaAttempts)

        repeat(MAX) { e.fail() }
        mfa.resetFailedTotpAttempts(MfaEnrollmentId(e.id!!))
        assertEquals(0, e.stored().failedMfaAttempts)
        assertNull(e.stored().mfaLockedUntil)
    }

    @Test
    fun `parallel failed attempts each count and lock once on the threshold`() {
        val e = enrollment()
        val attempts = MAX + 3
        val gate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(attempts)
        try {
            val results =
                (1..attempts).map {
                    pool.submit(
                        Callable {
                            gate.await()
                            e.fail()
                        },
                    )
                }
            gate.countDown()
            val outcomes = results.map { it.get() }
            assertEquals(MAX - 1, outcomes.count { it == FailedTotpAttempt.COUNTED })
            assertEquals(1, outcomes.count { it == FailedTotpAttempt.LOCKED })
            assertEquals(3, outcomes.count { it == FailedTotpAttempt.ALREADY_LOCKED })
            assertEquals(lockUntil, e.stored().mfaLockedUntil)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a lock set between read and claim refuses the claim and stays`() {
        val e = enrollment()
        repeat(MAX) { e.fail() }

        assertFalse(e.claim(100))
        assertEquals(lockUntil, e.stored().mfaLockedUntil)
        assertNull(e.stored().lastUsedStep)

        assertTrue(e.claim(100, at = lockUntil))
    }

    @Test
    fun `sign-in writes leave the fields other flows own alone`() {
        val e = enrollment()
        mfa.updateEnrollment(e.copy(enabled = false))

        e.claim(100)
        e.fail()
        mfa.resetFailedTotpAttempts(MfaEnrollmentId(e.id!!))

        val stored = e.stored()
        assertFalse(stored.enabled)
        assertTrue(stored.verified)
        assertEquals("s", stored.secret)
    }

    private companion object {
        const val MAX = 5
    }
}
