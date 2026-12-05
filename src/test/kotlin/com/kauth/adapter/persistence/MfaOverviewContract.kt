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
import com.kauth.domain.port.GroupRepository
import com.kauth.domain.port.MfaOverviewQuery
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.MfaUserFilter
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WebAuthnCredentialRepository
import com.kauth.domain.service.MfaPolicyImpact
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The MFA page's counts and pages, run against the fake and against Postgres, each held to
 * [MfaPolicyImpact], the in-memory rule the sign-in gate agrees with (MfaPolicyImpactGateTest).
 */
abstract class MfaOverviewContract {
    protected abstract val users: UserRepository
    protected abstract val mfa: MfaRepository
    protected abstract val passkeys: WebAuthnCredentialRepository
    protected abstract val roles: RoleRepository
    protected abstract val groups: GroupRepository
    protected abstract val query: MfaOverviewQuery

    /** A new, empty workspace in this implementation's world. */
    protected abstract fun newTenant(slug: String): TenantId

    private val enrolledAt = Instant.parse("2026-11-02T09:30:00Z")

    @Test
    fun `counts and pages agree with MfaPolicyImpact on the same data`() {
        val ws = newTenant("mfa-ov-${unique()}")
        seedWorkspace(ws)
        // Another workspace's users, factors and admin role must change nothing here.
        seedWorkspace(newTenant("mfa-ov-other-${unique()}"))

        listOf(true, false).forEach { passkeysCount ->
            val oracle = MfaPolicyImpact.of(ws, passkeysCount, users, mfa, passkeys, roles)
            assertEquals(oracle.counts, query.counts(ws, passkeysCount), "passkeys count: $passkeysCount")
            MfaUserFilter.entries.forEach { filter ->
                val expected = oracle.rows(filter)
                assertTrue(expected.isNotEmpty(), "the seed covers $filter")
                assertEquals(expected, query.page(ws, filter, passkeysCount, 100, 0), "$filter, $passkeysCount")
                val paged = (0 until expected.size step 3).flatMap { query.page(ws, filter, passkeysCount, 3, it) }
                assertEquals(expected, paged, "pages of 3 add up, $filter, $passkeysCount")
            }
        }
    }

    @Test
    fun `the counts name each kind of user`() {
        val ws = newTenant("mfa-ov-${unique()}")
        seedWorkspace(ws)

        val on = query.counts(ws, passkeysCount = true)
        val off = query.counts(ws, passkeysCount = false)

        // totp, passkey, both, none, unverified, switchedOff, disabled, disabledPasskey,
        // admin, nestedAdmin, groupAdmin, disabledAdmin, passkeyAdmin, cycleAdmin
        assertEquals(14, on.total)
        assertEquals(2, on.authenticator)
        assertEquals(4, on.passkey)
        assertEquals(9, on.unprotected)
        assertEquals(mapOf("optional" to 0, "required_admins" to 4, "required" to 7), on.affected)
        assertEquals(mapOf("optional" to 0, "required_admins" to 5, "required" to 9), off.affected)
        assertEquals(12, off.unprotected)
    }

    @Test
    fun `a user from another workspace is never counted or listed`() {
        val ws = newTenant("mfa-ov-${unique()}")
        val other = newTenant("mfa-ov-other-${unique()}")
        val mine = user(ws, "mine")
        val theirs = user(other, "theirs")
        enroll(theirs, other)
        passkey(theirs, other)
        roles.assignRoleToUser(
            theirs,
            roles.save(Role(tenantId = other, name = "admin", scope = RoleScope.TENANT)).id!!,
        )

        listOf(true, false).forEach { passkeysCount ->
            val counts = query.counts(ws, passkeysCount)
            assertEquals(1, counts.total)
            assertEquals(0, counts.authenticator)
            assertEquals(0, counts.passkey)
            assertEquals(mapOf("optional" to 0, "required_admins" to 0, "required" to 1), counts.affected)
            MfaUserFilter.entries.forEach { filter ->
                val listed = query.page(ws, filter, passkeysCount, 100, 0).map { it.userId }
                assertTrue(theirs !in listed, "$filter")
            }
            assertEquals(listOf(mine), query.page(ws, MfaUserFilter.ALL, passkeysCount, 100, 0).map { it.userId })
        }
    }

    private fun seedWorkspace(ws: TenantId) {
        val totp = user(ws, "totp")
        val passkey = user(ws, "passkey")
        val both = user(ws, "both")
        user(ws, "none")
        val unverified = user(ws, "unverified")
        val switchedOff = user(ws, "switched-off")
        user(ws, "disabled", enabled = false)
        val disabledPasskey = user(ws, "disabled-passkey", enabled = false)
        val admin = user(ws, "admin")
        val nestedAdmin = user(ws, "nested-admin")
        val groupAdmin = user(ws, "group-admin")
        val disabledAdmin = user(ws, "disabled-admin", enabled = false)
        val passkeyAdmin = user(ws, "passkey-admin")
        val cycleAdmin = user(ws, "cycle-admin")

        enroll(totp, ws)
        enroll(both, ws)
        enroll(unverified, ws, verified = false)
        enroll(switchedOff, ws, enabled = false)
        passkey(passkey, ws)
        passkey(passkey, ws)
        passkey(both, ws)
        passkey(disabledPasskey, ws)
        passkey(passkeyAdmin, ws)
        // Recovery codes are not a factor: this user stays unprotected.
        mfa.replaceRecoveryCodes(
            unverified,
            listOf(MfaRecoveryCode(userId = unverified, tenantId = ws, codeHash = "h-${unique()}")),
        )

        val adminRole = roles.save(Role(tenantId = ws, name = "admin", scope = RoleScope.TENANT)).id!!
        val ops = roles.save(Role(tenantId = ws, name = "ops", scope = RoleScope.TENANT)).id!!
        val lead = roles.save(Role(tenantId = ws, name = "lead", scope = RoleScope.TENANT)).id!!
        roles.addChildRole(ops, adminRole)
        roles.addChildRole(lead, ops)
        val loopA = roles.save(Role(tenantId = ws, name = "loop-a", scope = RoleScope.TENANT)).id!!
        val loopB = roles.save(Role(tenantId = ws, name = "loop-b", scope = RoleScope.TENANT)).id!!
        roles.addChildRole(loopA, loopB)
        roles.addChildRole(loopB, loopA)
        roles.addChildRole(loopB, ops)
        listOf(admin, disabledAdmin, passkeyAdmin).forEach { roles.assignRoleToUser(it, adminRole) }
        roles.assignRoleToUser(nestedAdmin, lead)
        roles.assignRoleToUser(cycleAdmin, loopA)
        val staff = groups.save(Group(tenantId = ws, name = "staff-${unique()}"))
        val oncall = groups.save(Group(tenantId = ws, name = "oncall-${unique()}", parentGroupId = staff.id))
        groups.assignRoleToGroup(staff.id!!, adminRole)
        groups.addUserToGroup(groupAdmin, oncall.id!!)
    }

    private fun unique() = UUID.randomUUID().toString().take(8)

    private fun user(
        tenantId: TenantId,
        username: String,
        enabled: Boolean = true,
    ): UserId =
        users
            .save(
                User(
                    tenantId = tenantId,
                    username = username,
                    email = "$username-${tenantId.value}@example.test",
                    fullName = username.replaceFirstChar { it.uppercaseChar() },
                    passwordHash = "x",
                    enabled = enabled,
                ),
            ).id!!

    private fun enroll(
        userId: UserId,
        tenantId: TenantId,
        verified: Boolean = true,
        enabled: Boolean = true,
    ) {
        val saved = mfa.saveEnrollment(MfaEnrollment(userId = userId, tenantId = tenantId, secret = "s"))
        mfa.updateEnrollment(saved.copy(verified = verified, enabled = enabled, verifiedAt = enrolledAt))
    }

    private fun passkey(
        userId: UserId,
        tenantId: TenantId,
    ) {
        passkeys.save(
            WebAuthnCredential(
                userId = userId,
                tenantId = tenantId,
                credentialId = "cred-${unique()}",
                publicKeyCose = ByteArray(4),
                signCounter = 0,
                aaguid = null,
                transports = emptyList(),
                name = "Key",
                backupEligible = false,
                backupState = false,
                createdAt = Instant.now().truncatedTo(ChronoUnit.MILLIS),
                lastUsedAt = null,
            ),
        )
    }
}
