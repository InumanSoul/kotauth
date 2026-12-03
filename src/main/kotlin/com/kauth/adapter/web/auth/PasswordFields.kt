package com.kauth.adapter.web.auth

import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.SecurityConfig
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.p

/** The workspace's password rules as one sentence, e.g. "At least 8 characters, including a number." */
internal fun passwordHintText(
    ctx: ViewContext,
    policy: SecurityConfig,
): String {
    val required =
        buildList {
            if (policy.passwordRequireUppercase) add(ctx.t("PASSWORD_HINT_UPPERCASE"))
            if (policy.passwordRequireNumber) add(ctx.t("PASSWORD_HINT_NUMBER"))
            if (policy.passwordRequireSpecial) add(ctx.t("PASSWORD_HINT_SPECIAL"))
        }
    val min = policy.passwordMinLength
    if (required.isEmpty()) return ctx.t("PASSWORD_HINT_LENGTH", min)
    val listed =
        if (required.size == 1) {
            required.single()
        } else {
            "${required.dropLast(1).joinToString(", ")} ${ctx.t("PASSWORD_HINT_AND")} ${required.last()}"
        }
    return ctx.t("PASSWORD_HINT_LENGTH_INCLUDING", min, listed)
}

/**
 * One field for a new password: show/hide, the policy as a hint the input is described by, and the
 * rules as data attributes for the live checklist. Typed once; the toggle is how a person checks it.
 */
internal fun FlowContent.newPasswordField(
    ctx: ViewContext,
    name: String,
    label: String,
    policy: SecurityConfig,
    autofocus: Boolean = false,
) {
    val hintId = "$name-hint"
    div("field") {
        label {
            htmlFor = name
            +label
        }
        div("field__input-wrap") {
            input(type = InputType.password, name = name) {
                id = name
                attributes["autocomplete"] = "new-password"
                attributes["aria-describedby"] = hintId
                required = true
                if (autofocus) attributes["autofocus"] = "true"
                attributes["data-pw-min-length"] = policy.passwordMinLength.toString()
                if (policy.passwordRequireUppercase) attributes["data-pw-require-upper"] = "true"
                if (policy.passwordRequireNumber) attributes["data-pw-require-number"] = "true"
                if (policy.passwordRequireSpecial) attributes["data-pw-require-special"] = "true"
            }
            passwordToggle(ctx, name)
        }
        p("field-hint") {
            id = hintId
            +passwordHintText(ctx, policy)
        }
    }
}

/** The show/hide button for the password input [inputId]; shared/password-toggle.js drives it. */
internal fun FlowContent.passwordToggle(
    ctx: ViewContext,
    inputId: String,
) {
    button(type = ButtonType.button, classes = "field__toggle-pw") {
        attributes["data-toggle-password"] = inputId
        attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
        attributes["data-label-show"] = ctx.t("AUTH_SHOW_PASSWORD")
        attributes["data-label-hide"] = ctx.t("AUTH_HIDE_PASSWORD")
        attributes["aria-pressed"] = "false"
        attributes["data-visible"] = "false"
        inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
        inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
    }
}

/** What a name form was last submitted with, so a refused form keeps it. */
data class NamePrefill(
    val fullName: String = "",
    val givenName: String = "",
    val familyName: String = "",
)

/**
 * The name field(s) the workspace's [format] asks for: one full name, or first and last side by
 * side. Field names are `fullName`, `givenName` and `familyName` on every form.
 */
internal fun FlowContent.nameFields(
    ctx: ViewContext,
    format: NameFormat,
    prefill: NamePrefill = NamePrefill(),
    required: Boolean = true,
    autofocus: Boolean = false,
) {
    when (format) {
        NameFormat.FULL_NAME ->
            textField(ctx.t("REGISTER_FULL_NAME"), "fullName", "name", prefill.fullName, required, autofocus)
        NameFormat.GIVEN_FAMILY ->
            div("field-pair") {
                textField(ctx.t("NAME_GIVEN"), "givenName", "given-name", prefill.givenName, required, autofocus)
                textField(ctx.t("NAME_FAMILY"), "familyName", "family-name", prefill.familyName, required)
            }
    }
}

private fun FlowContent.textField(
    label: String,
    name: String,
    autocomplete: String,
    value: String,
    required: Boolean,
    autofocus: Boolean = false,
) {
    div("field") {
        label {
            htmlFor = name
            +label
        }
        input(type = InputType.text, name = name) {
            id = name
            this.value = value
            attributes["autocomplete"] = autocomplete
            this.required = required
            if (autofocus) attributes["autofocus"] = "true"
        }
    }
}
