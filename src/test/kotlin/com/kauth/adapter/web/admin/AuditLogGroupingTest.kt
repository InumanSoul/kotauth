package com.kauth.adapter.web.admin

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.AuditLogEntry
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AuditLogGroupingTest {
    private val base = Instant.parse("2026-12-03T18:50:27Z")

    private fun entry(
        type: AuditEventType = AuditEventType.EMAIL_OTP_REJECTED,
        user: Int? = null,
        client: Int? = null,
        ip: String? = "192.168.65.1",
        secondsAgo: Long = 0,
        details: Map<String, String> = emptyMap(),
    ) = AuditLogEntry(
        event =
            AuditEvent(
                tenantId = TenantId(2),
                userId = user?.let(::UserId),
                clientId = client?.let(::ApplicationId),
                eventType = type,
                ipAddress = ip,
                userAgent = null,
                details = details,
                createdAt = base.minusSeconds(secondsAgo),
            ),
        username = null,
        applicationName = null,
        applicationClientId = null,
    )

    @Test
    fun `11 identical events in a row become one group of 11`() {
        val groups = groupConsecutive(List(11) { entry(secondsAgo = it.toLong()) })

        val group = groups.single()
        assertEquals(11, group.size)
        assertEquals(base, group.first.event.createdAt)
        assertEquals(base.minusSeconds(10), group.last.event.createdAt)
    }

    @Test
    fun `failures from one IP for different usernames do not group`() {
        val groups =
            groupConsecutive(
                listOf(
                    entry(type = AuditEventType.LOGIN_FAILED, details = mapOf("username" to "alice")),
                    entry(type = AuditEventType.LOGIN_FAILED, details = mapOf("username" to "bob")),
                    entry(type = AuditEventType.LOGIN_FAILED, details = mapOf("username" to "bob")),
                ),
            )

        assertEquals(listOf(1, 2), groups.map { it.size })
    }

    @Test
    fun `the same change with different details does not group`() {
        val groups =
            groupConsecutive(
                listOf(
                    entry(type = AuditEventType.ADMIN_ROLE_ASSIGNED, user = 1, details = mapOf("roleName" to "user")),
                    entry(
                        type = AuditEventType.ADMIN_ROLE_ASSIGNED,
                        user = 1,
                        details = mapOf("roleName" to "developer"),
                    ),
                ),
            )

        assertEquals(listOf(1, 1), groups.map { it.size })
    }

    @Test
    fun `an event in between splits the group`() {
        val groups =
            groupConsecutive(
                listOf(
                    entry(),
                    entry(),
                    entry(type = AuditEventType.LOGIN_SUCCESS),
                    entry(),
                ),
            )

        assertEquals(listOf(2, 1, 1), groups.map { it.size })
    }

    @Test
    fun `the same type for different IPs does not group`() {
        val groups = groupConsecutive(listOf(entry(ip = "10.0.0.1"), entry(ip = "10.0.0.2")))

        assertEquals(2, groups.size)
    }

    @Test
    fun `a different user or application does not group`() {
        assertEquals(2, groupConsecutive(listOf(entry(user = 1), entry(user = 2))).size)
        assertEquals(2, groupConsecutive(listOf(entry(client = 1), entry(client = 2))).size)
    }

    @Test
    fun `no entries make no groups`() {
        assertTrue(groupConsecutive(emptyList()).isEmpty())
    }
}
