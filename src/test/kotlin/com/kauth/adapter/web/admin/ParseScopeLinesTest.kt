package com.kauth.adapter.web.admin

import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.TenantId
import kotlin.test.Test
import kotlin.test.assertEquals

class ParseScopeLinesTest {
    @Test
    fun `text after a scope on its line is that scope's consent text`() {
        val (scopes, descriptions) =
            parseScopeLines("read:orders   See your orders\n\nwrite:orders\nadmin\tFull access")

        assertEquals(listOf("read:orders", "write:orders", "admin"), scopes)
        assertEquals(mapOf("read:orders" to "See your orders", "admin" to "Full access"), descriptions)
    }

    @Test
    fun `a repeated scope is kept so the service can refuse it`() {
        val (scopes, _) = parseScopeLines("read:orders\n  read:orders again")

        assertEquals(listOf("read:orders", "read:orders"), scopes)
    }

    @Test
    fun `no input declares nothing`() {
        assertEquals(emptyList<String>() to emptyMap(), parseScopeLines(null))
    }

    @Test
    fun `a stored API's text parses back to the same scopes and descriptions`() {
        val api =
            ResourceServer(
                tenantId = TenantId(1),
                identifier = "orders-api",
                name = "Orders",
                scopes = listOf("read:orders", "write:orders"),
                scopeDescriptions = mapOf("read:orders" to "See your orders"),
            )

        val text = scopeLines(api)

        assertEquals("read:orders See your orders\nwrite:orders", text)
        assertEquals(api.scopes to api.scopeDescriptions, parseScopeLines(text))
    }
}
