package com.kauth.adapter.persistence

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.AuditLogRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/**
 * Persistence adapter — read side of the audit log.
 *
 * Query-only (no writes). All writes go through [PostgresAuditLogAdapter].
 */
class PostgresAuditLogRepository : AuditLogRepository {
    override fun findByTenant(
        tenantId: TenantId,
        eventType: AuditEventType?,
        userId: UserId?,
        limit: Int,
        offset: Int,
    ): List<AuditEvent> =
        transaction {
            val query =
                AuditLogTable
                    .selectAll()
                    .where { AuditLogTable.tenantId eq tenantId.value }
            if (eventType != null) query.andWhere { AuditLogTable.eventType eq eventType.name }
            if (userId != null) query.andWhere { AuditLogTable.userId eq userId.value }
            query
                .orderBy(AuditLogTable.createdAt, SortOrder.DESC)
                .limit(limit)
                .offset(offset.toLong())
                .map { it.toAuditEvent() }
        }

    override fun countByTenant(
        tenantId: TenantId,
        eventType: AuditEventType?,
        userId: UserId?,
    ): Long =
        transaction {
            val query =
                AuditLogTable
                    .selectAll()
                    .where { AuditLogTable.tenantId eq tenantId.value }
            if (eventType != null) query.andWhere { AuditLogTable.eventType eq eventType.name }
            if (userId != null) query.andWhere { AuditLogTable.userId eq userId.value }
            query.count()
        }

    private fun ResultRow.toAuditEvent(): AuditEvent =
        AuditEvent(
            tenantId = this[AuditLogTable.tenantId]?.let { TenantId(it) },
            userId = this[AuditLogTable.userId]?.let { UserId(it) },
            clientId = this[AuditLogTable.clientId]?.let { ApplicationId(it) },
            eventType = auditEventTypeOf(this[AuditLogTable.eventType]),
            ipAddress = this[AuditLogTable.ipAddress],
            userAgent = this[AuditLogTable.userAgent],
            details = parseAuditDetails(this[AuditLogTable.details]),
            createdAt = this[AuditLogTable.createdAt].toInstant(),
        )
}

/** A stored type name this build does not know reads as [AuditEventType.UNKNOWN]. */
internal fun auditEventTypeOf(name: String): AuditEventType =
    runCatching { AuditEventType.valueOf(name) }.getOrDefault(AuditEventType.UNKNOWN)

internal fun parseAuditDetails(json: String?): Map<String, String> =
    json?.let {
        runCatching {
            val obj = Json.parseToJsonElement(it) as? JsonObject ?: return@runCatching emptyMap()
            obj.mapValues { (_, v) -> v.jsonPrimitive.content }
        }.getOrDefault(emptyMap())
    } ?: emptyMap()
