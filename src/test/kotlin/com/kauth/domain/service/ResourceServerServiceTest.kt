package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.ResourceServerId
import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeResourceServerRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourceServerServiceTest {
    private val tenant = TenantId(1)
    private val otherTenant = TenantId(2)
    private val apps = FakeApplicationRepository()
    private val repo = FakeResourceServerRepository(apps)
    private val audit = FakeAuditLogPort()
    private val service = ResourceServerService(repo, audit)

    private fun app(
        clientId: String,
        tenantId: TenantId = tenant,
        name: String = clientId,
    ): Application =
        apps.add(
            Application(
                id = ApplicationId(0),
                tenantId = tenantId,
                clientId = clientId,
                name = name,
                description = null,
                accessType = AccessType.CONFIDENTIAL,
                enabled = true,
            ),
        )

    private fun scopeError(result: ResourceServerResult<*>) =
        assertIs<ResourceServerError.InvalidScopes>(assertIs<ResourceServerResult.Failure>(result).error)

    private fun api(
        identifier: String = "https://orders.example.com",
        scopes: List<String> = listOf("read:orders", "write:orders"),
        tenantId: TenantId = tenant,
        enabled: Boolean = true,
    ): ResourceServer =
        repo.seed(
            ResourceServer(
                tenantId = tenantId,
                identifier = identifier,
                name = "Orders",
                scopes = scopes,
                enabled = enabled,
            ),
        )

    // --- create ---

    @Test
    fun `create records one ADMIN_API_CREATED with the identifier and scope count`() {
        val result = service.create(tenant, " https://orders.example.com ", "Orders", null, listOf("a", "b"))

        assertIs<ResourceServerResult.Success<ResourceServer>>(result)
        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_API_CREATED, event.eventType)
        assertEquals(tenant, event.tenantId)
        assertNull(event.userId)
        assertNull(event.clientId)
        assertEquals(mapOf("identifier" to "https://orders.example.com", "scopes" to "2"), event.details)
    }

    @Test
    fun `create refused by validation records nothing`() {
        service.create(tenant, "https://orders.example.com", "  ", null)
        service.create(tenant, "", "Orders", null)

        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `create with a taken identifier records nothing`() {
        api()

        val result = service.create(tenant, "https://orders.example.com", "Orders", null)

        assertIs<ResourceServerResult.Failure>(result)
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `create refuses invalid and repeated scopes, naming them, and records nothing`() {
        val result =
            service.create(tenant, "https://orders.example.com", "Orders", null, listOf("read", "bad\"x", "read"))

        val error = assertIs<ResourceServerError.InvalidScopes>(assertIs<ResourceServerResult.Failure>(result).error)
        assertEquals(listOf("bad\"x"), error.invalid)
        assertEquals(listOf("read"), error.duplicates)
        assertNull(repo.findByIdentifier(tenant, "https://orders.example.com"))
        assertTrue(audit.events.isEmpty())
    }

    // --- update ---

    @Test
    fun `update records one ADMIN_API_UPDATED`() {
        val rs = api()

        service.update(tenant, rs.id!!, "Orders v2", null, listOf("read:orders"))

        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_API_UPDATED, event.eventType)
        assertEquals(tenant, event.tenantId)
        assertEquals(mapOf("identifier" to "https://orders.example.com", "scopes" to "1"), event.details)
    }

    @Test
    fun `update that changes nothing records nothing`() {
        val rs = api()

        val result = service.update(tenant, rs.id!!, "Orders", null, rs.scopes)

        assertIs<ResourceServerResult.Success<ResourceServer>>(result)
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `update refuses a new invalid or repeated scope and changes nothing`() {
        val rs = api()

        val invalid = service.update(tenant, rs.id!!, "Orders", null, listOf("read:orders", "über"))
        val repeated = service.update(tenant, rs.id!!, "Orders", null, listOf("read:orders", "read:orders"))

        assertEquals(
            listOf("über"),
            (assertIs<ResourceServerResult.Failure>(invalid).error as ResourceServerError.InvalidScopes).invalid,
        )
        assertEquals(
            listOf("read:orders"),
            (assertIs<ResourceServerResult.Failure>(repeated).error as ResourceServerError.InvalidScopes).duplicates,
        )
        assertEquals(rs.scopes, repo.findById(tenant, rs.id!!)!!.scopes)
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `update keeps a scope the API already declares even when it is not a scope token`() {
        val rs = api(scopes = listOf("legacy scope"))

        val result = service.update(tenant, rs.id!!, "Orders v2", null, listOf("legacy scope"))

        assertIs<ResourceServerResult.Success<ResourceServer>>(result)
    }

    @Test
    fun `a new scope longer than 255 characters is refused`() {
        val long = "a".repeat(MAX_SCOPE_LENGTH + 1)

        val result = service.create(tenant, "https://orders.example.com", "Orders", null, listOf(long))

        assertEquals(listOf(long), scopeError(result).invalid)
    }

    @Test
    fun `a save past 100 scopes is refused, but a longer existing list keeps saving while it adds none`() {
        val hundred = (1..MAX_SCOPES_PER_API).map { "s$it" }
        val big = api(scopes = (1..105).map { "s$it" })
        val full = api(identifier = "https://full.example.com", scopes = hundred)

        val create = service.create(tenant, "https://new.example.com", "New", null, hundred + "extra")
        val shrink = service.update(tenant, big.id!!, "Orders", null, big.scopes.dropLast(1))
        val swap = service.update(tenant, big.id!!, "Orders", null, big.scopes.dropLast(2) + "new")
        val grow = service.update(tenant, full.id!!, "Orders", null, hundred + "extra")

        assertTrue(scopeError(create).tooMany)
        assertIs<ResourceServerResult.Success<ResourceServer>>(shrink)
        assertTrue(scopeError(swap).tooMany)
        assertTrue(scopeError(grow).tooMany)
    }

    @Test
    fun `update of a missing or another workspace's API records nothing`() {
        val foreign = api(tenantId = otherTenant)

        assertIs<ResourceServerResult.Failure>(service.update(tenant, ResourceServerId(999), "X", null))
        assertIs<ResourceServerResult.Failure>(service.update(tenant, foreign.id!!, "X", null))
        assertIs<ResourceServerResult.Failure>(service.update(tenant, api(identifier = "https://b").id!!, " ", null))
        assertTrue(audit.events.isEmpty())
    }

    // --- setEnabled ---

    @Test
    fun `disable then enable records one event each`() {
        val rs = api()

        service.setEnabled(tenant, rs.id!!, false)
        service.setEnabled(tenant, rs.id!!, true)

        assertEquals(
            listOf(AuditEventType.ADMIN_API_DISABLED, AuditEventType.ADMIN_API_ENABLED),
            audit.events.map { it.eventType },
        )
        assertEquals("https://orders.example.com", audit.events.first().details["identifier"])
    }

    @Test
    fun `enabling an enabled API or disabling a disabled one records nothing`() {
        val on = api()
        val off = api(identifier = "https://off.example.com", enabled = false)

        assertIs<ResourceServerResult.Success<Unit>>(service.setEnabled(tenant, on.id!!, true))
        assertIs<ResourceServerResult.Success<Unit>>(service.setEnabled(tenant, off.id!!, false))
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `setEnabled on a missing API records nothing`() {
        assertIs<ResourceServerResult.Failure>(service.setEnabled(tenant, ResourceServerId(42), false))
        assertTrue(audit.events.isEmpty())
    }

    // --- delete ---

    @Test
    fun `delete records one ADMIN_API_DELETED`() {
        val rs = api()

        service.delete(tenant, rs.id!!)

        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_API_DELETED, event.eventType)
        assertEquals(tenant, event.tenantId)
        assertEquals("https://orders.example.com", event.details["identifier"])
    }

    @Test
    fun `delete of a missing or another workspace's API records nothing`() {
        val foreign = api(tenantId = otherTenant)

        assertIs<ResourceServerResult.Failure>(service.delete(tenant, ResourceServerId(42)))
        assertIs<ResourceServerResult.Failure>(service.delete(tenant, foreign.id!!))
        assertTrue(audit.events.isEmpty())
    }

    // --- authorizations ---

    @Test
    fun `setAuthorized records one ADMIN_CLIENT_APIS_UPDATED with the client id`() {
        val client = app("orders-web")
        val rs = api()

        service.setAuthorized(client, listOf(rs.id!!))

        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_CLIENT_APIS_UPDATED, event.eventType)
        assertEquals(tenant, event.tenantId)
        assertEquals(client.id, event.clientId)
        assertNull(event.userId)
        assertEquals(
            mapOf("clientId" to "orders-web", "apis" to "1", "added" to "https://orders.example.com", "removed" to ""),
            event.details,
        )
    }

    @Test
    fun `setAuthorized lists the APIs added and removed`() {
        val client = app("orders-web")
        val orders = api()
        val billing = api(identifier = "https://billing.example.com")
        val crm = api(identifier = "https://crm.example.com")
        service.setAuthorized(client, listOf(orders.id!!, billing.id!!))
        audit.clear()

        service.setAuthorized(client, listOf(orders.id!!, crm.id!!))

        val details = audit.events.single().details
        assertEquals("2", details["apis"])
        assertEquals("https://crm.example.com", details["added"])
        assertEquals("https://billing.example.com", details["removed"])
    }

    @Test
    fun `setAuthorized caps the listed identifiers at twenty`() {
        val client = app("orders-web")
        val many = (1..25).map { api(identifier = "https://api-%02d.example.com".format(it)).id!! }

        service.setAuthorized(client, many)

        val added =
            audit.events
                .single()
                .details
                .getValue("added")
                .split(",")
        assertEquals(20, added.size)
        assertEquals("https://api-01.example.com", added.first())
        assertEquals("25", audit.events.single().details["apis"])
    }

    @Test
    fun `setAuthorized with the same set records nothing`() {
        val client = app("orders-web")
        val rs = api()
        service.setAuthorized(client, listOf(rs.id!!))
        audit.clear()

        assertIs<ResourceServerResult.Success<Unit>>(service.setAuthorized(client, listOf(rs.id!!)))
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `setAuthorized refused for another workspace's API records nothing`() {
        val client = app("orders-web")
        val foreign = api(tenantId = otherTenant)

        val result = service.setAuthorized(client, listOf(foreign.id!!))

        assertEquals(ResourceServerResult.Failure(ResourceServerError.CrossTenant), result)
        assertTrue(repo.listAuthorizedFor(client.id).isEmpty())
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `setAllowedScopes records the API identifier and scope count`() {
        val client = app("orders-web")
        val rs = api()
        service.setAuthorized(client, listOf(rs.id!!))
        audit.clear()

        service.setAllowedScopes(client, rs.id!!, setOf("read:orders"))

        val event = audit.events.single()
        assertEquals(AuditEventType.ADMIN_CLIENT_APIS_UPDATED, event.eventType)
        assertEquals(client.id, event.clientId)
        assertEquals(
            mapOf("clientId" to "orders-web", "identifier" to "https://orders.example.com", "scopes" to "1"),
            event.details,
        )
    }

    @Test
    fun `setAllowedScopes with the current scopes records nothing`() {
        val client = app("orders-web")
        val rs = api()
        service.setAuthorized(client, listOf(rs.id!!))
        audit.clear()

        // Authorizing seeds every declared scope, so choosing them all again is no change.
        service.setAllowedScopes(client, rs.id!!, rs.scopes.toSet())

        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `saving no scopes for an API that declares none records nothing`() {
        val client = app("orders-web")
        val bare = api(scopes = emptyList())
        service.setAuthorized(client, listOf(bare.id!!))
        audit.clear()

        assertIs<ResourceServerResult.Success<Unit>>(service.setAllowedScopes(client, bare.id!!, emptySet()))
        assertTrue(audit.events.isEmpty())
    }

    @Test
    fun `clearing every scope records once, and saving none again records nothing`() {
        val client = app("orders-web")
        val rs = api()
        service.setAuthorized(client, listOf(rs.id!!))
        audit.clear()

        service.setAllowedScopes(client, rs.id!!, emptySet())
        service.setAllowedScopes(client, rs.id!!, emptySet())

        assertEquals(1, audit.countOf(AuditEventType.ADMIN_CLIENT_APIS_UPDATED))
    }

    @Test
    fun `setAllowedScopes refused records nothing`() {
        val client = app("orders-web")
        val rs = api()
        val unauthorized = api(identifier = "https://billing.example.com")
        service.setAuthorized(client, listOf(rs.id!!))
        audit.clear()

        assertEquals(
            ResourceServerResult.Failure(ResourceServerError.UndeclaredScope(setOf("admin"))),
            service.setAllowedScopes(client, rs.id!!, setOf("admin")),
        )
        assertIs<ResourceServerResult.Failure>(service.setAllowedScopes(client, unauthorized.id!!, emptySet()))
        assertIs<ResourceServerResult.Failure>(service.setAllowedScopes(client, ResourceServerId(99), emptySet()))
        assertTrue(audit.events.isEmpty())
    }

    // --- used by ---

    @Test
    fun `usedBy maps each API to the applications authorized for it, by name, in this workspace only`() {
        val orders = api()
        val billing = api(identifier = "https://billing.example.com")
        val unused = api(identifier = "https://unused.example.com")
        val web = app("web", name = "Web shop")
        val admin = app("admin", name = "Admin panel")
        val foreignApp = app("foreign", tenantId = otherTenant)
        val foreignApi = api(identifier = "https://orders.example.com", tenantId = otherTenant)
        service.setAuthorized(web, listOf(orders.id!!, billing.id!!))
        service.setAuthorized(admin, listOf(orders.id!!))
        service.setAuthorized(foreignApp, listOf(foreignApi.id!!))

        val usedBy = service.usedBy(tenant)

        assertEquals(setOf(orders.id, billing.id), usedBy.keys)
        assertEquals(listOf("admin", "web"), usedBy.getValue(orders.id!!).map { it.clientId })
        assertEquals(listOf("Web shop"), usedBy.getValue(billing.id!!).map { it.name })
        assertNull(usedBy[unused.id!!])
        assertEquals(setOf(foreignApi.id), service.usedBy(otherTenant).keys)
    }

    @Test
    fun `usedBy leaves out a deleted application`() {
        val orders = api()
        val gone = app("gone")
        service.setAuthorized(gone, listOf(orders.id!!))
        apps.softDelete(gone.id)

        assertTrue(service.usedBy(tenant).isEmpty())
    }
}
