package com.kauth.adapter.persistence

import com.kauth.domain.model.MfaMethod
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.MfaCounts
import com.kauth.domain.port.MfaOverviewQuery
import com.kauth.domain.port.MfaUserFilter
import com.kauth.domain.port.MfaUserRow
import com.kauth.domain.service.MFA_ADMIN_ROLE_NAME
import org.jetbrains.exposed.v1.core.BooleanColumnType
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.IntegerColumnType
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.ResultSet
import java.time.OffsetDateTime

/** [MfaOverviewQuery] as one tenant-scoped statement per call. */
class PostgresMfaOverviewQuery : MfaOverviewQuery {
    override fun counts(
        tenantId: TenantId,
        passkeysCount: Boolean,
    ): MfaCounts =
        transaction {
            val sql =
                """
                WITH RECURSIVE $EFFECTIVE_ROLE_HOLDERS_CTE,
                facts AS ($FACTS)
                SELECT
                    COUNT(*),
                    COUNT(since),
                    COUNT(*) FILTER (WHERE passkeys > 0),
                    COUNT(*) FILTER (WHERE NOT protected),
                    COUNT(*) FILTER (WHERE enabled AND NOT protected AND id IN (SELECT user_id FROM holders)),
                    COUNT(*) FILTER (WHERE enabled AND NOT protected)
                FROM facts
                """.trimIndent()
            val args =
                listOf<Pair<IColumnType<*>, Any?>>(
                    IntegerColumnType() to tenantId.value,
                    VarCharColumnType() to MFA_ADMIN_ROLE_NAME,
                ) + factsArgs(tenantId, passkeysCount)
            exec(sql, args, StatementType.SELECT) { rs ->
                rs.next()
                MfaCounts(
                    total = rs.getInt(1),
                    authenticator = rs.getInt(2),
                    passkey = rs.getInt(3),
                    unprotected = rs.getInt(4),
                    affected = mapOf("optional" to 0, "required_admins" to rs.getInt(5), "required" to rs.getInt(6)),
                )
            } ?: MfaCounts.EMPTY
        }

    override fun page(
        tenantId: TenantId,
        filter: MfaUserFilter,
        passkeysCount: Boolean,
        limit: Int,
        offset: Int,
    ): List<MfaUserRow> =
        transaction {
            val where =
                when (filter) {
                    MfaUserFilter.ALL -> ""
                    MfaUserFilter.NONE -> "WHERE NOT protected"
                    MfaUserFilter.PROTECTED -> "WHERE protected"
                }
            val sql =
                """
                SELECT id, username, full_name, email, since, passkeys FROM ($FACTS) facts
                $where
                ORDER BY protected, username, id
                LIMIT ? OFFSET ?
                """.trimIndent()
            val args =
                factsArgs(tenantId, passkeysCount) +
                    listOf(IntegerColumnType() to limit, IntegerColumnType() to offset)
            exec(sql, args, StatementType.SELECT) { rs ->
                val rows = mutableListOf<MfaUserRow>()
                while (rs.next()) rows += rs.toRow()
                rows
            }.orEmpty()
        }

    private fun ResultSet.toRow() =
        MfaUserRow(
            userId = UserId(getInt("id")),
            username = getString("username"),
            fullName = getString("full_name"),
            email = getString("email"),
            authenticatorSince = getObject("since", OffsetDateTime::class.java)?.toInstant(),
            passkeyCount = getInt("passkeys"),
        )

    private fun factsArgs(
        tenantId: TenantId,
        passkeysCount: Boolean,
    ): List<Pair<IColumnType<*>, Any?>> =
        listOf(
            BooleanColumnType() to passkeysCount,
            IntegerColumnType() to tenantId.value,
            VarCharColumnType() to MfaMethod.TOTP.value,
            IntegerColumnType() to tenantId.value,
            IntegerColumnType() to tenantId.value,
        )

    private companion object {
        /**
         * One row per user of the workspace with their factors. Protected is what the sign-in gate
         * accepts: an active authenticator app, or a passkey when the first parameter is true.
         */
        const val FACTS = """
            SELECT u.id, u.username, u.full_name, u.email, u.enabled, a.since,
                COALESCE(p.n, 0) AS passkeys,
                (a.since IS NOT NULL OR (? AND COALESCE(p.n, 0) > 0)) AS protected
            FROM users u
            LEFT JOIN (
                SELECT user_id, MIN(COALESCE(verified_at, created_at)) AS since FROM mfa_enrollments
                WHERE tenant_id = ? AND method = ? AND verified AND enabled
                GROUP BY user_id
            ) a ON a.user_id = u.id
            LEFT JOIN (
                SELECT user_id, COUNT(*) AS n FROM webauthn_credentials WHERE tenant_id = ? GROUP BY user_id
            ) p ON p.user_id = u.id
            WHERE u.tenant_id = ?
        """
    }
}
