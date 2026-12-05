package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WorkspaceSettingsUpdate
import kotlinx.html.*

internal const val SIGN_UP_FORM_ID = "sign-up-form"

/**
 * Authentication → Sign-up. [values] and [botCheck] are what the form shows: the stored settings, or
 * what was entered when a save was refused. Sections that depend on the open switch carry
 * `data-show-when` and are hidden with the attribute, never disabled, so a save posts them as shown.
 */
internal fun signUpPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
    error: String? = null,
    saved: Boolean = false,
    botCheck: BotCheckFormValues = BotCheckFormValues.from(workspace.botCheck),
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        val open = values.registrationEnabled
        adminShell(
            pageTitle = "${EnglishStrings.SIGN_UP_TITLE} · ${workspace.displayName}",
            activeRail = Rail.AUTHENTICATION,
            activeAppSection = "sign-up",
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
                    title = EnglishStrings.SIGN_UP_TITLE,
                    subtitle = EnglishStrings.SIGN_UP_SUBTITLE,
                    sticky = true,
                    actions = { saveBarActions(SIGN_UP_FORM_ID, saved = saved) },
                )
                if (error != null) errorNotice(error)

                form(
                    action = "/admin/workspaces/$slug/authentication/sign-up",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = SIGN_UP_FORM_ID
                    attributes["data-dirty-form"] = ""

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.SIGN_UP_REGISTRATION_SECTION }
                        switchRow(
                            name = "registrationEnabled",
                            checked = open,
                            label = EnglishStrings.SIGN_UP_OPEN_LABEL,
                            description =
                                if (open) EnglishStrings.SIGN_UP_OPEN_DESC_ON else EnglishStrings.SIGN_UP_OPEN_DESC_OFF,
                            descAttrs =
                                mapOf(
                                    "data-hint-for" to "registrationEnabled",
                                    "data-hint-on" to EnglishStrings.SIGN_UP_OPEN_DESC_ON,
                                    "data-hint-off" to EnglishStrings.SIGN_UP_OPEN_DESC_OFF,
                                ),
                        )
                        dependsOnOpen(open) {
                            switchRow(
                                name = "emailOtpSignupEnabled",
                                checked = values.emailOtpSignupEnabled,
                                label = EnglishStrings.SIGN_UP_EMAIL_OTP_LABEL,
                                description = EnglishStrings.ADMIN_SECURITY_EMAIL_OTP_SIGNUP_DESC,
                            )
                        }
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.ADMIN_NAME_FORMAT_SECTION }
                        p("ov-card__intro") { +EnglishStrings.SIGN_UP_NAME_FIELDS_INTRO }
                        div("radio-group") {
                            radioRow(
                                "nameFormat",
                                NameFormat.FULL_NAME.name,
                                values.nameFormat == NameFormat.FULL_NAME,
                                EnglishStrings.ADMIN_NAME_FORMAT_FULL_LABEL,
                                EnglishStrings.ADMIN_NAME_FORMAT_FULL_DESC,
                            )
                            radioRow(
                                "nameFormat",
                                NameFormat.GIVEN_FAMILY.name,
                                values.nameFormat == NameFormat.GIVEN_FAMILY,
                                EnglishStrings.ADMIN_NAME_FORMAT_GIVEN_FAMILY_LABEL,
                                EnglishStrings.ADMIN_NAME_FORMAT_GIVEN_FAMILY_DESC,
                            )
                        }
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.SIGN_UP_CHECKS_SECTION }
                        switchRow(
                            name = "emailVerificationRequired",
                            checked = values.emailVerificationRequired,
                            label = EnglishStrings.SIGN_UP_VERIFY_EMAIL_LABEL,
                            description = EnglishStrings.SIGN_UP_VERIFY_EMAIL_DESC,
                        )
                        dependsOnOpen(open) {
                            botCheckFields(botCheck, secretStored = workspace.botCheck.secretKey != null)
                        }
                    }

                    dependsOnOpen(open, "ov-card") { formFieldsCard(workspace, values.nameFormat) }
                }
            }
        }
    }

/** Visible while the open switch is on; rendered hidden (not removed or disabled) while it is off. */
private fun FlowContent.dependsOnOpen(
    open: Boolean,
    classes: String? = null,
    block: DIV.() -> Unit,
) {
    div(classes) {
        attributes["data-show-when"] = "registrationEnabled"
        if (!open) attributes["hidden"] = ""
        block()
    }
}

/** The register page's fields in order: the name fields as chosen, then Username (unless sign-in is by email). */
private fun DIV.formFieldsCard(
    workspace: Tenant,
    nameFormat: NameFormat,
) {
    val slug = workspace.slug
    val byEmail = workspace.securityConfig.loginIdentifierMode == LoginIdentifierMode.EMAIL
    h2("ov-card__section-label") { +EnglishStrings.SIGN_UP_FORM_SECTION }
    ul("form-fields") {
        fun field(
            text: String,
            showWhen: String? = null,
            visible: Boolean = true,
        ) = li {
            if (showWhen != null) attributes["data-show-when"] = showWhen
            if (!visible) attributes["hidden"] = ""
            +text
        }
        val full = nameFormat == NameFormat.FULL_NAME
        field(EnglishStrings.SIGN_UP_FIELD_FULL_NAME, "nameFormat=${NameFormat.FULL_NAME.name}", full)
        field(EnglishStrings.SIGN_UP_FIELD_FIRST_NAME, "nameFormat=${NameFormat.GIVEN_FAMILY.name}", !full)
        field(EnglishStrings.SIGN_UP_FIELD_LAST_NAME, "nameFormat=${NameFormat.GIVEN_FAMILY.name}", !full)
        if (!byEmail) field(EnglishStrings.SIGN_UP_FIELD_USERNAME)
        field(EnglishStrings.SIGN_UP_FIELD_EMAIL)
        field(EnglishStrings.SIGN_UP_FIELD_PASSWORD)
    }
    p("ov-card__footer") {
        if (byEmail) {
            +"${EnglishStrings.SIGN_UP_USERNAME_NOTE} "
        }
        +EnglishStrings.SIGN_UP_FORM_FOLLOWS
        a(href = "/admin/workspaces/$slug/authentication/sign-in-methods") { +EnglishStrings.ADMIN_NAV_SIGN_IN_METHODS }
        +"."
    }
}
