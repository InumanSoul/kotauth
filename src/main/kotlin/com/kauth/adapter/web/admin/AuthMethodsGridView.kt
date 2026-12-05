package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuthMethodRow
import com.kauth.domain.model.EMAIL_OTP_LOCKOUT_THRESHOLD
import com.kauth.domain.model.MAGIC_LINK_TTL_MINUTES
import com.kauth.domain.model.MethodKey
import com.kauth.domain.model.Requirement
import com.kauth.domain.model.WorkspaceSettingsUpdate
import kotlinx.html.*

/** The methods a person signs in with directly. Identity providers have their own section on the page. */
internal val GRID_METHODS = listOf(MethodKey.PASSWORD, MethodKey.PASSKEY, MethodKey.EMAIL_OTP, MethodKey.MAGIC_LINK)

internal const val PASSKEY_OFF_CONFIRM_FIELD = "confirmPasskeyOff"

/** [count] users would be sent to authenticator setup by turning passkeys off; [confirming] asks the admin to say yes. */
class PasskeyOffWarning(
    val count: Int,
    val confirming: Boolean,
)

internal fun passkeyOffText(count: Int): String =
    if (count == 1) {
        EnglishStrings.SIGN_IN_METHODS_PASSKEY_OFF_ONE
    } else {
        EnglishStrings.SIGN_IN_METHODS_PASSKEY_OFF_MANY.replace("{count}", "$count")
    }

object AuthMethodsGridView {
    /**
     * [values] carries the email link expiry and the email code lockout, set under their method
     * rows. [providersOn] is how many identity providers are enabled: with every switch off and none
     * on, nobody could sign in, and sign-in-methods.js holds Save.
     */
    fun DIV.render(
        rows: List<AuthMethodRow>,
        tenantSlug: String,
        values: WorkspaceSettingsUpdate,
        providersOn: Int,
        passkeyOff: PasskeyOffWarning? = null,
    ) {
        val methods = GRID_METHODS.mapNotNull { key -> rows.firstOrNull { it.key == key } }
        div("ov-card") {
            attributes["data-method-guard"] = ""
            attributes["data-providers-on"] = providersOn.toString()
            attributes["data-message"] = EnglishStrings.SIGN_IN_METHODS_NONE_ON
            attributes["data-method-total"] = methods.size.toString()
            attributes["data-count-template"] = EnglishStrings.SIGN_IN_METHODS_COUNT
            div("ov-card__section-label") {
                h2("ov-card__title") { +EnglishStrings.SIGN_IN_METHODS_SECTION }
                span("ov-card__count") {
                    attributes["data-method-count"] = ""
                    +countText(methods.count { it.enabled }, methods.size)
                }
            }
            p("ov-card__intro") { +EnglishStrings.SIGN_IN_METHODS_HINT }
            methods.forEach { row ->
                div("method-item") {
                    attributes["data-method-key"] = row.key.name
                    renderRow(row, tenantSlug)
                    methodSetting(row.key, values)
                    if (row.key == MethodKey.PASSKEY && passkeyOff != null && passkeyOff.count > 0) {
                        passkeyOffNote(passkeyOff)
                    }
                }
            }
            val passwordRow = rows.firstOrNull { it.key == MethodKey.PASSWORD }
            if (passwordRow != null && !passwordRow.enabled) {
                notice(modifier = "notice--warn") {
                    span("notice__title") { +EnglishStrings.AUTH_METHODS_PASSWORD_OFF_WARNING }
                }
            }
        }
    }

    /** A note under the Passkey row; once the admin has tried to turn it off, the form's own confirm button. */
    private fun DIV.passkeyOffNote(warning: PasskeyOffWarning) {
        if (!warning.confirming) {
            p("edit-row__hint") { +passkeyOffText(warning.count) }
            return
        }
        notice(modifier = "notice--warn") {
            attributes["role"] = "alert"
            span("notice__title") { +passkeyOffText(warning.count) }
            // Submits the whole form with what was typed, so nothing the admin entered is lost.
            button(type = ButtonType.submit, name = PASSKEY_OFF_CONFIRM_FIELD, classes = "btn btn--danger btn--sm") {
                value = "true"
                +EnglishStrings.SIGN_IN_METHODS_PASSKEY_OFF_CONFIRM
            }
        }
    }

    private fun countText(
        on: Int,
        total: Int,
    ) = EnglishStrings.SIGN_IN_METHODS_COUNT.replace("{count}", on.toString()).replace("{total}", total.toString())

    /** The one number an email method has, in a row of its own under the method it tunes. */
    private fun DIV.methodSetting(
        key: MethodKey,
        values: WorkspaceSettingsUpdate,
    ) {
        when (key) {
            MethodKey.MAGIC_LINK ->
                div("method-item__setting") {
                    numberRow(
                        name = "magicLinkTokenTtlMinutes",
                        label = EnglishStrings.SIGN_IN_METHODS_LINK_TTL_LABEL,
                        value = values.magicLinkTokenTtlMinutes,
                        min = MAGIC_LINK_TTL_MINUTES.first,
                        max = MAGIC_LINK_TTL_MINUTES.last,
                        hint = EnglishStrings.SIGN_IN_METHODS_LINK_TTL_HINT.withRange(MAGIC_LINK_TTL_MINUTES),
                    )
                }
            MethodKey.EMAIL_OTP ->
                div("method-item__setting") {
                    numberRow(
                        name = "emailOtpLockoutThreshold",
                        label = EnglishStrings.SIGN_IN_METHODS_CODE_LOCKOUT_LABEL,
                        value = values.emailOtpLockoutThreshold,
                        min = EMAIL_OTP_LOCKOUT_THRESHOLD.first,
                        max = EMAIL_OTP_LOCKOUT_THRESHOLD.last,
                        hint = EnglishStrings.SIGN_IN_METHODS_CODE_LOCKOUT_HINT.withRange(EMAIL_OTP_LOCKOUT_THRESHOLD),
                    )
                }
            else -> {}
        }
    }

    private fun DIV.renderRow(
        row: AuthMethodRow,
        tenantSlug: String,
    ) {
        val label = EnglishStrings.byKey[row.labelKey] ?: row.labelKey
        val description = methodDescription(row)
        if (row.toggleable) {
            switchRow(
                name = "enabled_${row.key.name.lowercase()}",
                checked = row.enabled,
                label = label,
                description = description,
                inputAttrs = mapOf("data-method-switch" to ""),
            )
        } else {
            // One requirement, stated once, where the switch would be.
            div("toggle-row") {
                if (row.enabled) attributes["data-method-fixed-on"] = ""
                div("toggle-row__body") {
                    span("toggle-row__title") { +label }
                    description?.let { div("toggle-row__desc") { +it } }
                }
                row.requirements.firstOrNull()?.let { requirementNote(it, tenantSlug) }
            }
        }
    }

    private fun methodDescription(row: AuthMethodRow): String? =
        row.descriptionKey?.let { EnglishStrings.byKey[it] ?: it }
            ?: when (row.key) {
                MethodKey.PASSWORD -> EnglishStrings.AUTH_METHOD_PASSWORD_DESC
                MethodKey.PASSKEY -> EnglishStrings.AUTH_METHOD_PASSKEY_DESC
                else -> null
            }

    private fun FlowContent.requirementNote(requirement: Requirement, tenantSlug: String) {
        span("row-locked") {
            when (requirement) {
                is Requirement.SmtpRequired -> {
                    +EnglishStrings.REQUIREMENT_SMTP_REQUIRED
                    +". "
                    a(href = "/admin/workspaces/$tenantSlug/settings/email") { +EnglishStrings.REQUIREMENT_SMTP_LINK }
                }
                is Requirement.OAuthCredentialsRequired -> {
                    +EnglishStrings.REQUIREMENT_OAUTH_CREDENTIALS_REQUIRED
                    +". "
                    a(href = "#providers") { +EnglishStrings.REQUIREMENT_OAUTH_LINK }
                }
            }
        }
    }

    private fun String.withRange(range: IntRange) =
        replace("{min}", range.first.toString()).replace("{max}", range.last.toString())
}
