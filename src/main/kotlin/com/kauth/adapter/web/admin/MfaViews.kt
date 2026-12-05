package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.User
import com.kauth.domain.service.MFA_POLICIES
import com.kauth.domain.service.MfaPolicyImpact
import kotlinx.html.*

internal const val MFA_POLICY_FORM_ID = "mfa-policy-form"

/** The users table's `?f=` filter. */
internal enum class MfaUserFilter(
    val param: String,
    val label: String,
) {
    ALL("all", EnglishStrings.MFA_FILTER_ALL),
    NONE("none", EnglishStrings.MFA_FILTER_NONE),
    PROTECTED("protected", EnglishStrings.MFA_FILTER_PROTECTED),
    ;

    fun keeps(
        impact: MfaPolicyImpact,
        user: User,
    ): Boolean =
        when (this) {
            ALL -> true
            NONE -> !impact.isProtected(user)
            PROTECTED -> impact.isProtected(user)
        }

    companion object {
        fun of(param: String?): MfaUserFilter = entries.firstOrNull { it.param == param } ?: ALL
    }
}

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
    impact: MfaPolicyImpact,
    baseUrl: String,
    policy: String = workspace.mfaPolicy,
    filter: MfaUserFilter = MfaUserFilter.ALL,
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
                mfaNotices(workspace, impact)

                div("card-pair") {
                    policyCard(slug, policy, workspace.mfaPolicy, impact.counts)
                    enrollmentCard(slug, impact, baseUrl.trimEnd('/'), workspace.passkeysEnabled)
                }
                usersCard(slug, impact, filter)
            }
        }
    }

private fun uncountedPasskeysText(count: Int): String =
    if (count == 1) {
        EnglishStrings.MFA_PASSKEYS_UNCOUNTED_ONE
    } else {
        EnglishStrings.MFA_PASSKEYS_UNCOUNTED_MANY.replace("{count}", "$count")
    }

private fun FlowContent.mfaNotices(
    workspace: Tenant,
    impact: MfaPolicyImpact,
) {
    if (workspace.mfaPolicy != "optional" && impact.users.isNotEmpty() && impact.users.none(impact::isProtected)) {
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
        val uncounted = impact.users.count { impact.passkeyCount(it) > 0 }
        if (uncounted > 0) {
            notice(
                title = EnglishStrings.MFA_PASSKEYS_OFF_TITLE,
                description = uncountedPasskeysText(uncounted),
                modifier = "notice--info",
                iconName = "info",
                linkHref = "/admin/workspaces/${workspace.slug}/authentication/sign-in-methods",
                linkText = EnglishStrings.MFA_PASSKEYS_OFF_LINK,
            )
        }
    }
}

private fun DIV.policyCard(
    slug: String,
    policy: String,
    stored: String,
    counts: Map<String, Int>,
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
    counts: Map<String, Int>,
) {
    val count = counts[policy] ?: 0
    val stricter = MFA_POLICIES.indexOf(policy) > MFA_POLICIES.indexOf(stored)
    p("mfa-impact") {
        attributes["data-mfa-impact"] = "mfaPolicy"
        attributes["data-stored"] = stored
        attributes["data-policies"] = MFA_POLICIES.joinToString(" ")
        attributes["data-counts"] = MFA_POLICIES.joinToString(" ") { "${counts[it] ?: 0}" }
        attributes["data-one"] = EnglishStrings.MFA_IMPACT_ONE
        attributes["data-many"] = EnglishStrings.MFA_IMPACT_MANY
        attributes["aria-live"] = "polite"
        hidden = !(stricter && count > 0)
        +mfaImpactText(count)
    }
}

private fun DIV.enrollmentCard(
    slug: String,
    impact: MfaPolicyImpact,
    origin: String,
    passkeysEnabled: Boolean,
) {
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.MFA_ENROLLMENT_SECTION }
        val users = impact.users
        val total = EnglishStrings.MFA_STAT_OF_TOTAL.replace("{total}", users.size.toString())
        val without = users.count { !impact.isProtected(it) }
        div("insight-bar insight-bar--cols-3 insight-bar--flush") {
            enrollmentStat(
                EnglishStrings.MFA_STAT_AUTHENTICATOR,
                users.count { impact.authenticatorSince(it) != null },
                total,
            )
            enrollmentStat(EnglishStrings.MFA_STAT_PASSKEY, users.count { impact.passkeyCount(it) > 0 }, total)
            enrollmentStat(EnglishStrings.MFA_STAT_NONE, without, total, warn = without > 0)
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
    impact: MfaPolicyImpact,
    filter: MfaUserFilter,
) {
    div("ov-card") {
        div("ov-card__section-label") {
            h2("ov-card__title") { +EnglishStrings.MFA_USERS_SECTION }
            filterNav(slug, filter)
        }
        if (impact.users.isEmpty()) {
            emptyLine(EnglishStrings.MFA_EMPTY_USERS_LINE)
            return@div
        }
        // Those without a second factor first: they are who the page is for.
        val rows =
            impact.users
                .filter { filter.keeps(impact, it) }
                .sortedWith(compareBy({ impact.isProtected(it) }, { it.username }))
        if (rows.isEmpty()) {
            emptyLine(EnglishStrings.MFA_EMPTY_FILTER_LINE)
            return@div
        }
        table("data-table") {
            thead {
                tr {
                    th { +EnglishStrings.MFA_COL_USER }
                    th { +EnglishStrings.MFA_COL_EMAIL }
                    th { +EnglishStrings.MFA_COL_AUTHENTICATOR }
                    th { +EnglishStrings.MFA_COL_PASSKEYS }
                }
            }
            tbody { rows.forEach { userRow(slug, impact, it) } }
        }
    }
}

private fun DIV.filterNav(
    slug: String,
    current: MfaUserFilter,
) {
    nav("segmented") {
        attributes["aria-label"] = EnglishStrings.MFA_FILTER_LABEL
        MfaUserFilter.entries.forEach { filter ->
            val query = if (filter == MfaUserFilter.ALL) "" else "?f=${filter.param}"
            a("/admin/workspaces/$slug/authentication/mfa$query", classes = "segmented__item") {
                if (filter == current) attributes["aria-current"] = "true"
                +filter.label
            }
        }
    }
}

private fun TBODY.userRow(
    slug: String,
    impact: MfaPolicyImpact,
    user: User,
) {
    tr {
        td {
            a("/admin/workspaces/$slug/users/${user.id?.value}", classes = "data-table__name") {
                +user.fullName.ifBlank { user.username }
            }
            if (user.fullName.isNotBlank()) span("data-table__meta data-table__sub") { +user.username }
        }
        td { span("data-table__email") { +user.email } }
        td {
            val since = impact.authenticatorSince(user)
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
            when (val count = impact.passkeyCount(user)) {
                0 -> span("td-muted") { +EnglishStrings.MFA_PASSKEYS_NONE }
                1 -> +EnglishStrings.MFA_PASSKEYS_ONE
                else -> +EnglishStrings.MFA_PASSKEYS_MANY.replace("{count}", "$count")
            }
        }
    }
}
