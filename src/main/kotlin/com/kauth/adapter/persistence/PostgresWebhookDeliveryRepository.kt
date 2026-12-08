package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.port.WebhookDeliveryRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset

// =============================================================================
// Table definition
// =============================================================================

object WebhookDeliveriesTable : Table("webhook_deliveries") {
    val id = integer("id").autoIncrement()
    val endpointId = integer("endpoint_id") references WebhookEndpointsTable.id
    val eventType = varchar("event_type", 64)
    val payload = jsonb("payload") // JSONB column — requires PGobject wrapper
    val status = varchar("status", 16).default("pending")
    val attempts = integer("attempts").default(0)
    val lastAttemptAt = timestampWithTimeZone("last_attempt_at").nullable()
    val responseStatus = integer("response_status").nullable()
    val createdAt = timestampWithTimeZone("created_at")

    override val primaryKey = PrimaryKey(id)
}

// =============================================================================
// Repository
// =============================================================================

class PostgresWebhookDeliveryRepository : WebhookDeliveryRepository {
    override fun save(delivery: WebhookDelivery): WebhookDelivery =
        transaction {
            val insertedId =
                WebhookDeliveriesTable.insert {
                    it[endpointId] = delivery.endpointId
                    it[eventType] = delivery.eventType.value
                    it[payload] = delivery.payload
                    it[status] = delivery.status.value
                    it[attempts] = delivery.attempts
                    it[lastAttemptAt] =
                        delivery.lastAttemptAt?.let { ts ->
                            OffsetDateTime.ofInstant(ts, ZoneOffset.UTC)
                        }
                    it[responseStatus] = delivery.responseStatus
                    it[createdAt] = OffsetDateTime.ofInstant(delivery.createdAt, ZoneOffset.UTC)
                } get WebhookDeliveriesTable.id

            delivery.copy(id = insertedId)
        }

    override fun update(delivery: WebhookDelivery) =
        transaction {
            WebhookDeliveriesTable.update({ WebhookDeliveriesTable.id eq delivery.id!! }) {
                it[status] = delivery.status.value
                it[attempts] = delivery.attempts
                it[lastAttemptAt] =
                    delivery.lastAttemptAt?.let { ts ->
                        OffsetDateTime.ofInstant(ts, ZoneOffset.UTC)
                    }
                it[responseStatus] = delivery.responseStatus
            }
            Unit
        }

    override fun findByEndpointId(
        endpointId: Int,
        limit: Int,
    ): List<WebhookDelivery> =
        transaction {
            WebhookDeliveriesTable
                .selectAll()
                .where { WebhookDeliveriesTable.endpointId eq endpointId }
                .orderBy(WebhookDeliveriesTable.createdAt, SortOrder.DESC)
                .limit(limit)
                .map { it.toDelivery() }
        }

    override fun recentForEndpoints(
        tenantId: TenantId,
        endpointIds: List<Int>,
        perEndpoint: Int,
    ): Map<Int, List<WebhookDelivery>> {
        val ids = endpointIds.distinct()
        if (ids.isEmpty()) return emptyMap()
        val sql =
            """
            SELECT id, endpoint_id, event_type, payload::text AS payload, status, attempts, last_attempt_at,
                response_status, created_at
            FROM (
                SELECT d.*, ROW_NUMBER() OVER (
                    PARTITION BY d.endpoint_id ORDER BY d.created_at DESC, d.id DESC
                ) AS rn
                FROM webhook_deliveries d
                JOIN webhook_endpoints e ON e.id = d.endpoint_id AND e.tenant_id = ?
                WHERE d.endpoint_id IN (${ids.joinToString(", ") { "?" }})
            ) recent
            WHERE rn <= ?
            ORDER BY endpoint_id, created_at DESC, id DESC
            """.trimIndent()
        val args =
            listOf<Pair<IColumnType<*>, Any?>>(IntegerColumnType() to tenantId.value) +
                ids.map { IntegerColumnType() to it } +
                listOf(IntegerColumnType() to perEndpoint)
        return transaction {
            exec(sql, args, StatementType.SELECT) { rs ->
                buildList { while (rs.next()) add(rs.toDelivery()) }
            }
        }.orEmpty().groupBy { it.endpointId }
    }

    override fun findByTenantId(
        tenantId: TenantId,
        limit: Int,
    ): List<WebhookDelivery> =
        transaction {
            // Join to endpoint table to filter by tenant; selectAll() returns columns from both tables.
            // toDelivery() only reads WebhookDeliveriesTable columns so the extra endpoint columns are safe.
            (WebhookDeliveriesTable innerJoin WebhookEndpointsTable)
                .selectAll()
                .where { WebhookEndpointsTable.tenantId eq tenantId.value }
                .orderBy(WebhookDeliveriesTable.createdAt, SortOrder.DESC)
                .limit(limit)
                .map { it.toDelivery() }
        }

    override fun findById(id: Int): WebhookDelivery? =
        transaction {
            WebhookDeliveriesTable
                .selectAll()
                .where { WebhookDeliveriesTable.id eq id }
                .map { it.toDelivery() }
                .singleOrNull()
        }

    override fun findPending(limit: Int): List<WebhookDelivery> =
        transaction {
            WebhookDeliveriesTable
                .selectAll()
                .where { WebhookDeliveriesTable.status eq WebhookDeliveryStatus.PENDING.value }
                .orderBy(WebhookDeliveriesTable.createdAt, SortOrder.ASC)
                .limit(limit)
                .map { it.toDelivery() }
        }

    private fun ResultSet.toDelivery() =
        WebhookDelivery(
            id = getInt("id"),
            endpointId = getInt("endpoint_id"),
            eventType = WebhookEventType.fromValue(getString("event_type")) ?: WebhookEventType.USER_CREATED,
            payload = getString("payload"),
            status = WebhookDeliveryStatus.fromValue(getString("status")),
            attempts = getInt("attempts"),
            lastAttemptAt = getObject("last_attempt_at", OffsetDateTime::class.java)?.toInstant(),
            responseStatus = getObject("response_status") as Int?,
            createdAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
        )

    // -------------------------------------------------------------------------
    // Mapper
    // -------------------------------------------------------------------------

    private fun ResultRow.toDelivery(): WebhookDelivery {
        val lastAttempt: OffsetDateTime? = this[WebhookDeliveriesTable.lastAttemptAt]
        val created: OffsetDateTime = this[WebhookDeliveriesTable.createdAt]
        return WebhookDelivery(
            id = this[WebhookDeliveriesTable.id],
            endpointId = this[WebhookDeliveriesTable.endpointId],
            eventType =
                WebhookEventType.fromValue(this[WebhookDeliveriesTable.eventType])
                    ?: WebhookEventType.USER_CREATED,
            payload = this[WebhookDeliveriesTable.payload],
            status = WebhookDeliveryStatus.fromValue(this[WebhookDeliveriesTable.status]),
            attempts = this[WebhookDeliveriesTable.attempts],
            lastAttemptAt = lastAttempt?.toInstant(),
            responseStatus = this[WebhookDeliveriesTable.responseStatus],
            createdAt = created.toInstant(),
        )
    }
}
