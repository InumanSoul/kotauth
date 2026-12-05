package com.kauth.adapter.persistence

import com.kauth.domain.model.EmailOtpChallenge
import com.kauth.domain.model.TenantId
import com.kauth.infrastructure.DatabaseFactory
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A verified email challenge is exchanged for an authorization code once, against a real database. */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresEmailOtpChallengeRepositoryIntegrationTest {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val challenges = PostgresEmailOtpChallengeRepository()

    @BeforeAll
    fun startDb() {
        postgres = PostgreSQLContainer("postgres:15-alpine")
        postgres.start()
        DatabaseFactory.init(url = postgres.jdbcUrl, user = postgres.username, password = postgres.password)
    }

    @AfterAll
    fun stopDb() {
        postgres.stop()
    }

    private fun master(): TenantId =
        TenantId(
            transaction {
                TenantsTable.selectAll().where { TenantsTable.slug eq "master" }.single()[TenantsTable.id]
            },
        )

    private fun challenge(handle: String) =
        challenges.create(
            EmailOtpChallenge(
                userId = null,
                tenantId = master(),
                challengeId = handle,
                codeHash = "hash",
                expiresAt = Instant.now().plusSeconds(600),
            ),
        )

    @Test
    fun `an unverified challenge is not exchanged`() {
        challenge("unverified")

        assertEquals(0, challenges.deleteVerified("unverified"))
        assertNotNull(challenges.findByChallengeId("unverified"))
    }

    @Test
    fun `a verified challenge is exchanged exactly once`() {
        val saved = challenge("verified")
        challenges.markConsumed(saved.id!!, Instant.now())

        assertEquals(1, challenges.deleteVerified("verified"))
        assertEquals(0, challenges.deleteVerified("verified"))
        assertNull(challenges.findByChallengeId("verified"))
    }

    @Test
    fun `of two concurrent exchanges exactly one wins`() {
        repeat(20) { round ->
            val handle = "race-$round"
            val saved = challenge(handle)
            challenges.markConsumed(saved.id!!, Instant.now())
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            val results =
                (1..2).map {
                    pool.submit<Int> {
                        ready.countDown()
                        go.await()
                        challenges.deleteVerified(handle)
                    }
                }
            ready.await()
            go.countDown()
            val deleted = results.map { it.get(10, TimeUnit.SECONDS) }
            pool.shutdown()

            assertEquals(listOf(0, 1), deleted.sorted(), "round $round")
        }
    }
}
