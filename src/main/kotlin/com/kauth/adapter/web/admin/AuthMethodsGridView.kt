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

object AuthMethodsGridView {
    /** [values] carries the email link expiry and the email code lockout, set under their method rows. */
    fun DIV.render(
        rows: List<AuthMethodRow>,
        tenantSlug: String,
        values: WorkspaceSettingsUpdate,
    ) {
        val methods = GRID_METHODS.mapNotNull { key -> rows.firstOrNull { it.key == key } }
        div("ov-card") {
            h2("ov-card__section-label") { +EnglishStrings.SIGN_IN_METHODS_SECTION }
            p("ov-card__intro") { +EnglishStrings.SIGN_IN_METHODS_HINT }
            table("data-table method-table") {
                thead {
                    tr {
                        th { +EnglishStrings.AUTH_METHODS_TABLE_COL_METHOD }
                        th { +EnglishStrings.AUTH_METHODS_TABLE_COL_ENABLED }
                    }
                }
                tbody {
                    methods.forEach { row ->
                        renderRow(row, tenantSlug)
                        methodSetting(row.key, values)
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

    /** The one number an email method has, in a row of its own under the method it tunes. */
    private fun TBODY.methodSetting(key: MethodKey, values: WorkspaceSettingsUpdate) {
        when (key) {
            MethodKey.MAGIC_LINK -> settingRow {
                numberRow(
                    name = "magicLinkTokenTtlMinutes",
                    label = EnglishStrings.SIGN_IN_METHODS_LINK_TTL_LABEL,
                    value = values.magicLinkTokenTtlMinutes,
                    min = MAGIC_LINK_TTL_MINUTES.first,
                    max = MAGIC_LINK_TTL_MINUTES.last,
                    hint = EnglishStrings.SIGN_IN_METHODS_LINK_TTL_HINT.withRange(MAGIC_LINK_TTL_MINUTES),
                )
            }
            MethodKey.EMAIL_OTP -> settingRow {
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

    private fun TBODY.settingRow(content: TD.() -> Unit) {
        tr("method-table__setting") {
            td {
                colSpan = "2"
                content()
            }
        }
    }

    private fun TBODY.renderRow(row: AuthMethodRow, tenantSlug: String) {
        val label = EnglishStrings.byKey[row.labelKey] ?: row.labelKey
        tr {
            attributes["data-method-key"] = row.key.name
            td("method-table__method") {
                div("method-table__label") { +label }
                methodDescription(row)?.let { div("method-table__desc") { +it } }
            }
            td("method-table__enabled") {
                if (row.toggleable) {
                    // No value attribute: the route reads the browser default "on".
                    switchControl(
                        name = "enabled_${row.key.name.lowercase()}",
                        checked = row.enabled,
                        value = null,
                        ariaLabel = label,
                    )
                } else {
                    // One requirement, stated once, in the cell where the control would be.
                    row.requirements.firstOrNull()?.let { requirementNote(it, tenantSlug) }
                }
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
