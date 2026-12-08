package com.kauth.adapter.web.admin

import com.kauth.domain.port.AuditLogEntry

/** Consecutive identical events, newest [first] to oldest [last]. */
data class AuditLogGroup(
    val first: AuditLogEntry,
    val last: AuditLogEntry,
    val size: Int,
)

/**
 * Folds neighbours with the same type, user, application, IP address and attempted username into one group,
 * within [entries] only.
 */
fun groupConsecutive(entries: List<AuditLogEntry>): List<AuditLogGroup> {
    val groups = mutableListOf<AuditLogGroup>()
    entries.forEach { entry ->
        val open = groups.lastOrNull()
        if (open != null && sameEvent(open.first, entry)) {
            groups[groups.lastIndex] = open.copy(last = entry, size = open.size + 1)
        } else {
            groups += AuditLogGroup(first = entry, last = entry, size = 1)
        }
    }
    return groups
}

private fun sameEvent(
    a: AuditLogEntry,
    b: AuditLogEntry,
): Boolean =
    a.event.eventType == b.event.eventType &&
        a.event.userId == b.event.userId &&
        a.event.clientId == b.event.clientId &&
        a.event.ipAddress == b.event.ipAddress &&
        a.event.details["username"] == b.event.details["username"]
