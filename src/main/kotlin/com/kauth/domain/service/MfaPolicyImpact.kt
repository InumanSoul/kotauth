package com.kauth.domain.service

import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import java.time.Instant

/** The MFA policies a workspace can set, least strict first. */
val MFA_POLICIES: List<String> = listOf("optional", "required_admins", "required")

/** The role whose holders "required_admins" covers, of any scope. */
const val MFA_ADMIN_ROLE_NAME = "admin"

/**
 * Who in a workspace has which second factor, and whom each MFA policy would send to set one up.
 * Protected means what the sign-in gate accepts (ADR-34): an authenticator app, or a passkey
 * while the workspace's passkey method is on. Disabled users cannot sign in, so no policy affects them.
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

    /** The same workspace with its passkey method switched [on] or off. */
    fun withPasskeysEnabled(on: Boolean) = MfaPolicyImpact(users, authenticatorSince, passkeyCounts, admins, on)

    /** How many users each policy in [MFA_POLICIES] would affect. */
    val counts: Map<String, Int> by lazy { MFA_POLICIES.associateWith { affected(it).size } }

    private fun covers(
        policy: String,
        user: User,
    ): Boolean =
        when (policy) {
            "required" -> true
            "required_admins" -> user.id in admins
            else -> false
        }
}
