package com.kauth.adapter.web.auth

import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.BotCheckProvider

/**
 * What the register page needs to embed a bot-check provider's widget: the script, the element
 * it renders into, the form field its token arrives in, and the origin the page's CSP must allow.
 */
data class BotCheckWidget(
    val siteKey: String,
    val scriptUrl: String,
    val widgetClass: String,
    val tokenField: String,
    val origin: String,
    val action: String = REGISTER_ACTION,
) {
    companion object {
        /** The widget for an active check; null when the workspace has none to show. */
        fun of(config: BotCheckConfig): BotCheckWidget? {
            if (!config.isActive) return null
            return when (config.provider) {
                BotCheckProvider.TURNSTILE ->
                    BotCheckWidget(
                        siteKey = config.siteKey!!,
                        scriptUrl = "https://challenges.cloudflare.com/turnstile/v0/api.js",
                        widgetClass = "cf-turnstile",
                        tokenField = "cf-turnstile-response",
                        origin = "https://challenges.cloudflare.com",
                    )
            }
        }

        /** A field people never see or fill in; a bot that fills every field gives itself away. */
        const val HONEYPOT_FIELD = "fax"

        /** The widget's `data-action`; Siteverify echoes it, so a token from another form is refused. */
        const val REGISTER_ACTION = "register"
    }
}
