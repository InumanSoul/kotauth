package com.kauth.adapter.persistence

import com.kauth.domain.model.AuditEventType
import kotlin.test.Test
import kotlin.test.assertEquals

class AuditEventTypeOfTest {
    @Test
    fun `a stored type this build doesn't know reads as unknown, not a sign-in`() {
        assertEquals(AuditEventType.UNKNOWN, auditEventTypeOf("SOME_FUTURE_EVENT"))
        assertEquals(AuditEventType.UNKNOWN, auditEventTypeOf(""))
    }

    @Test
    fun `every known type reads as itself`() {
        AuditEventType.entries.forEach { assertEquals(it, auditEventTypeOf(it.name)) }
    }
}
