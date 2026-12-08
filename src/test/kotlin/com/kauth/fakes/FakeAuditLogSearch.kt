package com.kauth.fakes

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.eventTypes
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogEntry
import com.kauth.domain.port.AuditLogFilter
import com.kauth.domain.port.AuditLogSearch
import com.kauth.domain.port.CappedCount
import com.kauth.domain.port.UserRepository

/**
 * [AuditLogSearch] over the events [recorded] elsewhere and those added by hand, with the user and application
 * fakes, in the order the database sorts.
 */
class FakeAuditLogSearch(
    private val users: UserRepository,
    private val apps: ApplicationRepository,
    private val recorded: () -> List<AuditEvent> = { emptyList() },
) : AuditLogSearch {
    private val store = mutableListOf<AuditEvent>()

    var searchCalls = 0
        private set
    var countCalls = 0
        private set

    /** The filter of the latest [search], for tests that check what a page asked for. */
    var lastFilter: AuditLogFilter? = null
        private set

    fun add(event: AuditEvent) {
        store += event
    }

    override fun search(
        tenantId: TenantId,
        filter: AuditLogFilter,
        limit: Int,
        offset: Int,
    ): List<AuditLogEntry> {
        searchCalls++
        lastFilter = filter
        // The later recorded wins a tie, as the database's id descending does.
        return matching(tenantId, filter)
            .withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<Entry>> { it.value.event.createdAt }.thenByDescending { it.index },
            ).map { it.value.toEntry() }
            .drop(offset)
            .take(limit)
    }

    override fun count(
        tenantId: TenantId,
        filter: AuditLogFilter,
        cap: Int,
    ): CappedCount {
        countCalls++
        val counted = matching(tenantId, filter).size.toLong()
        return CappedCount(minOf(counted, cap.toLong()), capped = counted > cap)
    }

    private class Entry(
        val event: AuditEvent,
        val username: String?,
        val email: String?,
        val clientId: String?,
        val appName: String?,
    ) {
        fun toEntry() = AuditLogEntry(event, username, appName, clientId)
    }

    private fun matching(
        tenantId: TenantId,
        filter: AuditLogFilter,
    ): List<Entry> {
        val types = filter.category?.eventTypes()
        val needle = filter.search?.takeIf { it.isNotEmpty() }?.lowercase()
        return (recorded() + store)
            .filter { it.tenantId == tenantId }
            .filter { types == null || it.eventType in types }
            .filter { filter.since == null || it.createdAt >= filter.since }
            .map { event ->
                val user = event.userId?.let { users.findById(it, tenantId) }
                val app = event.clientId?.let { apps.findById(it) }?.takeIf { it.tenantId == tenantId }
                Entry(event, user?.username, user?.email, app?.clientId, app?.name)
            }.filter { e ->
                needle == null ||
                    listOf(e.username, e.email, e.clientId, e.appName, e.event.ipAddress)
                        .any { it?.lowercase()?.contains(needle) == true }
            }
    }
}
