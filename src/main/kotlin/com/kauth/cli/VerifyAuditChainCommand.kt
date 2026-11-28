package com.kauth.cli

import com.kauth.adapter.persistence.AuditLogTable
import com.kauth.adapter.persistence.TenantsTable
import com.kauth.adapter.persistence.serializeAuditDetails
import com.kauth.config.DbConfig
import com.kauth.infrastructure.AuditChainHasher
import com.kauth.infrastructure.DatabaseFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.system.exitProcess

object VerifyAuditChainCommand {
    fun execute(args: List<String>) {
        val tenantSlug = parseArg(args, "--tenant")
        val fromId = parseArg(args, "--from-id")?.toIntOrNull()
        val quiet = "--quiet" in args

        val secretKey = System.getenv("KAUTH_SECRET_KEY")
        if (secretKey == null) {
            System.err.println("KAUTH_SECRET_KEY is required")
            exitProcess(2)
        }

        val hasher = AuditChainHasher(secretKey)
        val dbConfig = DbConfig.load()
        DatabaseFactory.connectOnly(dbConfig)

        val exit =
            transaction {
                runVerification(hasher, tenantSlug, fromId, quiet)
            }

        exitProcess(exit)
    }

    internal fun runVerification(
        hasher: AuditChainHasher,
        tenantSlug: String?,
        fromId: Int?,
        quiet: Boolean,
    ): Int {
        val tenantIds: List<Int?> =
            if (tenantSlug != null) {
                val id =
                    TenantsTable
                        .selectAll()
                        .where { TenantsTable.slug eq tenantSlug }
                        .firstOrNull()
                        ?.get(TenantsTable.id)
                if (id == null) {
                    System.err.println("Tenant not found: $tenantSlug")
                    return 2
                }
                listOf(id)
            } else {
                AuditLogTable
                    .select(AuditLogTable.tenantId)
                    .groupBy(AuditLogTable.tenantId)
                    .map { it[AuditLogTable.tenantId] }
            }

        if (tenantIds.isEmpty()) {
            if (!quiet) println("No audit_log rows found.")
            return 2
        }

        var anyDivergence = false

        for (tid in tenantIds) {
            val diverged = verifyTenant(hasher, tid, fromId, quiet)
            if (diverged) anyDivergence = true
        }

        if (!anyDivergence && !quiet) println("Chain OK")
        return if (anyDivergence) 1 else 0
    }

    internal fun verifyTenant(
        hasher: AuditChainHasher,
        tenantId: Int?,
        fromId: Int?,
        quiet: Boolean,
    ): Boolean {
        val label = tenantId?.toString() ?: "system"
        var previousHash: ByteArray? = null
        var diverged = false

        val query =
            AuditLogTable
                .selectAll()
                .where {
                    if (tenantId == null) AuditLogTable.tenantId.isNull() else AuditLogTable.tenantId eq tenantId
                }.orderBy(AuditLogTable.id, SortOrder.ASC)

        if (fromId != null) {
            query.andWhere { AuditLogTable.id greaterEq fromId }
        }

        var rowCount = 0
        var legacyRows = 0
        for (row in query) {
            rowCount++
            val id = row[AuditLogTable.id]
            val storedRowHash = row[AuditLogTable.rowHash]

            if (storedRowHash == null) {
                if (!quiet) println("tenant=$label id=$id: pre-chain (no row_hash, skipped)")
                previousHash = null
                continue
            }

            val storedPrevHash = row[AuditLogTable.prevHash]

            if (previousHash != null && !storedPrevHash.contentEquals(previousHash)) {
                System.err.println("CHAIN BREAK at tenant=$label id=$id: prev_hash mismatch")
                diverged = true
                break
            }

            val check =
                checkRow(
                    hasher,
                    StoredAuditRow(
                        id = id,
                        tenantId = row[AuditLogTable.tenantId],
                        userId = row[AuditLogTable.userId],
                        clientId = row[AuditLogTable.clientId],
                        eventType = row[AuditLogTable.eventType],
                        ipAddress = row[AuditLogTable.ipAddress],
                        userAgent = row[AuditLogTable.userAgent],
                        createdAt = row[AuditLogTable.createdAt],
                        details = row[AuditLogTable.details],
                        prevHash = storedPrevHash,
                        rowHash = storedRowHash,
                    ),
                )

            if (check == RowCheck.MISMATCH) {
                System.err.println("TAMPERED at tenant=$label id=$id: row_hash mismatch")
                diverged = true
                break
            }
            if (check == RowCheck.MATCH_LEGACY_PRECISION) legacyRows++

            previousHash = storedRowHash
        }

        if (!quiet) printSummary(label, rowCount, legacyRows)
        return diverged
    }

    private fun printSummary(
        label: String,
        rowCount: Int,
        legacyRows: Int,
    ) {
        if (rowCount == 0) println("tenant=$label: no rows")
        if (legacyRows > 0) {
            println("tenant=$label: $legacyRows rows written before 1.33.0 verified against their nanosecond timestamp")
        }
    }

    internal data class StoredAuditRow(
        val id: Int,
        val tenantId: Int?,
        val userId: Int?,
        val clientId: Int?,
        val eventType: String,
        val ipAddress: String?,
        val userAgent: String?,
        val createdAt: OffsetDateTime,
        val details: String?,
        val prevHash: ByteArray?,
        val rowHash: ByteArray,
    )

    internal enum class RowCheck { MATCH, MATCH_LEGACY_PRECISION, MISMATCH }

    /**
     * Recomputes a row's hash from what Postgres returns. Before 1.33.0 the writer hashed the JVM
     * clock, which on Linux carries nanoseconds that `timestamptz` drops, so a row that doesn't match
     * as stored is retried with each sub-microsecond value it could have had.
     */
    internal fun checkRow(
        hasher: AuditChainHasher,
        row: StoredAuditRow,
    ): RowCheck {
        val createdAt = row.createdAt.withOffsetSameInstant(ZoneOffset.UTC)
        val details = canonicalDetails(row.details)
        val mac = hasher.newMac()
        val template =
            hasher.template(
                id = row.id,
                tenantId = row.tenantId,
                userId = row.userId,
                clientId = row.clientId,
                eventType = row.eventType,
                ipAddress = row.ipAddress,
                userAgent = row.userAgent,
                detailsJson = details,
                prevHash = row.prevHash,
            )

        fun matches(at: OffsetDateTime): Boolean = MessageDigest.isEqual(mac.doFinal(template.at(at)), row.rowHash)

        return when {
            matches(createdAt) -> RowCheck.MATCH
            LEGACY_NANO_OFFSETS.any { matches(createdAt.plusNanos(it)) } -> RowCheck.MATCH_LEGACY_PRECISION
            else -> RowCheck.MISMATCH
        }
    }

    // The driver rounds or truncates to the microsecond, so the lost part lies within ±999 ns.
    // Nearest first: a rounded value is usually found in a few hundred tries.
    private val LEGACY_NANO_OFFSETS: List<Long> = (1L..999L).flatMap { listOf(it, -it) }

    /** The details exactly as the writer serialized them; Postgres returns jsonb re-spaced and re-ordered. */
    internal fun canonicalDetails(stored: String?): String? {
        if (stored == null) return null
        val obj = runCatching { Json.parseToJsonElement(stored).jsonObject }.getOrNull() ?: return stored
        val values =
            obj.mapValues { (_, v) ->
                (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return stored
            }
        return serializeAuditDetails(values) ?: stored
    }

    private fun parseArg(
        args: List<String>,
        prefix: String,
    ): String? =
        args.firstNotNullOfOrNull { arg ->
            if (arg.startsWith("$prefix=")) arg.removePrefix("$prefix=").takeIf { it.isNotBlank() } else null
        }
}
