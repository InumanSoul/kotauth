package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminUserService
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.UsernameGenerator
import com.kauth.domain.service.WebAuthnService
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
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantClaimMapperRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.infrastructure.CachingClaimMapperService
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.KeyProvisioningService
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.install
import io.ktor.server.response.respond
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The users list (columns, status filter) and Create user (sections, name fields, first sign-in, created notice). */
class AdminUserDirectoryRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val emailPort = FakeEmailPort()
    private val hasher = FakePasswordHasher()

    private val workspace =
        Tenant(
            id = TenantId(2),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    @BeforeTest
    fun setup() {
        tenantRepo.add(Tenant(id = TenantId(1), slug = "master", displayName = "Master", issuerUrl = null))
        tenantRepo.add(workspace)
        userRepo.add(
            User(
                id = UserId(1),
                tenantId = TenantId(1),
                username = "admin",
                email = "admin@kotauth.dev",
                fullName = "Admin",
                passwordHash = hasher.hash("admin-pass"),
            ),
        )
        val adminRole = roleRepo.add(Role(tenantId = TenantId(1), name = "admin", scope = RoleScope.TENANT))
        roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)
    }

    private fun addUser(
        username: String,
        fullName: String = username,
        mfaEnabled: Boolean = false,
        enabled: Boolean = true,
        lastLoginAt: Instant? = null,
        lockedUntil: Instant? = null,
    ): User =
        userRepo.add(
            User(
                tenantId = workspace.id,
                username = username,
                email = "$username@acme.test",
                fullName = fullName,
                passwordHash = hasher.hash("pw"),
                mfaEnabled = mfaEnabled,
                enabled = enabled,
                lastLoginAt = lastLoginAt,
                lockedUntil = lockedUntil,
            ),
        )

    private fun addPasskey(user: User) =
        passkeys.save(
            WebAuthnCredential(
                userId = user.id!!,
                tenantId = workspace.id,
                credentialId = "cred-${user.username}",
                publicKeyCose = byteArrayOf(1),
                signCounter = 0,
                aaguid = null,
                transports = emptyList(),
                name = "Key",
                backupEligible = false,
                backupState = false,
                createdAt = Instant.now(),
                lastUsedAt = null,
            ),
        )

    private suspend fun ApplicationTestBuilder.signedIn(): HttpClient {
        application { installTestApp() }
        val client =
            createClient {
                install(HttpCookies)
                followRedirects = false
            }
        client.submitForm(url = "/test-admin-login", formParameters = Parameters.build { })
        return client
    }

    // ── Users list ───────────────────────────────────────────────────────

    @Test
    fun `each row shows the user, their second factor, their last sign-in and their status`() =
        testApplication {
            val ada =
                addUser("ada", "Ada Lovelace", mfaEnabled = true, lastLoginAt = Instant.parse("2026-12-03T21:48:00Z"))
            addPasskey(ada)
            addPasskey(addUser("bob", "Bob Ross"))
            addUser("cy", "Cy Twombly", mfaEnabled = true)
            addUser("dee", "Dee Dee")
            addUser("eve", "Eve Arden", enabled = false)
            addUser("flo", "Flo Jo", lockedUntil = Instant.now().plusSeconds(600))
            val client = signedIn()

            val body = client.get("/admin/workspaces/acme/users").bodyAsText()

            listOf("User", "Email", "Second factor", "Last sign-in", "Status").forEach {
                assertTrue(body.contains(">$it<"), "missing column $it")
            }
            val adaRow = body.split("<tr").first { it.contains("Ada Lovelace") }
            assertTrue(adaRow.contains(">ada<"), "the username sits under the full name")
            assertTrue(adaRow.contains("Authenticator and passkey"))
            assertTrue(adaRow.contains("Dec 3, 2026 21:48 UTC"), adaRow)
            assertTrue(adaRow.contains(">Active<"))
            assertTrue(body.split("<tr").first { it.contains("Bob Ross") }.contains(">Passkey<"))
            assertTrue(body.split("<tr").first { it.contains("Cy Twombly") }.contains(">Authenticator<"))
            val deeRow = body.split("<tr").first { it.contains("Dee Dee") }
            assertTrue(deeRow.contains(">None<") && deeRow.contains("Never"), deeRow)
            assertTrue(body.split("<tr").first { it.contains("Eve Arden") }.contains(">Disabled<"))
            assertTrue(body.split("<tr").first { it.contains("Flo Jo") }.contains(">Locked<"))
            assertEquals(1, passkeys.userIdsWithCredentialCalls, "passkeys are looked up once per page, not per row")
            assertFalse(body.contains(EnglishStrings.EMPTY_USERS_CLEAR_FILTER), "nothing to clear without a filter")
        }

    @Test
    fun `the status filter narrows the rows and the count and offers to clear it`() =
        testApplication {
            addUser("ada", "Ada Lovelace")
            addUser("flo", "Flo Jo", lockedUntil = Instant.now().plusSeconds(600))
            addUser("eve", "Eve Arden", enabled = false)
            val client = signedIn()

            val disabled = client.get("/admin/workspaces/acme/users?status=disabled").bodyAsText()
            val active = client.get("/admin/workspaces/acme/users?status=active").bodyAsText()

            assertTrue(disabled.contains("Eve Arden") && !disabled.contains("Ada Lovelace"))
            assertTrue(disabled.contains("Showing 1 of 1 user"), disabled.substringAfter("list-footer"))
            assertTrue(disabled.contains(">${EnglishStrings.EMPTY_USERS_CLEAR_FILTER}<"))
            val current = disabled.substringBefore("aria-current=\"true\"").substringAfterLast("<a")
            assertTrue(current.contains("href=\"/admin/workspaces/acme/users?status=disabled\""), current)
            assertTrue(active.contains("Ada Lovelace") && active.contains("Flo Jo") && !active.contains("Eve Arden"))
            assertTrue(active.contains("Showing 1–2 of 2 users"))
        }

    @Test
    fun `the filter links keep the search term`() =
        testApplication {
            addUser("ada", "Ada Lovelace")
            val client = signedIn()

            val body = client.get("/admin/workspaces/acme/users?q=ada&status=active").bodyAsText()

            assertTrue(body.contains("href=\"/admin/workspaces/acme/users?q=ada&amp;status=disabled\""), body)
            assertTrue(body.contains("name=\"status\" value=\"active\""), "the search box keeps the filter")
        }

    @Test
    fun `an unknown status is no filter at all`() =
        testApplication {
            addUser("ada", "Ada Lovelace")
            addUser("eve", "Eve Arden", enabled = false)
            val client = signedIn()

            val body = client.get("/admin/workspaces/acme/users?status=locked").bodyAsText()

            assertTrue(body.contains("Ada Lovelace") && body.contains("Eve Arden"))
            assertFalse(body.contains(EnglishStrings.EMPTY_USERS_CLEAR_FILTER))
        }

    @Test
    fun `a filter that matches nobody says so in one line and offers to clear it`() =
        testApplication {
            addUser("ada", "Ada Lovelace")
            val client = signedIn()

            val body = client.get("/admin/workspaces/acme/users?status=disabled").bodyAsText()

            assertTrue(body.contains("class=\"empty-line\""))
            assertTrue(body.contains(EnglishStrings.EMPTY_USERS_FILTERED))
            assertTrue(body.contains(EnglishStrings.EMPTY_USERS_CLEAR_FILTER))
            assertFalse(body.contains("Showing"))
        }

    // ── Create user ──────────────────────────────────────────────────────

    @Test
    fun `the create form asks who they are, then how they get in the first time`() =
        testApplication {
            val client = signedIn()

            val body = client.get("/admin/workspaces/acme/users/new").bodyAsText()

            val who = body.indexOf(EnglishStrings.CREATE_USER_WHO_HEADING)
            val access = body.indexOf(EnglishStrings.CREATE_USER_ACCESS_HEADING)
            assertTrue(who in 0 until access, "the sections come in order")
            assertTrue(body.contains("name=\"fullName\""))
            assertFalse(body.contains("name=\"givenName\""), "a full-name workspace asks for one name")
            assertTrue(body.contains("data-username-suggest"))
            assertFalse(body.contains("mustChangePassword"), "no first sign-in password box until that flow exists")
        }

    @Test
    fun `a first-and-last workspace asks for both names and builds the full name from them`() =
        testApplication {
            tenantRepo.add(workspace.copy(nameFormat = NameFormat.GIVEN_FAMILY))
            val client = signedIn()

            val form = client.get("/admin/workspaces/acme/users/new").bodyAsText()
            client.submitForm(
                url = "/admin/workspaces/acme/users",
                formParameters =
                    Parameters.build {
                        append("email", "ada@example.com")
                        append("givenName", "Ada")
                        append("familyName", "Lovelace")
                        append("setupMode", "password")
                        append("password", "correct-horse-battery")
                    },
            )

            assertTrue(form.contains("name=\"givenName\"") && form.contains("name=\"familyName\""))
            assertFalse(form.contains("name=\"fullName\""))
            for (field in listOf("givenName", "familyName")) {
                val tag = form.substringAfter("name=\"$field\"").substringBefore(">")
                assertFalse(tag.contains("required"), "a mononym can leave $field empty")
            }
            val stored = userRepo.findByEmail(workspace.id, "ada@example.com")!!
            assertEquals("Ada Lovelace", stored.fullName)
            assertEquals("Ada", stored.givenName)
        }

    @Test
    fun `a password user's page says it was created and offers to create another`() =
        testApplication {
            val client = signedIn()

            val response =
                client.submitForm(
                    url = "/admin/workspaces/acme/users",
                    formParameters =
                        Parameters.build {
                            append("username", "ada")
                            append("email", "ada@example.com")
                            append("fullName", "Ada Lovelace")
                            append("setupMode", "password")
                            append("password", "correct-horse-battery")
                        },
                )
            val location = response.headers["Location"]!!
            val detail = client.get(location).bodyAsText()

            assertEquals(HttpStatusCode.Found, response.status)
            val stored = userRepo.findByUsername(workspace.id, "ada")!!
            assertTrue(stored.requiredActions.isEmpty())
            assertEquals("/admin/workspaces/acme/users/${stored.id!!.value}?created=true", location)
            assertTrue(detail.contains(EnglishStrings.USER_CREATED), detail)
            assertTrue(detail.contains("href=\"/admin/workspaces/acme/users/new\""))
            assertTrue(detail.contains(EnglishStrings.USER_CREATED_CREATE_ANOTHER))
        }

    @Test
    fun `an invited user's page says the invite went out`() =
        testApplication {
            tenantRepo.add(
                workspace.copy(smtpEnabled = true, smtpHost = "smtp.acme.test", smtpFromAddress = "no-reply@acme.test"),
            )
            val client = signedIn()

            val location =
                client
                    .submitForm(
                        url = "/admin/workspaces/acme/users",
                        formParameters =
                            Parameters.build {
                                append("username", "ada")
                                append("email", "ada@example.com")
                                append("fullName", "Ada Lovelace")
                                append("setupMode", "invite")
                            },
                    ).headers["Location"]!!

            val stored = userRepo.findByUsername(workspace.id, "ada")!!
            assertEquals("/admin/workspaces/acme/users/${stored.id!!.value}?created=invited", location)
            assertTrue(client.get(location).bodyAsText().contains(EnglishStrings.USER_CREATED_INVITED))
            assertEquals(setOf(RequiredAction.SET_PASSWORD), stored.requiredActions)
            assertEquals(listOf("invite"), emailPort.sent.map { it.type })
        }

    @Test
    fun `an invite that could not be sent is not reported as sent`() =
        testApplication {
            val client = signedIn()

            val location =
                client
                    .submitForm(
                        url = "/admin/workspaces/acme/users",
                        formParameters =
                            Parameters.build {
                                append("username", "ada")
                                append("email", "ada@example.com")
                                append("setupMode", "invite")
                            },
                    ).headers["Location"]!!
            val detail = client.get(location).bodyAsText()

            val stored = userRepo.findByUsername(workspace.id, "ada")!!
            assertEquals("/admin/workspaces/acme/users/${stored.id!!.value}?saved=invite_send_failed", location)
            assertFalse(detail.contains(EnglishStrings.USER_CREATED_INVITED))
            assertTrue(detail.contains(EnglishStrings.TOAST_INVITE_SEND_FAILED), detail)
            assertTrue(emailPort.sent.isEmpty())
        }

    @Test
    fun `a refused create keeps the chosen first sign-in option`() =
        testApplication {
            // Invite is the default where email works, so a kept password choice shows.
            tenantRepo.add(
                workspace.copy(smtpEnabled = true, smtpHost = "smtp.acme.test", smtpFromAddress = "no-reply@acme.test"),
            )
            val client = signedIn()

            val body =
                client
                    .submitForm(
                        url = "/admin/workspaces/acme/users",
                        formParameters =
                            Parameters.build {
                                append("username", "ada")
                                append("email", "not-an-email")
                                append("setupMode", "password")
                                append("password", "correct-horse-battery")
                            },
                    ).bodyAsText()

            val radio = body.substringAfter("id=\"setupMode_password\"").substringBefore(">")
            assertTrue(radio.contains("checked"), radio)
        }

    private fun io.ktor.server.application.Application.installTestApp() {
        install(Sessions) {
            cookie<AdminSession>("KOTAUTH_ADMIN") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        val credentialFlowService =
            CredentialFlowService(
                userRepository = userRepo,
                tenantRepository = tenantRepo,
                sessionRepository = sessionRepo,
                passwordHasher = hasher,
                auditLog = auditLogPort,
                evTokenRepo = FakeEmailVerificationTokenRepository(),
                prTokenRepo = FakePasswordResetTokenRepository(),
                emailPort = emailPort,
                emailScope = CoroutineScope(Dispatchers.Unconfined),
                applicationRepository = appRepo,
            )
        routing {
            post("/test-admin-login") {
                call.sessions.set(AdminSession(userId = 1, tenantId = 1, username = "admin"))
                call.respond(HttpStatusCode.OK, "session set")
            }
            adminRoutes(
                accountService =
                    AdminAccountService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        auditLog = auditLogPort,
                        credentialFlowService = credentialFlowService,
                    ),
                workspaceSettingsService =
                    com.kauth.domain.service
                        .WorkspaceSettingsService(tenantRepo, auditLogPort),
                adminUserService =
                    AdminUserService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        sessionRepository = sessionRepo,
                        passwordHasher = hasher,
                        auditLog = auditLogPort,
                        credentialFlowService = credentialFlowService,
                        collisionCheck = IdentifierCollisionCheck(userRepo),
                        usernameGenerator = UsernameGenerator(userRepo),
                        applicationRepository = appRepo,
                    ),
                applicationManagementService =
                    com.kauth.domain.service.ApplicationManagementService(
                        applicationRepository = appRepo,
                        tenantRepository = tenantRepo,
                        passwordHasher = hasher,
                        auditLog = auditLogPort,
                    ),
                roleGroupService =
                    RoleGroupService(
                        roleRepository = roleRepo,
                        groupRepository = groupRepo,
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        applicationRepository = appRepo,
                        auditLog = auditLogPort,
                    ),
                appInfo = AppInfo(),
                tenantRepository = tenantRepo,
                applicationRepository = appRepo,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, appRepo),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                auditLogRepository = FakeAuditLogRepository(),
                keyProvisioningService = mockk<KeyProvisioningService>(relaxed = true),
                apiKeyService = ApiKeyService(apiKeyRepository = FakeApiKeyRepository(), tenantRepository = tenantRepo),
                encryptionService = EncryptionService("test-secret-key"),
                roleRepository = roleRepo,
                userAttributeService =
                    com.kauth.domain.service.UserAttributeService(
                        userAttributeRepository = FakeUserAttributeRepository(),
                        userRepository = userRepo,
                    ),
                claimMapperService =
                    CachingClaimMapperService(mapperRepository = FakeTenantClaimMapperRepository()),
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
                        credentialRepository = passkeys,
                        relyingParty = FakeRelyingPartyAdapter(),
                        secretKey = "test-secret-key",
                        auditLog = auditLogPort,
                        userRepository = userRepo,
                    ),
            )
        }
    }
}
