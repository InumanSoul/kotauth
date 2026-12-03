package com.kauth.domain.model

import java.time.Instant

/**
 * Short-lived email OTP challenge. The raw 6-digit code is never stored —
 * only its SHA-256 in [codeHash]. [challengeId] is the public opaque handle;
 * [id] stays internal.
 *
 * A challenge with no [userId] is a decoy, stored for an identifier that matches no account so
 * that checking a code against it runs the same steps as a real one. [lockoutKey] names who the
 * code was asked for (a hash of what was typed), for the per-address failure count.
 */
data class EmailOtpChallenge(
    val id: Int? = null,
    val userId: UserId?,
    val tenantId: TenantId,
    val challengeId: String,
    val codeHash: String,
    val originatingClientId: String? = null,
    val resources: List<String> = emptyList(),
    val scope: String? = null,
    val attemptCount: Int = 0,
    val resendCount: Int = 0,
    val expiresAt: Instant,
    val consumedAt: Instant? = null,
    val createdAt: Instant = Instant.now(),
    val lockoutKey: String = "",
) {
    val isExpired: Boolean get() = Instant.now().isAfter(expiresAt)
    val isConsumed: Boolean get() = consumedAt != null
    val isValid: Boolean get() = !isExpired && !isConsumed
}
