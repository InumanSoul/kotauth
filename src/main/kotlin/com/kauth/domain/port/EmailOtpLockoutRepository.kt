package com.kauth.domain.port

import com.kauth.domain.model.TenantId
import java.time.Instant

/**
 * Failed email codes, counted per lockout key (who the code was asked for) and IP address, so
 * failures lock out the address they came from and never the account itself (ADR-30).
 */
interface EmailOtpLockoutRepository {
    /** When codes from [ipAddress] for [lockoutKey] are refused until, or null when they are not. */
    fun lockedUntil(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
    ): Instant?

    /**
     * Counts one more challenge spent on wrong codes. At [threshold] the pair is locked until
     * [lockUntil] and the count starts again. Returns true when this failure set the lock.
     */
    fun recordFailedChallenge(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
        threshold: Int,
        lockUntil: Instant,
    ): Boolean

    /** A correct code from [ipAddress] clears its count. */
    fun clear(
        tenantId: TenantId,
        lockoutKey: String,
        ipAddress: String,
    )

    /** Deletes counts last touched before [before] whose lock, if any, has also run out. */
    fun purgeStale(before: Instant): Int
}
