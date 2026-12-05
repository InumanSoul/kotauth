package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Tenant
import com.kauth.domain.port.MfaCounts
import com.kauth.domain.port.MfaUserFilter
import com.kauth.domain.port.MfaUserRow
import com.kauth.domain.service.MFA_POLICIES
import kotlinx.html.*

internal const val MFA_POLICY_FORM_ID = "mfa-policy-form"

internal const val MFA_PAGE_SIZE = 50

/** The users table's `?f=` filter. */
internal enum class MfaFilterTab(
    val filter: MfaUserFilter,
    val param: String,
    val label: String,
) {
    ALL(MfaUserFilter.ALL, "all", EnglishStrings.MFA_FILTER_ALL),
    NONE(MfaUserFilter.NONE, "none", EnglishStrings.MFA_FILTER_NONE),
    PROTECTED(MfaUserFilter.PROTECTED, "protected", EnglishStrings.MFA_FILTER_PROTECTED),
    ;

    /** The page's address with this filter, ready for `page=N` or nothing more. */
    fun href(slug: String): String {
        val base = "/admin/workspaces/$slug/authentication/mfa"
        return if (this == ALL) base else "$base?f=$param"
    }

    companion object {
        fun of(param: String?): MfaFilterTab = entries.firstOrNull { it.param == param } ?: ALL
    }
}

/**
 * What the page shows: the workspace's [counts], one page of [rows] kept by [filter], and with
 * passkeys off, how many enabled users have only a passkey ([passkeyOnly]).
 */
internal data class MfaPageData(
    val counts: MfaCounts,
    val rows: List<MfaUserRow>,
    val passkeyOnly: Int,
    val filter: MfaFilterTab,
    val page: Int,
    val totalPages: Int,
)

/** "{count} users will be asked…", the line under the policy radio. Mirrored by mfa-impact.js. */
internal fun mfaImpactText(count: Int): String =
    if (count == 1) EnglishStrings.MFA_IMPACT_ONE else EnglishStrings.MFA_IMPACT_MANY.replace("{count}", "$count")

/**
 * Authentication → MFA and passkeys: who needs a second factor (its own form), and who has one.
 * [policy] is what the form shows: the stored policy, or what was entered when a save was refused.
 */
internal fun mfaPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    data: MfaPageData,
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
                mfaNotices(workspace, data)

                div("card-pair") {
                    policyCard(slug, policy, workspace.mfaPolicy, data.counts)
                    enrollmentCard(slug, data.counts, baseUrl.trimEnd('/'), workspace.passkeysEnabled)
                }
                usersCard(slug, data)
            }
        }
    }

/** The passkeys-off notice's description, leading with how many users it leaves without a second factor. */
private fun passkeysOffText(passkeyOnly: Int): String {
    val count =
        when (passkeyOnly) {
            0 -> return EnglishStrings.MFA_PASSKEYS_OFF_DESC
            1 -> EnglishStrings.MFA_PASSKEYS_ONLY_ONE
            else -> EnglishStrings.MFA_PASSKEYS_ONLY_MANY.replace("{count}", "$passkeyOnly")
        }
    return "$count ${EnglishStrings.MFA_PASSKEYS_OFF_DESC}"
}

private fun FlowContent.mfaNotices(
    workspace: Tenant,
    data: MfaPageData,
) {
    val counts = data.counts
    if (workspace.mfaPolicy != "optional" && counts.total > 0 && counts.unprotected == counts.total) {
        notice(
            title = EnglishStrings.MFA_NOBODY_ENROLLED_TITLE,
            description = EnglishStrings.MFA_NOBODY_ENROLLED_DESC,
        )
    }
    if (!workspace.passkeysEnabled) {
        notice(
            title = EnglishStrings.MFA_PASSKEYS_OFF_TITLE,
            description = passkeysOffText(data.passkeyOnly),
            modifier = "notice--info",
            iconName = "info",
            linkHref = "/admin/workspaces/${workspace.slug}/authentication/sign-in-methods",
            linkText = EnglishStrings.MFA_PASSKEYS_OFF_LINK,
        )
    }
}

private fun DIV.policyCard(
    slug: String,
    policy: String,
    stored: String,
    counts: MfaCounts,
) {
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
        impactLine(policy, stored, counts)
    }
}

/** Shown while the selected policy is stricter than the stored one and would send someone to setup. */
private fun FORM.impactLine(
    policy: String,
    stored: String,
    counts: MfaCounts,
) {
    val count = counts.affected(policy)
    val stricter = MFA_POLICIES.indexOf(policy) > MFA_POLICIES.indexOf(stored)
    p("mfa-impact") {
        attributes["data-mfa-impact"] = "mfaPolicy"
        attributes["data-stored"] = stored
        attributes["data-policies"] = MFA_POLICIES.joinToString(" ")
        attributes["data-counts"] = MFA_POLICIES.joinToString(" ") { "${counts.affected(it)}" }
        attributes["data-one"] = EnglishStrings.MFA_IMPACT_ONE
        attributes["data-many"] = EnglishStrings.MFA_IMPACT_MANY
        attributes["aria-live"] = "polite"
        hidden = !(stricter && count > 0)
        +mfaImpactText(count)
    }
}

private fun DIV.enrollmentCard(
    slug: String,
    counts: MfaCounts,
    origin: String,
    passkeysEnabled: Boolean,
) {
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.MFA_ENROLLMENT_SECTION }
        val total = EnglishStrings.MFA_STAT_OF_TOTAL.replace("{total}", counts.total.toString())
        div("insight-bar insight-bar--cols-3 insight-bar--flush") {
            enrollmentStat(EnglishStrings.MFA_STAT_AUTHENTICATOR, counts.authenticator, total)
            enrollmentStat(EnglishStrings.MFA_STAT_PASSKEY, counts.passkey, total)
            enrollmentStat(EnglishStrings.MFA_STAT_NONE, counts.unprotected, total, warn = counts.unprotected > 0)
        }
        div("info-card-body") {
            p("info-card-body__desc") { +EnglishStrings.MFA_ENROLL_LINKS_HINT }
            enrollLink(EnglishStrings.MFA_ENROLL_LINK_AUTHENTICATOR, "$origin/t/$slug/account/mfa/enroll")
            // A passkey link leads nowhere while passkey sign-in is off.
            if (passkeysEnabled) enrollLink(EnglishStrings.MFA_ENROLL_LINK_PASSKEY, "$origin/t/$slug/account/passkeys")
        }
    }
}

private fun DIV.enrollmentStat(
    label: String,
    value: Int,
    total: String,
    warn: Boolean = false,
) {
    div("insight-item insight-item--static") {
        span("insight-item__label") { +label }
        span(if (warn) "insight-item__value insight-item__value--warn" else "insight-item__value") {
            +"$value"
            span("insight-item__denominator") { +" $total" }
        }
    }
}

private fun DIV.enrollLink(
    label: String,
    url: String,
) {
    div("enroll-link") {
        span("enroll-link__label") { +label }
        div("copy-field") {
            span("copy-field__value") { +url }
            button(classes = "copy-field__btn copy-field__btn--text") {
                type = ButtonType.button
                attributes["data-copy"] = url
                attributes["data-copied-label"] = EnglishStrings.MFA_ENROLL_COPIED
                +EnglishStrings.MFA_ENROLL_LINK_COPY
            }
        }
    }
}

private fun DIV.usersCard(
    slug: String,
    data: MfaPageData,
) {
    div("ov-card") {
        div("ov-card__section-label") {
            h2("ov-card__title") { +EnglishStrings.MFA_USERS_SECTION }
            filterNav(slug, data.filter)
        }
        div {
            id = "mfa-user-list"
            when {
                data.counts.total == 0 -> emptyLine(EnglishStrings.MFA_EMPTY_USERS_LINE)
                data.rows.isEmpty() -> emptyLine(EnglishStrings.MFA_EMPTY_FILTER_LINE)
                else ->
                    table("data-table") {
                        thead {
                            tr {
                                th { +EnglishStrings.MFA_COL_USER }
                                th { +EnglishStrings.MFA_COL_EMAIL }
                                th { +EnglishStrings.MFA_COL_AUTHENTICATOR }
                                th { +EnglishStrings.MFA_COL_PASSKEYS }
                            }
                        }
                        tbody { data.rows.forEach { userRow(slug, it) } }
                    }
            }
            val href = data.filter.href(slug)
            paginationControls(
                currentPage = data.page,
                totalPages = data.totalPages,
                baseUrl = if ('?' in href) "$href&" else "$href?",
                htmxTarget = "#mfa-user-list",
            )
        }
    }
}

private fun DIV.filterNav(
    slug: String,
    current: MfaFilterTab,
) {
    nav("segmented") {
        attributes["aria-label"] = EnglishStrings.MFA_FILTER_LABEL
        MfaFilterTab.entries.forEach { filter ->
            a(filter.href(slug), classes = "segmented__item") {
                if (filter == current) attributes["aria-current"] = "true"
                +filter.label
            }
        }
    }
}

private fun TBODY.userRow(
    slug: String,
    user: MfaUserRow,
) {
    tr {
        td {
            a("/admin/workspaces/$slug/users/${user.userId.value}", classes = "data-table__name") {
                +user.fullName.ifBlank { user.username }
            }
            if (user.fullName.isNotBlank()) span("data-table__meta data-table__sub") { +user.username }
        }
        td { span("data-table__email") { +user.email } }
        td {
            val since = user.authenticatorSince
            if (since == null) {
                span("td-muted") { +EnglishStrings.MFA_NOT_ENROLLED }
            } else {
                val template = EnglishStrings.MFA_AUTHENTICATOR_ENROLLED
                +template.substringBefore("{date}")
                timestamp(since, dateOnly = true)
                +template.substringAfter("{date}")
            }
        }
        td {
            when (val count = user.passkeyCount) {
                0 -> span("td-muted") { +EnglishStrings.MFA_PASSKEYS_NONE }
                1 -> +EnglishStrings.MFA_PASSKEYS_ONE
                else -> +EnglishStrings.MFA_PASSKEYS_MANY.replace("{count}", "$count")
            }
        }
    }
}
