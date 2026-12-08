package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.WebAuthnService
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
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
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
import java.time.Instant
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AdminUserPasskeyRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val auditLogRepo = FakeAuditLogRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()
    private val credentialRepo = FakeWebAuthnCredentialRepository()
    private val mfaRepo = FakeMfaRepository()
    private val relyingParty = FakeRelyingPartyAdapter()

    private val keyProvisioningService = mockk<KeyProvisioningService>(relaxed = true)
    private val encryptionService = EncryptionService("test-secret-key-32-chars-plus-more")

    private val masterTenant =
        Tenant(
            id = TenantId(1),
            slug = "master",
            displayName = "Master",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val acmeTenant =
        Tenant(
            id = TenantId(2),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            passkeysEnabled = true,
        )

    private val adminUser =
        User(
            id = UserId(1),
            tenantId = TenantId(1),
            username = "admin",
            email = "admin@kauth",
            fullName = "Admin",
            passwordHash = hasher.hash("admin"),
            enabled = true,
        )

    private val alice =
        User(
            id = UserId(10),
            tenantId = TenantId(2),
            username = "alice",
            email = "alice@acme",
            fullName = "Alice",
            passwordHash = hasher.hash("pw"),
            enabled = true,
            mfaEnabled = true,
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

    private fun buildWebAuthnService() =
        WebAuthnService(
            secondFactorStartLimiter =
                com.kauth.infrastructure.InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60),
            startLimiter = com.kauth.infrastructure.InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60),
            challenges = com.kauth.fakes.FakeWebAuthnChallengeRepository(),
            credentialRepository = credentialRepo,
            relyingParty = relyingParty,
            secretKey = "test-secret-key-32chars-long-xxxx",
            auditLog = auditLogPort,
            userRepository = userRepo,
            recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(mfaRepo, credentialRepo),
        )

    private val mfaService =
        MfaService(
            mfaRepository = mfaRepo,
            userRepository = userRepo,
            tenantRepository = tenantRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            passkeys = credentialRepo,
        )

    private fun buildMfaService() = mfaService

    /** Alice keeps an authenticator app and holds a full set of recovery codes. */
    private fun giveAliceAnAuthenticatorAndCodes() {
        mfaRepo.saveEnrollment(
            com.kauth.domain.model.MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(2),
                secret = "s",
                verified = true,
            ),
        )
        mfaService.issueRecoveryCodes(UserId(10), TenantId(2))
        assertEquals(MfaService.RECOVERY_CODE_COUNT, mfaService.recoveryCodesLeft(UserId(10), TenantId(2)))
    }

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        appRepo.clear()
        sessionRepo.clear()
        roleRepo.clear()
        groupRepo.clear()
        auditLogRepo.clear()
        auditLogPort.clear()
        credentialRepo.clear()
        mfaRepo.clear()

        tenantRepo.add(masterTenant)
        tenantRepo.add(acmeTenant)
        userRepo.add(adminUser)
        userRepo.add(alice)

        val adminRole =
            roleRepo.save(
                com.kauth.domain.model.Role(
                    id = null,
                    tenantId = TenantId(1),
                    name = "admin",
                    scope = com.kauth.domain.model.RoleScope.TENANT,
                ),
            )
        roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)
    }

    private fun seedPasskey(userId: UserId = UserId(10)): WebAuthnCredential =
        credentialRepo.save(
            WebAuthnCredential(
                id = null,
                userId = userId,
                tenantId = TenantId(2),
                credentialId = "cred-${UUID.randomUUID()}",
                publicKeyCose = ByteArray(32) { it.toByte() },
                signCounter = 0L,
                aaguid = null,
                transports = emptyList(),
                name = "Alice's Passkey",
                backupEligible = false,
                backupState = false,
                createdAt = Instant.now(),
                lastUsedAt = null,
            ),
        )

    // =========================================================================
    // POST /users/{userId}/passkeys/{credId}/revoke
    // =========================================================================

    @Test
    fun `POST admin users passkey revoke removes credential and emits audit`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val cred = seedPasskey()
            val credId = cred.id!!

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/users/10/passkeys/$credId/revoke",
                    formParameters = Parameters.build {},
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(
                credentialRepo.findByUserId(UserId(10), TenantId(2)).isEmpty(),
                "Credential should be deleted after revoke",
            )
            val event = auditLogPort.events.single { it.eventType == AuditEventType.PASSKEY_ADMIN_REVOKED }
            assertEquals(UserId(10), event.userId, "the subject is the target user")
            assertEquals("admin", event.details["adminUsername"])
        }

    // =========================================================================
    // POST /users/{userId}/passkeys/reset-all
    // =========================================================================

    @Test
    fun `POST admin users passkey reset-all removes all credentials and emits audit`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            seedPasskey()
            seedPasskey()

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/users/10/passkeys/reset-all",
                    formParameters = Parameters.build {},
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(
                credentialRepo.findByUserId(UserId(10), TenantId(2)).isEmpty(),
                "All credentials should be deleted after reset-all",
            )
            val event = auditLogPort.events.single { it.eventType == AuditEventType.PASSKEY_ADMIN_RESET_ALL }
            assertEquals(UserId(10), event.userId, "the subject is the target user")
            assertEquals("admin", event.details["adminUsername"])
            assertTrue(event.details.containsKey("adminUserId"))
        }

    @Test
    fun `an admin passkey revoke deletes the codes of a user who keeps an authenticator app`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            val cred = seedPasskey()
            giveAliceAnAuthenticatorAndCodes()

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/users/10/passkeys/${cred.id}/revoke",
                    formParameters = Parameters.build {},
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(0, mfaService.recoveryCodesLeft(UserId(10), TenantId(2)))
        }

    @Test
    fun `an admin passkey reset-all deletes the codes of a user who keeps an authenticator app`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            seedPasskey()
            giveAliceAnAuthenticatorAndCodes()

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/users/10/passkeys/reset-all",
                    formParameters = Parameters.build {},
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(0, mfaService.recoveryCodesLeft(UserId(10), TenantId(2)))
        }

    @Test
    fun `Reset all and MFA reset on a user of another workspace answer 404 and change nothing`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            val outsider = UserId(20)
            userRepo.add(alice.copy(id = outsider, tenantId = TenantId(1), username = "outsider"))
            val acmeCopy = seedPasskey(outsider)
            credentialRepo.delete(acmeCopy.id!!, outsider)
            credentialRepo.save(acmeCopy.copy(id = null, tenantId = TenantId(1)))
            mfaRepo.saveEnrollment(
                com.kauth.domain.model.MfaEnrollment(
                    userId = outsider,
                    tenantId = TenantId(1),
                    secret = "s",
                    verified = true,
                ),
            )
            auditLogPort.clear()

            val resetAll =
                authed.submitForm(
                    url = "/admin/workspaces/acme/users/20/passkeys/reset-all",
                    formParameters = Parameters.build {},
                )
            val mfaReset =
                authed.submitForm(
                    url = "/admin/workspaces/acme/users/20/mfa/reset",
                    formParameters = Parameters.build {},
                )

            assertEquals(HttpStatusCode.NotFound, resetAll.status)
            assertEquals(HttpStatusCode.NotFound, mfaReset.status)
            assertTrue(auditLogPort.events.isEmpty(), "No audit row: ${auditLogPort.events.map { it.eventType }}")
            assertTrue(credentialRepo.findByUserId(outsider, TenantId(1)).isNotEmpty())
            assertTrue(mfaRepo.findEnrollmentByUserId(outsider) != null)
        }

    // =========================================================================
    // POST /users/{userId}/mfa/reset
    // =========================================================================

    @Test
    fun `POST admin users mfa reset disables MFA and emits audit`() =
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
                    url = "/admin/workspaces/acme/users/10/mfa/reset",
                    formParameters = Parameters.build {},
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val event = auditLogPort.events.single { it.eventType == AuditEventType.MFA_ADMIN_RESET }
            assertEquals(UserId(10), event.userId, "the subject is the target user")
            assertEquals("admin", event.details["adminUsername"])
            // MfaService.disableMfa also emits MFA_DISABLED
            assertTrue(
                auditLogPort.hasEvent(AuditEventType.MFA_DISABLED),
                "MFA_DISABLED audit event should be emitted by MfaService.disableMfa",
            )
        }

    // =========================================================================
    // POST /users/{userId}/passkeys/reset-all — SMTP gate
    // =========================================================================

    @Test
    fun `POST admin users passkey reset-all blocked when passwordLoginDisabled and no SMTP`() =
        testApplication {
            application { installTestApp(passwordLoginDisabledNoSmtp = true) }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            seedPasskey()

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/users/10/passkeys/reset-all",
                    formParameters = Parameters.build {},
                )

            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertTrue(
                response.bodyAsText().contains("OperatorLockoutBlocked"),
                "Response must contain OperatorLockoutBlocked error message",
            )
        }

    // ─── Shared Wiring ─────────────────────────────────────────────────────

    private suspend fun login(client: io.ktor.client.HttpClient) {
        client.submitForm(
            url = "/test-admin-login",
            formParameters = Parameters.build {},
        )
    }

    private fun io.ktor.server.application.Application.installTestApp(passwordLoginDisabledNoSmtp: Boolean = false) {
        if (passwordLoginDisabledNoSmtp) {
            tenantRepo.clear()
            tenantRepo.add(masterTenant)
            tenantRepo.add(
                acmeTenant.copy(
                    securityConfig = acmeTenant.securityConfig.copy(passwordLoginEnabled = false),
                    smtpEnabled = false,
                ),
            )
            userRepo.clear()
            userRepo.add(adminUser)
            userRepo.add(alice)
            val adminRole =
                roleRepo.save(
                    com.kauth.domain.model.Role(
                        id = null,
                        tenantId = TenantId(1),
                        name = "admin",
                        scope = com.kauth.domain.model.RoleScope.TENANT,
                    ),
                )
            roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)
        }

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
                        accessToken = "",
                        idToken = "",
                        adminSessionId = null,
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
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                auditLogRepository = auditLogRepo,
                keyProvisioningService = keyProvisioningService,
                encryptionService = encryptionService,
                userAttributeService =
                    com.kauth.domain.service.UserAttributeService(
                        userAttributeRepository = FakeUserAttributeRepository(),
                        userRepository = userRepo,
                    ),
                claimMapperService =
                    CachingClaimMapperService(
                        mapperRepository = FakeTenantClaimMapperRepository(),
                    ),
                webAuthnService = buildWebAuthnService(),
                mfaService = buildMfaService(),
                auditLogPort = auditLogPort,
            )
        }
    }
}
