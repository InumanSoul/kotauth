package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuthMethodRow
import com.kauth.domain.model.Tenant
import kotlinx.html.*

internal fun HTML.signInMethodsAdminPage(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    rows: List<AuthMethodRow>,
    toastMessage: String? = null,
    error: String? = null,
) {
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
                actions = {
                    // The only toast this page shows is the one for a save.
                    saveBarActions("sign-in-methods-form", saved = toastMessage != null)
                },
            )

            if (error != null) {
                errorNotice(error)
            }

            form(
                action = "/admin/workspaces/$slug/settings/sign-in-methods",
                encType = FormEncType.applicationXWwwFormUrlEncoded,
                method = FormMethod.post,
            ) {
                id = "sign-in-methods-form"
                attributes["data-dirty-form"] = ""
                div {
                    with(AuthMethodsGridView) { render(rows, workspace) }
                }
            }
        }
    }
}
