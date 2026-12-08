package com.kauth.adapter.persistence

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.TenantId
import com.kauth.infrastructure.DatabaseFactory
import com.kauth.infrastructure.EncryptionService
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer

/**
 * [WorkspaceOverviewQueryContract] against a real Postgres: the window function and the tenant-scoped joins.
 *
 * Tagged `postgres` — run with `make test-postgres`, not part of `make test`.
 */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresWorkspaceOverviewQueryContractTest : WorkspaceOverviewQueryContract() {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val tenants = PostgresTenantRepository(EncryptionService("test-secret-key-for-overview-query!"))

    override val users = PostgresUserRepository()
    override val sessions = PostgresSessionRepository()
    override val query = PostgresWorkspaceOverviewQuery()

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

    override fun seed(event: AuditEvent) {
        transaction {
            AuditLogTable.insert {
                it[tenantId] = event.tenantId?.value
                it[userId] = event.userId?.value
                it[clientId] = event.clientId?.value
                it[eventType] = event.eventType.name
                it[ipAddress] = event.ipAddress
                it[userAgent] = event.userAgent
                it[details] = serializeAuditDetails(event.details)
                it[createdAt] = event.createdAt.asStoredTimestamp()
            }
        }
    }
}
