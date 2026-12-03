package com.kauth.adapter.web.auth

import com.kauth.adapter.web.ViewContext
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.p

/**
 * A six-digit code input. The real input is all the page needs; with script, auth.js draws six
 * cells over it and submits the form once the sixth digit lands.
 */
internal fun FlowContent.oneTimeCodeField(
    ctx: ViewContext,
    labelKey: String,
    placeholderKey: String,
    name: String = "code",
    inputId: String = "code",
) {
    div("field code-field") {
        attributes["data-code-cells"] = "6"
        attributes["data-code-checking"] = ctx.t("AUTH_CODE_CHECKING")
        label {
            htmlFor = inputId
            +ctx.t(labelKey)
        }
        div("code-field__box") {
            input(type = InputType.text, name = name) {
                id = inputId
                placeholder = ctx.t(placeholderKey)
                attributes["autocomplete"] = "one-time-code"
                attributes["inputmode"] = "numeric"
                attributes["pattern"] = "\\d{6}"
                attributes["maxlength"] = "6"
                required = true
                attributes["autofocus"] = "true"
            }
        }
        p("code-field__status") {
            attributes["role"] = "status"
            attributes["aria-live"] = "polite"
        }
    }
}
