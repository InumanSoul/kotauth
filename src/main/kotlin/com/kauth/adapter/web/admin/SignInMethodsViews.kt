package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuthMethodRow
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.SignInFlow
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WorkspaceSettingsUpdate
import kotlinx.html.*

internal const val SIGN_IN_METHODS_FORM_ID = "sign-in-methods-form"

/**
 * Authentication → Sign-in methods: the identifier, the flow and the methods in one form, then the
 * identity providers, which each save on their own. [rows] and [values] are what the form shows:
 * the stored settings, or what was entered when a save was refused.
 */
internal fun signInMethodsPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    rows: List<AuthMethodRow>,
    providers: List<IdentityProvider>,
    failures: Map<ProviderKey, List<SignInFailureRow>>,
    values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
    error: String? = null,
    saved: Boolean = false,
    toastMessage: String? = null,
    passkeyOff: PasskeyOffWarning? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.ADMIN_NAV_SIGN_IN_METHODS} · ${workspace.displayName}",
            activeRail = Rail.AUTHENTICATION,
            activeAppSection = "sign-in-methods",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = toastMessage,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_RAIL_AUTHENTICATION to "/admin/workspaces/$slug/authentication/sign-in-methods",
                    title = EnglishStrings.ADMIN_NAV_SIGN_IN_METHODS,
                    subtitle = EnglishStrings.SIGN_IN_METHODS_PAGE_SUB,
                    sticky = true,
                    actions = { saveBarActions(SIGN_IN_METHODS_FORM_ID, saved = saved) },
                )
                if (error != null) errorNotice(error)

                form(
                    action = "/admin/workspaces/$slug/authentication/sign-in-methods",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = SIGN_IN_METHODS_FORM_ID
                    attributes["data-dirty-form"] = ""

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_SECTION }
                        p("ov-card__intro") { +EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_HINT }
                        div("radio-group") {
                            identifierRow(values, LoginIdentifierMode.USERNAME, EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_USERNAME_LABEL, EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_USERNAME_DESC)
                            identifierRow(values, LoginIdentifierMode.EMAIL, EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_EMAIL_LABEL, EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_EMAIL_DESC)
                            identifierRow(values, LoginIdentifierMode.EITHER, EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_EITHER_LABEL, EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_EITHER_DESC)
                        }
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.ADMIN_SIGN_IN_FLOW_SECTION }
                        p("ov-card__intro") { +EnglishStrings.SIGN_IN_FLOW_HINT }
                        div("radio-group") {
                            flowRow(values, SignInFlow.SINGLE_PAGE, EnglishStrings.ADMIN_SIGN_IN_FLOW_SINGLE_PAGE_LABEL, EnglishStrings.ADMIN_SIGN_IN_FLOW_SINGLE_PAGE_DESC)
                            flowRow(values, SignInFlow.IDENTIFIER_FIRST, EnglishStrings.ADMIN_IDENTIFIER_FIRST_LABEL, EnglishStrings.ADMIN_IDENTIFIER_FIRST_DESC)
                        }
                    }

                    div {
                        with(AuthMethodsGridView) { render(rows, slug, values, providers.count { it.enabled }, passkeyOff) }
                    }
                }

                // Outside the form: each provider is switched on and off by its own small form.
                identityProvidersSection(slug, providers, failures)
            }
        }
    }

private fun FlowContent.identifierRow(
    values: WorkspaceSettingsUpdate,
    mode: LoginIdentifierMode,
    label: String,
    description: String,
) = radioRow("loginIdentifierMode", mode.name, values.loginIdentifierMode == mode, label, description)

private fun FlowContent.flowRow(
    values: WorkspaceSettingsUpdate,
    flow: SignInFlow,
    label: String,
    description: String,
) = radioRow("signInFlow", flow.name, values.signInFlow == flow, label, description)
