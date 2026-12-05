package com.kauth.domain.port

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import java.time.Instant

/**
 * Who in a workspace has which second factor, counted and listed in the database. Protected means
 * what the sign-in gate accepts (ADR-34): an active authenticator app, or a passkey when
 * [passkeysCount]. Recovery codes never count.
 */
interface MfaOverviewQuery {
    fun counts(
        tenantId: TenantId,
        passkeysCount: Boolean,
    ): MfaCounts

    /** Those without a second factor first, then by username. */
    fun page(
        tenantId: TenantId,
        filter: MfaUserFilter,
        passkeysCount: Boolean,
        limit: Int,
        offset: Int,
    ): List<MfaUserRow>
}

/**
 * [total], [authenticator], [passkey] and [unprotected] count every user, disabled ones included.
 * [affected] counts, per MFA policy, the enabled unprotected users it covers: admins (holders of
 * the admin role, by any path) for `required_admins`, everyone for `required`, nobody for `optional`.
 */
data class MfaCounts(
    val total: Int,
    val authenticator: Int,
    val passkey: Int,
    val unprotected: Int,
    val affected: Map<String, Int>,
) {
    fun affected(policy: String): Int = affected[policy] ?: 0

    /**
     * How many enabled users [policy] covers that these counts, taken with passkeys not counting, send to
     * setup and [withPasskeys] does not: those whose only second factor is a passkey. Recovery codes never count.
     */
    fun passkeyOnly(
        withPasskeys: MfaCounts,
        policy: String = "required",
    ): Int = affected(policy) - withPasskeys.affected(policy)

    /** How many users [filter] keeps. */
    fun matching(filter: MfaUserFilter): Int =
        when (filter) {
            MfaUserFilter.ALL -> total
            MfaUserFilter.NONE -> unprotected
            MfaUserFilter.PROTECTED -> total - unprotected
        }

    companion object {
        val EMPTY = MfaCounts(0, 0, 0, 0, emptyMap())
    }
}

enum class MfaUserFilter { ALL, NONE, PROTECTED }

/** One user's row on the MFA page. [authenticatorSince] is null without an active authenticator app. */
data class MfaUserRow(
    val userId: UserId,
    val username: String,
    val fullName: String,
    val email: String,
    val authenticatorSince: Instant?,
    val passkeyCount: Int,
)
