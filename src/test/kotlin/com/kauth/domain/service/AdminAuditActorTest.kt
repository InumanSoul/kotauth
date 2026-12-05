package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.AdminActor
import com.kauth.domain.model.ApiKeyActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WorkspaceSettingsUpdate
import com.kauth.domain.model.by
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakePortalConfigRepository
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import com.kauth.fakes.FakeUserRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Every console admin event names the administrator who acted, in its details and its origin. */
class AdminAuditActorTest {
    private val actor = AdminActor(UserId(9), "root", "10.0.0.1", "ua")
    private val tenantId = TenantId(1)
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val hasher = FakePasswordHasher()
    private val audit = FakeAuditLogPort()

    private val tenant =
        tenants.add(
            Tenant(
                id = tenantId,
                slug = "acme",
                displayName = "Acme",
                issuerUrl = null,
                smtpEnabled = true,
                smtpHost = "smtp.example.com",
                smtpFromAddress = "no-reply@example.com",
            ),
        )

    private fun assertActed(
        events: List<AuditEvent>,
        vararg types: AuditEventType,
    ) {
        assertEquals(types.toSet(), events.map { it.eventType }.toSet(), "recorded events")
        events.forEach {
            assertEquals("9", it.details["adminUserId"], "${it.eventType} adminUserId")
            assertEquals("root", it.details["adminUsername"], "${it.eventType} adminUsername")
            assertEquals("10.0.0.1", it.ipAddress, "${it.eventType} ipAddress")
            assertEquals("ua", it.userAgent, "${it.eventType} userAgent")
        }
    }

    @Test
    fun `an api key actor stamps its key and keeps the event's own details`() {
        val event =
            AuditEvent(tenantId, UserId(5), null, AuditEventType.ADMIN_USER_UPDATED, null, null, mapOf("a" to "b"))
                .by(ApiKeyActor(3, "ci", "1.2.3.4", "curl"))

        assertEquals(mapOf("apiKeyId" to "3", "apiKeyName" to "ci", "a" to "b"), event.details)
        assertEquals("1.2.3.4", event.ipAddress)
        assertEquals(UserId(5), event.userId)
    }

    @Test
    fun `no actor leaves the event unchanged`() {
        val event = AuditEvent(tenantId, null, null, AuditEventType.ADMIN_USER_UPDATED, "ip", "ua", mapOf("a" to "b"))

        assertEquals(event, event.by(null))
    }

    @Test
    fun `the actor is on every workspace settings event`() {
        val svc =
            WorkspaceSettingsService(
                tenants,
                audit,
                themeRepository = FakeThemeRepository(),
                portalConfigRepository = FakePortalConfigRepository(),
            )
        svc.createWorkspace("beta", "Beta", null, actor = actor)
        svc.updateWorkspaceSettings(
            "acme",
            WorkspaceSettingsUpdate.from(tenant).copy(passwordLoginEnabled = false, magicLinkEnabled = true),
            actor,
        )
        svc.updateTheme("acme", TenantTheme.DEFAULT, actor)
        svc.updatePortalLayout("acme", PortalLayout.CENTERED, actor)

        assertActed(
            audit.events,
            AuditEventType.ADMIN_TENANT_CREATED,
            AuditEventType.ADMIN_TENANT_UPDATED,
            AuditEventType.ADMIN_SECURITY_CONFIG_UPDATED,
        )
        assertEquals(5, audit.events.size)
    }

    @Test
    fun `the actor is on every client event`() {
        val svc = ApplicationManagementService(apps, tenants, hasher, audit)
        val created =
            svc.createApplication(
                tenantId = tenantId,
                clientId = "my-app",
                name = "My App",
                description = null,
                accessType = "confidential",
                redirectUris = listOf("https://example.com/cb"),
                grantTypes = GrantType.defaultsFor(AccessType.CONFIDENTIAL),
                actor = actor,
            )
        val id = assertIs<AdminResult.Success<CreatedApplication>>(created).value.application.id
        svc.updateApplication(id, tenantId, name = "Renamed", actor = actor)
        svc.setApplicationEnabled(id, tenantId, false, actor)
        svc.regenerateClientSecret(id, tenantId, actor)
        svc.deleteApplication(id, tenantId, actor)

        assertActed(
            audit.events,
            AuditEventType.ADMIN_CLIENT_CREATED,
            AuditEventType.ADMIN_CLIENT_UPDATED,
            AuditEventType.ADMIN_CLIENT_DISABLED,
            AuditEventType.ADMIN_CLIENT_SECRET_REGENERATED,
            AuditEventType.ADMIN_CLIENT_DELETED,
        )
    }

    @Test
    fun `the actor is on every role and group event and the subject stays the user`() {
        val svc = RoleGroupService(FakeRoleRepository(), FakeGroupRepository(), tenants, users, apps, audit)
        val user = users.add(testUser("alice"))
        val role =
            (
                svc.createRole(
                    tenantId,
                    "editor",
                    null,
                    RoleScope.TENANT,
                    null,
                    actor,
                ) as AdminResult.Success
            ).value
        svc.updateRole(role.id!!, tenantId, "editor", "d", actor)
        svc.assignRoleToUser(user.id!!, role.id!!, tenantId, actor)
        svc.unassignRoleFromUser(user.id!!, role.id!!, tenantId, actor)
        val group = (svc.createGroup(tenantId, "staff", null, null, actor) as AdminResult.Success).value
        svc.addUserToGroup(user.id!!, group.id!!, tenantId, actor)
        svc.removeUserFromGroup(user.id!!, group.id!!, tenantId, actor)
        svc.assignRoleToGroup(group.id!!, role.id!!, tenantId, actor)
        svc.unassignRoleFromGroup(group.id!!, role.id!!, tenantId, actor)
        svc.unassignRoleFromGroup(group.id!!, role.id!!, tenantId, actor)
        svc.deleteGroup(group.id!!, tenantId, actor)
        svc.deleteRole(role.id!!, tenantId, actor)

        assertActed(
            audit.events,
            AuditEventType.ADMIN_ROLE_CREATED,
            AuditEventType.ADMIN_ROLE_UPDATED,
            AuditEventType.ADMIN_ROLE_ASSIGNED,
            AuditEventType.ADMIN_ROLE_UNASSIGNED,
            AuditEventType.ADMIN_ROLE_DELETED,
            AuditEventType.ADMIN_GROUP_CREATED,
            AuditEventType.ADMIN_GROUP_MEMBER_ADDED,
            AuditEventType.ADMIN_GROUP_MEMBER_REMOVED,
            AuditEventType.ADMIN_GROUP_ROLE_ASSIGNED,
            AuditEventType.ADMIN_GROUP_ROLE_UNASSIGNED,
            AuditEventType.ADMIN_GROUP_DELETED,
        )
        assertEquals(1, audit.events.count { it.eventType == AuditEventType.ADMIN_GROUP_ROLE_UNASSIGNED })
        val membership = audit.events.single { it.eventType == AuditEventType.ADMIN_GROUP_MEMBER_ADDED }
        assertEquals(user.id, membership.userId)
    }

    @Test
    fun `the actor is on every api event`() {
        val svc = ResourceServerService(FakeResourceServerRepository(apps), audit)
        val api =
            (
                svc.create(
                    tenantId,
                    "https://api.example.com",
                    "Api",
                    null,
                    listOf("r"),
                    actor = actor,
                ) as ResourceServerResult.Success
            ).value
        svc.update(tenantId, api.id!!, "Api 2", null, listOf("r"), actor = actor)
        svc.setEnabled(tenantId, api.id!!, false, actor)
        svc.delete(tenantId, api.id!!, actor)

        assertActed(
            audit.events,
            AuditEventType.ADMIN_API_CREATED,
            AuditEventType.ADMIN_API_UPDATED,
            AuditEventType.ADMIN_API_DISABLED,
            AuditEventType.ADMIN_API_DELETED,
        )
    }

    @Test
    fun `the actor is on the smtp and password events of the account service`() {
        val sessions = FakeSessionRepository()
        val flow =
            CredentialFlowService(
                userRepository = users,
                tenantRepository = tenants,
                sessionRepository = sessions,
                passwordHasher = hasher,
                auditLog = audit,
                evTokenRepo = FakeEmailVerificationTokenRepository(),
                prTokenRepo = FakePasswordResetTokenRepository(),
                emailPort = FakeEmailPort(),
            )
        val svc = AdminAccountService(tenants, users, audit, flow)
        val user = users.add(testUser("alice"))
        svc.updateSmtpConfig("acme", "smtp.example.com", 587, null, null, "a@example.com", null, true, true, actor)
        svc.setTemporaryPassword(user.id!!, tenantId, actor)
        svc.sendPasswordResetEmail(user.id!!, tenantId, "https://auth.example", actor)

        assertActed(
            audit.events.filter { it.eventType.name.startsWith("ADMIN_") },
            AuditEventType.ADMIN_SMTP_UPDATED,
            AuditEventType.ADMIN_FORCED_PASSWORD_CHANGE,
            AuditEventType.ADMIN_USER_PASSWORD_RESET,
        )
    }

    @Test
    fun `the actor is on every user event and the subject stays the user`() {
        val sessions = FakeSessionRepository()
        val svc =
            AdminUserService(
                tenantRepository = tenants,
                userRepository = users,
                sessionRepository = sessions,
                passwordHasher = hasher,
                auditLog = audit,
                credentialFlowService =
                    CredentialFlowService(
                        userRepository = users,
                        tenantRepository = tenants,
                        sessionRepository = sessions,
                        passwordHasher = hasher,
                        auditLog = audit,
                        evTokenRepo = FakeEmailVerificationTokenRepository(),
                        prTokenRepo = FakePasswordResetTokenRepository(),
                        emailPort = FakeEmailPort(),
                    ),
                collisionCheck = IdentifierCollisionCheck(users),
                usernameGenerator = UsernameGenerator(users),
            )
        val created = svc.createUser(tenantId, "carol", "carol@example.com", "Carol", "Passw0rd!x", actor = actor)
        val id = assertIs<AdminResult.Success<User>>(created).value.id!!
        svc.updateUser(id, tenantId, fullName = "Carol B", actor = actor)
        svc.setUserEnabled(id, tenantId, false, actor)

        assertActed(
            audit.events,
            AuditEventType.ADMIN_USER_CREATED,
            AuditEventType.ADMIN_USER_UPDATED,
            AuditEventType.ADMIN_USER_DISABLED,
        )
        assertTrue(audit.events.all { it.userId == id })
    }

    @Test
    fun `the actor is on the test email event`() {
        val svc =
            AdminUserService(
                tenantRepository = tenants,
                userRepository = users,
                sessionRepository = FakeSessionRepository(),
                passwordHasher = hasher,
                auditLog = audit,
                credentialFlowService = flowService(),
                collisionCheck = IdentifierCollisionCheck(users),
                usernameGenerator = UsernameGenerator(users),
                emailPort = FakeEmailPort(),
            )

        svc.sendTestEmail(tenantId, "to@example.com", actor)

        assertActed(audit.events, AuditEventType.ADMIN_SMTP_TEST)
    }

    private fun flowService() =
        CredentialFlowService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = FakeSessionRepository(),
            passwordHasher = hasher,
            auditLog = audit,
            evTokenRepo = FakeEmailVerificationTokenRepository(),
            prTokenRepo = FakePasswordResetTokenRepository(),
            emailPort = FakeEmailPort(),
        )

    private fun testUser(name: String) =
        User(
            id = null,
            tenantId = tenantId,
            username = name,
            email = "$name@example.com",
            fullName = name,
            passwordHash = hasher.hash("pass"),
        )
}
