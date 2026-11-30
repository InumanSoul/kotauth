package com.kauth.domain.port

import com.kauth.domain.model.PasswordResetToken
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TokenPurpose
import com.kauth.domain.model.UserId
import java.time.Instant

/**
 * Output port — persistence for password reset tokens.
 *
 * Implemented by [PostgresPasswordResetTokenRepository].
 * Tokens are keyed by their SHA-256 hash — the raw token lives only in email links.
 */
interface PasswordResetTokenRepository {
    /** Persists a new token record. Returns the saved instance with its DB id. */
    fun create(token: PasswordResetToken): PasswordResetToken

    /** Looks up a token by its SHA-256 hash. Returns null if not found. */
    fun findByTokenHash(hash: String): PasswordResetToken?

    /** The newest token for a user with a specific [purpose], used or expired included. */
    fun findLatestByUserAndPurpose(
        userId: UserId,
        tenantId: TenantId,
        purpose: TokenPurpose,
    ): PasswordResetToken?

    /** Marks a token as used. Idempotent — no-op if already marked. */
    fun markUsed(
        tokenId: Int,
        usedAt: Instant = Instant.now(),
    )

    /**
     * Deletes all unused tokens for a user.
     * Called before issuing a new one (prevents multiple valid reset links in flight)
     * and after a successful reset (cleanup).
     */
    fun deleteByUser(userId: UserId)

    /**
     * Deletes all unused tokens for a user with a specific [purpose].
     * Used to invalidate old invite tokens before issuing a new one,
     * without touching password reset tokens (and vice versa).
     */
    fun deleteByUserAndPurpose(
        userId: UserId,
        purpose: TokenPurpose,
    )
}
