package com.kauth.fakes

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnChallenge
import com.kauth.domain.model.WebAuthnChallengePurpose
import com.kauth.domain.port.WebAuthnChallengeRepository
import java.time.Instant

/** In-memory [WebAuthnChallengeRepository]; consume is synchronized, so it is single-use like the DELETE. */
class FakeWebAuthnChallengeRepository : WebAuthnChallengeRepository {
    private val store = LinkedHashMap<String, WebAuthnChallenge>()

    val all: List<WebAuthnChallenge> @Synchronized get() = store.values.toList()

    @Synchronized
    fun clear() = store.clear()

    @Synchronized
    override fun save(challenge: WebAuthnChallenge) {
        store[challenge.challengeHash] = challenge
    }

    @Synchronized
    override fun consume(
        challengeHash: String,
        tenantId: TenantId,
        purpose: WebAuthnChallengePurpose,
        userId: UserId?,
        binding: String?,
        now: Instant,
    ): WebAuthnChallenge? {
        val found = store[challengeHash] ?: return null
        val matches =
            found.tenantId == tenantId &&
                found.purpose == purpose &&
                found.userId == userId &&
                found.binding == binding &&
                found.expiresAt.isAfter(now)
        if (!matches) return null
        return store.remove(challengeHash)
    }

    @Synchronized
    override fun deleteExpired(now: Instant): Int {
        val expired = store.values.filter { !it.expiresAt.isAfter(now) }.map { it.challengeHash }
        expired.forEach(store::remove)
        return expired.size
    }
}
