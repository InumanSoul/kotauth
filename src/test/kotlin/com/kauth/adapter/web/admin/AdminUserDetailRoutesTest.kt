package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Group
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Session
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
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
import com.kauth.fakes.FakeTenantKeyRepository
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The user page: header menus, its sections, and managing the user's roles and groups from it. */
class AdminUserDetailRoutesTest {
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
    private val otherWorkspace = Tenant(id = TenantId(3), slug = "other", displayName = "Other", issuerUrl = null)

    @BeforeTest
    fun setup() {
        tenantRepo.add(Tenant(id = TenantId(1), slug = "master", displayName = "Master", issuerUrl = null))
        tenantRepo.add(workspace)
        tenantRepo.add(otherWorkspace)
        userRepo.add(
            User(
                id = ADMIN_ID,
                tenantId = TenantId(1),
                username = "admin",
                email = "admin@kotauth.dev",
                fullName = "Admin",
                passwordHash = hasher.hash("admin-pass"),
            ),
        )
        val adminRole = roleRepo.add(Role(tenantId = TenantId(1), name = "admin", scope = RoleScope.TENANT))
        roleRepo.assignRoleToUser(ADMIN_ID, adminRole.id!!)
    }

    private fun addUser(
        username: String,
        fullName: String = username,
        tenantId: TenantId = workspace.id,
        createdAt: Instant? = null,
        lastLoginAt: Instant? = null,
    ): User =
        userRepo.add(
            User(
                tenantId = tenantId,
                username = username,
                email = "$username@acme.test",
                fullName = fullName,
                passwordHash = hasher.hash("pw"),
                createdAt = createdAt,
                lastLoginAt = lastLoginAt,
                lastPasswordChangeAt = Instant.parse("2026-11-30T10:00:00Z"),
            ),
        )

    private fun role(
        name: String,
        tenantId: TenantId = workspace.id,
        scope: RoleScope = RoleScope.TENANT,
        clientId: ApplicationId? = null,
    ): Role = roleRepo.add(Role(tenantId = tenantId, name = name, scope = scope, clientId = clientId))

    private fun group(
        name: String,
        tenantId: TenantId = workspace.id,
        parent: Group? = null,
    ): Group = groupRepo.add(Group(tenantId = tenantId, name = name, parentGroupId = parent?.id))

    private fun app(name: String): Application =
        appRepo.add(
            Application(
                id = ApplicationId(0),
                tenantId = workspace.id,
                clientId = name.lowercase(),
                name = name,
                description = null,
                accessType = AccessType.PUBLIC,
                enabled = true,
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

    /** The markup from section [id] up to the next section of the page. */
    private fun sectionOf(
        body: String,
        id: String,
    ): String {
        val start = body.indexOf("id=\"$id\"")
        assertTrue(start >= 0, "no section $id")
        val end =
            listOf("profile-section", "roles", "sessions", "sign-in", "app-access", "attributes")
                .map { body.indexOf("id=\"$it\"", start + 1) }
                .filter { it > start }
                .minOrNull() ?: body.length
        return body.substring(start, end)
    }

    // ── Header ───────────────────────────────────────────────────────────

    @Test
    fun `the header names the user and puts every account action in two menus`() =
        testApplication {
            val ada = addUser("ada", "Ada Lovelace")
            val client = signedIn()

            val body = client.get("/admin/workspaces/acme/users/${ada.id!!.value}").bodyAsText()
            val header = body.substringAfter("page-header").substringBefore("id=\"profile-section\"")
            val base = "/admin/workspaces/acme/users/${ada.id!!.value}"

            assertTrue(header.contains(">Ada Lovelace<"), header)
            assertTrue(header.contains(">Active<"))
            assertTrue(header.contains("ada · ada@acme.test"))
            assertTrue(header.contains(">${EnglishStrings.USER_EDIT_PROFILE}<"))
            val reset =
                header
                    .substringAfter(
                        ">${EnglishStrings.USER_RESET_PASSWORD_MENU}<",
                    ).substringBefore("</details>")
            assertTrue(reset.contains(EnglishStrings.USER_EMAIL_RESET_LINK))
            assertTrue(reset.contains(EnglishStrings.ADMIN_RESET_EMAIL_NEEDS_SMTP), "disabled with its reason")
            assertFalse(reset.contains("action=\"$base/send-reset-email\""), "no form while email is off")
            val temp = reset.substringAfter("action=\"$base/set-temporary-password\"").substringBefore("</form>")
            assertTrue(temp.contains("data-confirm="), temp)
            val more = header.substringAfter(">${EnglishStrings.USER_MORE_MENU}<").substringBefore("</details>")
            val impersonate = more.substringAfter("action=\"$base/impersonate\"").substringBefore("</form>")
            assertTrue(impersonate.contains("data-confirm="), more)
            assertTrue(more.contains(EnglishStrings.USER_REVOKE_ALL_SESSIONS_NONE), "nothing to revoke yet")
            assertTrue(more.contains(EnglishStrings.USER_SEND_VERIFICATION))
            val disable = more.substringAfter("action=\"$base/toggle\"").substringBefore("</form>")
            assertTrue(disable.contains(EnglishStrings.USER_DISABLE) && disable.contains("data-confirm="))
            assertFalse(more.contains("/unlock"), "unlock only when locked")
            assertTrue(body.contains("content-inner content-inner--wide"))
        }

    @Test
    fun `with email delivery the reset link posts and a pending invite can be resent from More`() =
        testApplication {
            tenantRepo.add(
                workspace.copy(smtpEnabled = true, smtpHost = "smtp.acme.test", smtpFromAddress = "no-reply@acme.test"),
            )
            val ada =
                userRepo.add(
                    User(
                        tenantId = workspace.id,
                        username = "ada",
                        email = "ada@acme.test",
                        fullName = "Ada",
                        passwordHash = User.SENTINEL_PASSWORD_HASH,
                        requiredActions = setOf(RequiredAction.SET_PASSWORD),
                    ),
                )
            val client = signedIn()
            val base = "/admin/workspaces/acme/users/${ada.id!!.value}"

            val body = client.get(base).bodyAsText()
            val more = body.substringAfter(">${EnglishStrings.USER_MORE_MENU}<").substringBefore("</details>")

            assertTrue(body.contains("action=\"$base/send-reset-email\""))
            assertTrue(more.contains("action=\"$base/resend-invite\""), more)
            assertTrue(more.contains(EnglishStrings.IMPERSONATE_BLOCKED_PENDING), "impersonation explains why not")
            assertTrue(sectionOf(body, "sign-in").contains(EnglishStrings.USER_PASSWORD_NOT_SET))
        }

    // ── Sections ─────────────────────────────────────────────────────────

    @Test
    fun `the sections come in order and the sign-in section reads the user's credentials`() =
        testApplication {
            val ada = addUser("ada", "Ada Lovelace", lastLoginAt = Instant.parse("2026-12-03T21:48:00Z"))
            val crm = app("CRM")
            sessionRepo.save(
                Session(
                    tenantId = workspace.id,
                    userId = ada.id,
                    clientId = crm.id,
                    accessTokenHash = "a",
                    refreshTokenHash = null,
                    ipAddress = "203.0.113.9",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
            val client = signedIn()

            val body = client.get("/admin/workspaces/acme/users/${ada.id!!.value}").bodyAsText()

            val order =
                listOf(
                    EnglishStrings.USER_PROFILE_HEADING,
                    EnglishStrings.USER_ACCESS_HEADING,
                    EnglishStrings.USER_SESSIONS_HEADING,
                    EnglishStrings.USER_SIGN_IN_HEADING,
                    EnglishStrings.USER_ATTRIBUTES_HEADING,
                ).map { body.indexOf(">$it<").also { at -> assertTrue(at >= 0, "missing $it") } }
            assertEquals(order.sorted(), order)
            val profile = sectionOf(body, "profile-section")
            assertTrue(profile.contains(EnglishStrings.USER_EMAIL_NOT_VERIFIED))
            assertTrue(profile.contains(EnglishStrings.USER_SUBJECT_LABEL))
            val sessions = sectionOf(body, "sessions")
            assertTrue(sessions.contains(">CRM<"), sessions)
            assertTrue(sessions.contains("203.0.113.9"))
            assertTrue(sessions.contains("/sessions/") && sessions.contains("data-confirm="))
            val signIn = sectionOf(body, "sign-in")
            assertTrue(signIn.contains(EnglishStrings.USER_PASSWORD_SET_CHANGED), signIn)
            assertTrue(signIn.contains(EnglishStrings.USER_AUTHENTICATOR_NOT_ENROLLED))
            assertTrue(signIn.contains(EnglishStrings.USER_LINKED_ACCOUNTS_NONE_PASSWORD))
            assertTrue(signIn.contains("Dec 3, 2026 21:48 UTC"))
            val more = body.substringAfter(">${EnglishStrings.USER_MORE_MENU}<").substringBefore("</details>")
            assertFalse(more.contains(EnglishStrings.USER_REVOKE_ALL_SESSIONS_NONE), "a session to revoke")
        }

    @Test
    fun `a user who never signed in says so`() =
        testApplication {
            val ada = addUser("ada")
            val client = signedIn()

            val signIn = sectionOf(client.get("/admin/workspaces/acme/users/${ada.id!!.value}").bodyAsText(), "sign-in")

            assertTrue(signIn.contains(">${EnglishStrings.USER_LAST_SIGN_IN_LABEL}<"))
            assertTrue(signIn.contains(EnglishStrings.USERS_LAST_SIGN_IN_NEVER), signIn)
        }

    @Test
    fun `roles show directly and each group says which roles it adds, including its parent's`() =
        testApplication {
            val ada = addUser("ada")
            val admin = role("admin")
            val developer = role("developer")
            val viewer = role("viewer", scope = RoleScope.CLIENT, clientId = app("CRM").id)
            val org = group("Org")
            groupRepo.assignRoleToGroup(org.id!!, developer.id!!)
            groupRepo.assignRoleToGroup(org.id!!, viewer.id!!)
            val core = group("Core Team", parent = org)
            groupRepo.assignRoleToGroup(core.id!!, admin.id!!)
            roleRepo.assignRoleToUser(ada.id!!, viewer.id!!)
            groupRepo.addUserToGroup(ada.id!!, core.id!!)
            val client = signedIn()

            val access = sectionOf(client.get("/admin/workspaces/acme/users/${ada.id!!.value}").bodyAsText(), "roles")

            val overview = access.substringAfter("</details>")
            assertTrue(overview.contains(">viewer (CRM)<"), overview)
            assertTrue(overview.contains(">Core Team<"))
            assertTrue(overview.contains("adds admin, developer, viewer (CRM)"))
            val panel = access.substringBefore("</details>")
            assertTrue(panel.contains(">${EnglishStrings.USER_ACCESS_MANAGE}<"))
            val addRole = panel.substringAfter("name=\"roleId\"").substringBefore("</select>")
            assertTrue(addRole.contains(">admin<") && addRole.contains(">developer<"))
            assertFalse(addRole.contains(">viewer<"), "a role held directly is not offered again")
            assertTrue(addRole.contains("label=\"${EnglishStrings.USER_ACCESS_WORKSPACE_ROLES}\""))
            val addGroup = panel.substringAfter("name=\"groupId\"").substringBefore("</select>")
            assertTrue(addGroup.contains(">Org<") && !addGroup.contains(">Core Team<"))
            val removeRole = panel.substringAfter("/roles/${viewer.id!!.value}/remove").substringBefore("</form>")
            assertTrue(removeRole.contains("data-confirm="))
            val removeGroup = panel.substringAfter("/groups/${core.id!!.value}/remove").substringBefore("</form>")
            assertTrue(removeGroup.contains("data-confirm="))
            assertFalse(panel.contains("/roles/${admin.id!!.value}/remove"), "a role through a group is not removable")
        }

    // ── Manage roles and groups ──────────────────────────────────────────

    @Test
    fun `assigning and removing a role records the service's audit events`() =
        testApplication {
            val ada = addUser("ada")
            val editor = role("editor")
            val client = signedIn()
            val base = "/admin/workspaces/acme/users/${ada.id!!.value}"

            val added = client.submitForm("$base/roles", Parameters.build { append("roleId", "${editor.id!!.value}") })

            assertEquals(HttpStatusCode.Found, added.status)
            assertEquals("$base#roles", added.headers["Location"])
            assertEquals(listOf("editor"), roleRepo.findRolesForUser(ada.id!!).map { it.name })
            assertTrue(auditLogPort.hasEvent(AuditEventType.ADMIN_ROLE_ASSIGNED))

            val removed = client.submitForm("$base/roles/${editor.id!!.value}/remove", Parameters.build { })

            assertEquals("$base#roles", removed.headers["Location"])
            assertTrue(roleRepo.findRolesForUser(ada.id!!).isEmpty())
            assertTrue(auditLogPort.hasEvent(AuditEventType.ADMIN_ROLE_UNASSIGNED))
        }

    @Test
    fun `adding to and removing from a group records the service's audit events`() =
        testApplication {
            val ada = addUser("ada")
            val team = group("Team")
            val client = signedIn()
            val base = "/admin/workspaces/acme/users/${ada.id!!.value}"

            val added = client.submitForm("$base/groups", Parameters.build { append("groupId", "${team.id!!.value}") })

            assertEquals("$base#roles", added.headers["Location"])
            assertEquals(listOf("Team"), groupRepo.findGroupsForUser(ada.id!!).map { it.name })
            assertTrue(auditLogPort.hasEvent(AuditEventType.ADMIN_GROUP_MEMBER_ADDED))

            val removed = client.submitForm("$base/groups/${team.id!!.value}/remove", Parameters.build { })

            assertEquals("$base#roles", removed.headers["Location"])
            assertTrue(groupRepo.findGroupsForUser(ada.id!!).isEmpty())
            assertTrue(auditLogPort.hasEvent(AuditEventType.ADMIN_GROUP_MEMBER_REMOVED))
        }

    @Test
    fun `a role or group from another workspace is not found and changes nothing`() =
        testApplication {
            val ada = addUser("ada")
            val foreignRole = role("root", tenantId = otherWorkspace.id)
            val foreignGroup = group("Elsewhere", tenantId = otherWorkspace.id)
            val client = signedIn()
            val base = "/admin/workspaces/acme/users/${ada.id!!.value}"

            val role =
                client.submitForm(
                    "$base/roles",
                    Parameters.build { append("roleId", "${foreignRole.id!!.value}") },
                )
            val group =
                client.submitForm("$base/groups", Parameters.build { append("groupId", "${foreignGroup.id!!.value}") })
            val removeRole = client.submitForm("$base/roles/${foreignRole.id!!.value}/remove", Parameters.build { })
            val removeGroup = client.submitForm("$base/groups/${foreignGroup.id!!.value}/remove", Parameters.build { })

            listOf(role, group, removeRole, removeGroup).forEach { assertEquals(HttpStatusCode.NotFound, it.status) }
            assertTrue(roleRepo.findRolesForUser(ada.id!!).isEmpty())
            assertTrue(groupRepo.findGroupsForUser(ada.id!!).isEmpty())
            assertTrue(auditLogPort.events.isEmpty())
        }

    @Test
    fun `a user from another workspace is not found`() =
        testApplication {
            val stranger = addUser("stranger", tenantId = otherWorkspace.id)
            val editor = role("editor")
            val client = signedIn()

            val response =
                client.submitForm(
                    "/admin/workspaces/acme/users/${stranger.id!!.value}/roles",
                    Parameters.build { append("roleId", "${editor.id!!.value}") },
                )

            assertEquals(HttpStatusCode.NotFound, response.status)
            assertTrue(roleRepo.findRolesForUser(stranger.id!!).isEmpty())
        }

    // ── Created notice ───────────────────────────────────────────────────

    @Test
    fun `the created notice shows once, right after creating, and never from a typed URL`() =
        testApplication {
            val old = addUser("old", createdAt = Instant.parse("2025-01-01T00:00:00Z"))
            val client = signedIn()

            val typed = client.get("/admin/workspaces/acme/users/${old.id!!.value}?created=true").bodyAsText()
            assertFalse(typed.contains(EnglishStrings.USER_CREATED), "a typed ?created=true shows nothing")

            val location =
                client
                    .submitForm(
                        url = "/admin/workspaces/acme/users",
                        formParameters =
                            Parameters.build {
                                append("username", "ada")
                                append("email", "ada@example.com")
                                append("setupMode", "password")
                                append("password", "correct-horse-battery")
                            },
                    ).headers["Location"]!!
            assertTrue(client.get(location).bodyAsText().contains(EnglishStrings.USER_CREATED))
            assertFalse(client.get(location).bodyAsText().contains(EnglishStrings.USER_CREATED), "not on reload")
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
                call.sessions.set(AdminSession(userId = ADMIN_ID.value, tenantId = 1, username = "admin"))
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
                keyProvisioningService = KeyProvisioningService(tenantRepo, FakeTenantKeyRepository()),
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

    private companion object {
        // Clear of the ids the fakes hand out, so the admin's own role is never the user's.
        val ADMIN_ID = UserId(900)
    }
}
