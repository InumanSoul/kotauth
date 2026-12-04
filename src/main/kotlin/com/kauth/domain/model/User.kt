package com.kauth.domain.model

import java.time.Instant

/**
 * Actions a user must complete before normal authentication is allowed.
 *
 * Stored as `text[]` in PostgreSQL — new values can be added without a migration.
 * The auth flow checks this set before password verification and short-circuits
 * with a specific error for each action type.
 */
enum class RequiredAction {
    /** User was created via invite and must set a password before logging in. */
    SET_PASSWORD,

    /**
     * Admin triggered a forced password change (e.g. after a security incident
     * or when handing a temporary password to a locked-out user). Checked after
     * the user's existing password is verified — the user authenticates normally,
     * then is redirected to a forced-change page before being issued tokens.
     */
    CHANGE_PASSWORD,
}

/**
 * Core domain entity representing an authenticated user.
 * This class has zero dependencies on any framework (Ktor, Exposed, etc.).
 *
 * [tenantId] scopes this user to exactly one tenant. A user cannot
 * authenticate against a different tenant's clients.
 */
data class User(
    val id: UserId? = null,
    val tenantId: TenantId,
    val username: String,
    val email: String,
    val fullName: String,
    val passwordHash: String,
    /** The identity provider's own key for this user. Null for locally-created users. */
    val externalId: String? = null,
    /** SCIM `name.givenName`. Null when unknown — never reverse-engineered from fullName. */
    val givenName: String? = null,
    /** SCIM `name.familyName`. Null when unknown. */
    val familyName: String? = null,
    val emailVerified: Boolean = false,
    val enabled: Boolean = true,
    val requiredActions: Set<RequiredAction> = emptySet(),
    val lastPasswordChangeAt: Instant? = null,
    val mfaEnabled: Boolean = false,
    val failedLoginAttempts: Int = 0,
    val lockedUntil: Instant? = null,
    val failedOtpChallenges: Int = 0,
    val createdAt: Instant? = null,
    /**
     * The OIDC `sub`. Null only before the first save, which assigns a random UUID; users that
     * predate V71 carry their row id. Never derived from the id after that.
     */
    val subject: String? = null,
    /** When the user last renamed their own account; administrator renames leave it alone. */
    val usernameSelfChangedAt: Instant? = null,
    /** When the user last finished signing in; null when they never have. */
    val lastLoginAt: Instant? = null,
) {
    /** True when the account is currently locked out (lockout window has not yet expired). */
    val isLocked: Boolean get() = lockedUntil != null && lockedUntil.isAfter(Instant.now())

    /** The `sub` to put in a token. A stored user always has [subject]; the fallback covers unsaved ones. */
    val tokenSubject: String get() = subject ?: id!!.value.toString()

    companion object {
        /** Sentinel password hash for users who have not yet set a password (invite flow, social login). */
        const val SENTINEL_PASSWORD_HASH = "!"
    }
}
