package com.kauth.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeleteTenantCommandTest {
    @Test
    fun `the slug and its confirmation are read from the arguments`() {
        assertEquals(
            DeleteTenantCommand.Args("acme-old", "acme-old"),
            DeleteTenantCommand.parse(listOf("acme-old", "--confirm=acme-old")),
        )
    }

    @Test
    fun `a missing slug or confirmation prints the usage instead`() {
        assertNull(DeleteTenantCommand.parse(emptyList()))
        assertNull(DeleteTenantCommand.parse(listOf("acme-old")))
        assertNull(DeleteTenantCommand.parse(listOf("--confirm=acme-old")))
    }

    @Test
    fun `a confirmation that differs is passed on, for the service to refuse`() {
        assertEquals("acme", DeleteTenantCommand.parse(listOf("acme-old", "--confirm=acme"))?.confirm)
    }
}
