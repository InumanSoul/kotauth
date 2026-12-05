package com.kauth.adapter.persistence

import com.kauth.domain.model.Group
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.infrastructure.DatabaseFactory
import com.kauth.infrastructure.EncryptionService
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The workspace-wide queries behind the MFA page, against a real database: each must agree with
 * the per-user lookup it replaces, which the in-memory fakes cannot prove.
 */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresSecondFactorQueriesIntegrationTest {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val encryption = EncryptionService("test-secret-key-at-least-32-chars!!")
    private val tenants = PostgresTenantRepository(encryption)
    private val users = PostgresUserRepository()
    private val roles = PostgresRoleRepository()
    private val groups = PostgresGroupRepository()
    private val mfa = PostgresMfaRepository(encryption)
    private val passkeys = PostgresWebAuthnCredentialRepository()

    @BeforeAll
    fun startDb() {
        postgres = PostgreSQLContainer("postgres:15-alpine")
        postgres.start()
        DatabaseFactory.init(
            url = postgres.jdbcUrl,
            user = postgres.username,
            password = postgres.password,
        )
    }

    @AfterAll
    fun stopDb() {
        postgres.stop()
    }

    @Test
    fun `effective role holders match resolveEffectiveRoles for every user`() {
        val ws = tenants.create("roles-ws", "Roles").id
        val other = tenants.create("roles-other", "Other").id
        val direct = user(ws, "direct")
        val byGroup = user(ws, "by-group")
        val bySubgroup = user(ws, "by-subgroup")
        val byComposite = user(ws, "by-composite")
        val byClientRole = user(ws, "by-client-role")
        val plain = user(ws, "plain")
        val byCycle = user(ws, "by-cycle")
        val inCycle = user(ws, "in-cycle")
        val foreign = user(other, "foreign")

        val admin = roles.save(Role(tenantId = ws, name = "admin", scope = RoleScope.TENANT))
        val ops = roles.save(Role(tenantId = ws, name = "ops", scope = RoleScope.TENANT))
        val lead = roles.save(Role(tenantId = ws, name = "lead", scope = RoleScope.TENANT))
        roles.addChildRole(lead.id!!, ops.id!!)
        roles.addChildRole(ops.id!!, admin.id!!)
        // Included roles that loop back on themselves (A includes B includes A) end the walk, with
        // admin reached through one loop and not through the other.
        val cycleA = roles.save(Role(tenantId = ws, name = "cycle-a", scope = RoleScope.TENANT))
        val cycleB = roles.save(Role(tenantId = ws, name = "cycle-b", scope = RoleScope.TENANT))
        roles.addChildRole(cycleA.id!!, cycleB.id!!)
        roles.addChildRole(cycleB.id!!, cycleA.id!!)
        roles.addChildRole(cycleB.id!!, ops.id!!)
        roles.assignRoleToUser(byCycle, cycleA.id!!)
        val loopA = roles.save(Role(tenantId = ws, name = "loop-a", scope = RoleScope.TENANT))
        val loopB = roles.save(Role(tenantId = ws, name = "loop-b", scope = RoleScope.TENANT))
        roles.addChildRole(loopA.id!!, loopB.id!!)
        roles.addChildRole(loopB.id!!, loopA.id!!)
        roles.assignRoleToUser(inCycle, loopA.id!!)
        val otherAdmin = roles.save(Role(tenantId = other, name = "admin", scope = RoleScope.TENANT))

        roles.assignRoleToUser(direct, admin.id!!)
        roles.assignRoleToUser(byComposite, lead.id!!)
        roles.assignRoleToUser(foreign, otherAdmin.id!!)
        roles.assignRoleToUser(plain, roles.save(Role(tenantId = ws, name = "viewer", scope = RoleScope.TENANT)).id!!)
        val staff = groups.save(Group(tenantId = ws, name = "staff"))
        val oncall = groups.save(Group(tenantId = ws, name = "oncall", parentGroupId = staff.id))
        groups.assignRoleToGroup(staff.id!!, ops.id!!)
        groups.addUserToGroup(byGroup, staff.id!!)
        groups.addUserToGroup(bySubgroup, oncall.id!!)
        val app = applicationId(ws)
        val clientAdmin = roles.save(Role(tenantId = ws, name = "admin", scope = RoleScope.CLIENT, clientId = app))
        roles.assignRoleToUser(byClientRole, clientAdmin.id!!)

        val found = roles.findUserIdsWithEffectiveRole(ws, "admin")

        val expected =
            listOf(direct, byGroup, bySubgroup, byComposite, byClientRole, plain, byCycle, inCycle)
                .filter { id -> roles.resolveEffectiveRoles(id, ws).any { it.name == "admin" } }
                .toSet()
        assertEquals(setOf(direct, byGroup, bySubgroup, byComposite, byClientRole, byCycle), expected)
        assertEquals(expected, found)
        assertEquals(setOf(foreign), roles.findUserIdsWithEffectiveRole(other, "admin"))
    }

    @Test
    fun `active enrollments are the verified and enabled authenticator apps of the workspace`() {
        val ws = tenants.create("mfa-ws", "Mfa").id
        val other = tenants.create("mfa-other", "Other").id
        val verifiedAt = Instant.now().minus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS)
        val active = user(ws, "active")
        val unverified = user(ws, "unverified")
        val switchedOff = user(ws, "switched-off")
        val elsewhere = user(other, "elsewhere")
        enroll(active, ws, verified = true, verifiedAt = verifiedAt)
        enroll(unverified, ws, verified = false)
        enroll(switchedOff, ws, verified = true, enabled = false)
        enroll(elsewhere, other, verified = true)

        val found = mfa.findActiveEnrollments(ws)

        assertEquals(setOf(active), found.keys)
        assertEquals(verifiedAt, found.getValue(active).truncatedTo(ChronoUnit.MILLIS))
    }

    @Test
    fun `passkeys are counted per user within the workspace`() {
        val ws = tenants.create("pk-ws", "Passkeys").id
        val other = tenants.create("pk-other", "Other").id
        val two = user(ws, "two")
        val one = user(ws, "one")
        user(ws, "none")
        val elsewhere = user(other, "elsewhere")
        passkey(two, ws, "two-a")
        passkey(two, ws, "two-b")
        passkey(one, ws, "one-a")
        passkey(elsewhere, other, "elsewhere-a")

        assertEquals(mapOf(two to 2, one to 1), passkeys.countCredentialsByUser(ws))
    }

    @Test
    fun `unused recovery codes are counted for the user in their workspace`() {
        val ws = tenants.create("codes-ws", "Codes").id
        val alice = user(ws, "alice")
        val bob = user(ws, "bob")
        mfa.replaceRecoveryCodes(
            alice,
            (1..3).map { MfaRecoveryCode(userId = alice, tenantId = ws, codeHash = "h$it") },
        )
        mfa.replaceRecoveryCodes(bob, listOf(MfaRecoveryCode(userId = bob, tenantId = ws, codeHash = "b")))
        mfa.markRecoveryCodeUsed(mfa.findUnusedRecoveryCodes(alice).first().id!!)

        assertEquals(2, mfa.countUnusedRecoveryCodes(ws, alice))
        assertEquals(1, mfa.countUnusedRecoveryCodes(ws, bob))
        assertEquals(0, mfa.countUnusedRecoveryCodes(tenants.create("codes-other", "Other").id, alice))

        mfa.replaceRecoveryCodes(alice, listOf(MfaRecoveryCode(userId = alice, tenantId = ws, codeHash = "new")))
        assertEquals(
            listOf("new"),
            mfa.findUnusedRecoveryCodes(alice).map {
                it.codeHash
            },
            "A replacement leaves only the new set",
        )
        assertEquals(1, mfa.countUnusedRecoveryCodes(ws, bob))
    }

    @Test
    fun `deleting a user's recovery codes stays in the workspace named`() {
        val ws = tenants.create("drop-ws", "Drop").id
        val other = tenants.create("drop-other", "Other").id
        val alice = user(ws, "alice")
        val bob = user(ws, "bob")
        mfa.replaceRecoveryCodes(alice, listOf(MfaRecoveryCode(userId = alice, tenantId = ws, codeHash = "a")))
        mfa.replaceRecoveryCodes(bob, listOf(MfaRecoveryCode(userId = bob, tenantId = ws, codeHash = "b")))

        mfa.deleteRecoveryCodes(other, alice)
        assertEquals(1, mfa.countUnusedRecoveryCodes(ws, alice), "Another workspace deletes nothing")

        mfa.deleteRecoveryCodes(ws, alice)
        assertEquals(0, mfa.countUnusedRecoveryCodes(ws, alice))
        assertEquals(1, mfa.countUnusedRecoveryCodes(ws, bob))
    }

    private fun user(
        tenantId: TenantId,
        username: String,
    ): UserId =
        users
            .save(
                User(
                    tenantId = tenantId,
                    username = username,
                    email = "$username-${tenantId.value}@example.test",
                    fullName = username,
                    passwordHash = "x",
                ),
            ).id!!

    private fun applicationId(tenantId: TenantId) =
        PostgresApplicationRepository()
            .create(
                tenantId = tenantId,
                clientId = "app-${tenantId.value}",
                name = "App",
                description = null,
                accessType = "public",
                redirectUris = emptyList(),
                grantTypes = emptySet(),
                clientSecretHash = null,
                audience = null,
            ).id

    private fun enroll(
        userId: UserId,
        tenantId: TenantId,
        verified: Boolean,
        enabled: Boolean = true,
        verifiedAt: Instant? = null,
    ) {
        val saved = mfa.saveEnrollment(MfaEnrollment(userId = userId, tenantId = tenantId, secret = "s"))
        mfa.updateEnrollment(
            saved.copy(verified = verified, enabled = enabled, verifiedAt = verifiedAt ?: Instant.now()),
        )
    }

    private fun passkey(
        userId: UserId,
        tenantId: TenantId,
        credentialId: String,
    ) {
        passkeys.save(
            WebAuthnCredential(
                userId = userId,
                tenantId = tenantId,
                credentialId = credentialId,
                publicKeyCose = ByteArray(4),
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
    }
}
