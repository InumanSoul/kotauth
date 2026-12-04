package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.auth.passwordHintText
import com.kauth.domain.model.PASSWORD_MIN_LENGTH_RANGE
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WorkspaceSettingsUpdate
import com.kauth.infrastructure.EnglishOnlyTranslation
import kotlinx.html.*

internal const val PASSWORDS_FORM_ID = "passwords-form"

/**
 * Authentication → Passwords. [values] are what the form shows: the stored settings, or what was
 * entered when a save was refused. The summary always describes the stored policy.
 */
internal fun passwordsPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
    error: String? = null,
    saved: Boolean = false,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.PASSWORDS_TITLE} · ${workspace.displayName}",
            activeRail = Rail.AUTHENTICATION,
            activeAppSection = "passwords",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = if (saved) EnglishStrings.TOAST_SETTINGS_SAVED else null,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_RAIL_AUTHENTICATION to "/admin/workspaces/$slug/authentication/sign-in-methods",
                    title = EnglishStrings.PASSWORDS_TITLE,
                    subtitle = EnglishStrings.PASSWORDS_SUBTITLE,
                    sticky = true,
                    actions = { saveBarActions(PASSWORDS_FORM_ID, saved = saved) },
                )
                if (error != null) errorNotice(error)

                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.PASSWORDS_SUMMARY_SECTION }
                    p("edit-row__hint") { +EnglishStrings.PASSWORDS_SUMMARY_DESC }
                    div("ov-card__row") {
                        span("ov-card__value") { +storedPolicySummary(workspace) }
                    }
                }

                form(
                    action = "/admin/workspaces/$slug/authentication/passwords",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = PASSWORDS_FORM_ID
                    attributes["data-dirty-form"] = ""

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.PASSWORDS_LENGTH_SECTION }
                        numberRow(
                            name = "passwordPolicyMinLength",
                            label = EnglishStrings.PASSWORDS_MIN_LENGTH_LABEL,
                            value = values.passwordPolicyMinLength,
                            // A minimum stored below the floor before it existed still submits unchanged.
                            min = minOf(PASSWORD_MIN_LENGTH_RANGE.first, workspace.securityConfig.passwordMinLength),
                            max = PASSWORD_MIN_LENGTH_RANGE.last,
                            hint =
                                EnglishStrings.PASSWORDS_MIN_LENGTH_HINT
                                    .replace("{min}", PASSWORD_MIN_LENGTH_RANGE.first.toString())
                                    .replace("{max}", PASSWORD_MIN_LENGTH_RANGE.last.toString()),
                            required = true,
                        )
                        numberRow(
                            name = "passwordPolicyHistoryCount",
                            label = EnglishStrings.PASSWORDS_HISTORY_LABEL,
                            value = values.passwordPolicyHistoryCount,
                            min = 0,
                            max = 24,
                            hint = EnglishStrings.PASSWORDS_HISTORY_HINT,
                        )
                        numberRow(
                            name = "passwordPolicyMaxAgeDays",
                            label = EnglishStrings.PASSWORDS_EXPIRY_LABEL,
                            value = values.passwordPolicyMaxAgeDays,
                            min = 0,
                            max = 365,
                            hint = EnglishStrings.PASSWORDS_EXPIRY_HINT,
                        )
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.PASSWORDS_RULES_SECTION }
                        requirementRow(
                            "passwordPolicyRequireUppercase",
                            values.passwordPolicyRequireUppercase,
                            EnglishStrings.PASSWORDS_RULE_UPPERCASE,
                        )
                        requirementRow(
                            "passwordPolicyRequireNumber",
                            values.passwordPolicyRequireNumber,
                            EnglishStrings.PASSWORDS_RULE_NUMBER,
                        )
                        requirementRow(
                            "passwordPolicyRequireSpecial",
                            values.passwordPolicyRequireSpecial,
                            EnglishStrings.PASSWORDS_RULE_SPECIAL,
                            EnglishStrings.PASSWORDS_RULE_SPECIAL_HINT,
                        )
                        requirementRow(
                            "passwordPolicyBlacklistEnabled",
                            values.passwordPolicyBlacklistEnabled,
                            EnglishStrings.PASSWORDS_RULE_COMMON,
                            EnglishStrings.PASSWORDS_RULE_COMMON_HINT,
                        )
                        switchRow(
                            name = "hibpCheckEnabled",
                            checked = values.hibpCheckEnabled,
                            label = EnglishStrings.PASSWORDS_HIBP_LABEL,
                            description = EnglishStrings.PASSWORDS_HIBP_DESC,
                        )
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.PASSWORDS_LOCKOUT_SECTION }
                        numberRow(
                            name = "lockoutMaxAttempts",
                            label = EnglishStrings.PASSWORDS_LOCKOUT_ATTEMPTS_LABEL,
                            value = values.lockoutMaxAttempts,
                            min = 0,
                            max = 100,
                            hint = EnglishStrings.PASSWORDS_LOCKOUT_ATTEMPTS_HINT,
                        )
                        numberRow(
                            name = "lockoutDurationMinutes",
                            label = EnglishStrings.PASSWORDS_LOCKOUT_DURATION_LABEL,
                            value = values.lockoutDurationMinutes,
                            min = 1,
                            max = 1440,
                            hint = EnglishStrings.PASSWORDS_LOCKOUT_DURATION_HINT,
                        )
                    }
                }
            }
        }
    }

/** The sentence the hosted pages show under a new-password field, plus the common-password rule. */
private fun storedPolicySummary(workspace: Tenant): String {
    val ctx = ViewContext.englishOnly(workspace.theme, workspace.displayName, EnglishOnlyTranslation())
    val policy = workspace.securityConfig
    val base = passwordHintText(ctx, policy)
    return if (policy.passwordBlacklistEnabled) "$base ${EnglishStrings.PASSWORDS_SUMMARY_COMMON}" else base
}

/** A labelled number field with its hint, laid out as an edit row. */
internal fun FlowContent.numberRow(
    name: String,
    label: String,
    value: Int?,
    min: Int,
    max: Int,
    hint: String,
    required: Boolean = false,
    placeholder: String? = null,
) {
    val fieldId = "field-$name"
    div("edit-row") {
        label("edit-row__label") {
            htmlFor = fieldId
            +label
        }
        div {
            input(type = InputType.number, name = name) {
                id = fieldId
                classes = setOf("edit-row__field", "edit-row__field--mono")
                attributes["min"] = min.toString()
                attributes["max"] = max.toString()
                attributes["aria-describedby"] = "$fieldId-hint"
                if (required) this.required = true
                if (placeholder != null) this.placeholder = placeholder
                this.value = value?.toString().orEmpty()
            }
            div("edit-row__hint") {
                id = "$fieldId-hint"
                +hint
            }
        }
    }
}

/** One password requirement: a plain checkbox, since it is a rule in a list rather than a feature. */
private fun FlowContent.requirementRow(
    name: String,
    checked: Boolean,
    label: String,
    hint: String? = null,
) {
    label("check-row") {
        input(type = InputType.checkBox, name = name) {
            attributes["value"] = "true"
            if (checked) this.checked = true
        }
        span("check-row__label") { +label }
        if (hint != null) span("check-row__hint") { +hint }
    }
}
