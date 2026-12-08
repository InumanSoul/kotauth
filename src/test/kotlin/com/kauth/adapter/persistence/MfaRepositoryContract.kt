package com.kauth.adapter.persistence

import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaEnrollmentId
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.UserRepository
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    private fun MfaEnrollment.claim(step: Long) = mfa.claimTotpStep(MfaEnrollmentId(id!!), step)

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
        assertFalse(mfa.claimTotpStep(MfaEnrollmentId(Int.MAX_VALUE), 100))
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
}
