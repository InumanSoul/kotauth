package com.kauth.domain.service

import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserStatusFilter
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Create user's first-sign-in choices, and the user list's status filter. */
class AdminUserServiceCreateTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val sessions = FakeSessionRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()

    private val svc =
        AdminUserService(
            tenantRepository = tenants,
            userRepository = users,
            sessionRepository = sessions,
            passwordHasher = hasher,
            auditLog = auditLog,
            credentialFlowService =
                CredentialFlowService(
                    userRepository = users,
                    tenantRepository = tenants,
                    sessionRepository = sessions,
                    passwordHasher = hasher,
                    auditLog = auditLog,
                    evTokenRepo = FakeEmailVerificationTokenRepository(),
                    prTokenRepo = FakePasswordResetTokenRepository(),
                    emailPort = FakeEmailPort(),
                ),
            collisionCheck = IdentifierCollisionCheck(users),
            usernameGenerator = UsernameGenerator(users),
        )

    private val tenantId = TenantId(1)

    @BeforeTest
    fun setup() {
        tenants.add(Tenant(id = tenantId, slug = "acme", displayName = "Acme", issuerUrl = null))
    }

    @Test
    fun `asking for a new password at first sign-in sets CHANGE_PASSWORD`() {
        val result =
            svc.createUser(tenantId, "ada", "ada@x.com", "Ada", password = "Password8!", mustChangePassword = true)

        assertIs<AdminResult.Success<User>>(result)
        assertEquals(setOf(RequiredAction.CHANGE_PASSWORD), result.value.requiredActions)
    }

    @Test
    fun `a password set now without the request leaves no required action`() {
        val result = svc.createUser(tenantId, "ada", "ada@x.com", "Ada", password = "Password8!")

        assertIs<AdminResult.Success<User>>(result)
        assertTrue(result.value.requiredActions.isEmpty())
    }

    @Test
    fun `an invitee chooses their own password, so the request is ignored`() {
        val result =
            svc.createUser(tenantId, "ada", "ada@x.com", "Ada", sendInvite = true, mustChangePassword = true)

        assertIs<AdminResult.Success<User>>(result)
        assertEquals(setOf(RequiredAction.SET_PASSWORD), result.value.requiredActions)
    }

    @Test
    fun `the status filter narrows the list and its count, and a locked user counts as active`() {
        svc.createUser(tenantId, "on", "on@x.com", "On", password = "Password8!")
        val off =
            (
                svc.createUser(
                    tenantId,
                    "off",
                    "off@x.com",
                    "Off",
                    password = "Password8!",
                ) as AdminResult.Success
            ).value
        val locked =
            (
                svc.createUser(
                    tenantId,
                    "locked",
                    "locked@x.com",
                    "Locked",
                    password = "Password8!",
                ) as AdminResult.Success
            ).value
        users.update(off.copy(enabled = false))
        users.recordFailedLogin(
            locked.id!!,
            5,
            java.time.Instant
                .now()
                .plusSeconds(600),
        )

        val active = svc.listUsers(tenantId, status = UserStatusFilter.ACTIVE).map { it.username }

        assertEquals(listOf("on", "locked"), active)
        assertEquals(2, svc.countUsers(tenantId, status = UserStatusFilter.ACTIVE))
        assertEquals(listOf("off"), svc.listUsers(tenantId, status = UserStatusFilter.DISABLED).map { it.username })
        assertEquals(1, svc.countUsers(tenantId, search = "of", status = UserStatusFilter.DISABLED))
        assertEquals(3, svc.countUsers(tenantId))
    }
}
