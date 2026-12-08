package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.ResourceServerService
import com.kauth.domain.service.RoleGroupService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.KeyProvisioningService
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdminApplicationRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val auditLogRepo = FakeAuditLogRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()
    private val tokenPort = FakeTokenPort()
    private val fakeResourceServerRepo = FakeResourceServerRepository()

    private val keyProvisioningService = mockk<KeyProvisioningService>(relaxed = true)
    private val encryptionService = EncryptionService("test-secret-key")

    private val tenantId = TenantId(2)
    private val tenantSlug = "acme"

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
            id = tenantId,
            slug = tenantSlug,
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
        fakeResourceServerRepo.clear()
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
    // POST /applications — create
    // =========================================================================

    @Test
    fun `a new client secret is shown once and never travels in the URL`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/applications",
                    formParameters =
                        Parameters.build {
                            append("clientId", "erp-caller")
                            append("name", "ERP Caller")
                            append("accessType", "confidential")
                            append("grantTypes", "client_credentials")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val location = response.headers["Location"]!!
            val app = appRepo.findByClientId(tenantId, "erp-caller")!!
            val secret = appRepo.findClientSecretHash(app.id)!!.removePrefix("hashed:")
            assertFalse(location.contains("?"), "Got: $location")

            val first = authed.get(location)
            assertTrue(first.bodyAsText().contains(secret))
            assertTrue(first.bodyAsText().contains(EnglishStrings.APP_SECRET_SHOWN_ONCE))
            assertEquals("no-store", first.headers["Cache-Control"])
            assertFalse(authed.get(location).bodyAsText().contains(secret), "A reload must not show it again")
            assertEquals(
                "admin",
                auditLogPort.events
                    .single {
                        it.eventType == AuditEventType.ADMIN_CLIENT_CREATED
                    }.details["adminUsername"],
            )
        }

    @Test
    fun `a temporary password link is shown once and never travels in the URL`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val user =
                userRepo.add(
                    com.kauth.domain.model.User(
                        tenantId = tenantId,
                        username = "temp-user",
                        email = "temp-user@acme.test",
                        fullName = "Temp User",
                        passwordHash = "hashed:old",
                    ),
                )

            val response = authed.post("/admin/workspaces/$tenantSlug/users/${user.id!!.value}/set-temporary-password")

            assertEquals(HttpStatusCode.Found, response.status)
            val location = response.headers["Location"]!!
            assertFalse(location.contains("token") || location.contains("flash"), "Got: $location")
            assertTrue(authed.get(location).bodyAsText().contains("/t/$tenantSlug/change-password?token="))
            assertFalse(authed.get(location).bodyAsText().contains("/t/$tenantSlug/change-password?token="))
        }

    @Test
    fun `the workspace page confirms a backup import`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val body = authed.get("/admin/workspaces/$tenantSlug?saved=imported&rewrites=0").bodyAsText()

            assertTrue(body.contains(com.kauth.adapter.web.EnglishStrings.TOAST_BACKUP_IMPORTED))
        }

    @Test
    fun `the import confirmation says how many users got a new sub`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val body = authed.get("/admin/workspaces/$tenantSlug?saved=imported&rewrites=0&newsubjects=3").bodyAsText()

            assertTrue(
                body.contains("3 users got a new sub"),
                "the operator must learn that relying parties must relink",
            )
        }

    @Test
    fun `creating a confidential application with client credentials in one submit succeeds`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/applications",
                    formParameters =
                        Parameters.build {
                            append("clientId", "m2m-caller")
                            append("name", "M2M Caller")
                            append("accessType", "confidential")
                            append("grantTypes", "client_credentials")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val stored = appRepo.findByClientId(tenantId, "m2m-caller")
            assertEquals(
                setOf(com.kauth.domain.model.GrantType.CLIENT_CREDENTIALS),
                stored?.grantTypes,
            )
        }

    @Test
    fun `creating a public application does not flash a secret`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/applications",
                    formParameters =
                        Parameters.build {
                            append("clientId", "spa-client")
                            append("name", "SPA Client")
                            append("accessType", "public")
                            append("redirectUris", "https://app.example.com/callback")
                            append("grantTypes", "authorization_code")
                            append("grantTypes", "refresh_token")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(
                response.headers
                    .getAll("Set-Cookie")
                    .orEmpty()
                    .none { it.startsWith("KOTAUTH_ADMIN_FLASH=") },
            )

            val stored = appRepo.findByClientId(tenantId, "spa-client")
            assertEquals(
                setOf(
                    com.kauth.domain.model.GrantType.AUTHORIZATION_CODE,
                    com.kauth.domain.model.GrantType.REFRESH_TOKEN,
                ),
                stored?.grantTypes,
            )
        }

    @Test
    fun `the create form asks for consent by default, and an unticked box creates an app that doesn't`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val form = authed.get("/admin/workspaces/$tenantSlug/applications/new").bodyAsText()
            assertTrue(
                Regex("""<input[^>]*name="consentRequired"[^>]*checked""").containsMatchIn(form),
                "the consent box starts ticked",
            )

            authed.submitForm(
                url = "/admin/workspaces/$tenantSlug/applications",
                formParameters =
                    Parameters.build {
                        append("clientId", "own-spa")
                        append("name", "Own SPA")
                        append("accessType", "public")
                        append("redirectUris", "https://own.example.com/callback")
                        append("grantTypes", "authorization_code")
                    },
            )
            authed.submitForm(
                url = "/admin/workspaces/$tenantSlug/applications",
                formParameters =
                    Parameters.build {
                        append("clientId", "partner-spa")
                        append("name", "Partner SPA")
                        append("accessType", "public")
                        append("redirectUris", "https://partner.example.com/callback")
                        append("grantTypes", "authorization_code")
                        append("consentRequired", "true")
                    },
            )

            assertEquals(false, appRepo.findByClientId(tenantId, "own-spa")?.consentRequired)
            assertEquals(true, appRepo.findByClientId(tenantId, "partner-spa")?.consentRequired)
        }

    @Test
    fun `the create form constrains client id to the server regex`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val body =
                authed.get("/admin/workspaces/$tenantSlug/applications/new").bodyAsText()

            assertTrue(body.contains("""pattern="[a-z0-9-]+""""))
        }

    @Test
    fun `the create form does not disable the client credentials checkbox`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val body =
                authed.get("/admin/workspaces/$tenantSlug/applications/new").bodyAsText()

            val checkbox =
                Regex("""<input[^>]*value="client_credentials"[^>]*>""").find(body)?.value
            assertTrue(checkbox != null, "client_credentials checkbox not found in create form")
            assertFalse(checkbox.contains("disabled"))
        }

    // =========================================================================
    // POST /applications/{clientId}/edit — update grants
    // =========================================================================

    @Test
    fun `editing an application updates its grant types`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val created =
                appRepo.create(
                    tenantId = tenantId,
                    clientId = "erp-caller",
                    name = "ERP Caller",
                    description = null,
                    accessType = "confidential",
                    redirectUris = emptyList(),
                    grantTypes = setOf(com.kauth.domain.model.GrantType.CLIENT_CREDENTIALS),
                    clientSecretHash = hasher.hash("secret"),
                    audience = null,
                )

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/applications/${created.clientId}/edit",
                    formParameters =
                        Parameters.build {
                            append("name", "ERP Caller")
                            append("accessType", "confidential")
                            append("grantTypes", "client_credentials")
                            append("grantTypes", "refresh_token")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val stored = appRepo.findByClientId(tenantId, "erp-caller")
            assertEquals(
                setOf(
                    com.kauth.domain.model.GrantType.CLIENT_CREDENTIALS,
                    com.kauth.domain.model.GrantType.REFRESH_TOKEN,
                ),
                stored?.grantTypes,
            )
        }

    @Test
    fun `the edit form sets a token lifetime, keeps it when absent, and clears it when blank`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            appRepo.create(
                tenantId = tenantId,
                clientId = "ttl-worker",
                name = "TTL Worker",
                description = null,
                accessType = "confidential",
                redirectUris = emptyList(),
                grantTypes = setOf(com.kauth.domain.model.GrantType.CLIENT_CREDENTIALS),
                clientSecretHash = hasher.hash("secret"),
                audience = null,
            )

            suspend fun submit(lifetime: String?) =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/applications/ttl-worker/edit",
                    formParameters =
                        Parameters.build {
                            append("name", "TTL Worker")
                            append("accessType", "confidential")
                            append("grantTypes", "client_credentials")
                            lifetime?.let { append("tokenExpiryOverride", it) }
                        },
                )

            assertEquals(HttpStatusCode.Found, submit("900").status)
            assertEquals(900, appRepo.findByClientId(tenantId, "ttl-worker")?.tokenExpiryOverride)

            assertEquals(HttpStatusCode.Found, submit(null).status)
            assertEquals(900, appRepo.findByClientId(tenantId, "ttl-worker")?.tokenExpiryOverride)

            assertEquals(HttpStatusCode.UnprocessableEntity, submit("ten").status)
            assertEquals(900, appRepo.findByClientId(tenantId, "ttl-worker")?.tokenExpiryOverride)

            assertEquals(HttpStatusCode.Found, submit("").status)
            assertEquals(null, appRepo.findByClientId(tenantId, "ttl-worker")?.tokenExpiryOverride)
        }

    @Test
    fun `the edit page shows the workspace lifetime a blank token lifetime falls back to`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            appRepo.create(
                tenantId = tenantId,
                clientId = "ttl-page",
                name = "TTL Page",
                description = null,
                accessType = "confidential",
                redirectUris = emptyList(),
                grantTypes = setOf(com.kauth.domain.model.GrantType.CLIENT_CREDENTIALS),
                clientSecretHash = hasher.hash("secret"),
                audience = null,
            )
            val workspaceSeconds = tenantRepo.findById(tenantId)!!.tokenExpirySeconds.toString()

            val html = authed.get("/admin/workspaces/$tenantSlug/applications/ttl-page/edit").bodyAsText()

            assertTrue("name=\"tokenExpiryOverride\"" in html)
            assertTrue("placeholder=\"$workspaceSeconds\"" in html)
        }

    @Test
    fun `the edit form shows and saves the sign-in tagline and brand colour`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            appRepo.create(
                tenantId = tenantId,
                clientId = "cobalto",
                name = "Cobalto",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://cobalto.example.com/callback"),
                grantTypes = setOf(com.kauth.domain.model.GrantType.AUTHORIZATION_CODE),
                clientSecretHash = null,
                audience = null,
                loginTagline = "Your plant, in order",
                brandColor = "#0A6EBD",
            )

            val html = authed.get("/admin/workspaces/$tenantSlug/applications/cobalto/edit").bodyAsText()
            assertTrue("name=\"loginTagline\"" in html && "value=\"Your plant, in order\"" in html)
            assertTrue("name=\"brandColor\"" in html && "value=\"#0A6EBD\"" in html)

            suspend fun submit(
                tagline: String,
                color: String,
            ) = authed.submitForm(
                url = "/admin/workspaces/$tenantSlug/applications/cobalto/edit",
                formParameters =
                    Parameters.build {
                        append("name", "Cobalto")
                        append("accessType", "public")
                        append("grantTypes", "authorization_code")
                        append("redirectUris", "https://cobalto.example.com/callback")
                        append("loginTagline", tagline)
                        append("brandColor", color)
                    },
            )

            assertEquals(HttpStatusCode.Found, submit("Plan production", "#112233").status)
            val saved = appRepo.findByClientId(tenantId, "cobalto")!!
            assertEquals("Plan production", saved.loginTagline)
            assertEquals("#112233", saved.brandColor)

            assertEquals(HttpStatusCode.UnprocessableEntity, submit("Plan production", "blue").status)
            assertEquals("#112233", appRepo.findByClientId(tenantId, "cobalto")!!.brandColor)

            assertEquals(HttpStatusCode.Found, submit("", "").status)
            assertEquals(null, appRepo.findByClientId(tenantId, "cobalto")!!.loginTagline)
            assertEquals(null, appRepo.findByClientId(tenantId, "cobalto")!!.brandColor)
        }

    // =========================================================================
    // GET /applications/{clientId} — Authorized APIs card
    // =========================================================================

    @Test
    fun `the application detail page links to the authorized APIs page`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val created =
                appRepo.create(
                    tenantId = tenantId,
                    clientId = "erp-caller",
                    name = "ERP Caller",
                    description = null,
                    accessType = "confidential",
                    redirectUris = emptyList(),
                    grantTypes = setOf(com.kauth.domain.model.GrantType.CLIENT_CREDENTIALS),
                    clientSecretHash = hasher.hash("secret"),
                    audience = null,
                )

            val body =
                authed
                    .get("/admin/workspaces/$tenantSlug/applications/${created.clientId}")
                    .bodyAsText()

            assertTrue(body.contains("/admin/workspaces/$tenantSlug/applications/${created.clientId}/authorized-apis"))
            assertTrue(body.contains(EnglishStrings.AUTHORIZED_APIS_CARD_TITLE))
            assertTrue(body.contains(EnglishStrings.AUTHORIZED_APIS_CARD_EMPTY_TITLE))
            assertTrue(body.contains(EnglishStrings.AUTHORIZED_APIS_CARD_EMPTY))
            assertTrue(body.contains("class=\"empty-line\""))
        }

    @Test
    fun `the application detail page lists the APIs the application is authorized for`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val created =
                appRepo.create(
                    tenantId = tenantId,
                    clientId = "erp-caller",
                    name = "ERP Caller",
                    description = null,
                    accessType = "confidential",
                    redirectUris = emptyList(),
                    grantTypes = setOf(com.kauth.domain.model.GrantType.CLIENT_CREDENTIALS),
                    clientSecretHash = hasher.hash("secret"),
                    audience = null,
                )
            val resourceServer =
                fakeResourceServerRepo.seed(
                    com.kauth.domain.model.ResourceServer(
                        tenantId = tenantId,
                        identifier = "https://api.acme.example.com",
                        name = "ERP API",
                    ),
                )
            fakeResourceServerRepo.registerClient(created.id, tenantId)
            fakeResourceServerRepo.setAuthorizedResources(created.id, listOf(resourceServer.id!!))

            val body =
                authed
                    .get("/admin/workspaces/$tenantSlug/applications/${created.clientId}")
                    .bodyAsText()

            assertTrue(body.contains("ERP API"))
            assertTrue(body.contains("https://api.acme.example.com"))
            assertFalse(body.contains(EnglishStrings.AUTHORIZED_APIS_CARD_EMPTY))
        }

    @Test
    fun `a refused scope choice on the authorized APIs page says why in words`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val created = webApp(clientId = "scope-caller")
            val api =
                fakeResourceServerRepo.seed(
                    com.kauth.domain.model.ResourceServer(
                        tenantId = tenantId,
                        identifier = "https://api.acme.example.com",
                        name = "ERP API",
                        scopes = listOf("read"),
                    ),
                )
            fakeResourceServerRepo.registerClient(created.id, tenantId)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/$tenantSlug/applications/${created.clientId}/authorized-apis",
                    formParameters =
                        Parameters.build {
                            append("resource", api.id!!.value.toString())
                            append("scope:${api.id!!.value}", "write")
                        },
                )
            val body = response.bodyAsText()

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(body.contains("This API does not declare: write."))
            assertFalse(body.contains("UndeclaredScope"))
        }

    private fun scopeTick(
        body: String,
        apiId: Int,
        scope: String,
    ): Boolean {
        val tag = Regex("""<input[^>]*name="scope:$apiId"[^>]*value="$scope"[^>]*>""").find(body)?.value
        assertNotNull(tag, "no checkbox for $scope")
        return tag.contains("checked")
    }

    @Test
    fun `a refused Authorized APIs save keeps the ticked scopes`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val created = webApp(clientId = "tick-caller")
            val api =
                fakeResourceServerRepo.seed(
                    com.kauth.domain.model.ResourceServer(
                        tenantId = tenantId,
                        identifier = "https://api.acme.example.com",
                        name = "ERP API",
                        scopes = listOf("read", "write"),
                    ),
                )
            val foreign =
                fakeResourceServerRepo.seed(
                    com.kauth.domain.model.ResourceServer(
                        tenantId = TenantId(999),
                        identifier = "https://api.other.example.com",
                        name = "Other API",
                    ),
                )
            fakeResourceServerRepo.registerClient(created.id, tenantId)
            fakeResourceServerRepo.setAuthorizedResources(created.id, listOf(api.id!!))
            fakeResourceServerRepo.setAllowedScopes(created.id, api.id!!, setOf("write"))
            val url = "/admin/workspaces/$tenantSlug/applications/${created.clientId}/authorized-apis"
            val apiId = api.id!!.value

            // The scope branch: an undeclared scope is posted next to a valid tick.
            val scopeRefused =
                authed.submitForm(
                    url = url,
                    formParameters =
                        Parameters.build {
                            append("resource", apiId.toString())
                            append("scope:$apiId", "read")
                            append("scope:$apiId", "bogus")
                        },
                )
            val scopeBody = scopeRefused.bodyAsText()
            assertEquals(HttpStatusCode.UnprocessableEntity, scopeRefused.status)
            assertTrue(scopeTick(scopeBody, apiId, "read"))
            assertFalse(scopeTick(scopeBody, apiId, "write"))

            // The authorization branch: a foreign API is posted next to the same ticks.
            val authRefused =
                authed.submitForm(
                    url = url,
                    formParameters =
                        Parameters.build {
                            append("resource", apiId.toString())
                            append("resource", foreign.id!!.value.toString())
                            append("scope:$apiId", "read")
                        },
                )
            val authBody = authRefused.bodyAsText()
            assertEquals(HttpStatusCode.UnprocessableEntity, authRefused.status)
            assertTrue(scopeTick(authBody, apiId, "read"))
            assertFalse(scopeTick(authBody, apiId, "write"))
        }

    @Test
    fun `an API that no longer exists is reported in words`() {
        assertEquals(
            EnglishStrings.API_ERROR_NOT_FOUND,
            resourceServerErrorMessage(com.kauth.domain.service.ResourceServerError.NotFound),
        )
    }

    // =========================================================================
    // Detail page — inline redirect URIs
    // =========================================================================

    private fun webApp(
        clientId: String = "web-app",
        redirectUris: List<String> = listOf("https://app.acme.test/callback"),
        tenant: TenantId = tenantId,
    ) = appRepo.create(
        tenantId = tenant,
        clientId = clientId,
        name = "Web App",
        description = null,
        accessType = "confidential",
        redirectUris = redirectUris,
        grantTypes = setOf(com.kauth.domain.model.GrantType.AUTHORIZATION_CODE),
        clientSecretHash = hasher.hash("secret"),
        audience = null,
    )

    private val updated = com.kauth.domain.model.AuditEventType.ADMIN_CLIENT_UPDATED
    private val deleted = com.kauth.domain.model.AuditEventType.ADMIN_CLIENT_DELETED

    @Test
    fun `adding a redirect URI inline saves it through the update path and records the change`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp()

            val response =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/web-app/redirect-uris",
                    Parameters.build { append("uri", "  http://localhost:5173/callback ") },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(
                "/admin/workspaces/$tenantSlug/applications/web-app#redirect-uris",
                response.headers["Location"],
            )
            assertEquals(
                listOf("https://app.acme.test/callback", "http://localhost:5173/callback"),
                appRepo.findByClientId(tenantId, "web-app")!!.redirectUris,
            )
            assertEquals(1, auditLogPort.countOf(updated))
        }

    @Test
    fun `a refused redirect URI re-renders the page with the reason and keeps what was typed`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp()

            val response =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/web-app/redirect-uris",
                    Parameters.build { append("uri", "http://app.acme.test/callback") },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains(com.kauth.domain.util.REDIRECT_URI_SCHEME_RULE))
            assertTrue(body.contains("value=\"http://app.acme.test/callback\""))
            assertTrue(body.contains("aria-invalid=\"true\""))
            assertEquals(
                listOf("https://app.acme.test/callback"),
                appRepo.findByClientId(tenantId, "web-app")!!.redirectUris,
            )
            assertEquals(0, auditLogPort.countOf(updated))
        }

    @Test
    fun `adding a redirect URI that is already registered changes nothing`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp()

            val response =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/web-app/redirect-uris",
                    Parameters.build { append("uri", "https://app.acme.test/callback") },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(
                listOf("https://app.acme.test/callback"),
                appRepo.findByClientId(tenantId, "web-app")!!.redirectUris,
            )
            assertEquals(0, auditLogPort.countOf(updated))
        }

    @Test
    fun `removing a redirect URI inline saves the shorter list and records the change`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp(redirectUris = listOf("https://app.acme.test/callback", "https://app.acme.test/other"))

            val response =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/web-app/redirect-uris/remove",
                    Parameters.build { append("uri", "https://app.acme.test/other") },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(
                listOf("https://app.acme.test/callback"),
                appRepo.findByClientId(tenantId, "web-app")!!.redirectUris,
            )
            assertEquals(1, auditLogPort.countOf(updated))
        }

    @Test
    fun `removing the last redirect URI is refused with the edit form's message`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp()

            val inline =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/web-app/redirect-uris/remove",
                    Parameters.build { append("uri", "https://app.acme.test/callback") },
                )
            val edit =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/web-app/edit",
                    Parameters.build {
                        append("name", "Web App")
                        append("accessType", "confidential")
                        append("grantTypes", "authorization_code")
                        append("redirectUris", "")
                    },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, inline.status)
            assertEquals(HttpStatusCode.UnprocessableEntity, edit.status)
            val message = "At least one redirect URI is required."
            assertTrue(inline.bodyAsText().contains(message))
            assertTrue(edit.bodyAsText().contains(message))
            assertEquals(
                listOf("https://app.acme.test/callback"),
                appRepo.findByClientId(tenantId, "web-app")!!.redirectUris,
            )
            assertEquals(0, auditLogPort.countOf(updated))
        }

    @Test
    fun `a refused redirect URI does not use up a secret waiting to be shown`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val app = webApp()

            authed.post("/admin/workspaces/$tenantSlug/applications/web-app/regenerate-secret")
            val secret = appRepo.findClientSecretHash(app.id)!!.removePrefix("hashed:")
            val refused =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/web-app/redirect-uris",
                    Parameters.build { append("uri", "http://app.acme.test/callback") },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
            assertFalse(refused.bodyAsText().contains(secret))
            assertTrue(authed.get("/admin/workspaces/$tenantSlug/applications/web-app").bodyAsText().contains(secret))
        }

    @Test
    fun `the create form refuses a built-in client ID`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications",
                    Parameters.build {
                        append("clientId", "kotauth-portal")
                        append("name", "Fake portal")
                        append("accessType", "public")
                        append("grantTypes", "authorization_code")
                        append("redirectUris", "https://evil.example/cb")
                    },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(response.bodyAsText().contains("reserved for a built-in application"))
            assertEquals(null, appRepo.findByClientId(tenantId, "kotauth-portal"))
        }

    @Test
    fun `a refused edit re-renders 422 with what was typed and a retry saves the typed icon URL`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            appRepo.create(
                tenantId = tenantId,
                clientId = "web-app",
                name = "Web App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://app.example.com/cb"),
                grantTypes = setOf(com.kauth.domain.model.GrantType.AUTHORIZATION_CODE),
                clientSecretHash = null,
                audience = null,
                iconUrl = "https://cdn.example.com/stored.png",
            )
            val editUrl = "/admin/workspaces/$tenantSlug/applications/web-app/edit"

            fun typed(redirect: String) =
                Parameters.build {
                    append("name", "Typed name")
                    append("description", "Typed description")
                    append("accessType", "confidential")
                    append("grantTypes", "authorization_code")
                    append("grantTypes", "refresh_token")
                    append("redirectUris", redirect)
                    append("audience", "https://typed-audience")
                    append("tokenExpiryOverride", "7200")
                    append("launcherDisplayOrder", "5")
                    append("loginTagline", "Typed tagline")
                    append("iconUrl", "https://cdn.example.com/typed.png")
                    append("iconUrlRendered", "https://cdn.example.com/stored.png")
                }

            val response = authed.submitForm(editUrl, typed("http://insecure.example/cb"))

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val body = response.bodyAsText()
            listOf(
                "Typed name",
                "Typed description",
                "http://insecure.example/cb",
                "https://typed-audience",
                "Typed tagline",
                "7200",
            ).forEach { assertTrue(body.contains(it), "missing $it") }

            fun tag(name: String) = Regex("""<input[^>]*name="$name"[^>]*>""").find(body)?.value.orEmpty()
            assertTrue(Regex("""<option[^>]*value="confidential"[^>]*selected""").containsMatchIn(body))
            assertEquals(
                2,
                Regex("""name="grantTypes"[^>]*checked|checked[^>]*name="grantTypes"""").findAll(body).count(),
            )
            assertFalse(tag("launcherVisible").contains("checked"))
            assertTrue(tag("launcherDisplayOrder").contains("""value="5""""))
            assertTrue(tag("tokenExpiryOverride").contains("""value="7200""""))
            assertTrue(tag("iconUrl").contains("typed.png"))
            assertTrue(tag("iconUrlRendered").contains("stored.png"))
            assertEquals("Web App", appRepo.findByClientId(tenantId, "web-app")?.name)

            val retry = authed.submitForm(editUrl, typed("https://app.example.com/cb"))
            assertEquals(HttpStatusCode.Found, retry.status)
            assertEquals("https://cdn.example.com/typed.png", appRepo.findByClientId(tenantId, "web-app")?.iconUrl)
        }

    // =========================================================================
    // Delete application
    // =========================================================================

    @Test
    fun `the delete page asks for the client ID`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp()

            val body = authed.get("/admin/workspaces/$tenantSlug/applications/web-app/delete").bodyAsText()

            assertTrue(body.contains("name=\"confirmClientId\""))
            assertTrue(body.contains("data-confirm-slug=\"web-app\""))
            assertTrue(body.contains(EnglishStrings.APP_DELETE_EFFECT_TOKENS))
        }

    @Test
    fun `a delete with the wrong client ID deletes nothing and says why`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp()

            val response =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/web-app/delete",
                    Parameters.build { append("confirmClientId", "Web App") },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(response.bodyAsText().contains(EnglishStrings.APP_DELETE_MISMATCH))
            assertTrue(appRepo.findByClientId(tenantId, "web-app") != null)
            assertEquals(0, auditLogPort.countOf(deleted))
        }

    @Test
    fun `a delete with the exact client ID deletes the application and returns to the list`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp()

            val response =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/web-app/delete",
                    Parameters.build { append("confirmClientId", "web-app") },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val location = response.headers["Location"]!!
            assertEquals("/admin/workspaces/$tenantSlug/applications?saved=deleted", location)
            assertEquals(null, appRepo.findByClientId(tenantId, "web-app"))
            assertEquals(1, auditLogPort.countOf(deleted))
            assertTrue(authed.get(location).bodyAsText().contains(EnglishStrings.TOAST_APP_DELETED))
        }

    @Test
    fun `a built-in application can't be deleted from the console`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp(clientId = "kotauth-portal")

            val detail = authed.get("/admin/workspaces/$tenantSlug/applications/kotauth-portal").bodyAsText()
            val response =
                authed.submitForm(
                    "/admin/workspaces/$tenantSlug/applications/kotauth-portal/delete",
                    Parameters.build { append("confirmClientId", "kotauth-portal") },
                )

            assertFalse(detail.contains("href=\"/admin/workspaces/$tenantSlug/applications/kotauth-portal/delete\""))
            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(appRepo.findByClientId(tenantId, "kotauth-portal") != null)
            assertEquals(0, auditLogPort.countOf(deleted))
        }

    @Test
    fun `another workspace's application is not found from this one`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            webApp(clientId = "master-app", tenant = masterTenant.id)
            val base = "/admin/workspaces/$tenantSlug/applications/master-app"

            assertEquals(HttpStatusCode.NotFound, authed.get(base).status)
            assertEquals(HttpStatusCode.NotFound, authed.get("$base/delete").status)
            assertEquals(
                HttpStatusCode.NotFound,
                authed
                    .submitForm(
                        "$base/redirect-uris",
                        Parameters.build { append("uri", "https://x.test/cb") },
                    ).status,
            )
            assertEquals(
                HttpStatusCode.NotFound,
                authed
                    .submitForm(
                        "$base/redirect-uris/remove",
                        Parameters.build { append("uri", "https://app.acme.test/callback") },
                    ).status,
            )
            assertEquals(
                HttpStatusCode.NotFound,
                authed.submitForm("$base/delete", Parameters.build { append("confirmClientId", "master-app") }).status,
            )
            assertTrue(appRepo.findByClientId(masterTenant.id, "master-app") != null)
            assertEquals(0, auditLogPort.countOf(updated) + auditLogPort.countOf(deleted))
        }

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
                auditLogRepository = auditLogRepo,
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, appRepo),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                keyProvisioningService = keyProvisioningService,
                encryptionService = encryptionService,
                userAttributeService =
                    com.kauth.domain.service.UserAttributeService(
                        userAttributeRepository = com.kauth.fakes.FakeUserAttributeRepository(),
                        userRepository = userRepo,
                    ),
                claimMapperService =
                    com.kauth.infrastructure.CachingClaimMapperService(
                        mapperRepository = com.kauth.fakes.FakeTenantClaimMapperRepository(),
                    ),
                resourceServerService = ResourceServerService(fakeResourceServerRepo, auditLogPort),
            )
        }
    }
}
