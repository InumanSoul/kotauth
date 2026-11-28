package com.kauth.adapter.persistence

import com.kauth.cli.VerifyAuditChainCommand
import com.kauth.cli.VerifyAuditChainCommand.RowCheck
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.TenantId
import com.kauth.infrastructure.AuditChainHasher
import com.kauth.infrastructure.DatabaseFactory
import com.kauth.infrastructure.EncryptionService
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** The audit chain written by the real adapter verifies against what Postgres hands back. */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresAuditChainIntegrationTest {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val tenants = PostgresTenantRepository(EncryptionService("test-secret-key-for-audit-chain-it"))
    private val hasher = AuditChainHasher("test-secret-key-for-audit-chain-hasher")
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

    private fun verify(slug: String): Int =
        transaction { VerifyAuditChainCommand.runVerification(hasher, slug, fromId = null, quiet = true) }

    private fun event(
        tenantId: TenantId,
        createdAt: Instant,
        details: Map<String, String>,
    ) = AuditEvent(
        tenantId = tenantId,
        userId = null,
        clientId = null,
        eventType = AuditEventType.ADMIN_TENANT_EXPORTED,
        ipAddress = "203.0.113.1",
        userAgent = "curl/8.5",
        details = details,
        createdAt = createdAt,
    )

    @Test
    fun `rows with details and a nanosecond clock verify`() {
        val tenant = tenants.create("nanos-ws", "Nanos")
        // What Instant.now() returns on a Linux JVM.
        val linuxClock = Instant.parse("2026-11-28T19:30:47.367238346Z")
        audit.record(event(tenant.id, linuxClock, mapOf("slug" to "nanos-ws", "via" to "console", "a" to "\"quoted\"")))
        audit.record(event(tenant.id, linuxClock.plusNanos(951_541), mapOf("displayName" to "Ñandú & Co")))

        assertEquals(0, verify("nanos-ws"))
        val checks =
            transaction {
                AuditLogTable.selectAll().where { AuditLogTable.tenantId eq tenant.id.value }.map { row ->
                    VerifyAuditChainCommand.checkRow(
                        hasher,
                        VerifyAuditChainCommand.StoredAuditRow(
                            id = row[AuditLogTable.id],
                            tenantId = row[AuditLogTable.tenantId],
                            userId = row[AuditLogTable.userId],
                            clientId = row[AuditLogTable.clientId],
                            eventType = row[AuditLogTable.eventType],
                            ipAddress = row[AuditLogTable.ipAddress],
                            userAgent = row[AuditLogTable.userAgent],
                            createdAt = row[AuditLogTable.createdAt],
                            details = row[AuditLogTable.details],
                            prevHash = row[AuditLogTable.prevHash],
                            rowHash = row[AuditLogTable.rowHash]!!,
                        ),
                    )
                }
            }
        assertEquals(listOf(RowCheck.MATCH, RowCheck.MATCH), checks, "new rows must not need the legacy fallback")
    }

    @Test
    fun `a row written before 1_33_0 with a nanosecond timestamp still verifies`() {
        val tenant = tenants.create("legacy-ws", "Legacy")
        val hashedAt = OffsetDateTime.parse("2026-11-01T08:15:30.123456789Z")
        // The old writer: hash the full-precision value, let the driver round it on the way in.
        transaction {
            val id =
                AuditLogTable.insert {
                    it[tenantId] = tenant.id.value
                    it[eventType] = AuditEventType.LOGIN_SUCCESS.name
                    it[ipAddress] = "203.0.113.1"
                    it[details] = serializeAuditDetails(mapOf("method" to "password"))
                    it[createdAt] = hashedAt
                }[AuditLogTable.id]
            val hash =
                hasher.hmac(
                    hasher.canonicalize(
                        id = id,
                        tenantId = tenant.id.value,
                        userId = null,
                        clientId = null,
                        eventType = AuditEventType.LOGIN_SUCCESS.name,
                        ipAddress = "203.0.113.1",
                        userAgent = null,
                        createdAt = hashedAt,
                        detailsJson = serializeAuditDetails(mapOf("method" to "password")),
                        prevHash = null,
                    ),
                )
            AuditLogTable.update({ AuditLogTable.id eq id }) {
                it[rowHash] = hash
                it[chainKeyId] = hasher.chainKeyId
            }
        }
        audit.record(event(tenant.id, Instant.parse("2026-11-29T00:00:00.000000001Z"), mapOf("slug" to "legacy-ws")))

        assertEquals(0, verify("legacy-ws"))

        transaction {
            AuditLogTable.update({ AuditLogTable.tenantId eq tenant.id.value }) {
                it[createdAt] = OffsetDateTime.of(2026, 11, 1, 8, 15, 31, 0, ZoneOffset.UTC)
            }
        }
        assertEquals(1, verify("legacy-ws"), "moving the timestamp is still caught")
    }
}
