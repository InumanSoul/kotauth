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
 * [WebhookDeliveryRepositoryContract] against a real Postgres: claims, due rows, tenant-scoped reads, retention
 * and secret rotation.
 *
 * Tagged `postgres` — run with `make test-postgres`, not part of `make test`.
 */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresWebhookDeliveryRepositoryContractTest : WebhookDeliveryRepositoryContract() {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val tenants = PostgresTenantRepository(EncryptionService("test-secret-key-for-webhook-details!"))

    override val endpoints = PostgresWebhookEndpointRepository()
    override val deliveries = PostgresWebhookDeliveryRepository()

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
