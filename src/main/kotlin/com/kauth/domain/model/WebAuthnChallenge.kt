package com.kauth.domain.model

import java.time.Instant

/** What a WebAuthn assertion challenge was issued for. */
enum class WebAuthnChallengePurpose { SIGN_IN, SECOND_FACTOR }

/**
 * An assertion challenge held on the server until its one answer (ADR-34). [challengeHash] is the
 * SHA-256 of the challenge, never the challenge itself. A second-factor challenge is bound to the
 * pending user and to the pending sign-in ([binding], its issue time), so it answers that one only.
 */
data class WebAuthnChallenge(
    val challengeHash: String,
    val tenantId: TenantId,
    val purpose: WebAuthnChallengePurpose,
    val userId: UserId?,
    val binding: String?,
    val requestJson: String,
    val expiresAt: Instant,
)
