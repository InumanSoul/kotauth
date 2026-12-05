package com.kauth.adapter.web.api

import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.ApiKeyResult
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.BotCheckSettingsService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.ResourceServerService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.WebAuthnService
import com.kauth.domain.service.WebhookService
import com.kauth.domain.service.WorkspacePatchService
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantClaimMapperRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import com.kauth.infrastructure.ApiKeyPrincipal
import com.kauth.infrastructure.CachingClaimMapperService
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Integration tests for the v1.21.0 read-only `GET /workspace` endpoint.
 */
class ApiWorkspaceRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val apiKeyRepo = FakeApiKeyRepository()
    private val auditLogRepo = FakeAuditLogRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val evTokenRepo = FakeEmailVerificationTokenRepository()
    private val prTokenRepo = FakePasswordResetTokenRepository()
    private val emailPort = FakeEmailPort()
    private val userAttributeRepo = FakeUserAttributeRepository()
    private val claimMapperRepo = FakeTenantClaimMapperRepository()
    private val mfaRepo = FakeMfaRepository()
    private val hasher = FakePasswordHasher()

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = "https://acme.kotauth.dev",
            theme = TenantTheme.DEFAULT,
            passkeysEnabled = true,
            securityConfig =
                SecurityConfig(
                    passwordMinLength = 12,
                    passwordRequireSpecial = true,
                    passwordRequireUppercase = true,
                    passwordRequireNumber = true,
                    passwordHistoryCount = 5,
                    passwordMaxAgeDays = 90,
                    passwordBlacklistEnabled = true,
                    mfaPolicy = "required",
                    lockoutMaxAttempts = 5,
                    lockoutDurationMinutes = 30,
                    corsAllowCredentials = true,
                    hibpCheckEnabled = true,
                    magicLinkEnabled = true,
                    magicLinkTokenTtlMinutes = 20,
                    passwordLoginEnabled = true,
                    emailOtpSignupEnabled = true,
                    emailOtpLockoutThreshold = 3,
                    emailOtpLoginEnabled = true,
                ),
            smtpHost = "smtp.acme.example",
            smtpUsername = "smtp-user",
            smtpPassword = "super-secret-smtp-password",
            smtpFromAddress = "noreply@acme.example",
            smtpEnabled = true,
        )

    private val apiKeyService = ApiKeyService(apiKeyRepository = apiKeyRepo, tenantRepository = tenantRepo)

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
        MfaService(
            mfaRepository = mfaRepo,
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

    private val userAttributeService =
        com.kauth.domain.service.UserAttributeService(
            userAttributeRepository = userAttributeRepo,
            userRepository = userRepo,
        )

    private val claimMapperService =
        CachingClaimMapperService(mapperRepository = claimMapperRepo)

    private val jsonCodec = Json { ignoreUnknownKeys = true }

    private val workspacePatchService =
        WorkspacePatchService(
            tenantRepository = tenantRepo,
            workspaceSettingsService =
                WorkspaceSettingsService(tenantRepo, auditLogPort, themeRepository = FakeThemeRepository()),
            accountService = adminService,
            availableLocales = { setOf("en", "es") },
            transactionRunner = com.kauth.fakes.FakeTransactionRunner(tenantRepo),
            botCheckSettingsService = BotCheckSettingsService(tenantRepo, auditLogPort),
        )

    private var rawApiKey: String = ""

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        apiKeyRepo.clear()
        auditLogRepo.clear()
        auditLogPort.clear()
        evTokenRepo.clear()
        prTokenRepo.clear()
        emailPort.clear()
        sessionRepo.clear()
        mfaRepo.clear()

        tenantRepo.add(tenant)
        tenantRepo.add(Tenant(id = TenantId(2), slug = "other", displayName = "Other", issuerUrl = null))

        rawApiKey =
            (
                apiKeyService.create(
                    tenantId = TenantId(1),
                    name = "Test Key",
                    scopes = listOf(ApiScope.WORKSPACE_READ),
                ) as ApiKeyResult.Success
            ).value.rawKey
    }

    private fun apiKeyMissingScope(scopes: List<String>): String =
        (
            apiKeyService.create(
                tenantId = TenantId(1),
                name = "Limited Key",
                scopes = scopes,
            ) as ApiKeyResult.Success
        ).value.rawKey

    @Test
    fun `GET workspace returns tenant metadata`() =
        testApplication {
            application { installTestApp() }

            val response = client.get("/t/acme/api/v1/workspace") { bearerAuth(rawApiKey) }

            assertEquals(HttpStatusCode.OK, response.status)
            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals(1, body["id"]!!.jsonPrimitive.content.toInt())
            assertEquals("acme", body["slug"]!!.jsonPrimitive.content)
            assertEquals("Acme Corp", body["displayName"]!!.jsonPrimitive.content)
            assertEquals("https://acme.kotauth.dev", body["issuerUrl"]!!.jsonPrimitive.content)
        }

    @Test
    fun `GET workspace signInMethods reflects SecurityConfig flags`() =
        testApplication {
            application { installTestApp() }

            val response = client.get("/t/acme/api/v1/workspace") { bearerAuth(rawApiKey) }

            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            val signInMethods = body["signInMethods"]!!.jsonObject
            assertTrue(signInMethods["password"]!!.jsonPrimitive.boolean)
            assertTrue(signInMethods["passkey"]!!.jsonPrimitive.boolean)
            assertTrue(signInMethods["magicLink"]!!.jsonPrimitive.boolean)
            assertTrue(signInMethods["emailOtp"]!!.jsonPrimitive.boolean)
        }

    @Test
    fun `GET workspace passwordPolicy reflects SecurityConfig`() =
        testApplication {
            application { installTestApp() }

            val response = client.get("/t/acme/api/v1/workspace") { bearerAuth(rawApiKey) }

            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            val passwordPolicy = body["passwordPolicy"]!!.jsonObject
            assertEquals(12, passwordPolicy["minLength"]!!.jsonPrimitive.content.toInt())
            assertTrue(passwordPolicy["requireSpecial"]!!.jsonPrimitive.boolean)
            assertTrue(passwordPolicy["requireUppercase"]!!.jsonPrimitive.boolean)
            assertTrue(passwordPolicy["requireNumber"]!!.jsonPrimitive.boolean)
            assertEquals(5, passwordPolicy["historyCount"]!!.jsonPrimitive.content.toInt())
            assertEquals(90, passwordPolicy["maxAgeDays"]!!.jsonPrimitive.content.toInt())
            assertTrue(passwordPolicy["blacklistEnabled"]!!.jsonPrimitive.boolean)
            assertTrue(passwordPolicy["hibpCheckEnabled"]!!.jsonPrimitive.boolean)
        }

    @Test
    fun `GET workspace does NOT expose smtpHost or smtpPassword under any key`() =
        testApplication {
            application { installTestApp() }

            val response = client.get("/t/acme/api/v1/workspace") { bearerAuth(rawApiKey) }
            val rawBody = response.bodyAsText()

            assertFalse(rawBody.contains("smtp", ignoreCase = true))
        }

    @Test
    fun `GET workspace mfaPolicy round-trips string`() =
        testApplication {
            application { installTestApp() }

            val response = client.get("/t/acme/api/v1/workspace") { bearerAuth(rawApiKey) }

            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("required", body["mfaPolicy"]!!.jsonPrimitive.content)
        }

    @Test
    fun `GET workspace 403 when key lacks workspace_read scope`() =
        testApplication {
            application { installTestApp() }
            val limitedKey = apiKeyMissingScope(listOf(ApiScope.USERS_READ))

            val response = client.get("/t/acme/api/v1/workspace") { bearerAuth(limitedKey) }

            assertEquals(HttpStatusCode.Forbidden, response.status)
        }

    // -------------------------------------------------------------------------
    // PATCH /workspace
    // -------------------------------------------------------------------------

    private fun writeKey(): String = apiKeyMissingScope(listOf(ApiScope.WORKSPACE_READ, ApiScope.WORKSPACE_WRITE))

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.patchWorkspace(
        body: String,
        key: String = writeKey(),
        slug: String = "acme",
    ) = client.patch("/t/$slug/api/v1/workspace") {
        bearerAuth(key)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    @Test
    fun `PATCH workspace changes the given settings and GET shows them`() =
        testApplication {
            application { installTestApp() }

            val response =
                patchWorkspace(
                    """
                    {"registrationEnabled": false, "mfaPolicy": "optional", "tokenExpirySeconds": 600,
                     "signInMethods": {"password": false},
                     "passwordPolicy": {"minLength": 16},
                     "lockoutMaxAttempts": 3, "loginIdentifierMode": "email", "usernameChangeEnabled": true,
                     "signInFlow": "identifier_first", "nameFormat": "given_family"}
                    """.trimIndent(),
                )
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

            val body =
                jsonCodec
                    .parseToJsonElement(
                        client.get("/t/acme/api/v1/workspace") { bearerAuth(rawApiKey) }.bodyAsText(),
                    ).jsonObject
            assertFalse(body["registrationEnabled"]!!.jsonPrimitive.boolean)
            assertEquals("optional", body["mfaPolicy"]!!.jsonPrimitive.content)
            assertEquals(600, body["tokenExpirySeconds"]!!.jsonPrimitive.content.toInt())
            assertFalse(body["signInMethods"]!!.jsonObject["password"]!!.jsonPrimitive.boolean)
            assertTrue(body["signInMethods"]!!.jsonObject["emailOtp"]!!.jsonPrimitive.boolean)
            assertEquals(
                16,
                body["passwordPolicy"]!!
                    .jsonObject["minLength"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
            assertEquals(3, body["lockoutMaxAttempts"]!!.jsonPrimitive.content.toInt())
            assertEquals("EMAIL", body["loginIdentifierMode"]!!.jsonPrimitive.content)
            assertTrue(body["usernameChangeEnabled"]!!.jsonPrimitive.boolean)
            assertEquals("IDENTIFIER_FIRST", body["signInFlow"]!!.jsonPrimitive.content)
            assertEquals("GIVEN_FAMILY", body["nameFormat"]!!.jsonPrimitive.content)
            // Untouched fields keep their values.
            assertEquals("Acme Corp", body["displayName"]!!.jsonPrimitive.content)
            assertTrue(body["passwordPolicy"]!!.jsonObject["requireSpecial"]!!.jsonPrimitive.boolean)
        }

    @Test
    fun `PATCH workspace sets the bot check and never returns the secret key`() =
        testApplication {
            application { installTestApp() }

            val response =
                patchWorkspace(
                    """
                    {"botCheck": {"enabled": true, "provider": "turnstile",
                                  "siteKey": "site-key-123", "secretKey": "secret-456"}}
                    """.trimIndent(),
                )
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
            assertFalse(response.bodyAsText().contains("secret-456"))

            val raw = client.get("/t/acme/api/v1/workspace") { bearerAuth(rawApiKey) }.bodyAsText()
            assertFalse(raw.contains("secret-456"), "the secret key is write-only")
            val botCheck = jsonCodec.parseToJsonElement(raw).jsonObject["botCheck"]!!.jsonObject
            assertTrue(botCheck["enabled"]!!.jsonPrimitive.boolean)
            assertEquals("TURNSTILE", botCheck["provider"]!!.jsonPrimitive.content)
            assertEquals("site-key-123", botCheck["siteKey"]!!.jsonPrimitive.content)
            assertTrue(botCheck["secretKeySet"]!!.jsonPrimitive.boolean)
            assertFalse(botCheck["failOpen"]!!.jsonPrimitive.boolean)
            assertEquals("secret-456", tenantRepo.findBySlug("acme")!!.botCheck.secretKey)
        }

    @Test
    fun `GET workspace shows the bot check off by default`() =
        testApplication {
            application { installTestApp() }

            val raw = client.get("/t/acme/api/v1/workspace") { bearerAuth(rawApiKey) }.bodyAsText()
            val botCheck = jsonCodec.parseToJsonElement(raw).jsonObject["botCheck"]!!.jsonObject

            assertFalse(botCheck["enabled"]!!.jsonPrimitive.boolean)
            assertFalse(botCheck["secretKeySet"]!!.jsonPrimitive.boolean)
        }

    @Test
    fun `PATCH workspace refuses to turn the bot check on without keys, and an unknown provider`() =
        testApplication {
            application { installTestApp() }

            val key = writeKey()
            val noKeys = patchWorkspace("""{"botCheck": {"enabled": true}}""", key)
            val unknown = patchWorkspace("""{"botCheck": {"provider": "recaptcha"}}""", key)

            assertEquals(HttpStatusCode.UnprocessableEntity, noKeys.status)
            assertEquals(HttpStatusCode.UnprocessableEntity, unknown.status)
            assertTrue(unknown.bodyAsText().contains("botCheck.provider"))
            assertFalse(tenantRepo.findBySlug("acme")!!.botCheck.enabled)
        }

    @Test
    fun `PATCH workspace sets, normalizes and clears the public domain, and refuses a path`() =
        testApplication {
            application { installTestApp() }
            val key = writeKey()

            val set = patchWorkspace("""{"publicBaseUrl": "https://Auth.Acme.test/"}""", key)
            val withPath = patchWorkspace("""{"publicBaseUrl": "https://auth.acme.test/t/acme"}""", key)
            val cleared = patchWorkspace("""{"publicBaseUrl": ""}""", key)

            assertEquals(HttpStatusCode.OK, set.status, set.bodyAsText())
            assertEquals(
                "https://auth.acme.test",
                jsonCodec
                    .parseToJsonElement(set.bodyAsText())
                    .jsonObject["publicBaseUrl"]!!
                    .jsonPrimitive.content,
            )
            assertEquals(HttpStatusCode.UnprocessableEntity, withPath.status)
            assertEquals(HttpStatusCode.OK, cleared.status)
            assertTrue(
                jsonCodec
                    .parseToJsonElement(cleared.bodyAsText())
                    .jsonObject["publicBaseUrl"]
                    .let { it == null || it.toString() == "null" },
            )
        }

    @Test
    fun `PATCH workspace sets defaultLocale`() =
        testApplication {
            application { installTestApp() }

            val response = patchWorkspace("""{"defaultLocale": "es"}""")

            assertEquals(HttpStatusCode.OK, response.status)
            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("es", body["defaultLocale"]!!.jsonPrimitive.content)
        }

    @Test
    fun `PATCH workspace writes SMTP and never returns the password`() =
        testApplication {
            application { installTestApp() }

            val response =
                patchWorkspace(
                    """{"smtp": {"host": "mail.acme.example", "port": 2525, "password": "new-smtp-secret"}}""",
                )

            assertEquals(HttpStatusCode.OK, response.status)
            assertFalse(response.bodyAsText().contains("new-smtp-secret"))
            assertFalse(response.bodyAsText().contains("smtp", ignoreCase = true))
            val stored = tenantRepo.findBySlug("acme")!!
            assertEquals("mail.acme.example", stored.smtpHost)
            assertEquals(2525, stored.smtpPort)
            assertEquals("new-smtp-secret", stored.smtpPassword)
            assertEquals("noreply@acme.example", stored.smtpFromAddress)
        }

    @Test
    fun `PATCH workspace switches SMTP off and reports email delivery as not ready`() =
        testApplication {
            application { installTestApp() }

            val response = patchWorkspace("""{"smtp": {"enabled": false}}""")

            assertEquals(HttpStatusCode.OK, response.status)
            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            assertFalse(body["emailDeliveryReady"]!!.jsonPrimitive.boolean)
            assertEquals("super-secret-smtp-password", tenantRepo.findBySlug("acme")!!.smtpPassword)
        }

    @Test
    fun `PATCH workspace 403 when key lacks workspace_write scope`() =
        testApplication {
            application { installTestApp() }

            val response = patchWorkspace("""{"registrationEnabled": false}""", key = rawApiKey)

            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertTrue(tenantRepo.findBySlug("acme")!!.registrationEnabled)
        }

    @Test
    fun `PATCH workspace with a key of another workspace changes nothing`() =
        testApplication {
            application { installTestApp() }

            val response = patchWorkspace("""{"registrationEnabled": false}""", slug = "other")

            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertTrue(tenantRepo.findBySlug("other")!!.registrationEnabled)
        }

    @Test
    fun `PATCH workspace 400 on an unknown field`() =
        testApplication {
            application { installTestApp() }

            val response = patchWorkspace("""{"registrationEnabld": false}""")

            assertEquals(HttpStatusCode.BadRequest, response.status)
        }

    @Test
    fun `PATCH workspace 422 on an invalid value, leaving the workspace unchanged`() =
        testApplication {
            application { installTestApp() }

            val response =
                patchWorkspace("""{"registrationEnabled": false, "smtp": {"port": 2525}, "mfaPolicy": "sometimes"}""")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val stored = tenantRepo.findBySlug("acme")!!
            assertTrue(stored.registrationEnabled)
            assertEquals(587, stored.smtpPort)
        }

    @Test
    fun `PATCH workspace 422 on an unknown loginIdentifierMode, signInFlow, nameFormat or locale`() =
        testApplication {
            application { installTestApp() }
            val key = writeKey()

            val flow = patchWorkspace("""{"signInFlow": "two_step"}""", key)
            assertEquals(HttpStatusCode.UnprocessableEntity, flow.status)
            assertTrue(flow.bodyAsText().contains("signInFlow must be one of: SINGLE_PAGE, IDENTIFIER_FIRST."))

            assertEquals(
                HttpStatusCode.UnprocessableEntity,
                patchWorkspace("""{"loginIdentifierMode": "phone"}""", key).status,
            )
            assertEquals(HttpStatusCode.UnprocessableEntity, patchWorkspace("""{"defaultLocale": "xx"}""", key).status)

            val names = patchWorkspace("""{"nameFormat": "nickname"}""", key)
            assertEquals(HttpStatusCode.UnprocessableEntity, names.status)
            assertTrue(names.bodyAsText().contains("nameFormat must be one of: FULL_NAME, GIVEN_FAMILY."))
        }

    // -------------------------------------------------------------------------
    // Test wiring
    // -------------------------------------------------------------------------

    @Test
    fun `every REST admin event names the API key that made the call`() =
        testApplication {
            application { installTestApp() }
            val created =
                apiKeyService.create(
                    tenantId = TenantId(1),
                    name = "Provisioning",
                    scopes =
                        listOf(
                            ApiScope.APPLICATIONS_WRITE,
                            ApiScope.WORKSPACE_WRITE,
                            ApiScope.ROLES_WRITE,
                            ApiScope.USERS_WRITE,
                            ApiScope.RESOURCE_SERVERS_WRITE,
                        ),
                ) as ApiKeyResult.Success
            val key = created.value
            auditLogPort.clear()

            suspend fun send(
                path: String,
                body: String,
                method: io.ktor.http.HttpMethod = io.ktor.http.HttpMethod.Post,
            ) = client.request("/t/acme/api/v1$path") {
                this.method = method
                bearerAuth(key.rawKey)
                header(HttpHeaders.UserAgent, "provisioner/1.0")
                contentType(ContentType.Application.Json)
                setBody(body)
            }

            val responses =
                listOf(
                    send(
                        "/applications",
                        """{"clientId":"web","name":"Web","redirectUris":["https://app.example/cb"]}""",
                    ),
                    send(
                        "/workspace",
                        """{"displayName":"Acme Inc","botCheck":{"enabled":true,"provider":"turnstile",""" +
                            """"siteKey":"site-key-123","secretKey":"secret-456"}}""",
                        io.ktor.http.HttpMethod.Patch,
                    ),
                    send("/roles", """{"name":"editor"}"""),
                    send(
                        "/users",
                        """{"username":"ada","email":"ada@acme.example","fullName":"Ada L","password":"Str0ng!Passw0rd"}""",
                    ),
                    send("/resource-servers", """{"identifier":"https://api.acme.dev","name":"Acme API"}"""),
                )
            responses.forEach { assertTrue(it.status.isSuccess(), "${it.status}: ${it.bodyAsText()}") }
            val resourceServerId =
                jsonCodec
                    .parseToJsonElement(responses.last().bodyAsText())
                    .jsonObject["id"]!!
                    .jsonPrimitive.content
            assertTrue(
                send(
                    "/resource-servers/$resourceServerId",
                    """{"name":"Acme API v2"}""",
                    io.ktor.http.HttpMethod.Put,
                ).status.isSuccess(),
            )

            val adminEvents = auditLogPort.events.filter { it.eventType.name.startsWith("ADMIN_") }
            assertEquals(
                setOf(
                    AuditEventType.ADMIN_CLIENT_CREATED,
                    AuditEventType.ADMIN_TENANT_UPDATED,
                    AuditEventType.ADMIN_BOT_CHECK_UPDATED,
                    AuditEventType.ADMIN_ROLE_CREATED,
                    AuditEventType.ADMIN_USER_CREATED,
                    AuditEventType.ADMIN_API_CREATED,
                    AuditEventType.ADMIN_API_UPDATED,
                ),
                adminEvents.map { it.eventType }.toSet(),
            )
            adminEvents.forEach { event ->
                assertEquals("Provisioning", event.details["apiKeyName"], "${event.eventType}")
                assertEquals(key.apiKey.id.toString(), event.details["apiKeyId"], "${event.eventType}")
                assertEquals("provisioner/1.0", event.userAgent, "${event.eventType}")
                assertNotNull(event.ipAddress, "${event.eventType}")
            }

            val other =
                apiKeyService.create(
                    tenantId = TenantId(1),
                    name = "Other",
                    scopes = listOf(ApiScope.ROLES_WRITE),
                ) as ApiKeyResult.Success
            auditLogPort.clear()
            val secondCall =
                client.request("/t/acme/api/v1/roles") {
                    method = io.ktor.http.HttpMethod.Post
                    bearerAuth(other.value.rawKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"name":"viewer"}""")
                }
            assertTrue(secondCall.status.isSuccess())
            val secondEvent = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_ROLE_CREATED }
            assertEquals("Other", secondEvent.details["apiKeyName"])
            assertEquals(
                other.value.apiKey.id
                    .toString(),
                secondEvent.details["apiKeyId"],
            )
            val everything = adminEvents.flatMap { it.details.values }.joinToString("\n")
            assertFalse(everything.contains(key.rawKey))
            assertFalse(everything.contains(key.apiKey.keyHash))
            assertFalse(everything.contains("secret-456"))
        }

    private fun io.ktor.server.application.Application.installTestApp() {
        install(ContentNegotiation) { json() }
        install(Authentication) {
            bearer("api-key") {
                realm = "KotAuth REST API"
                authenticate { creds ->
                    if (creds.token.startsWith("kauth_")) ApiKeyPrincipal(rawToken = creds.token) else null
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
                workspacePatchService = workspacePatchService,
            )
        }
    }
}
