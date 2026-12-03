package com.kauth.domain.model

/** A service that tells people from bots on the register page. */
enum class BotCheckProvider {
    TURNSTILE,
    ;

    companion object {
        fun parseOrNull(raw: String?): BotCheckProvider? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }

        /** A stored value this build doesn't know reads as the default, never as a crash. */
        fun fromStorage(raw: String?): BotCheckProvider = parseOrNull(raw) ?: TURNSTILE
    }
}

/**
 * A workspace's bot check on self-registration. Off by default. [siteKey] is public: the
 * register page hands it to the provider's widget. [secretKey] is stored encrypted and is never
 * shown or exported; this field holds the decrypted value at runtime.
 *
 * With [failOpen] a sign-up goes through when the provider can't be reached; without it (the
 * default) the sign-up is refused until the provider answers.
 */
data class BotCheckConfig(
    val enabled: Boolean = false,
    val provider: BotCheckProvider = BotCheckProvider.TURNSTILE,
    val siteKey: String? = null,
    val secretKey: String? = null,
    val failOpen: Boolean = false,
    /** A secret is stored but this instance can't decrypt it (e.g. the secret key changed). */
    val secretUnreadable: Boolean = false,
) {
    /** Both keys are set, so the widget can render and the token can be verified. */
    val isConfigured: Boolean get() = !siteKey.isNullOrBlank() && !secretKey.isNullOrBlank()

    /** The register page shows the widget and checks its answer. */
    val isActive: Boolean get() = enabled && isConfigured

    override fun toString(): String =
        "BotCheckConfig(enabled=$enabled, provider=$provider, siteKey=$siteKey, " +
            "secretKey=${if (secretUnreadable) {
                "unreadable"
            } else if (secretKey.isNullOrBlank()) {
                "unset"
            } else {
                "set"
            }}, " +
            "failOpen=$failOpen)"
}

/**
 * A partial change to [BotCheckConfig]. A null field keeps the current value. [secretKey] is
 * write-only: only a non-blank value replaces it. An empty [siteKey] clears it.
 */
data class BotCheckPatch(
    val enabled: Boolean? = null,
    val provider: BotCheckProvider? = null,
    val siteKey: String? = null,
    val secretKey: String? = null,
    val failOpen: Boolean? = null,
)

/** The longest key either field accepts; Turnstile's are well under it. */
const val BOT_CHECK_KEY_MAX_LENGTH = 255
