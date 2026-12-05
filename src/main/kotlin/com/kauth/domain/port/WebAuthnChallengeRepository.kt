package com.kauth.domain.port

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnChallenge
import com.kauth.domain.model.WebAuthnChallengePurpose
import java.time.Instant

/** Server-held WebAuthn challenges, each consumed at most once. */
interface WebAuthnChallengeRepository {
    fun save(challenge: WebAuthnChallenge)

    /**
     * Removes and returns the unexpired challenge matching every argument, atomically: of any number
     * of concurrent calls for one challenge, at most one gets it. Null when it is unknown, expired,
     * already consumed, or issued for another workspace, purpose, user or pending sign-in.
     */
    fun consume(
        challengeHash: String,
        tenantId: TenantId,
        purpose: WebAuthnChallengePurpose,
        userId: UserId?,
        binding: String?,
        now: Instant,
    ): WebAuthnChallenge?

    fun deleteExpired(now: Instant): Int
}
