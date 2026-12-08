package com.kauth.domain.port

import com.kauth.domain.model.AuditCategory
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.TenantId
import java.time.Instant

/**
 * What the Logs page asks of a workspace's audit log. [search] matches, case-insensitively and literally,
 * the username, email, application client id or name, or IP address of an event.
 */
data class AuditLogFilter(
    val category: AuditCategory? = null,
    val search: String? = null,
    val since: Instant? = null,
)

/** An audit event with the names of whom and what it was about; null when the user or application is gone. */
data class AuditLogEntry(
    val event: AuditEvent,
    val username: String?,
    val applicationName: String?,
    val applicationClientId: String?,
)

/** Pages and counts a workspace's audit log in the database, one statement each. */
interface AuditLogSearch {
    /** Newest first; events at the same instant, the later recorded first. */
    fun search(
        tenantId: TenantId,
        filter: AuditLogFilter,
        limit: Int,
        offset: Int,
    ): List<AuditLogEntry>

    fun count(
        tenantId: TenantId,
        filter: AuditLogFilter,
    ): Long
}
