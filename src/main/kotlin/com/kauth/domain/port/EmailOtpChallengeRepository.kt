package com.kauth.domain.port

import com.kauth.domain.model.EmailOtpChallenge
import com.kauth.domain.model.UserId
import java.time.Instant

interface EmailOtpChallengeRepository {
    fun create(challenge: EmailOtpChallenge): EmailOtpChallenge

    fun findByChallengeId(challengeId: String): EmailOtpChallenge?

    fun incrementAttempts(id: Int): Int

    fun markConsumed(
        id: Int,
        consumedAt: Instant = Instant.now(),
    )

    /** Deletes any unconsumed challenges for the user, e.g. when their email address changes. */
    fun deleteActiveByUser(userId: UserId): Int

    /** Deletes one unconsumed challenge: the code a browser held before asking for a new one. */
    fun deleteActive(challengeId: String): Int

    /**
     * Deletes a verified challenge as it is exchanged for an authorization code. Of any number of
     * concurrent exchanges exactly one gets 1, so a verified challenge yields at most one code.
     */
    fun deleteVerified(challengeId: String): Int

    fun deleteExpired(now: Instant = Instant.now()): Int
}
