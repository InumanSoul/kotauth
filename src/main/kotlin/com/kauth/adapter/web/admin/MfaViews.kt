package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import kotlinx.html.*

internal const val MFA_POLICY_FORM_ID = "mfa-policy-form"

/** Which of a workspace's users have an authenticator app and which have a passkey. */
internal class SecondFactors(
    val users: List<User>,
    private val authenticator: Set<UserId>,
    private val passkey: Set<UserId>,
) {
    fun hasAuthenticator(user: User) = user.id in authenticator

    fun hasPasskey(user: User) = user.id in passkey

    val authenticatorCount get() = users.count(::hasAuthenticator)
    val passkeyCount get() = users.count(::hasPasskey)
    val withoutCount get() = users.count { !hasAuthenticator(it) && !hasPasskey(it) }
}

/**
 * Authentication → MFA and passkeys: who needs a second factor (its own form), and who has one.
 * [policy] is what the form shows: the stored policy, or what was entered when a save was refused.
 */
internal fun mfaPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    factors: SecondFactors,
    baseUrl: String,
    policy: String = workspace.mfaPolicy,
    error: String? = null,
    saved: Boolean = false,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.ADMIN_NAV_MFA} · ${workspace.displayName}",
            activeRail = Rail.AUTHENTICATION,
            activeAppSection = "mfa",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = if (saved) EnglishStrings.TOAST_SETTINGS_SAVED else null,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_RAIL_AUTHENTICATION to "/admin/workspaces/$slug/authentication/sign-in-methods",
                    title = EnglishStrings.ADMIN_NAV_MFA,
                    subtitle = EnglishStrings.MFA_PAGE_SUBTITLE,
                    sticky = true,
                    actions = { saveBarActions(MFA_POLICY_FORM_ID, saved = saved) },
                )
                if (error != null) errorNotice(error)
                mfaNotices(workspace, factors)

                div("card-pair") {
                    policyCard(slug, policy)
                    enrollmentCard(slug, factors, baseUrl.trimEnd('/'), workspace.passkeysEnabled)
                }
                usersCard(slug, factors)
            }
        }
    }

private fun FlowContent.mfaNotices(workspace: Tenant, factors: SecondFactors) {
    if (workspace.mfaPolicy != "optional" && factors.authenticatorCount == 0 && factors.users.isNotEmpty()) {
        notice(
            title = EnglishStrings.MFA_NOBODY_ENROLLED_TITLE,
            description = EnglishStrings.MFA_NOBODY_ENROLLED_DESC,
        )
    }
    if (!workspace.passkeysEnabled) {
        notice(
            title = EnglishStrings.MFA_PASSKEYS_OFF_TITLE,
            description = EnglishStrings.MFA_PASSKEYS_OFF_DESC,
            modifier = "notice--info",
            iconName = "info",
            linkHref = "/admin/workspaces/${workspace.slug}/authentication/sign-in-methods",
            linkText = EnglishStrings.MFA_PASSKEYS_OFF_LINK,
        )
    }
}

private fun DIV.policyCard(slug: String, policy: String) {
    form(
        action = "/admin/workspaces/$slug/authentication/mfa",
        encType = FormEncType.applicationXWwwFormUrlEncoded,
        method = FormMethod.post,
        classes = "ov-card",
    ) {
        id = MFA_POLICY_FORM_ID
        attributes["data-dirty-form"] = ""
        h2("ov-card__section-label") { +EnglishStrings.MFA_POLICY_SECTION }
        div("radio-group") {
            radioRow(
                "mfaPolicy",
                "optional",
                policy == "optional",
                EnglishStrings.MFA_POLICY_OPTIONAL_LABEL,
                EnglishStrings.MFA_POLICY_OPTIONAL_DESC,
            )
            radioRow(
                "mfaPolicy",
                "required_admins",
                policy == "required_admins",
                EnglishStrings.MFA_POLICY_ADMINS_LABEL,
                EnglishStrings.MFA_POLICY_ADMINS_DESC,
            )
            radioRow(
                "mfaPolicy",
                "required",
                policy == "required",
                EnglishStrings.MFA_POLICY_EVERYONE_LABEL,
                EnglishStrings.MFA_POLICY_EVERYONE_DESC,
            )
        }
    }
}

private fun DIV.enrollmentCard(slug: String, factors: SecondFactors, origin: String, passkeysEnabled: Boolean) {
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.MFA_ENROLLMENT_SECTION }
        val total = EnglishStrings.MFA_STAT_OF_TOTAL.replace("{total}", factors.users.size.toString())
        div("insight-bar insight-bar--cols-3 insight-bar--flush") {
            enrollmentStat(EnglishStrings.MFA_STAT_AUTHENTICATOR, factors.authenticatorCount, total)
            enrollmentStat(EnglishStrings.MFA_STAT_PASSKEY, factors.passkeyCount, total)
            enrollmentStat(EnglishStrings.MFA_STAT_NONE, factors.withoutCount, total, warn = factors.withoutCount > 0)
        }
        div("info-card-body") {
            p("info-card-body__desc") { +EnglishStrings.MFA_ENROLL_LINKS_HINT }
            enrollLink(EnglishStrings.MFA_ENROLL_LINK_AUTHENTICATOR, "$origin/t/$slug/account/mfa/enroll")
            // A passkey link leads nowhere while passkey sign-in is off.
            if (passkeysEnabled) enrollLink(EnglishStrings.MFA_ENROLL_LINK_PASSKEY, "$origin/t/$slug/account/passkeys")
        }
    }
}

private fun DIV.enrollmentStat(label: String, value: Int, total: String, warn: Boolean = false) {
    div("insight-item insight-item--static") {
        span("insight-item__label") { +label }
        span(if (warn) "insight-item__value insight-item__value--warn" else "insight-item__value") {
            +"$value"
            span("insight-item__denominator") { +" $total" }
        }
    }
}

private fun DIV.enrollLink(label: String, url: String) {
    div("enroll-link") {
        span("enroll-link__label") { +label }
        div("copy-field") {
            span("copy-field__value") { +url }
            button(classes = "copy-field__btn") {
                type = ButtonType.button
                attributes["data-copy"] = url
                attributes["title"] = "Copy"
                inlineSvgIcon("copy", "Copy")
            }
        }
    }
}

private fun DIV.usersCard(slug: String, factors: SecondFactors) {
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.MFA_USERS_SECTION }
        if (factors.users.isEmpty()) {
            emptyLine(EnglishStrings.MFA_EMPTY_USERS_LINE)
            return@div
        }
        // Those without a second factor first: they are who the page is for.
        val sorted =
            factors.users.sortedWith(
                compareBy({ factors.hasAuthenticator(it) || factors.hasPasskey(it) }, { it.username }),
            )
        table("data-table") {
            thead {
                tr {
                    th { +EnglishStrings.MFA_COL_USER }
                    th { +EnglishStrings.MFA_COL_EMAIL }
                    th { +EnglishStrings.MFA_COL_AUTHENTICATOR }
                    th { +EnglishStrings.MFA_COL_PASSKEY }
                    th { +"" }
                }
            }
            tbody {
                sorted.forEach { u ->
                    tr {
                        td {
                            a("/admin/workspaces/$slug/users/${u.id?.value}", classes = "data-table__name") {
                                +u.fullName.ifBlank { u.username }
                            }
                            div("data-table__meta") { +u.username }
                        }
                        td { span("data-table__email") { +u.email } }
                        td { factorCell(factors.hasAuthenticator(u)) }
                        td { factorCell(factors.hasPasskey(u)) }
                        rowChevronCell()
                    }
                }
            }
        }
    }
}

private fun FlowContent.factorCell(enrolled: Boolean) {
    if (enrolled) {
        span("badge badge--active") { +EnglishStrings.MFA_ENROLLED }
    } else {
        span("badge badge--inactive") { +EnglishStrings.MFA_NOT_ENROLLED }
    }
}
