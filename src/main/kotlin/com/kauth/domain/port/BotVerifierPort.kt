package com.kauth.domain.port

import com.kauth.domain.model.BotCheckProvider

/**
 * Port (outbound): asks a bot-check provider whether the token its widget put in a form was
 * earned by a person. One implementation per [BotCheckProvider].
 *
 * Implementations MUST NOT throw and MUST bound the call with a timeout: a provider that can't
 * be reached, answers late or answers something unreadable is [BotVerdict.UNAVAILABLE], and the
 * caller decides from the workspace's setting whether that lets the sign-up through.
 */
interface BotVerifierPort {
    val provider: BotCheckProvider

    fun verify(
        secretKey: String,
        token: String,
        remoteIp: String?,
        expected: BotCheckExpectation? = null,
    ): BotVerdict
}

/**
 * Where a token must have been earned: on one of [hostnames] (empty: not checked) and for
 * [action], the widget's `data-action`. A token from another site or form is refused.
 */
data class BotCheckExpectation(
    val hostnames: Set<String>,
    val action: String,
)

enum class BotVerdict {
    /** The provider vouched for the token. */
    HUMAN,

    /** The provider refused the token: wrong, expired, used twice, or a bot's. */
    REJECTED,

    /** No usable answer from the provider. */
    UNAVAILABLE,

    /** The provider refused the workspace's own keys or request: no one passes until an operator fixes it. */
    MISCONFIGURED,
}
