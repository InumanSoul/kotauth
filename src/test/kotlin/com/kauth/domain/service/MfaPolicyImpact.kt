package com.kauth.domain.service

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.MfaCounts
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.MfaUserFilter
import com.kauth.domain.port.MfaUserRow
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WebAuthnCredentialRepository
import java.time.Instant

/**
 * The test oracle for the MFA page: who in a workspace has which second factor and whom each MFA
 * policy would send to set one up, worked out in memory from the repositories. Protected means
 * what the sign-in gate accepts (ADR-34): an authenticator app, or a passkey while the workspace's
 * passkey method is on. Disabled users cannot sign in, so no policy affects them.
 */
class MfaPolicyImpact(
    val users: List<User>,
    private val authenticatorSince: Map<UserId, Instant>,
    private val passkeyCounts: Map<UserId, Int>,
    private val admins: Set<UserId>,
    private val passkeysEnabled: Boolean,
) {
    /** When [user] set up their authenticator app, or null when they have none that is active. */
    fun authenticatorSince(user: User): Instant? = authenticatorSince[user.id]

    fun passkeyCount(user: User): Int = passkeyCounts[user.id] ?: 0

    fun isProtected(user: User): Boolean =
        authenticatorSince(user) != null || (passkeysEnabled && passkeyCount(user) > 0)

    /** The enabled users [policy] would send to set up a second factor at their next sign-in. */
    fun affected(policy: String): List<User> = users.filter { it.enabled && !isProtected(it) && covers(policy, it) }

    val counts: MfaCounts
        get() =
            MfaCounts(
                total = users.size,
                authenticator = users.count { authenticatorSince(it) != null },
                passkey = users.count { passkeyCount(it) > 0 },
                unprotected = users.count { !isProtected(it) },
                affected = MFA_POLICIES.associateWith { affected(it).size },
            )

    /** Every row [filter] keeps, in the page's order: those without a second factor first, then by username. */
    fun rows(filter: MfaUserFilter): List<MfaUserRow> =
        users
            .filter {
                when (filter) {
                    MfaUserFilter.ALL -> true
                    MfaUserFilter.NONE -> !isProtected(it)
                    MfaUserFilter.PROTECTED -> isProtected(it)
                }
            }.sortedWith(compareBy({ isProtected(it) }, { it.username }, { it.id!!.value }))
            .map { MfaUserRow(it.id!!, it.username, it.fullName, it.email, authenticatorSince(it), passkeyCount(it)) }

    private fun covers(
        policy: String,
        user: User,
    ): Boolean =
        when (policy) {
            "required" -> true
            "required_admins" -> user.id in admins
            else -> false
        }

    companion object {
        /** The workspace as the repositories hold it, one query per kind. */
        fun of(
            tenantId: TenantId,
            passkeysCount: Boolean,
            users: UserRepository,
            mfa: MfaRepository,
            passkeys: WebAuthnCredentialRepository,
            roles: RoleRepository,
        ) = MfaPolicyImpact(
            users = users.findByTenantId(tenantId, null),
            authenticatorSince = mfa.findActiveEnrollments(tenantId),
            passkeyCounts = passkeys.countCredentialsByUser(tenantId),
            admins = roles.findUserIdsWithEffectiveRole(tenantId, MFA_ADMIN_ROLE_NAME),
            passkeysEnabled = passkeysCount,
        )
    }
}
