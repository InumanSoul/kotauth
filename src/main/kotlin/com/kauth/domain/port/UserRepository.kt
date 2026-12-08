package com.kauth.domain.port

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.UserStatusFilter
import java.time.Instant

/**
 * Port (outbound) — defines what the domain needs from user persistence.
 * All queries are scoped by [tenantId] — there are no cross-tenant lookups.
 */
interface UserRepository {
    fun findById(
        id: UserId,
        tenantId: TenantId,
    ): User?

    /**
     * Exact-match username lookup. Usernames are stored normalized (trimmed, lowercased) by
     * every write path, so this is effectively case-insensitive from a caller that also
     * normalizes its input before calling — which is what
     * [com.kauth.domain.service.UserIdentifierResolver] does for sign-in: it lowercases the
     * submitted identifier first, then calls this exact-match method.
     */
    fun findByUsername(
        tenantId: TenantId,
        username: String,
    ): User?

    /**
     * Case-insensitive username lookup, for callers that cannot first normalize their input.
     * Emails are lowercased on write but are a separate namespace from usernames, so matching a
     * submitted email against existing usernames (as
     * [com.kauth.domain.service.IdentifierCollisionCheck] does) must ignore case explicitly
     * rather than relying on the input already being lowercase — this method exists for exactly
     * that comparison. Sign-in does not need it: see [findByUsername].
     */
    fun findByUsernameIgnoreCase(
        tenantId: TenantId,
        username: String,
    ): User?

    fun findByEmail(
        tenantId: TenantId,
        email: String,
    ): User?

    /** Finds a user by the `sub` Kotauth issues for them. */
    fun findBySubject(
        tenantId: TenantId,
        subject: String,
    ): User?

    /** Finds a user by the identity provider's key. Null when unprovisioned or unknown. */
    fun findByExternalId(
        tenantId: TenantId,
        externalId: String,
    ): User?

    /** Returns all users matching [ids] scoped to [tenantId] in a single batch query. */
    fun findByIds(
        ids: Collection<UserId>,
        tenantId: TenantId,
    ): List<User>

    /** The username of each of [ids] that is a user in [tenantId], so a long list can be sorted before loading. */
    fun findUsernames(
        ids: Collection<UserId>,
        tenantId: TenantId,
    ): Map<UserId, String>

    /** Returns users in a tenant, optionally filtered by a search term and a status, and paginated. */
    fun findByTenantId(
        tenantId: TenantId,
        search: String? = null,
        limit: Int = Int.MAX_VALUE,
        offset: Int = 0,
        status: UserStatusFilter? = null,
    ): List<User>

    /** Returns total count of users matching [search] and [status] in [tenantId]. Used for pagination. */
    fun countByTenantId(
        tenantId: TenantId,
        search: String? = null,
        status: UserStatusFilter? = null,
    ): Long

    /** Persists [user] verbatim — callers must pass an already-normalized (trimmed, lowercased) username. */
    fun save(user: User): User

    /**
     * Updates mutable profile fields (username, email, fullName, emailVerified, enabled).
     * Persists [user]'s username verbatim — callers must pass an already-normalized
     * (trimmed, lowercased) value.
     */
    fun update(user: User): User

    /** A user's rename of their own account: the new username and when, in one write. */
    fun renameBySelf(
        userId: UserId,
        username: String,
        changedAt: Instant,
    ): User

    /**
     * Updates a user's password hash and records the change timestamp.
     * Intentionally separate from [update] to keep the change explicit and auditable.
     * Called by self-service password change and admin force-reset.
     */
    fun updatePassword(
        userId: UserId,
        passwordHash: String,
        changedAt: Instant,
    ): User

    fun existsByUsername(
        tenantId: TenantId,
        username: String,
    ): Boolean

    fun existsByEmail(
        tenantId: TenantId,
        email: String,
    ): Boolean

    /**
     * Increments the failed login counter and optionally locks the account until [lockedUntil].
     * Pass `lockedUntil = null` to increment without triggering a lockout.
     */
    fun recordFailedLogin(
        userId: UserId,
        newCount: Int,
        lockedUntil: Instant?,
    )

    /** Clears the failed login counter and removes any active lockout on [userId]. */
    fun resetFailedLogins(userId: UserId)

    /** Sets [userId]'s last sign-in to [at], unless a later one is already recorded. */
    fun recordLogin(
        userId: UserId,
        at: Instant,
    )
}
