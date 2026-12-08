package com.kauth.adapter.persistence

import com.kauth.domain.model.AuditEventSets
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.TenantId
import com.kauth.domain.port.FailureBurst
import com.kauth.domain.port.SignInCounts
import com.kauth.domain.port.WorkspaceOverviewQuery
import org.jetbrains.exposed.v1.core.DoubleColumnType
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.IntegerColumnType
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

/** [WorkspaceOverviewQuery] as one tenant-scoped statement per call, with every value bound. */
class PostgresWorkspaceOverviewQuery : WorkspaceOverviewQuery {
    override fun signInCounts(
        tenantId: TenantId,
        since: Instant,
    ): SignInCounts {
        val completed = AuditEventSets.SIGN_IN_COMPLETED
        val failed = AuditEventSets.SIGN_IN_FAILURE
        val sql =
            """
            SELECT COUNT(*) FILTER (WHERE event_type IN (${marks(completed)})),
                COUNT(*) FILTER (WHERE event_type IN (${marks(failed)}))
            FROM audit_log
            WHERE tenant_id = ? AND created_at >= ? AND event_type IN (${marks(completed + failed)})
            """.trimIndent()
        val args =
            names(completed) + names(failed) +
                listOf(IntegerColumnType() to tenantId.value, timestamp(since)) +
                names(completed + failed)
        return transaction {
            exec(sql, args, StatementType.SELECT) { rs ->
                rs.next()
                SignInCounts(completed = rs.getLong(1), failed = rs.getLong(2))
            }
        } ?: SignInCounts(0, 0)
    }

    override fun worstFailureBurst(
        tenantId: TenantId,
        since: Instant,
        window: Duration,
        min: Int,
    ): FailureBurst? {
        val failed = AuditEventSets.SIGN_IN_FAILURE
        // Partitioned by the workspace's user, or by IP when the failure names none; RANGE takes peers at
        // the frame's ends, so a window includes both its start and every failure at its end instant.
        val sql =
            """
            SELECT who, is_ip, n, created_at FROM (
                SELECT COALESCE(u.username, a.ip_address) AS who, u.id IS NULL AS is_ip, a.created_at, a.id,
                    COUNT(*) OVER (
                        PARTITION BY u.id, CASE WHEN u.id IS NULL THEN a.ip_address END
                        ORDER BY a.created_at
                        RANGE BETWEEN make_interval(secs => ?) PRECEDING AND CURRENT ROW
                    ) AS n
                FROM audit_log a
                LEFT JOIN users u ON u.id = a.user_id AND u.tenant_id = ?
                WHERE a.tenant_id = ? AND a.created_at >= ? AND a.event_type IN (${marks(failed)})
                    AND (u.id IS NOT NULL OR a.ip_address IS NOT NULL)
            ) bursts
            WHERE n >= ?
            ORDER BY n DESC, created_at DESC, id DESC
            LIMIT 1
            """.trimIndent()
        val args =
            listOf(
                DoubleColumnType() to window.toNanos() / NANOS_PER_SECOND,
                IntegerColumnType() to tenantId.value,
                IntegerColumnType() to tenantId.value,
                timestamp(since),
            ) + names(failed) + listOf(IntegerColumnType() to min)
        return transaction {
            exec(sql, args, StatementType.SELECT) { rs ->
                if (!rs.next()) return@exec null
                FailureBurst(
                    who = rs.getString("who"),
                    isIp = rs.getBoolean("is_ip"),
                    count = rs.getInt("n"),
                    endedAt = rs.getObject("created_at", OffsetDateTime::class.java).toInstant(),
                )
            }
        }
    }

    override fun activeSessionUsers(
        tenantId: TenantId,
        now: Instant,
    ): Int {
        val sql =
            """
            SELECT COUNT(DISTINCT user_id) FROM sessions
            WHERE tenant_id = ? AND user_id IS NOT NULL AND revoked_at IS NULL AND expires_at > ?
            """.trimIndent()
        return transaction {
            exec(sql, listOf(IntegerColumnType() to tenantId.value, timestamp(now)), StatementType.SELECT) { rs ->
                rs.next()
                rs.getInt(1)
            }
        } ?: 0
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0

        fun marks(types: Set<AuditEventType>) = types.joinToString(", ") { "?" }

        fun names(types: Set<AuditEventType>): List<Pair<IColumnType<*>, Any?>> =
            types.map { VarCharColumnType() to it.name }

        fun timestamp(at: Instant): Pair<IColumnType<*>, Any?> =
            JavaOffsetDateTimeColumnType() to at.asStoredTimestamp()
    }
}
