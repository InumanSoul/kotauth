package com.kauth.adapter.persistence

import com.kauth.cli.VerifyAuditChainCommand
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.TenantId
import com.kauth.infrastructure.AuditChainHasher
import com.kauth.infrastructure.DatabaseFactory
import com.kauth.infrastructure.EncryptionService
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** V75 against a real database: a soft-deleted workspace is hidden, reserved, and its audit chain verifies. */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresTenantSoftDeleteIntegrationTest {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val tenants = PostgresTenantRepository(EncryptionService("test-secret-key-for-soft-delete-it"))
    private val hasher = AuditChainHasher("test-secret-key-for-soft-delete-chain")
    private val audit = PostgresAuditLogAdapter(auditChainHasher = hasher)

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

    private fun recordHistory(tenantId: TenantId) {
        for (type in listOf(AuditEventType.ADMIN_TENANT_CREATED, AuditEventType.LOGIN_SUCCESS)) {
            audit.record(
                AuditEvent(
                    tenantId = tenantId,
                    userId = null,
                    clientId = null,
                    eventType = type,
                    ipAddress = "203.0.113.1",
                    userAgent = null,
                    details = mapOf("slug" to tenantId.value.toString(), "via" to "console"),
                ),
            )
        }
    }

    private fun verify(slug: String): Int =
        transaction { VerifyAuditChainCommand.runVerification(hasher, slug, fromId = null, quiet = true) }

    @Test
    fun `a soft-deleted workspace is hidden from every read but keeps its slug`() {
        val retired = tenants.create("retired-ws", "Retired")
        val kept = tenants.create("kept-ws", "Kept")

        assertTrue(tenants.softDelete(retired.id, Instant.now()))

        assertNull(tenants.findBySlug("retired-ws"))
        assertNull(tenants.findById(retired.id))
        assertFalse(tenants.findAll().any { it.slug == "retired-ws" })
        assertTrue(tenants.existsBySlug("retired-ws"), "the slug must stay reserved")
        assertTrue("retired-ws" in tenants.findDeletedSlugs())
        assertFalse("kept-ws" in tenants.findDeletedSlugs())
        assertNotNull(tenants.findBySlug("kept-ws"))
        assertNotNull(tenants.findBySlug("master"))
        assertFalse(tenants.softDelete(retired.id, Instant.now()), "a second delete changes nothing")
        assertEquals(kept.id, tenants.findById(kept.id)?.id)
    }

    @Test
    fun `the deleted workspace's audit chain still verifies`() {
        val tenant = tenants.create("chain-ws", "Chain")
        recordHistory(tenant.id)
        assertEquals(0, verify("chain-ws"))

        tenants.softDelete(tenant.id, Instant.now())

        assertEquals(0, verify("chain-ws"), "soft delete must leave every audit row as it was")
    }

    @Test
    fun `nulling tenant_id, which a hard delete does, breaks the chain`() {
        // Why the delete is soft: audit_log.tenant_id is ON DELETE SET NULL, and the hash covers it.
        val tenant = tenants.create("hard-ws", "Hard")
        recordHistory(tenant.id)
        assertEquals(0, verify("hard-ws"))

        transaction {
            AuditLogTable.update({ AuditLogTable.tenantId eq tenant.id.value }) { it[tenantId] = null }
        }

        assertEquals(1, transaction { VerifyAuditChainCommand.runVerification(hasher, null, null, true) })
    }
}
