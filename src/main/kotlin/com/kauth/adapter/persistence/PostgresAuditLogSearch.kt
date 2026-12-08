package com.kauth.adapter.persistence

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.model.eventTypes
import com.kauth.domain.port.AuditLogEntry
import com.kauth.domain.port.AuditLogFilter
import com.kauth.domain.port.AuditLogSearch
import com.kauth.domain.port.CappedCount
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.IntegerColumnType
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.ResultSet
import java.time.OffsetDateTime

/**
 * [AuditLogSearch] as one tenant-scoped statement per call. Users and applications are joined in the same
 * statement and only from the same workspace; every value is bound, the search term after its LIKE
 * wildcards are escaped so `%`, `_` and `\` match themselves.
 */
class PostgresAuditLogSearch : AuditLogSearch {
    override fun search(
        tenantId: TenantId,
        filter: AuditLogFilter,
        limit: Int,
        offset: Int,
    ): List<AuditLogEntry> {
        val where = Where.of(tenantId, filter) ?: return emptyList()
        return transaction {
            val sql =
                """
                SELECT a.tenant_id, a.user_id, a.client_id, a.event_type, a.ip_address, a.user_agent,
                    a.details::text AS details, a.created_at,
                    u.username, c.name AS app_name, c.client_id AS app_client_id
                ${where.sql}
                ORDER BY a.created_at DESC, a.id DESC
                LIMIT ? OFFSET ?
                """.trimIndent()
            val args = where.args + listOf(IntegerColumnType() to limit, IntegerColumnType() to offset)
            exec(sql, args, StatementType.SELECT) { rs ->
                val rows = mutableListOf<AuditLogEntry>()
                while (rs.next()) rows += rs.toEntry()
                rows
            }.orEmpty()
        }
    }

    override fun count(
        tenantId: TenantId,
        filter: AuditLogFilter,
        cap: Int,
    ): CappedCount {
        val where = Where.of(tenantId, filter) ?: return CappedCount(0, capped = false)
        val counted =
            transaction {
                // One row past the cap tells "exactly the cap" from "more than the cap".
                val sql = "SELECT COUNT(*) FROM (SELECT 1 ${where.sql} LIMIT ?) capped"
                exec(sql, where.args + (IntegerColumnType() to cap + 1), StatementType.SELECT) { rs ->
                    rs.next()
                    rs.getLong(1)
                } ?: 0L
            }
        return CappedCount(minOf(counted, cap.toLong()), capped = counted > cap)
    }

    private fun ResultSet.toEntry() =
        AuditLogEntry(
            event =
                AuditEvent(
                    tenantId = getObject("tenant_id")?.let { TenantId(getInt("tenant_id")) },
                    userId = getObject("user_id")?.let { UserId(getInt("user_id")) },
                    clientId = getObject("client_id")?.let { ApplicationId(getInt("client_id")) },
                    eventType = auditEventTypeOf(getString("event_type")),
                    ipAddress = getString("ip_address"),
                    userAgent = getString("user_agent"),
                    details = parseAuditDetails(getString("details")),
                    createdAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
                ),
            username = getString("username"),
            applicationName = getString("app_name"),
            applicationClientId = getString("app_client_id"),
        )

    /** The FROM and WHERE clauses with all their values in order; null when the filter can match nothing. */
    private class Where(
        val sql: String,
        val args: List<Pair<IColumnType<*>, Any?>>,
    ) {
        companion object {
            fun of(
                tenantId: TenantId,
                filter: AuditLogFilter,
            ): Where? {
                val clauses = mutableListOf("a.tenant_id = ?")
                val args =
                    mutableListOf<Pair<IColumnType<*>, Any?>>(
                        IntegerColumnType() to tenantId.value, // the users join
                        IntegerColumnType() to tenantId.value, // the clients join
                        IntegerColumnType() to tenantId.value,
                    )
                filter.category?.let { category ->
                    val types = category.eventTypes().map { it.name }
                    if (types.isEmpty()) return null
                    clauses += "a.event_type IN (${types.joinToString(", ") { "?" }})"
                    types.forEach { args += VarCharColumnType() to it }
                }
                filter.since?.let {
                    clauses += "a.created_at >= ?"
                    args += JavaOffsetDateTimeColumnType() to it.asStoredTimestamp()
                }
                filter.search?.takeIf { it.isNotEmpty() }?.let { term ->
                    val like = "%${escapeLike(term)}%"
                    clauses +=
                        "(u.username ILIKE ? ESCAPE '\\' OR u.email ILIKE ? ESCAPE '\\' OR " +
                        "c.client_id ILIKE ? ESCAPE '\\' OR c.name ILIKE ? ESCAPE '\\' OR " +
                        "a.ip_address ILIKE ? ESCAPE '\\')"
                    repeat(SEARCH_COLUMNS) { args += VarCharColumnType() to like }
                }
                return Where(FROM + "WHERE " + clauses.joinToString(" AND "), args)
            }
        }
    }

    private companion object {
        const val SEARCH_COLUMNS = 5

        const val FROM = """
            FROM audit_log a
            LEFT JOIN users u ON u.id = a.user_id AND u.tenant_id = ?
            LEFT JOIN clients c ON c.id = a.client_id AND c.tenant_id = ?
        """

        fun escapeLike(term: String): String = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    }
}
