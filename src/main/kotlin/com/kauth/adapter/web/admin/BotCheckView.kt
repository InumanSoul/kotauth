package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.BotCheckProvider
import com.kauth.domain.model.Tenant
import kotlinx.html.*

/** General settings → the register page's bot check. Its own form: the secret key is write-only. */
internal fun FlowContent.botCheckCard(workspace: Tenant) {
    val slug = workspace.slug
    val config = workspace.botCheck
    div("ov-card") {
        id = "bot-check"
        h2("ov-card__section-label") { +EnglishStrings.ADMIN_BOT_CHECK_SECTION }
        p("edit-row__hint") { +EnglishStrings.ADMIN_BOT_CHECK_DESC }
        form(
            action = "/admin/workspaces/$slug/settings/bot-check",
            encType = FormEncType.applicationXWwwFormUrlEncoded,
            method = FormMethod.post,
        ) {
            label("check-row") {
                input(type = InputType.checkBox, name = "enabled") {
                    attributes["value"] = "true"
                    if (config.enabled) checked = true
                }
                div("check-row__body") {
                    span("check-row__label") { +EnglishStrings.ADMIN_BOT_CHECK_ENABLED_LABEL }
                    span("check-row__desc") { +EnglishStrings.ADMIN_BOT_CHECK_ENABLED_DESC }
                }
            }
            div("edit-row") {
                label("edit-row__label") {
                    htmlFor = "field-botCheckProvider"
                    +EnglishStrings.ADMIN_BOT_CHECK_PROVIDER
                }
                select {
                    this.id = "field-botCheckProvider"
                    name = "provider"
                    classes = setOf("edit-row__field")
                    for (provider in BotCheckProvider.entries) {
                        option {
                            value = provider.name
                            if (config.provider == provider) selected = true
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
                input(type = InputType.text, name = "siteKey") {
                    this.id = "field-botCheckSiteKey"
                    classes = setOf("edit-row__field", "edit-row__field--mono")
                    attributes["autocomplete"] = "off"
                    value = config.siteKey.orEmpty()
                }
            }
            div("edit-row") {
                label("edit-row__label") {
                    htmlFor = "field-botCheckSecretKey"
                    +EnglishStrings.ADMIN_BOT_CHECK_SECRET_KEY
                }
                div {
                    input(type = InputType.password, name = "secretKey") {
                        this.id = "field-botCheckSecretKey"
                        classes = setOf("edit-row__field", "edit-row__field--mono")
                        attributes["autocomplete"] = "new-password"
                        if (config.secretKey != null) placeholder = "•".repeat(10)
                    }
                    div("edit-row__hint") {
                        +if (config.secretKey != null) {
                            EnglishStrings.ADMIN_BOT_CHECK_SECRET_KEY_STORED
                        } else {
                            EnglishStrings.ADMIN_BOT_CHECK_SECRET_KEY_HINT
                        }
                    }
                }
            }
            label("check-row") {
                input(type = InputType.checkBox, name = "failOpen") {
                    attributes["value"] = "true"
                    if (config.failOpen) checked = true
                }
                div("check-row__body") {
                    span("check-row__label") { +EnglishStrings.ADMIN_BOT_CHECK_FAIL_OPEN_LABEL }
                    span("check-row__desc") { +EnglishStrings.ADMIN_BOT_CHECK_FAIL_OPEN_DESC }
                }
            }
            div("ov-card__actions") {
                button(type = ButtonType.submit, classes = "btn btn--primary") {
                    +EnglishStrings.ADMIN_BOT_CHECK_SAVE
                }
            }
        }
    }
}
