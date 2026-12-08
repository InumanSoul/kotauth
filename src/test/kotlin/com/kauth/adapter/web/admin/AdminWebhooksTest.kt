package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.WebhookEndpointService
import com.kauth.domain.service.WebhookResult
import com.kauth.domain.service.WebhookService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.KeyProvisioningService
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Integration tests for admin webhook management UI routes.
 */
class AdminWebhooksTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val auditLogRepo = FakeAuditLogRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val webhookEndpointRepo = FakeWebhookEndpointRepository()
    private val webhookDeliveryRepo = FakeWebhookDeliveryRepository(webhookEndpointRepo)
    private val hasher = FakePasswordHasher()
    private val tokenPort = FakeTokenPort()

    private val keyProvisioningService = mockk<KeyProvisioningService>(relaxed = true)
    private val encryptionService = EncryptionService("test-secret-key")

    private val webhookService =
        WebhookService(
            endpointRepository = webhookEndpointRepo,
            deliveryRepository = webhookDeliveryRepo,
            sender = FakeWebhookSender(),
        )

    private val webhookEndpointService =
        WebhookEndpointService(
            endpoints = webhookEndpointRepo,
            auditLog = auditLogPort,
            sender = FakeWebhookSender(),
        )

    private val masterTenant =
        Tenant(
            id = TenantId(1),
            slug = "master",
            displayName = "Master",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val workspace =
        Tenant(
            id = TenantId(2),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val adminUser =
        User(
            id = UserId(1),
            tenantId = TenantId(1),
            username = "admin",
            email = "admin@kotauth.dev",
            fullName = "Admin",
            passwordHash = hasher.hash("admin-pass"),
            enabled = true,
        )

    private fun buildCredentialFlowService() =
        CredentialFlowService(
            userRepository = userRepo,
            tenantRepository = tenantRepo,
            sessionRepository = sessionRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            evTokenRepo = FakeEmailVerificationTokenRepository(),
            prTokenRepo = FakePasswordResetTokenRepository(),
            emailPort = FakeEmailPort(),
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    private fun buildAdminService() =
        AdminAccountService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            auditLog = auditLogPort,
            credentialFlowService = buildCredentialFlowService(),
        )

    private fun buildAdminUserService() =
        com.kauth.domain.service.AdminUserService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            sessionRepository = sessionRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            credentialFlowService = buildCredentialFlowService(),
            collisionCheck =
                com.kauth.domain.service
                    .IdentifierCollisionCheck(userRepo),
            usernameGenerator =
                com.kauth.domain.service
                    .UsernameGenerator(userRepo),
        )

    private fun buildAppMgmtService() =
        com.kauth.domain.service.ApplicationManagementService(
            applicationRepository = appRepo,
            tenantRepository = tenantRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
        )

    private fun buildRoleGroupService() =
        RoleGroupService(
            roleRepository = roleRepo,
            groupRepository = groupRepo,
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            applicationRepository = appRepo,
            auditLog = auditLogPort,
        )

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        roleRepo.clear()
        webhookEndpointRepo.clear()
        webhookDeliveryRepo.clear()
        auditLogPort.clear()
        tokenPort.reset()
        tenantRepo.add(masterTenant)
        tenantRepo.add(workspace)
        userRepo.add(adminUser)
        val adminRole =
            roleRepo.add(
                Role(
                    tenantId = TenantId(1),
                    name = "admin",
                    scope = RoleScope.TENANT,
                ),
            )
        roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)
    }

    // =========================================================================
    // Webhook management
    // =========================================================================

    @Test
    fun `GET webhooks list returns 200`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response = authed.get("/admin/workspaces/acme/settings/webhooks")

            assertEquals(HttpStatusCode.OK, response.status)
            val html = response.bodyAsText()
            assertContains(html, "<title>KotAuth · Webhooks · ")
            assertContains(html, "Receive HTTP callbacks when security events occur. Payloads signed with HMAC-SHA256.")
            assertContains(html, "Create endpoint")
        }

    @Test
    fun `creating an endpoint redirects to its page and shows the secret once`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/webhooks",
                    formParameters =
                        Parameters.build {
                            append("url", "https://hooks.example.com/kotauth")
                            append("description", "CI/CD hook")
                            append("events", "user.created")
                            append("events", "user.deleted")
                        },
                )

            val created = webhookEndpointRepo.findByTenantId(TenantId(2)).single()
            val page = "/admin/workspaces/acme/settings/webhooks/${created.id}"
            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$page?created=1", response.headers[HttpHeaders.Location])

            val shown = authed.get("$page?created=1")
            assertEquals("no-store", shown.headers[HttpHeaders.CacheControl])
            val shownHtml = shown.bodyAsText()
            assertContains(shownHtml, """data-copy="${created.secret}"""")
            assertContains(shownHtml, "Webhook created.")
            assertContains(shownHtml, "X-KotAuth-Signature")
            assertFalse(shownHtml.contains("Each request body is signed with HMAC-SHA256."))
            assertFalse(shownHtml.contains("New signing secret"))

            val reloaded = authed.get(page).bodyAsText()
            assertFalse(reloaded.contains(created.secret))
            assertContains(reloaded, "Signing secret, hidden")
        }

    @Test
    fun `another endpoint's page neither shows nor consumes the secret flash`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            val other = seedEndpoint("other", "https://hooks.example.com/other", 1)

            authed.submitForm(
                url = "/admin/workspaces/acme/settings/webhooks",
                formParameters =
                    Parameters.build {
                        append("url", "https://hooks.example.com/kotauth")
                        append("events", "user.created")
                    },
            )
            val created = webhookEndpointRepo.findByTenantId(TenantId(2)).single { it.id != other.id }
            val base = "/admin/workspaces/acme/settings/webhooks"

            val elsewhere = authed.get("$base/${other.id}").bodyAsText()
            assertFalse(elsewhere.contains(created.secret))
            assertFalse(elsewhere.contains("data-copy"))

            assertContains(authed.get("$base/${created.id}").bodyAsText(), """data-copy="${created.secret}"""")
        }

    @Test
    fun `a 257-character description is refused on create`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/webhooks",
                    formParameters =
                        Parameters.build {
                            append("url", "https://hooks.example.com/kotauth")
                            append("description", "d".repeat(257))
                            append("events", "user.created")
                        },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), "Description must be 256 characters or fewer.")
            assertTrue(webhookEndpointRepo.findByTenantId(TenantId(2)).isEmpty())
        }

    @Test
    fun `POST webhooks with blank URL returns 422`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/webhooks",
                    formParameters =
                        Parameters.build {
                            append("url", "")
                            append("events", "user.created")
                        },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        }

    @Test
    fun `POST webhooks delete redirects back to list`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val endpointId = createdEndpointId()

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/webhooks/$endpointId/delete",
                    formParameters = Parameters.build { },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(response.headers["Location"]?.contains("/settings/webhooks") == true)
        }

    @Test
    fun `console create, toggle and delete record the admin as the actor`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            authed.submitForm(
                url = "/admin/workspaces/acme/settings/webhooks",
                formParameters =
                    Parameters.build {
                        append("url", "https://hooks.example.com/x")
                        append("events", "user.created")
                    },
            )
            val endpointId = webhookEndpointRepo.findByTenantId(TenantId(2)).single().id!!

            authed.submitForm(
                url = "/admin/workspaces/acme/settings/webhooks/$endpointId/toggle",
                formParameters = Parameters.build { append("enabled", "false") },
            )
            authed.submitForm(
                url = "/admin/workspaces/acme/settings/webhooks/$endpointId/delete",
                formParameters = Parameters.build { },
            )

            val webhookEvents = auditLogPort.events.filter { it.eventType.name.startsWith("ADMIN_WEBHOOK_") }
            assertEquals(
                listOf(
                    AuditEventType.ADMIN_WEBHOOK_CREATED,
                    AuditEventType.ADMIN_WEBHOOK_DISABLED,
                    AuditEventType.ADMIN_WEBHOOK_DELETED,
                ),
                webhookEvents.map { it.eventType },
            )
            assertTrue(webhookEvents.all { it.details["adminUsername"] == "admin" && it.tenantId == TenantId(2) })
        }

    @Test
    fun `list shows health per endpoint and links to detail`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val failing = seedEndpoint("Billing hooks", "https://billing.example.com/hook?token=abc", 2)
            val unnamed = seedEndpoint("", "https://quiet.example.com:8443/in", 1)
            repeat(3) { seedDelivery(failing.id!!, WebhookEventType.USER_CREATED, WebhookDeliveryStatus.FAILED) }
            repeat(3) { seedDelivery(unnamed.id!!, WebhookEventType.TEST_PING, WebhookDeliveryStatus.FAILED) }

            val html = authed.get("/admin/workspaces/acme/settings/webhooks").bodyAsText()

            val failingRow = row(html, failing.id!!)
            assertContains(failingRow, ">Billing hooks<")
            assertContains(failingRow, "https://billing.example.com<")
            assertContains(failingRow, "2 events")
            assertContains(failingRow, ">Failing<")
            assertContains(failingRow, ">Enabled<")
            assertFalse(html.contains("token=abc"), "the list shows the host, not the full URL")

            val unnamedRow = row(html, unnamed.id!!)
            assertContains(unnamedRow, ">https://quiet.example.com:8443<")
            assertContains(unnamedRow, "1 event<")
            assertContains(unnamedRow, ">No deliveries yet<", message = "test pings never count toward health")

            assertFalse(html.contains("Recent delivery history"))
            assertFalse(html.contains("/toggle"))
            assertFalse(html.contains("/delete"))
            assertFalse(html.contains("s3cret"))
        }

    private fun row(
        html: String,
        id: Int,
    ): String =
        Regex(
            """<tr>(?:(?!</tr>).)*href="/admin/workspaces/acme/settings/webhooks/$id"(?:(?!</tr>).)*</tr>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(html)
            ?.value ?: error("no row for endpoint $id")

    private fun seedEndpoint(
        description: String,
        url: String,
        eventCount: Int,
    ): WebhookEndpoint =
        webhookEndpointRepo.add(
            WebhookEndpoint(
                tenantId = TenantId(2),
                url = url,
                secret = "s3cret-$description",
                events =
                    WebhookEventType.entries
                        .filter { it.subscribable }
                        .take(eventCount)
                        .toSet(),
                description = description,
            ),
        )

    private fun seedDelivery(
        endpointId: Int,
        event: WebhookEventType,
        status: WebhookDeliveryStatus,
    ) {
        webhookDeliveryRepo.save(
            WebhookDelivery(
                endpointId = endpointId,
                eventType = event,
                payload = "{}",
                status = status,
                attempts = 3,
                responseStatus = 500,
            ),
        )
    }

    private fun createdEndpointId(): Int =
        (
            webhookEndpointService.create(
                TenantId(2),
                "https://hooks.example.com/test",
                setOf(WebhookEventType.USER_CREATED),
                "test",
            ) as WebhookResult.Success
        ).endpoint.id!!

    // =========================================================================
    // Helpers
    // =========================================================================

    private suspend fun login(client: io.ktor.client.HttpClient) {
        client.submitForm(
            url = "/test-admin-login",
            formParameters = Parameters.build { },
        )
    }

    private fun io.ktor.server.application.Application.installTestApp() {
        install(ContentNegotiation) { json() }
        install(Sessions) {
            cookie<AdminSession>("KOTAUTH_ADMIN") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        routing {
            post("/test-admin-login") {
                call.sessions.set(
                    AdminSession(
                        userId = 1,
                        tenantId = 1,
                        username = "admin",
                    ),
                )
                call.respond(HttpStatusCode.OK, "session set")
            }
            adminRoutes(
                accountService = buildAdminService(),
                workspaceSettingsService =
                    com.kauth.domain.service
                        .WorkspaceSettingsService(tenantRepo, auditLogPort),
                adminUserService = buildAdminUserService(),
                applicationManagementService = buildAppMgmtService(),
                roleGroupService = buildRoleGroupService(),
                appInfo = AppInfo(),
                tenantRepository = tenantRepo,
                applicationRepository = appRepo,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, appRepo),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                auditLogRepository = auditLogRepo,
                keyProvisioningService = keyProvisioningService,
                webhookService = webhookService,
                webhookEndpointService = webhookEndpointService,
                encryptionService = encryptionService,
                roleRepository = roleRepo,
                userAttributeService =
                    com.kauth.domain.service.UserAttributeService(
                        userAttributeRepository = com.kauth.fakes.FakeUserAttributeRepository(),
                        userRepository = userRepo,
                    ),
                claimMapperService =
                    com.kauth.infrastructure.CachingClaimMapperService(
                        mapperRepository = com.kauth.fakes.FakeTenantClaimMapperRepository(),
                    ),
            )
        }
    }
}
