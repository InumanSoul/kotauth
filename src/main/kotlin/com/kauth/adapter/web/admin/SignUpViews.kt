package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WorkspaceSettingsUpdate
import kotlinx.html.*

internal const val SIGN_UP_FORM_ID = "sign-up-form"

/**
 * Authentication → Sign-up. [values] are what the form shows: the stored settings, or what was
 * entered when a save was refused. The bot check is its own form below the main one.
 */
internal fun signUpPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
    error: String? = null,
    saved: Boolean = false,
    botCheckSaved: Boolean = false,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.SIGN_UP_TITLE} · ${workspace.displayName}",
            activeRail = Rail.AUTHENTICATION,
            activeAppSection = "sign-up",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = if (saved || botCheckSaved) EnglishStrings.TOAST_SETTINGS_SAVED else null,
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
                            checked = values.registrationEnabled,
                            label = EnglishStrings.SIGN_UP_OPEN_LABEL,
                            description = EnglishStrings.SIGN_UP_OPEN_DESC,
                        )
                        switchRow(
                            name = "emailOtpSignupEnabled",
                            checked = values.emailOtpSignupEnabled,
                            label = EnglishStrings.SIGN_UP_EMAIL_OTP_LABEL,
                            description = EnglishStrings.ADMIN_SECURITY_EMAIL_OTP_SIGNUP_DESC,
                        )
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.ADMIN_NAME_FORMAT_SECTION }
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
                    }
                }

                // Its own form, so a blank secret field means "keep", not "clear".
                botCheckCard(workspace, saved = botCheckSaved)
            }
        }
    }
