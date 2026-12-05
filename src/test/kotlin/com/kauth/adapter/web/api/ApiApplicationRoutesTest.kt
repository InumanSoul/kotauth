package com.kauth.adapter.web.api

import com.kauth.adapter.web.badRequestsAsClientErrors
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.Application
import com.kauth.domain.model.Asset
import com.kauth.domain.model.AssetFormat
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.ApiKeyResult
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.ApplicationManagementService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.ResourceServerService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.WebAuthnService
import com.kauth.domain.service.WebhookService
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAssetStore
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
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import com.kauth.infrastructure.ApiKeyPrincipal
import com.kauth.infrastructure.CachingClaimMapperService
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
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Integration tests for the v1.21.0 application CRUD endpoints:
 *   - POST   /applications
 *   - DELETE /applications/{id}
 *   - POST   /applications/{id}/regenerate-secret
 */
class ApiApplicationRoutesTest {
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
    private val assetStore = FakeAssetStore()

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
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
        ApplicationManagementService(
            applicationRepository = appRepo,
            tenantRepository = tenantRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            assetStore = assetStore,
            instanceBaseUrl = "https://id.example.com",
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

    private var rawApiKey: String = ""

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        appRepo.clear()
        apiKeyRepo.clear()
        auditLogRepo.clear()
        auditLogPort.clear()
        evTokenRepo.clear()
        prTokenRepo.clear()
        emailPort.clear()
        sessionRepo.clear()
        mfaRepo.clear()
        assetStore
            .listForTenant(
                TenantId(1),
            ).forEach { assetStore.deleteCurrent(it.tenantId, it.slot, it.applicationId) }

        tenantRepo.add(tenant)

        rawApiKey =
            (
                apiKeyService.create(
                    tenantId = TenantId(1),
                    name = "Test Key",
                    scopes = listOf(ApiScope.APPLICATIONS_WRITE, ApiScope.APPLICATIONS_READ),
                ) as ApiKeyResult.Success
            ).value.rawKey
    }

    private fun seedApp(
        clientId: String = "existing-app",
        accessType: String = "public",
    ): Application =
        appRepo.create(
            tenantId = TenantId(1),
            clientId = clientId,
            name = "Existing App",
            description = null,
            accessType = accessType,
            redirectUris = listOf("https://x/cb"),
            grantTypes = GrantType.defaultsFor(AccessType.fromValue(accessType)),
            clientSecretHash = null,
            audience = null,
        )

    private fun apiKeyMissingScope(scopes: List<String>): String =
        (
            apiKeyService.create(
                tenantId = TenantId(1),
                name = "Limited Key",
                scopes = scopes,
            ) as ApiKeyResult.Success
        ).value.rawKey

    private fun createAppBody(
        clientId: String = "new-app",
        accessType: String = "public",
        redirectUris: String = """["https://example.com/callback"]""",
    ) = """{"clientId":"$clientId","name":"New App","accessType":"$accessType","redirectUris":$redirectUris}"""

    // =========================================================================
    // POST /applications
    // =========================================================================

    @Test
    fun `POST applications creates a public app and returns clientSecret null`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(createAppBody(accessType = "public"))
                }

            assertEquals(HttpStatusCode.Created, response.status)
            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("new-app", body["application"]!!.jsonObject["clientId"]!!.jsonPrimitive.content)
            assertEquals(JsonNull, body["clientSecret"])
        }

    @Test
    fun `POST applications sets the audience in the same call`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"clientId":"spa","name":"SPA","accessType":"public",""" +
                            """"redirectUris":["https://example.com/cb"],"audience":"my-api"}""",
                    )
                }

            assertEquals(HttpStatusCode.Created, response.status)
            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals("my-api", body["application"]!!.jsonObject["audience"]!!.jsonPrimitive.content)
        }

    @Test
    fun `POST applications with a body that doesn't decode answers 400, not 500`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"clientId":"spa","name":"SPA","redirectUris":["https://example.com/cb"],"bogus":1}""")
                }

            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertEquals("application/problem+json", response.contentType()?.withoutParameters()?.toString())
        }

    @Test
    fun `POST applications creates a confidential app and returns non-null clientSecret`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(createAppBody(accessType = "confidential"))
                }

            assertEquals(HttpStatusCode.Created, response.status)
            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            val secret = body["clientSecret"]!!.jsonPrimitive.content
            assertTrue(secret.isNotBlank())
            val app = appRepo.findByClientId(TenantId(1), "new-app")!!
            assertEquals("hashed:$secret", appRepo.findClientSecretHash(app.id))
        }

    @Test
    fun `POST applications omitting grantTypes defaults to authorization code and refresh token`() =
        testApplication {
            application { installTestApp() }

            client.post("/t/acme/api/v1/applications") {
                bearerAuth(rawApiKey)
                contentType(ContentType.Application.Json)
                setBody(createAppBody())
            }

            val app = appRepo.findByClientId(TenantId(1), "new-app")!!
            assertEquals(setOf(GrantType.AUTHORIZATION_CODE, GrantType.REFRESH_TOKEN), app.grantTypes)
        }

    @Test
    fun `POST applications with explicit grantTypes stores exactly the requested set`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"clientId":"m2m-app","name":"M2M App","accessType":"confidential",""" +
                            """"redirectUris":[],"grantTypes":["client_credentials"]}""",
                    )
                }

            assertEquals(HttpStatusCode.Created, response.status)
            val app = appRepo.findByClientId(TenantId(1), "m2m-app")!!
            assertEquals(setOf(GrantType.CLIENT_CREDENTIALS), app.grantTypes)
        }

    @Test
    fun `POST applications returns 422 and does not create the app when grantTypes contains an unknown value`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"clientId":"typo-app","name":"Typo App","accessType":"public",""" +
                            """"redirectUris":["https://example.com/callback"],"grantTypes":["authorization_code","typo"]}""",
                    )
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(response.bodyAsText().contains("typo"))
            assertNull(appRepo.findByClientId(TenantId(1), "typo-app"))
        }

    @Test
    fun `POST applications returns 422 when clientId has uppercase`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(createAppBody(clientId = "New-App"))
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        }

    @Test
    fun `POST applications returns 422 when redirectUris is empty`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(createAppBody(redirectUris = "[]"))
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        }

    @Test
    fun `POST applications returns 409 when clientId already exists`() =
        testApplication {
            application { installTestApp() }
            seedApp(clientId = "new-app")

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(createAppBody(clientId = "new-app"))
                }

            assertEquals(HttpStatusCode.Conflict, response.status)
        }

    @Test
    fun `POST applications returns 409 when clientId matches a soft-deleted app`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(clientId = "new-app")
            appRepo.softDelete(app.id)
            // Confirm the reuse-blocking policy premise: soft-deleted apps are invisible to reads...
            assertNull(appRepo.findByClientId(TenantId(1), "new-app"))

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(createAppBody(clientId = "new-app"))
                }

            // ...but existsByClientId still sees them, so client_id remains globally unique.
            assertEquals(HttpStatusCode.Conflict, response.status)
        }

    @Test
    fun `scope enforcement key without APPLICATIONS_WRITE gets 403 on POST applications`() =
        testApplication {
            application { installTestApp() }
            val limitedKey = apiKeyMissingScope(listOf(ApiScope.APPLICATIONS_READ))

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(limitedKey)
                    contentType(ContentType.Application.Json)
                    setBody(createAppBody())
                }

            assertEquals(HttpStatusCode.Forbidden, response.status)
        }

    // =========================================================================
    // PUT /applications/{id}
    // =========================================================================

    @Test
    fun `a new application asks for consent unless the caller says otherwise, and PUT can turn it off`() =
        testApplication {
            application { installTestApp() }

            val created =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(createAppBody(clientId = "consenting-app"))
                }
            val application = jsonCodec.parseToJsonElement(created.bodyAsText()).jsonObject["application"]!!.jsonObject
            assertEquals("true", application["consentRequired"]!!.jsonPrimitive.content)
            val id = application["id"]!!.jsonPrimitive.content

            val renamed =
                client.put("/t/acme/api/v1/applications/$id") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"name":"Renamed"}""")
                }
            assertEquals(
                "true",
                jsonCodec.parseToJsonElement(renamed.bodyAsText()).jsonObject["consentRequired"].toString(),
            )

            client.put("/t/acme/api/v1/applications/$id") {
                bearerAuth(rawApiKey)
                contentType(ContentType.Application.Json)
                setBody("""{"consentRequired":false}""")
            }
            assertEquals(false, appRepo.findByClientId(TenantId(1), "consenting-app")!!.consentRequired)
        }

    @Test
    fun `PUT applications omitting grantTypes leaves the existing grants unchanged`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(clientId = "unchanged-app", accessType = "confidential")

            val response =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"name":"Renamed"}""")
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(app.grantTypes, appRepo.findById(app.id)!!.grantTypes)
        }

    @Test
    fun `PUT applications sets and clears the token lifetime and GET returns it`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(clientId = "ttl-app", accessType = "confidential")

            suspend fun put(body: String) =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }

            val set = put("""{"tokenExpiryOverride":900}""")
            assertEquals(HttpStatusCode.OK, set.status)
            assertTrue("\"tokenExpiryOverride\":900" in set.bodyAsText())
            assertEquals(900, appRepo.findById(app.id)!!.tokenExpiryOverride)

            assertEquals(HttpStatusCode.UnprocessableEntity, put("""{"tokenExpiryOverride":30}""").status)
            assertEquals(900, appRepo.findById(app.id)!!.tokenExpiryOverride)

            assertEquals(HttpStatusCode.OK, put("""{"tokenExpiryOverride":0}""").status)
            assertEquals(null, appRepo.findById(app.id)!!.tokenExpiryOverride)
        }

    @Test
    fun `POST applications sets the sign-in branding and returns it`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"clientId":"cobalto","name":"Cobalto","redirectUris":["https://example.com/cb"],""" +
                            """"loginTagline":"Your plant, in order","brandColor":"#0A6EBD"}""",
                    )
                }

            assertEquals(HttpStatusCode.Created, response.status)
            val app = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject["application"]!!.jsonObject
            assertEquals("Your plant, in order", app["loginTagline"]!!.jsonPrimitive.content)
            assertEquals("#0A6EBD", app["brandColor"]!!.jsonPrimitive.content)
        }

    @Test
    fun `PUT applications sets, keeps and clears the sign-in branding and refuses a non-hex colour`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(clientId = "brand-app", accessType = "public")

            suspend fun put(body: String) =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }

            val set = put("""{"loginTagline":"Invoices","brandColor":"#fc0"}""")
            assertEquals(HttpStatusCode.OK, set.status)
            assertTrue("\"brandColor\":\"#fc0\"" in set.bodyAsText())

            assertEquals(HttpStatusCode.UnprocessableEntity, put("""{"brandColor":"red"}""").status)
            assertEquals(HttpStatusCode.OK, put("""{"name":"Renamed"}""").status)
            assertEquals("#fc0", appRepo.findById(app.id)!!.brandColor)
            assertEquals("Invoices", appRepo.findById(app.id)!!.loginTagline)

            assertEquals(HttpStatusCode.OK, put("""{"loginTagline":"","brandColor":""}""").status)
            assertEquals(null, appRepo.findById(app.id)!!.brandColor)
            assertEquals(null, appRepo.findById(app.id)!!.loginTagline)
        }

    @Test
    fun `POST applications sets the icon and launcher URLs and returns them`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"clientId":"cobalto","name":"Cobalto","redirectUris":["https://app.example.com/cb"],""" +
                            """"iconUrl":"https://cdn.example.com/cobalto.svg",""" +
                            """"launcherUrl":"https://app.example.com/"}""",
                    )
                }

            assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
            val app = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject["application"]!!.jsonObject
            assertEquals("https://cdn.example.com/cobalto.svg", app["iconUrl"]!!.jsonPrimitive.content)
            assertEquals("https://app.example.com/", app["launcherUrl"]!!.jsonPrimitive.content)
            val stored = appRepo.findByClientId(TenantId(1), "cobalto")!!
            assertEquals("https://cdn.example.com/cobalto.svg", stored.iconUrl)
            assertEquals("https://app.example.com/", stored.launcherUrl)
        }

    @Test
    fun `POST applications refuses a launcher URL off the redirect origins, and creates nothing`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"clientId":"stray","name":"Stray","redirectUris":["https://app.example.com/cb"],""" +
                            """"launcherUrl":"https://elsewhere.example.com/"}""",
                    )
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertEquals(null, appRepo.findByClientId(TenantId(1), "stray"))
        }

    @Test
    fun `PUT applications sets, keeps and clears the icon and launcher URLs`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(clientId = "launch-app", accessType = "public")

            suspend fun put(body: String) =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }

            assertEquals(
                HttpStatusCode.OK,
                put("""{"iconUrl":"https://x/icon.png","launcherUrl":"https://x/home"}""").status,
            )
            assertEquals(HttpStatusCode.UnprocessableEntity, put("""{"iconUrl":"javascript:alert(1)"}""").status)
            assertEquals(HttpStatusCode.OK, put("""{"name":"Renamed"}""").status)
            assertEquals("https://x/icon.png", appRepo.findById(app.id)!!.iconUrl)
            assertEquals("https://x/home", appRepo.findById(app.id)!!.launcherUrl)

            assertEquals(HttpStatusCode.OK, put("""{"iconUrl":"","launcherUrl":""}""").status)
            assertEquals(null, appRepo.findById(app.id)!!.iconUrl)
            assertEquals(null, appRepo.findById(app.id)!!.launcherUrl)
        }

    private val iconHash = "b".repeat(64)
    private val iconPath = "/t/acme/assets/$iconHash.png"
    private val iconAbsolute = "https://id.example.com$iconPath"

    private fun seedAppWithUploadedIcon(): Application {
        val app = seedApp(clientId = "icon-app")
        assetStore.replace(
            Asset(
                tenantId = TenantId(1),
                applicationId = app.id,
                slot = AssetSlot.APP_ICON,
                format = AssetFormat.PNG,
                sha256 = iconHash,
                bytes = byteArrayOf(1),
                width = 1,
                height = 1,
                createdAt = java.time.Instant.now(),
            ),
        )
        applicationManagementService.updateApplication(app.id, TenantId(1), iconUrl = iconPath)
        return appRepo.findById(app.id)!!
    }

    @Test
    fun `GET application returns an uploaded icon as an absolute URL`() =
        testApplication {
            application { installTestApp() }
            val app = seedAppWithUploadedIcon()

            val response =
                client.get("/t/acme/api/v1/applications/${app.id.value}") { bearerAuth(rawApiKey) }

            val json = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals(iconAbsolute, json["iconUrl"]!!.jsonPrimitive.content)
            assertEquals(iconPath, appRepo.findById(app.id)!!.iconUrl)
        }

    @Test
    fun `PUT that sends the absolute icon URL back keeps the stored row and relative path`() =
        testApplication {
            application { installTestApp() }
            val app = seedAppWithUploadedIcon()

            val response =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"name":"Renamed","iconUrl":"$iconAbsolute"}""")
                }

            assertEquals(HttpStatusCode.OK, response.status)
            val json = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals(iconAbsolute, json["iconUrl"]!!.jsonPrimitive.content)
            assertEquals(iconPath, appRepo.findById(app.id)!!.iconUrl)
            assertTrue(assetStore.findCurrent(TenantId(1), AssetSlot.APP_ICON, app.id) != null)
        }

    @Test
    fun `PUT that sends the relative icon path keeps the stored row`() =
        testApplication {
            application { installTestApp() }
            val app = seedAppWithUploadedIcon()

            val response =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"iconUrl":"$iconPath"}""")
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(iconPath, appRepo.findById(app.id)!!.iconUrl)
            assertTrue(assetStore.findCurrent(TenantId(1), AssetSlot.APP_ICON, app.id) != null)
        }

    @Test
    fun `PUT with another application's icon path is refused and both rows survive`() =
        testApplication {
            application { installTestApp() }
            val owner = seedAppWithUploadedIcon()
            val other = seedApp(clientId = "other-app")
            val otherHash = "d".repeat(64)
            assetStore.replace(
                Asset(
                    tenantId = TenantId(1),
                    applicationId = other.id,
                    slot = AssetSlot.APP_ICON,
                    format = AssetFormat.PNG,
                    sha256 = otherHash,
                    bytes = byteArrayOf(2),
                    width = 1,
                    height = 1,
                    createdAt = java.time.Instant.now(),
                ),
            )
            val otherPath = "/t/acme/assets/$otherHash.png"
            applicationManagementService.updateApplication(other.id, TenantId(1), iconUrl = otherPath)

            val response =
                client.put("/t/acme/api/v1/applications/${other.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"iconUrl":"$iconPath"}""")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertEquals(otherPath, appRepo.findById(other.id)!!.iconUrl)
            assertTrue(assetStore.findCurrent(TenantId(1), AssetSlot.APP_ICON, owner.id) != null)
            assertTrue(assetStore.findCurrent(TenantId(1), AssetSlot.APP_ICON, other.id) != null)
        }

    @Test
    fun `PUT with another https icon URL replaces the uploaded icon and deletes its row`() =
        testApplication {
            application { installTestApp() }
            val app = seedAppWithUploadedIcon()

            val response =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"iconUrl":"https://cdn.example.com/icon.png"}""")
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("https://cdn.example.com/icon.png", appRepo.findById(app.id)!!.iconUrl)
            assertNull(assetStore.findCurrent(TenantId(1), AssetSlot.APP_ICON, app.id))
        }

    @Test
    fun `PUT applications with explicit grantTypes replaces the stored set`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(clientId = "narrowed-app", accessType = "confidential")

            val response =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"grantTypes":["client_credentials"]}""")
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(setOf(GrantType.CLIENT_CREDENTIALS), appRepo.findById(app.id)!!.grantTypes)
        }

    @Test
    fun `PUT applications can demote a confidential app to public once client_credentials is dropped`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(clientId = "demoted-app", accessType = "confidential")

            val response =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"accessType":"public","redirectUris":["https://x/cb"],""" +
                            """"grantTypes":["authorization_code","refresh_token"]}""",
                    )
                }

            assertEquals(HttpStatusCode.OK, response.status)
            val updated = appRepo.findById(app.id)!!
            assertEquals(AccessType.PUBLIC, updated.accessType)
            assertEquals(setOf(GrantType.AUTHORIZATION_CODE, GrantType.REFRESH_TOKEN), updated.grantTypes)
        }

    @Test
    fun `PUT applications returns 422 and leaves grants unchanged when grantTypes contains an unknown value`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(clientId = "typo-update-app", accessType = "confidential")

            val response =
                client.put("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"grantTypes":["typo"]}""")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertEquals(app.grantTypes, appRepo.findById(app.id)!!.grantTypes)
        }

    @Test
    fun `GET application includes grantTypes`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(clientId = "readable-app", accessType = "confidential")

            val response =
                client.get("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.OK, response.status)
            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            val grantTypes = body["grantTypes"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
            assertEquals(setOf("authorization_code", "client_credentials", "refresh_token"), grantTypes)
        }

    // =========================================================================
    // DELETE /applications/{id}
    // =========================================================================

    @Test
    fun `DELETE applications returns 204 and marks app as deleted`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp()

            val response =
                client.delete("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NoContent, response.status)
            assertNull(appRepo.findById(app.id))
            assertEquals(1, auditLogPort.countOf(com.kauth.domain.model.AuditEventType.ADMIN_CLIENT_DELETED))
        }

    @Test
    fun `DELETE applications subsequent GET returns 404`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp()

            client.delete("/t/acme/api/v1/applications/${app.id.value}") {
                bearerAuth(rawApiKey)
            }
            val getResponse =
                client.get("/t/acme/api/v1/applications/${app.id.value}") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NotFound, getResponse.status)
        }

    @Test
    fun `DELETE applications returns 404 for unknown id`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.delete("/t/acme/api/v1/applications/99999") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NotFound, response.status)
        }

    // =========================================================================
    // POST /applications/{id}/regenerate-secret
    // =========================================================================

    @Test
    fun `POST regenerate-secret returns new secret and hashes it into storage`() =
        testApplication {
            application { installTestApp() }
            val app = seedApp(accessType = "confidential")

            val response =
                client.post("/t/acme/api/v1/applications/${app.id.value}/regenerate-secret") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.Created, response.status)
            val body = jsonCodec.parseToJsonElement(response.bodyAsText()).jsonObject
            val secret = body["clientSecret"]!!.jsonPrimitive.content
            assertTrue(secret.isNotBlank())
            assertEquals("hashed:$secret", appRepo.findClientSecretHash(app.id))
        }

    @Test
    fun `POST regenerate-secret returns 404 for unknown id`() =
        testApplication {
            application { installTestApp() }

            val response =
                client.post("/t/acme/api/v1/applications/99999/regenerate-secret") {
                    bearerAuth(rawApiKey)
                }

            assertEquals(HttpStatusCode.NotFound, response.status)
        }

    // -------------------------------------------------------------------------
    // Test wiring
    // -------------------------------------------------------------------------

    private fun io.ktor.server.application.Application.installTestApp() {
        install(ContentNegotiation) { json() }
        install(io.ktor.server.plugins.statuspages.StatusPages) {
            badRequestsAsClientErrors { respond(it) }
        }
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
            )
        }
    }
}
