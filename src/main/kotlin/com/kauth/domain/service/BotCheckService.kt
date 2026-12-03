package com.kauth.domain.service

import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.port.BotCheckExpectation
import com.kauth.domain.port.BotVerdict
import com.kauth.domain.port.BotVerifierPort

sealed interface BotCheckResult {
    /** No check is due, or the check passed. */
    data object Passed : BotCheckResult

    /** The answer was a bot's: no token, a token the provider refused, or a filled-in honeypot. */
    data object Rejected : BotCheckResult

    /** The provider couldn't be asked and the workspace fails closed. */
    data object Unavailable : BotCheckResult
}

/**
 * The register page's bot check. It runs only when the workspace turned it on and both keys
 * are set. A filled-in honeypot fails without asking the provider.
 */
class BotCheckService(
    verifiers: List<BotVerifierPort>,
) {
    private val byProvider = verifiers.associateBy { it.provider }

    fun check(
        config: BotCheckConfig,
        token: String?,
        honeypot: String?,
        remoteIp: String?,
        expected: BotCheckExpectation? = null,
    ): BotCheckResult {
        // Turned on with a secret nobody can read: refuse rather than quietly drop the check.
        if (config.enabled && config.secretUnreadable) return BotCheckResult.Unavailable
        if (!config.isActive) return BotCheckResult.Passed
        if (!honeypot.isNullOrEmpty() || token.isNullOrBlank()) return BotCheckResult.Rejected
        val verdict =
            byProvider[config.provider]?.verify(config.secretKey!!, token, remoteIp, expected)
                ?: BotVerdict.UNAVAILABLE
        return when (verdict) {
            BotVerdict.HUMAN -> BotCheckResult.Passed
            BotVerdict.REJECTED -> BotCheckResult.Rejected
            BotVerdict.UNAVAILABLE -> if (config.failOpen) BotCheckResult.Passed else BotCheckResult.Unavailable
            // Fail-open is for a provider outage, never for keys the provider refuses.
            BotVerdict.MISCONFIGURED -> BotCheckResult.Unavailable
        }
    }
}
