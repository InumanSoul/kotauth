package com.kauth.adapter.web.api

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.Session
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.ResourceServerService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.WebAuthnService
import com.kauth.domain.service.WebhookService
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import com.kauth.infrastructure.ApiKeyPrincipal
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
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
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Integration tests for [apiRoutes].
 *
 * Spins up Ktor's in-memory test engine with the real routing, real auth
 * intercept, and real scope guard — wired to fakes for all persistence.
 *
 * Focus areas:
 *   1. API key authentication guard (missing, invalid, wrong tenant, expired, revoked)
 *   2. Scope enforcement (missing scope → 403)
 *   3. User CRUD through the API (list, get, create)
 *   4. Cross-tenant isolation
 *   5. Audit log query endpoint
 */
class ApiRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val apiKeyRepo = FakeApiKeyRepository()
    private val auditLogRepo = FakeAuditLogRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val otherTenant =
        Tenant(
            id = TenantId(50),
            slug = "other",
            displayName = "Other Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val user =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@example.com",
            fullName = "Alice Smith",
            passwordHash = hasher.hash("password123"),
            enabled = true,
        )

    private val evTokenRepo = FakeEmailVerificationTokenRepository()
    private val prTokenRepo = FakePasswordResetTokenRepository()
    private val emailPort = FakeEmailPort()

    private val apiKeyService =
        ApiKeyService(
            apiKeyRepository = apiKeyRepo,
            tenantRepository = tenantRepo,
        )

    private val accountSelfService =
        CredentialFlowService(
            userRepository = userRepo,
            tenantRepository = tenantRepo,
            sessionRepository = sessionRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            evTokenRepo = evTokenRepo,
            prTokenRepo = prTokenRepo,
            emailPort = emailPort,
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    private val adminService =
        AdminAccountService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            auditLog = auditLogPort,
            credentialFlowService = accountSelfService,
        )

    private val adminUserService =
        com.kauth.domain.service.AdminUserService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            sessionRepository = sessionRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            credentialFlowService = accountSelfService,
            collisionCheck =
                com.kauth.domain.service
                    .IdentifierCollisionCheck(userRepo),
            usernameGenerator =
                com.kauth.domain.service
                    .UsernameGenerator(userRepo),
        )

    private val mfaService =
        com.kauth.domain.service.MfaService(
            mfaRepository = com.kauth.fakes.FakeMfaRepository(),
            userRepository = userRepo,
            tenantRepository = tenantRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
        )

    private val applicationManagementService =
        com.kauth.domain.service.ApplicationManagementService(
            applicationRepository = appRepo,
            tenantRepository = tenantRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
        )

    private val roleGroupService =
        RoleGroupService(
            roleRepository = roleRepo,
            groupRepository = groupRepo,
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            applicationRepository = appRepo,
            auditLog = auditLogPort,
        )

    private val userAttributeRepo = com.kauth.fakes.FakeUserAttributeRepository()
    private val claimMapperRepo = com.kauth.fakes.FakeTenantClaimMapperRepository()

    private val userAttributeService =
        com.kauth.domain.service.UserAttributeService(
            userAttributeRepository = userAttributeRepo,
            userRepository = userRepo,
        )

    private val claimMapperService =
        com.kauth.infrastructure.CachingClaimMapperService(
            mapperRepository = claimMapperRepo,
        )

    private var rawApiKey: String = ""

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        roleRepo.clear()
        groupRepo.clear()
        appRepo.clear()
        sessionRepo.clear()
        apiKeyRepo.clear()
        auditLogRepo.clear()
        auditLogPort.clear()
        evTokenRepo.clear()
        prTokenRepo.clear()
        emailPort.clear()
        userAttributeRepo.clear()
        claimMapperRepo.clear()

        tenantRepo.add(tenant)
        tenantRepo.add(otherTenant)
        userRepo.add(user)

        val created =
            apiKeyService.create(
                tenantId = TenantId(1),
                name = "Test Key",
                scopes = ApiScope.ALL,
            )
        rawApiKey = (created as com.kauth.domain.service.ApiKeyResult.Success).value.rawKey
    }

    // =========================================================================
    // Auth guard — missing / invalid / wrong-tenant / expired / revoked key
    // =========================================================================

    @Test
    fun `GET users returns 401 when no Bearer token is provided`() =
        testApplication {
            application { installTestApp() }

            val response = client.get("/t/acme/api/v1/users")

            // Ktor's bearer challenge fires before the route intercept — body is empty
            assertEquals(HttpStatusCode.Unauthorized, response.status)
        }

    @Test
    fun `GET users returns 401 when Bearer token does not start with kauth_`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.get("/t/acme/api/v1/users") {
                    bearerAuth("not-a-valid-prefix-token")
                }

            assertEquals(HttpStatusCode.Unauthorized, response.status)
        }

    @Test
    fun `GET users returns 401 when Bearer token is unknown`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.get("/t/acme/api/v1/users") {
                    bearerAuth("kauth_acme_thiskeyDoesNotExistInTheRepo0000000")
                }

            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertTrue(response.bodyAsText().contains("Invalid API key"))
        }

    @Test
    fun `GET users returns 401 when API key belongs to a different tenant`() =
        testApplication {
            application { installTestApp() }

            val otherKey =
                apiKeyService.create(
                    tenantId = TenantId(50),
                    name = "Other Tenant Key",
                    scopes = ApiScope.ALL,
                )
            val otherRawKey = (otherKey as com.kauth.domain.service.ApiKeyResult.Success).value.rawKey

            val response =
                client.get("/t/acme/api/v1/users") {
                    bearerAuth(otherRawKey)
                }

            assertEquals(HttpStatusCode.Unauthorized, response.status)
        }

    @Test
    fun `GET users returns 401 when API key is revoked`() =
        testApplication {
            application { installTestApp() }

            val revokedResult =
                apiKeyService.create(
                    tenantId = TenantId(1),
                    name = "Revoked Key",
                    scopes = ApiScope.ALL,
                )
            val revokedKey = (revokedResult as com.kauth.domain.service.ApiKeyResult.Success).value
            apiKeyService.revoke(revokedKey.apiKey.id!!, tenantId = TenantId(1))

            val response =
                client.get("/t/acme/api/v1/users") {
                    bearerAuth(revokedKey.rawKey)
                }

            assertEquals(HttpStatusCode.Unauthorized, response.status)
        }

    @Test
    fun `GET users returns 404 for unknown tenant slug`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.get("/t/ghost/api/v1/users") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NotFound, response.status)
            assertTrue(response.bodyAsText().contains("Tenant not found"))
        }

    // =========================================================================
    // Scope enforcement
    // =========================================================================

    @Test
    fun `GET users returns 403 when API key lacks users_read scope`() =
        testApplication {
            application { installTestApp() }

            val limitedResult =
                apiKeyService.create(
                    tenantId = TenantId(1),
                    name = "Roles Only Key",
                    scopes = listOf(ApiScope.ROLES_READ),
                )
            val limitedRawKey = (limitedResult as com.kauth.domain.service.ApiKeyResult.Success).value.rawKey

            val response =
                client.get("/t/acme/api/v1/users") {
                    bearerAuth(limitedRawKey)
                }

            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertTrue(response.bodyAsText().contains("Insufficient scope"))
        }

    // =========================================================================
    // User CRUD
    // =========================================================================

    @Test
    fun `GET users returns 200 with user list for valid API key`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.get("/t/acme/api/v1/users") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("\"data\""), "Response must contain data envelope")
            assertTrue(body.contains("alice"), "Response must include alice user")
        }

    @Test
    fun `GET users by id returns 200 with user details`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.get("/t/acme/api/v1/users/10") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("alice"))
            assertTrue(body.contains("alice@example.com"))
        }

    @Test
    fun `GET users by id returns 404 for user in different tenant`() =
        testApplication {
            application { installTestApp() }

            userRepo.add(
                User(
                    id = UserId(20),
                    tenantId = TenantId(50),
                    username = "bob",
                    email = "bob@other.com",
                    fullName = "Bob",
                    passwordHash = hasher.hash("pass"),
                    enabled = true,
                ),
            )

            val response =
                client.get("/t/acme/api/v1/users/20") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NotFound, response.status)
        }

    @Test
    fun `POST users creates a new user and returns 201`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/users") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{
                        |"username":"charlie",
                        |"email":"charlie@example.com",
                        |"fullName":"Charlie Brown",
                        |"password":"StrongP@ss1"
                        |}
                        """.trimMargin(),
                    )
                }

            assertEquals(HttpStatusCode.Created, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("charlie"))
        }

    @Test
    fun `POST users omitting username succeeds and returns a generated username`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/users") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{
                        |"email":"generated@example.com",
                        |"fullName":"Generated User",
                        |"password":"StrongP@ss1"
                        |}
                        """.trimMargin(),
                    )
                }

            assertEquals(HttpStatusCode.Created, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("\"username\""))
            assertTrue(!body.contains("\"username\":null"), "expected a generated username, got: $body")
        }

    @Test
    fun `POST users invite omitting username succeeds and returns a generated username`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/users/invite") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{
                        |"email":"invited@example.com",
                        |"fullName":"Invited User"
                        |}
                        """.trimMargin(),
                    )
                }

            assertEquals(HttpStatusCode.Created, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("\"username\""))
            assertTrue(!body.contains("\"username\":null"), "expected a generated username, got: $body")
        }

    // =========================================================================
    // Audit log query
    // =========================================================================

    @Test
    fun `GET audit-logs returns events for the tenant`() =
        testApplication {
            application { installTestApp() }

            auditLogRepo.add(
                AuditEvent(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = null,
                    eventType = AuditEventType.LOGIN_SUCCESS,
                    ipAddress = "127.0.0.1",
                    userAgent = "test",
                ),
            )

            val limitedResult =
                apiKeyService.create(
                    tenantId = TenantId(1),
                    name = "Audit Key",
                    scopes = listOf(ApiScope.AUDIT_LOGS_READ),
                )
            val auditRawKey = (limitedResult as com.kauth.domain.service.ApiKeyResult.Success).value.rawKey

            val response =
                client.get("/t/acme/api/v1/audit-logs") {
                    bearerAuth(auditRawKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("LOGIN_SUCCESS"))
        }

    // =========================================================================
    // Roles CRUD
    // =========================================================================

    @Test
    fun `POST roles creates a new role and returns 201`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/roles") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"name":"editor","description":"Can edit content"}""")
                }

            assertEquals(HttpStatusCode.Created, response.status)
            assertTrue(response.bodyAsText().contains("editor"))
        }

    @Test
    fun `GET roles returns list of roles for tenant`() =
        testApplication {
            application { installTestApp() }

            roleGroupService.createRole(
                TenantId(1),
                "viewer",
                "Read only",
                com.kauth.domain.model.RoleScope.TENANT,
                null,
            )

            val response =
                client.get("/t/acme/api/v1/roles") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("viewer"))
        }

    @Test
    fun `PUT roles updates an existing role`() =
        testApplication {
            application { installTestApp() }

            val created =
                roleGroupService.createRole(
                    TenantId(1),
                    "old-name",
                    null,
                    com.kauth.domain.model.RoleScope.TENANT,
                    null,
                )
            val roleId = (created as AdminResult.Success).value.id

            val response =
                client.put("/t/acme/api/v1/roles/${roleId!!.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"name":"new-name","description":"Updated"}""")
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("new-name"))
        }

    @Test
    fun `DELETE roles removes a role and returns 204`() =
        testApplication {
            application { installTestApp() }

            val created =
                roleGroupService.createRole(
                    TenantId(1),
                    "temp-role",
                    null,
                    com.kauth.domain.model.RoleScope.TENANT,
                    null,
                )
            val roleId = (created as AdminResult.Success).value.id

            val response =
                client.delete("/t/acme/api/v1/roles/${roleId!!.value}") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NoContent, response.status)
        }

    // =========================================================================
    // Groups CRUD
    // =========================================================================

    @Test
    fun `POST groups creates a new group and returns 201`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/groups") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"name":"engineering","description":"Eng team"}""")
                }

            assertEquals(HttpStatusCode.Created, response.status)
            assertTrue(response.bodyAsText().contains("engineering"))
        }

    @Test
    fun `GET group by id returns 404 for group in different tenant`() =
        testApplication {
            application { installTestApp() }

            groupRepo.add(
                com.kauth.domain.model.Group(
                    id =
                        com.kauth.domain.model
                            .GroupId(100),
                    tenantId = TenantId(50),
                    name = "other-group",
                ),
            )

            val response =
                client.get("/t/acme/api/v1/groups/100") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NotFound, response.status)
        }

    @Test
    fun `DELETE groups removes a group and returns 204`() =
        testApplication {
            application { installTestApp() }

            val created = roleGroupService.createGroup(TenantId(1), "temp-group", null, null)
            val groupId = (created as AdminResult.Success).value.id

            val response =
                client.delete("/t/acme/api/v1/groups/${groupId!!.value}") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NoContent, response.status)
        }

    @Test
    fun `POST group member adds user to group and returns 204`() =
        testApplication {
            application { installTestApp() }

            val created = roleGroupService.createGroup(TenantId(1), "dev-team", null, null)
            val groupId = (created as AdminResult.Success).value.id

            val response =
                client.post("/t/acme/api/v1/groups/${groupId!!.value}/members/10") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NoContent, response.status)
        }

    // =========================================================================
    // Applications CRUD
    // =========================================================================

    @Test
    fun `GET applications returns empty list when none exist`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.get("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("\"data\""))
        }

    @Test
    fun `GET application by id returns 200 for existing app`() =
        testApplication {
            application { installTestApp() }

            appRepo.add(
                Application(
                    id = ApplicationId(1),
                    tenantId = TenantId(1),
                    clientId = "spa-app",
                    name = "SPA",
                    description = "Single page app",
                    accessType = AccessType.PUBLIC,
                    enabled = true,
                ),
            )

            val response =
                client.get("/t/acme/api/v1/applications/1") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("spa-app"))
        }

    @Test
    fun `GET application by id returns 404 for app in different tenant`() =
        testApplication {
            application { installTestApp() }

            appRepo.add(
                Application(
                    id = ApplicationId(2),
                    tenantId = TenantId(50),
                    clientId = "other-app",
                    name = "Other",
                    description = null,
                    accessType = AccessType.CONFIDENTIAL,
                    enabled = true,
                ),
            )

            val response =
                client.get("/t/acme/api/v1/applications/2") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NotFound, response.status)
        }

    // =========================================================================
    // Sessions
    // =========================================================================

    @Test
    fun `GET sessions returns active sessions for tenant`() =
        testApplication {
            application { installTestApp() }

            sessionRepo.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = null,
                    accessTokenHash = "hash1",
                    refreshTokenHash = null,
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )

            val response =
                client.get("/t/acme/api/v1/sessions") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("\"data\""))
        }

    @Test
    fun `DELETE session revokes session and returns 204`() =
        testApplication {
            application { installTestApp() }

            val saved =
                sessionRepo.save(
                    Session(
                        tenantId = TenantId(1),
                        userId = UserId(10),
                        clientId = null,
                        accessTokenHash = "hash-to-revoke",
                        refreshTokenHash = null,
                        scopes = "openid",
                        expiresAt = Instant.now().plusSeconds(3600),
                    ),
                )

            val response =
                client.delete("/t/acme/api/v1/sessions/${saved.id!!.value}") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NoContent, response.status)
        }

    @Test
    fun `DELETE session returns 404 for session in different tenant`() =
        testApplication {
            application { installTestApp() }

            val saved =
                sessionRepo.save(
                    Session(
                        tenantId = TenantId(50),
                        userId = UserId(99),
                        clientId = null,
                        accessTokenHash = "other-hash",
                        refreshTokenHash = null,
                        scopes = "openid",
                        expiresAt = Instant.now().plusSeconds(3600),
                    ),
                )

            val response =
                client.delete("/t/acme/api/v1/sessions/${saved.id!!.value}") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NotFound, response.status)
        }

    // =========================================================================
    // Audit logs — filtered query
    // =========================================================================

    @Test
    fun `GET audit-logs with userId filter returns only matching events`() =
        testApplication {
            application { installTestApp() }

            auditLogRepo.add(
                AuditEvent(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = null,
                    eventType = AuditEventType.LOGIN_SUCCESS,
                    ipAddress = "127.0.0.1",
                    userAgent = "test",
                ),
            )
            auditLogRepo.add(
                AuditEvent(
                    tenantId = TenantId(1),
                    userId = UserId(99),
                    clientId = null,
                    eventType = AuditEventType.LOGIN_FAILED,
                    ipAddress = "127.0.0.1",
                    userAgent = "test",
                ),
            )

            val auditKey = apiKeyService.create(TenantId(1), "Audit Key 2", listOf(ApiScope.AUDIT_LOGS_READ))
            val auditRawKey = (auditKey as com.kauth.domain.service.ApiKeyResult.Success).value.rawKey

            val response =
                client.get("/t/acme/api/v1/audit-logs?userId=10") {
                    bearerAuth(auditRawKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("LOGIN_SUCCESS"))
            assertTrue(!body.contains("LOGIN_FAILED"), "Must not include events for other users")
        }

    // =========================================================================
    // Client default roles
    // =========================================================================

    @Test
    fun `GET default-roles is empty for a fresh application`() =
        testApplication {
            application { installTestApp() }
            val app =
                appRepo.create(
                    tenantId = TenantId(1),
                    clientId = "spa",
                    name = "SPA",
                    description = null,
                    accessType = "public",
                    redirectUris = listOf("https://spa.test/cb"),
                    grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                    clientSecretHash = null,
                    audience = null,
                )

            val response =
                client.get("/t/acme/api/v1/applications/${app.id.value}/default-roles") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("\"total\":0"))
        }

    @Test
    fun `PUT default-roles sets the roles and GET returns them`() =
        testApplication {
            application { installTestApp() }
            val app =
                appRepo.create(
                    tenantId = TenantId(1),
                    clientId = "spa",
                    name = "SPA",
                    description = null,
                    accessType = "public",
                    redirectUris = listOf("https://spa.test/cb"),
                    grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                    clientSecretHash = null,
                    audience = null,
                )
            val role =
                (
                    roleGroupService.createRole(
                        TenantId(1),
                        "applicant",
                        null,
                        com.kauth.domain.model.RoleScope.TENANT,
                        null,
                    ) as AdminResult.Success
                ).value

            val put =
                client.put("/t/acme/api/v1/applications/${app.id.value}/default-roles") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"roleIds":[${role.id!!.value}]}""")
                }
            assertEquals(HttpStatusCode.OK, put.status)
            assertTrue(put.bodyAsText().contains("applicant"))

            val get =
                client.get("/t/acme/api/v1/applications/${app.id.value}/default-roles") {
                    bearerAuth(rawApiKey)
                }
            assertTrue(get.bodyAsText().contains("applicant"))
        }

    @Test
    fun `PUT default-roles rejects a client-scoped role from another application`() =
        testApplication {
            application { installTestApp() }
            val appA =
                appRepo.create(
                    tenantId = TenantId(1),
                    clientId = "app-a",
                    name = "App A",
                    description = null,
                    accessType = "public",
                    redirectUris = listOf("https://a.test/cb"),
                    grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                    clientSecretHash = null,
                    audience = null,
                )
            val appB =
                appRepo.create(
                    tenantId = TenantId(1),
                    clientId = "app-b",
                    name = "App B",
                    description = null,
                    accessType = "public",
                    redirectUris = listOf("https://b.test/cb"),
                    grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
                    clientSecretHash = null,
                    audience = null,
                )
            val foreignRole =
                (
                    roleGroupService.createRole(
                        TenantId(1),
                        "b-only",
                        null,
                        com.kauth.domain.model.RoleScope.CLIENT,
                        appB.id,
                    ) as AdminResult.Success
                ).value

            val response =
                client.put("/t/acme/api/v1/applications/${appA.id.value}/default-roles") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"roleIds":[${foreignRole.id!!.value}]}""")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        }

    // =========================================================================
    // Test application wiring
    // =========================================================================

    private fun io.ktor.server.application.Application.installTestApp() {
        install(ContentNegotiation) { json() }
        install(Authentication) {
            bearer("api-key") {
                realm = "KotAuth REST API"
                authenticate { tokenCredential ->
                    if (tokenCredential.token.startsWith("kauth_")) {
                        ApiKeyPrincipal(rawToken = tokenCredential.token)
                    } else {
                        null
                    }
                }
            }
        }
        routing {
            apiRoutes(
                apiKeyService = apiKeyService,
                tenantRepository = tenantRepo,
                roleRepository = roleRepo,
                groupRepository = groupRepo,
                applicationRepository = appRepo,
                sessionRepository = sessionRepo,
                auditLogRepository = auditLogRepo,
                roleGroupService = roleGroupService,
                accountService = adminService,
                adminUserService = adminUserService,
                mfaService = mfaService,
                applicationManagementService = applicationManagementService,
                userAttributeService = userAttributeService,
                claimMapperService = claimMapperService,
                emailOtpService = stubEmailOtpService(),
                otpEmailRateLimiter = AlwaysAllowLimiter(),
                otpIpRateLimiter = AlwaysAllowLimiter(),
                apiWriteRateLimiter = AlwaysAllowLimiter(),
                apiReadRateLimiter = AlwaysAllowLimiter(),
                webhookService =
                    WebhookService(
                        FakeWebhookEndpointRepository(),
                        FakeWebhookDeliveryRepository(),
                        FakeWebhookSender(),
                    ),
                resourceServerService = ResourceServerService(FakeResourceServerRepository(), auditLogPort),
                webAuthnService =
                    WebAuthnService(
                        recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(),
                        secondFactorStartLimiter =
                            com.kauth.infrastructure.InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60),
                        startLimiter =
                            com.kauth.infrastructure.InMemoryRateLimiter(
                                maxRequests = 1000,
                                windowSeconds = 60,
                            ),
                        challenges = com.kauth.fakes.FakeWebAuthnChallengeRepository(),
                        credentialRepository = FakeWebAuthnCredentialRepository(),
                        relyingParty = FakeRelyingPartyAdapter(),
                        secretKey = "test-secret-key-32chars-long-xxxx",
                        auditLog = FakeAuditLogPort(),
                        userRepository = FakeUserRepository(),
                    ),
                webAuthnCredentialRepository = FakeWebAuthnCredentialRepository(),
                userRepository = userRepo,
                transactionRunner = com.kauth.fakes.FakeTransactionRunner(),
            )
        }
    }
}
