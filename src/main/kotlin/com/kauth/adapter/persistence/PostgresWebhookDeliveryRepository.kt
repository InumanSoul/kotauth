package com.kauth.adapter.persistence

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.WebhookSendError
import com.kauth.domain.port.WebhookDeliveryRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.ResultSet
import java.time.Instant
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
    val durationMs = integer("duration_ms").nullable()
    val responseSnippet = varchar("response_snippet", 512).nullable()
    val error = varchar("error", 32).nullable()
    val nextAttemptAt = timestampWithTimeZone("next_attempt_at").nullable()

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
                    it[durationMs] = delivery.durationMs
                    it[responseSnippet] = delivery.responseSnippet
                    it[error] = delivery.error?.value
                    it[nextAttemptAt] = delivery.nextAttemptAt?.asStoredTimestamp()
                } get WebhookDeliveriesTable.id

            delivery.copy(id = insertedId)
        }

    override fun update(delivery: WebhookDelivery) =
        transaction {
            writeOutcome(delivery, WebhookDeliveriesTable.id eq delivery.id!!)
            Unit
        }

    override fun recordOutcome(delivery: WebhookDelivery): Boolean =
        transaction {
            writeOutcome(
                delivery,
                (WebhookDeliveriesTable.id eq delivery.id!!) and (WebhookDeliveriesTable.attempts eq delivery.attempts),
            ) == 1
        }

    private fun writeOutcome(
        delivery: WebhookDelivery,
        where: Op<Boolean>,
    ): Int =
        WebhookDeliveriesTable.update({ where }) {
            it[status] = delivery.status.value
            it[attempts] = delivery.attempts
            it[lastAttemptAt] =
                delivery.lastAttemptAt?.let { ts ->
                    OffsetDateTime.ofInstant(ts, ZoneOffset.UTC)
                }
            it[responseStatus] = delivery.responseStatus
            it[durationMs] = delivery.durationMs
            it[responseSnippet] = delivery.responseSnippet
            it[error] = delivery.error?.value
            it[nextAttemptAt] = delivery.nextAttemptAt?.asStoredTimestamp()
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
        if (ids.isEmpty() || perEndpoint <= 0) return emptyMap()
        val sql =
            """
            SELECT $COLUMNS
            FROM webhook_endpoints e
            JOIN LATERAL (
                SELECT * FROM webhook_deliveries wd
                WHERE wd.endpoint_id = e.id AND wd.event_type <> ?
                ORDER BY wd.created_at DESC, wd.id DESC
                LIMIT ?
            ) d ON TRUE
            WHERE e.tenant_id = ? AND e.id IN (${ids.joinToString(", ") { "?" }})
            ORDER BY d.endpoint_id, d.created_at DESC, d.id DESC
            """.trimIndent()
        val args =
            listOf<Pair<IColumnType<*>, Any?>>(
                VarCharColumnType() to WebhookEventType.TEST_PING.value,
                IntegerColumnType() to perEndpoint,
                IntegerColumnType() to tenantId.value,
            ) + ids.map { IntegerColumnType() to it }
        return select(sql, args).groupBy { it.endpointId }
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

    override fun findById(
        id: Int,
        tenantId: TenantId,
    ): WebhookDelivery? =
        select(
            """
            SELECT $COLUMNS
            FROM webhook_deliveries d JOIN webhook_endpoints e ON e.id = d.endpoint_id
            WHERE d.id = ? AND e.tenant_id = ?
            """.trimIndent(),
            listOf(IntegerColumnType() to id, IntegerColumnType() to tenantId.value),
        ).singleOrNull()

    override fun claimAttempt(
        id: Int,
        expectedAttempts: Int,
        now: Instant,
        leaseUntil: Instant,
    ): Boolean =
        transaction {
            WebhookDeliveriesTable.update({
                (WebhookDeliveriesTable.id eq id) and
                    (WebhookDeliveriesTable.attempts eq expectedAttempts) and
                    (WebhookDeliveriesTable.status neq WebhookDeliveryStatus.DELIVERED.value)
            }) {
                it.update(WebhookDeliveriesTable.attempts, WebhookDeliveriesTable.attempts + 1)
                it[lastAttemptAt] = now.asStoredTimestamp()
                it[nextAttemptAt] = leaseUntil.asStoredTimestamp()
            } == 1
        }

    override fun findDue(
        now: Instant,
        limit: Int,
    ): List<WebhookDelivery> =
        select(
            """
            SELECT $COLUMNS
            FROM webhook_deliveries d
            WHERE d.status = ?
                AND (d.next_attempt_at <= ? OR (d.next_attempt_at IS NULL AND d.attempts = 0))
            ORDER BY d.created_at, d.id
            LIMIT ?
            """.trimIndent(),
            listOf(
                VarCharColumnType() to WebhookDeliveryStatus.PENDING.value,
                JavaOffsetDateTimeColumnType() to now.asStoredTimestamp(),
                IntegerColumnType() to limit,
            ),
        )

    override fun findForEndpoint(
        tenantId: TenantId,
        endpointId: Int,
        failedOnly: Boolean,
        limit: Int,
    ): List<WebhookDelivery> =
        select(
            """
            SELECT $COLUMNS
            FROM webhook_deliveries d JOIN webhook_endpoints e ON e.id = d.endpoint_id
            WHERE d.endpoint_id = ? AND e.tenant_id = ?${if (failedOnly) FAILED_ONLY else ""}
            ORDER BY d.created_at DESC, d.id DESC
            LIMIT ?
            """.trimIndent(),
            endpointArgs(tenantId, endpointId) + (IntegerColumnType() to limit),
        )

    override fun countForEndpoint(
        tenantId: TenantId,
        endpointId: Int,
        failedOnly: Boolean,
    ): Int {
        val sql =
            """
            SELECT COUNT(*) AS n
            FROM webhook_deliveries d JOIN webhook_endpoints e ON e.id = d.endpoint_id
            WHERE d.endpoint_id = ? AND e.tenant_id = ?${if (failedOnly) FAILED_ONLY else ""}
            """.trimIndent()
        return transaction {
            exec(sql, endpointArgs(tenantId, endpointId), StatementType.SELECT) { rs ->
                if (rs.next()) rs.getInt("n") else 0
            }
        } ?: 0
    }

    override fun purgeOlderThan(cutoff: Instant): Int =
        transaction {
            WebhookDeliveriesTable.deleteWhere { WebhookDeliveriesTable.createdAt less cutoff.asStoredTimestamp() }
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

    private fun select(
        sql: String,
        args: List<Pair<IColumnType<*>, Any?>>,
    ): List<WebhookDelivery> =
        transaction {
            exec(sql, args, StatementType.SELECT) { rs ->
                buildList { while (rs.next()) add(rs.toDelivery()) }
            }
        }.orEmpty()

    private fun endpointArgs(
        tenantId: TenantId,
        endpointId: Int,
    ): List<Pair<IColumnType<*>, Any?>> =
        listOf(IntegerColumnType() to endpointId, IntegerColumnType() to tenantId.value)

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
            durationMs = getObject("duration_ms") as Int?,
            responseSnippet = getString("response_snippet"),
            error = getString("error")?.let { WebhookSendError.fromValue(it) },
            nextAttemptAt = getObject("next_attempt_at", OffsetDateTime::class.java)?.toInstant(),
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
            durationMs = this[WebhookDeliveriesTable.durationMs],
            responseSnippet = this[WebhookDeliveriesTable.responseSnippet],
            error = this[WebhookDeliveriesTable.error]?.let { WebhookSendError.fromValue(it) },
            nextAttemptAt = this[WebhookDeliveriesTable.nextAttemptAt]?.toInstant(),
        )
    }

    private companion object {
        const val COLUMNS =
            "d.id, d.endpoint_id, d.event_type, d.payload::text AS payload, d.status, d.attempts, " +
                "d.last_attempt_at, d.response_status, d.created_at, d.duration_ms, d.response_snippet, d.error, " +
                "d.next_attempt_at"

        /** Failed, or waiting to retry after at least one attempt. */
        const val FAILED_ONLY = " AND (d.status = 'failed' OR (d.status = 'pending' AND d.attempts > 0))"
    }
}
