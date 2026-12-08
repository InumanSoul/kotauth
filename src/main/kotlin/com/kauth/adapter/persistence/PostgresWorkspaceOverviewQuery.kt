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
        // Each failure counts once for its workspace user and once for its IP; on a tie the user wins. RANGE takes
        // peers at the frame's ends, so a window includes both its start and every failure at its end instant.
        val sql =
            """
            WITH failures AS (
                SELECT id, user_id, ip_address, created_at FROM audit_log
                WHERE tenant_id = ? AND created_at >= ? AND event_type IN (${marks(failed)})
            )
            SELECT who, is_ip, n, created_at FROM (
                SELECT u.username AS who, false AS is_ip, f.created_at, f.id,
                    COUNT(*) OVER (
                        PARTITION BY u.id ORDER BY f.created_at
                        RANGE BETWEEN make_interval(secs => ?) PRECEDING AND CURRENT ROW
                    ) AS n
                FROM failures f
                JOIN users u ON u.id = f.user_id AND u.tenant_id = ?
                UNION ALL
                SELECT f.ip_address, true, f.created_at, f.id,
                    COUNT(*) OVER (
                        PARTITION BY f.ip_address ORDER BY f.created_at
                        RANGE BETWEEN make_interval(secs => ?) PRECEDING AND CURRENT ROW
                    )
                FROM failures f
                WHERE f.ip_address IS NOT NULL
            ) bursts
            WHERE n >= ?
            ORDER BY n DESC, created_at DESC, id DESC, is_ip
            LIMIT 1
            """.trimIndent()
        val seconds = DoubleColumnType() to window.toNanos() / NANOS_PER_SECOND
        val args =
            listOf(IntegerColumnType() to tenantId.value, timestamp(since)) + names(failed) +
                listOf(seconds, IntegerColumnType() to tenantId.value, seconds, IntegerColumnType() to min)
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

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0

        fun marks(types: Set<AuditEventType>) = types.joinToString(", ") { "?" }

        fun names(types: Set<AuditEventType>): List<Pair<IColumnType<*>, Any?>> =
            types.map { VarCharColumnType() to it.name }

        fun timestamp(at: Instant): Pair<IColumnType<*>, Any?> =
            JavaOffsetDateTimeColumnType() to at.asStoredTimestamp()
    }
}
