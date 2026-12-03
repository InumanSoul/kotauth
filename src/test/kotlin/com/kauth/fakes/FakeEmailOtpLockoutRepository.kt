package com.kauth.fakes

import com.kauth.domain.model.TenantId
import com.kauth.domain.port.EmailOtpLockoutRepository
import java.time.Instant

class FakeEmailOtpLockoutRepository : EmailOtpLockoutRepository {
    private data class Key(
        val tenantId: TenantId,
        val lockoutKey: String,
        val ipAddress: String,
    )

    private data class Entry(
        val failedChallenges: Int,
        val lockedUntil: Instant?,
    )

    private val store = mutableMapOf<Key, Entry>()

    fun clear() = store.clear()

    /** Every address currently holding a lock, for assertions. */
    fun lockedAddresses(): Set<String> =
        store
            .filterValues { it.lockedUntil != null }
            .keys
            .map { it.ipAddress }
            .toSet()

    override fun lockedUntil(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
    ): Instant? = store[Key(tenantId, lockoutKey, ipAddress)]?.lockedUntil

    override fun recordFailedChallenge(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
        threshold: Int,
        lockUntil: Instant,
    ): Boolean {
        val key = Key(tenantId, lockoutKey, ipAddress)
        val current = store[key]
        val count = (current?.failedChallenges ?: 0) + 1
        val locks = count >= threshold
        store[key] =
            Entry(
                failedChallenges = if (locks) 0 else count,
                lockedUntil = if (locks) lockUntil else current?.lockedUntil,
            )
        return locks
    }

    override fun clear(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
    ) {
        store.remove(Key(tenantId, lockoutKey, ipAddress))
    }

    override fun purgeStale(before: Instant): Int {
        val stale = store.filterValues { it.lockedUntil == null || it.lockedUntil.isBefore(before) }.keys
        stale.forEach(store::remove)
        return stale.size
    }
}
