package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.BotCheckProvider
import kotlinx.html.*

/** The bot check fields as the Sign-up form shows them. The secret key is write-only, so it is not here. */
data class BotCheckFormValues(
    val enabled: Boolean,
    val provider: BotCheckProvider,
    val siteKey: String,
    val failOpen: Boolean,
) {
    companion object {
        fun from(config: BotCheckConfig) =
            BotCheckFormValues(config.enabled, config.provider, config.siteKey.orEmpty(), config.failOpen)
    }
}

/** Posted by the Sign-up form; a post without [PROVIDER_FIELD] did not come from the rendered form. */
object BotCheckFields {
    const val ENABLED = "botCheckEnabled"
    const val PROVIDER_FIELD = "botCheckProvider"
    const val SITE_KEY = "botCheckSiteKey"
    const val SECRET_KEY = "botCheckSecretKey"
    const val FAIL_OPEN = "botCheckFailOpen"
}

/**
 * The bot check inside the Sign-up form: its switch, then provider, site key, secret key and fail-open.
 * Saved by the page's Save. A blank secret means keep the stored one, so it is never sent back.
 */
internal fun FlowContent.botCheckFields(
    values: BotCheckFormValues,
    secretStored: Boolean,
) {
    switchRow(
        name = BotCheckFields.ENABLED,
        checked = values.enabled,
        label = EnglishStrings.SIGN_UP_BOT_LABEL,
        description = EnglishStrings.SIGN_UP_BOT_DESC,
    )
    // Follows its switch; hidden, never disabled, so a save posts the values as shown.
    div {
        attributes["data-show-when"] = BotCheckFields.ENABLED
        if (!values.enabled) attributes["hidden"] = ""
        div("method-item__setting") {
            div("edit-row") {
                label("edit-row__label") {
                    htmlFor = "field-botCheckProvider"
                    +EnglishStrings.ADMIN_BOT_CHECK_PROVIDER
                }
                select {
                    this.id = "field-botCheckProvider"
                    name = BotCheckFields.PROVIDER_FIELD
                    classes = setOf("edit-row__field")
                    for (provider in BotCheckProvider.entries) {
                        option {
                            value = provider.name
                            if (values.provider == provider) selected = true
                            +when (provider) {
                                BotCheckProvider.TURNSTILE -> "Cloudflare Turnstile"
                            }
                        }
                    }
                }
            }
            div("edit-row") {
                label("edit-row__label") {
                    htmlFor = "field-botCheckSiteKey"
                    +EnglishStrings.ADMIN_BOT_CHECK_SITE_KEY
                }
                input(type = InputType.text, name = BotCheckFields.SITE_KEY) {
                    this.id = "field-botCheckSiteKey"
                    classes = setOf("edit-row__field", "edit-row__field--mono")
                    attributes["autocomplete"] = "off"
                    value = values.siteKey
                }
            }
            div("edit-row") {
                label("edit-row__label") {
                    htmlFor = "field-botCheckSecretKey"
                    +EnglishStrings.ADMIN_BOT_CHECK_SECRET_KEY
                }
                div {
                    input(type = InputType.password, name = BotCheckFields.SECRET_KEY) {
                        this.id = "field-botCheckSecretKey"
                        classes = setOf("edit-row__field", "edit-row__field--mono")
                        attributes["autocomplete"] = "new-password"
                        if (secretStored) placeholder = "•".repeat(10)
                    }
                    div("edit-row__hint") {
                        +if (secretStored) {
                            EnglishStrings.ADMIN_BOT_CHECK_SECRET_KEY_STORED
                        } else {
                            EnglishStrings.ADMIN_BOT_CHECK_SECRET_KEY_HINT
                        }
                    }
                }
            }
        }
        switchRow(
            name = BotCheckFields.FAIL_OPEN,
            checked = values.failOpen,
            label = EnglishStrings.ADMIN_BOT_CHECK_FAIL_OPEN_LABEL,
            description = EnglishStrings.ADMIN_BOT_CHECK_FAIL_OPEN_DESC,
        )
    }
}
