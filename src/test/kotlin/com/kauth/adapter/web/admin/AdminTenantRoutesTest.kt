package com.kauth.adapter.web.admin

import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.service.ApiKeyBootstrapService
import com.kauth.domain.service.ApiKeyResult
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.WorkspaceCreationService
import com.kauth.domain.service.WorkspaceDeletionService
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.domain.util.sha256Hex
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantKeyRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTransactionRunner
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.ApiKeyPrincipal
import com.kauth.infrastructure.KeyProvisioningService
import com.kauth.infrastructure.PortalClientProvisioning
import com.kauth.infrastructure.TenantProvisioner
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdminTenantRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val appRepo = FakeApplicationRepository()
    private val roleRepo = FakeRoleRepository()
    private val tenantKeys = FakeTenantKeyRepository()
    private val audit = FakeAuditLogPort()
    private val sessions = FakeSessionRepository()
    private val apiKeyRepo = FakeApiKeyRepository()
    private val apiKeyService = ApiKeyService(apiKeyRepository = apiKeyRepo, tenantRepository = tenantRepo)
    private val apiKeyBootstrap = ApiKeyBootstrapService(apiKeyRepo, tenantRepo)

    private val master = Tenant(TenantId(1), "master", "Master", issuerUrl = null, theme = TenantTheme.DEFAULT)
    private val acme = Tenant(TenantId(2), "acme", "Acme", issuerUrl = null, theme = TenantTheme.DEFAULT)

    private var writeKey = ""
    private var importOnlyKey = ""
    private var nonMasterKey = ""

    @BeforeTest
    fun setup() {
        tenantRepo.add(master)
        tenantRepo.add(acme)
        writeKey = key(master.id, listOf(ApiScope.TENANTS_WRITE))
        importOnlyKey = key(master.id, listOf(ApiScope.TENANTS_IMPORT))
        nonMasterKey = key(acme.id, listOf(ApiScope.TENANTS_WRITE))
    }

    private fun key(
        tenantId: TenantId,
        scopes: List<String>,
    ): String {
        val created = apiKeyService.create(tenantId = tenantId, name = "k-${scopes.joinToString()}", scopes = scopes)
        return (created as ApiKeyResult.Success).value.rawKey
    }

    private fun ApplicationTestBuilder.installApp() {
        val workspaceSettings = WorkspaceSettingsService(tenantRepo, audit)
        val roleGroups =
            RoleGroupService(roleRepo, FakeGroupRepository(), tenantRepo, FakeUserRepository(), appRepo, audit)
        val creation =
            WorkspaceCreationService(
                workspaceSettingsService = workspaceSettings,
                roleGroupService = roleGroups,
                tenantProvisioning =
                    TenantProvisioner(
                        KeyProvisioningService(tenantRepo, tenantKeys),
                        PortalClientProvisioning(tenantRepo, appRepo, baseUrl = "https://auth.example"),
                        apiKeyBootstrap,
                    ),
                transactionRunner = FakeTransactionRunner.passThrough(),
            )
        application {
            install(ContentNegotiation) { json() }
            install(Authentication) {
                bearer("api-key") {
                    authenticate { c ->
                        if (c.token.startsWith("kauth_")) ApiKeyPrincipal(rawToken = c.token) else null
                    }
                }
            }
            val deletion =
                WorkspaceDeletionService(
                    tenantRepository = tenantRepo,
                    sessionRepository = sessions,
                    auditLog = audit,
                    transactionRunner = FakeTransactionRunner.passThrough(),
                )
            routing { adminTenantRoutes(apiKeyService, tenantRepo, creation, deletion) }
        }
    }

    private suspend fun ApplicationTestBuilder.createTenant(
        body: String,
        bearer: String? = writeKey,
    ): HttpResponse =
        client.post("/admin/api/v1/tenants") {
            bearer?.let { bearerAuth(it) }
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    @Test
    fun `a master key with tenants write creates a usable workspace`() =
        testApplication {
            installApp()

            val response =
                createTenant(
                    """{"slug":"orders","displayName":"Orders","registrationEnabled":false,""" +
                        """"emailVerificationRequired":true}""",
                )

            assertEquals(HttpStatusCode.Created, response.status)
            val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("orders", body["slug"]!!.jsonPrimitive.content)
            assertFalse(body["registrationEnabled"]!!.jsonPrimitive.boolean)
            val created = assertNotNull(tenantRepo.findBySlug("orders"))
            assertNotNull(tenantKeys.findActiveKey(created.id), "must sign tokens without a restart")
            assertNotNull(appRepo.findByClientId(created.id, PortalClientProvisioning.PORTAL_CLIENT_ID))
            assertEquals(setOf("admin", "user"), roleRepo.findByTenantId(created.id).map { it.name }.toSet())
            val events = audit.events.filter { it.eventType.name.startsWith("ADMIN_") }
            assertTrue(events.isNotEmpty())
            events.forEach { assertEquals("k-tenants:write", it.details["apiKeyName"], "${it.eventType}") }
        }

    @Test
    fun `a bootstrap key waiting for the workspace works as soon as it is created`() =
        testApplication {
            val rawKey = "kauth_orders_provisioner-secret"
            apiKeyBootstrap.ensureBootstrapped(
                listOf(
                    ApiKeyBootstrapService.Entry(
                        tenantSlug = "orders",
                        name = "orders-provisioner",
                        scopes = listOf(ApiScope.WORKSPACE_WRITE),
                        keyHash = sha256Hex(rawKey),
                        awaitTenant = true,
                    ),
                ),
            )
            installApp()

            assertEquals(HttpStatusCode.Created, createTenant("""{"slug":"orders","displayName":"Orders"}""").status)

            val orders = assertNotNull(tenantRepo.findBySlug("orders"))
            val key = assertNotNull(apiKeyService.validate(rawKey, orders.id), "the waiting key must now authenticate")
            assertEquals(listOf(ApiScope.WORKSPACE_WRITE), key.scopes)
        }

    @Test
    fun `an existing slug answers 409`() =
        testApplication {
            installApp()
            assertEquals(HttpStatusCode.Conflict, createTenant("""{"slug":"acme","displayName":"Acme"}""").status)
        }

    @Test
    fun `an invalid slug answers 422`() =
        testApplication {
            installApp()
            val response = createTenant("""{"slug":"Not Valid!","displayName":"X"}""")
            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        }

    @Test
    fun `a body without the required fields answers 400`() =
        testApplication {
            installApp()
            assertEquals(HttpStatusCode.BadRequest, createTenant("""{"displayName":"X"}""").status)
        }

    @Test
    fun `a key without tenants write answers 403 and creates nothing`() =
        testApplication {
            installApp()
            val response = createTenant("""{"slug":"orders","displayName":"Orders"}""", bearer = importOnlyKey)
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertNull(tenantRepo.findBySlug("orders"))
        }

    @Test
    fun `a workspace key cannot create workspaces even with the scope`() =
        testApplication {
            installApp()
            val response = createTenant("""{"slug":"orders","displayName":"Orders"}""", bearer = nonMasterKey)
            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertNull(tenantRepo.findBySlug("orders"))
        }

    @Test
    fun `no bearer token answers 401`() =
        testApplication {
            installApp()
            assertEquals(
                HttpStatusCode.Unauthorized,
                createTenant("""{"slug":"orders","displayName":"Orders"}""", bearer = null).status,
            )
        }

    // =========================================================================
    // DELETE /admin/api/v1/tenants/{slug}
    // =========================================================================

    private suspend fun ApplicationTestBuilder.deleteTenant(
        path: String,
        bearer: String? = writeKey,
    ): HttpResponse = client.delete("/admin/api/v1/tenants/$path") { bearer?.let { bearerAuth(it) } }

    @Test
    fun `a master key with tenants write deletes a workspace and records it in master's log`() =
        testApplication {
            installApp()

            val response = deleteTenant("acme?confirm=acme")

            assertEquals(HttpStatusCode.NoContent, response.status)
            assertNull(tenantRepo.findBySlug("acme"))
            assertTrue(tenantRepo.existsBySlug("acme"))
            val event = audit.events.single { it.eventType == AuditEventType.ADMIN_TENANT_DELETED }
            assertEquals(master.id, event.tenantId)
            assertEquals("api", event.details["via"])
            assertEquals("acme", event.details["slug"])
        }

    @Test
    fun `a delete whose confirm does not repeat the slug answers 422 and deletes nothing`() =
        testApplication {
            installApp()

            assertEquals(HttpStatusCode.UnprocessableEntity, deleteTenant("acme").status)
            assertEquals(HttpStatusCode.UnprocessableEntity, deleteTenant("acme?confirm=other").status)
            assertNotNull(tenantRepo.findBySlug("acme"))
        }

    @Test
    fun `master cannot be deleted through the API`() =
        testApplication {
            installApp()

            assertEquals(HttpStatusCode.UnprocessableEntity, deleteTenant("master?confirm=master").status)
            assertNotNull(tenantRepo.findBySlug("master"))
        }

    @Test
    fun `deleting an unknown or already deleted workspace answers 404`() =
        testApplication {
            installApp()

            assertEquals(HttpStatusCode.NotFound, deleteTenant("nope?confirm=nope").status)
            assertEquals(HttpStatusCode.NoContent, deleteTenant("acme?confirm=acme").status)
            assertEquals(HttpStatusCode.NotFound, deleteTenant("acme?confirm=acme").status)
        }

    @Test
    fun `a deleted slug cannot be created again`() =
        testApplication {
            installApp()
            deleteTenant("acme?confirm=acme")

            assertEquals(HttpStatusCode.Conflict, createTenant("""{"slug":"acme","displayName":"Acme"}""").status)
        }

    @Test
    fun `deleting needs tenants write and a master key`() =
        testApplication {
            installApp()

            assertEquals(HttpStatusCode.Forbidden, deleteTenant("acme?confirm=acme", bearer = importOnlyKey).status)
            assertEquals(HttpStatusCode.Unauthorized, deleteTenant("acme?confirm=acme", bearer = nonMasterKey).status)
            assertEquals(HttpStatusCode.Unauthorized, deleteTenant("acme?confirm=acme", bearer = null).status)
            assertNotNull(tenantRepo.findBySlug("acme"))
        }
}
