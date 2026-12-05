package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.infrastructure.DatabaseFactory
import com.kauth.infrastructure.EncryptionService
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer

/**
 * [SessionSearchContract] against a real Postgres: the joined, tenant-scoped search query.
 *
 * Tagged `postgres` — run with `make test-postgres`, not part of `make test`.
 */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresSessionSearchContractTest : SessionSearchContract() {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val tenants = PostgresTenantRepository(EncryptionService("test-secret-key-for-session-search"))

    override val sessions = PostgresSessionRepository()
    override val users = PostgresUserRepository()
    override val apps = PostgresApplicationRepository()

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

    override fun newTenant(slug: String): TenantId = tenants.create(slug, slug).id
}
