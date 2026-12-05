package com.kauth.domain.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScopeTokenValidatorTest {
    @Test
    fun `printable ASCII without space, quote or backslash is a scope token`() {
        listOf("read", "read:orders", "api://orders/read", "a.b_c-d", "!#[]~*").forEach {
            assertTrue(isValidScopeToken(it), it)
        }
    }

    @Test
    fun `empty, spaced, quoted, backslashed and non-ASCII scopes are not`() {
        listOf("", "read orders", "read\"x", "read\\x", "lectura:catálogo", "tab\there").forEach {
            assertFalse(isValidScopeToken(it), it)
        }
    }

    @Test
    fun `duplicateScopes names each repeat once`() {
        assertEquals(listOf("a", "b"), duplicateScopes(listOf("a", "b", "a", "b", "a", "c")))
        assertEquals(emptyList(), duplicateScopes(listOf("a", "b")))
    }
}
