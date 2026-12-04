package com.kauth.adapter.persistence

import com.kauth.domain.model.Application
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.TenantId
import com.kauth.infrastructure.DatabaseFactory
import com.kauth.infrastructure.EncryptionService
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The "Used by" query against a real database: one join, scoped to the workspace, skipping deleted apps. */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresResourceServerRepositoryIntegrationTest {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val tenants = PostgresTenantRepository(EncryptionService("test-secret-key-for-resource-server-it"))
    private val apps = PostgresApplicationRepository()
    private val apis = PostgresResourceServerRepository()

    @BeforeAll
    fun startDb() {
        postgres = PostgreSQLContainer("postgres:15-alpine")
        postgres.start()
        DatabaseFactory.init(url = postgres.jdbcUrl, user = postgres.username, password = postgres.password)
    }

    @AfterAll
    fun stopDb() {
        postgres.stop()
    }

    private fun app(
        tenantId: TenantId,
        clientId: String,
        name: String = clientId,
    ): Application =
        apps.create(
            tenantId = tenantId,
            clientId = clientId,
            name = name,
            description = null,
            accessType = "confidential",
            redirectUris = listOf("https://$clientId.example.com/cb"),
            grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
            clientSecretHash = "x",
            audience = null,
            consentRequired = false,
        )

    @Test
    fun `findAuthorizedApplications maps each API to its live applications in one workspace`() {
        val ws = tenants.create("used-by-ws", "Used by").id
        val other = tenants.create("used-by-other", "Other").id
        val orders = apis.create(ws, "https://orders.example.com", "Orders", null, listOf("read"))
        val billing = apis.create(ws, "https://billing.example.com", "Billing", null)
        val unused = apis.create(ws, "https://unused.example.com", "Unused", null)
        val foreignApi = apis.create(other, "https://orders.example.com", "Orders", null)
        val web = app(ws, "web", "Web shop")
        val admin = app(ws, "admin", "Admin panel")
        val gone = app(ws, "gone", "Gone")
        val foreignApp = app(other, "foreign")
        apis.setAuthorizedResources(web.id, listOf(orders.id!!, billing.id!!))
        apis.setAuthorizedResources(admin.id, listOf(orders.id!!))
        apis.setAuthorizedResources(gone.id, listOf(billing.id!!))
        apis.setAuthorizedResources(foreignApp.id, listOf(foreignApi.id!!))
        apps.softDelete(gone.id)

        val usedBy = apis.findAuthorizedApplications(ws)

        assertEquals(setOf(orders.id, billing.id), usedBy.keys)
        assertEquals(listOf("admin", "web"), usedBy.getValue(orders.id!!).map { it.clientId })
        assertEquals(listOf("Admin panel", "Web shop"), usedBy.getValue(orders.id!!).map { it.name })
        assertEquals(listOf(true, true), usedBy.getValue(orders.id!!).map { it.enabled })
        assertEquals(listOf(web.id), usedBy.getValue(billing.id!!).map { it.id })
        assertNull(usedBy[unused.id!!])
        assertEquals(
            listOf("foreign"),
            apis.findAuthorizedApplications(other).getValue(foreignApi.id!!).map { it.clientId },
        )
    }

    @Test
    fun `an authorized API with no allowed scopes has no findAllowedScopes entry`() {
        val ws = tenants.create("allowed-empty", "Allowed empty").id
        val bare = apis.create(ws, "https://bare.example.com", "Bare", null)
        val rs = apis.create(ws, "https://rs.example.com", "Rs", null, listOf("a"))
        val client = app(ws, "allowed-client")
        apis.setAuthorizedResources(client.id, listOf(bare.id!!, rs.id!!))
        apis.setAllowedScopes(client.id, rs.id!!, emptySet())

        val allowed = apis.findAllowedScopes(client.id)
        assertNull(allowed[bare.id!!])
        assertNull(allowed[rs.id!!])
    }

    @Test
    fun `findAuthorizedApplications is empty for a workspace with no authorizations`() {
        val ws = tenants.create("used-by-empty", "Empty").id
        apis.create(ws, "https://lonely.example.com", "Lonely", null)

        assertTrue(apis.findAuthorizedApplications(ws).isEmpty())
    }
}
