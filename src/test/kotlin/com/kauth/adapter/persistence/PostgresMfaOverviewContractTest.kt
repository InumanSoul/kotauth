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
 * [MfaOverviewContract] against a real Postgres: the single tenant-scoped count and page statements.
 *
 * Tagged `postgres` — run with `make test-postgres`, not part of `make test`.
 */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresMfaOverviewContractTest : MfaOverviewContract() {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val encryption = EncryptionService("test-secret-key-for-mfa-overview!!")
    private val tenants = PostgresTenantRepository(encryption)

    override val users = PostgresUserRepository()
    override val mfa = PostgresMfaRepository(encryption)
    override val passkeys = PostgresWebAuthnCredentialRepository()
    override val roles = PostgresRoleRepository()
    override val groups = PostgresGroupRepository()
    override val query = PostgresMfaOverviewQuery()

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
