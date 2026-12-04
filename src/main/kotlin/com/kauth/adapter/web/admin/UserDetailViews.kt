package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.adapter.webauthn.AaguidLookup
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Group
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Session
import com.kauth.domain.model.SocialAccount
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.User
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.ConsentedApplication
import kotlinx.html.*

/** The notice right after Create user, read once from a flash cookie so a typed URL can't bring it back. */
enum class UserCreated(
    val flashValue: String,
    val message: String,
) {
    PASSWORD("true", EnglishStrings.USER_CREATED),
    INVITED("invited", EnglishStrings.USER_CREATED_INVITED),
    ;

    companion object {
        fun fromFlash(value: String?): UserCreated? = entries.find { it.flashValue == value }
    }
}

/** What the page says about the request that led to it. */
data class UserDetailNotices(
    val toast: String? = null,
    val error: String? = null,
    val created: UserCreated? = null,
    val tempPasswordLink: String? = null,
    /** A refused role or group change; it opens Manage so the reason sits beside the forms. */
    val accessError: String? = null,
)

/** The user's direct roles and groups, and the workspace's roles and groups to add from. */
data class UserAccess(
    val directRoles: List<Role> = emptyList(),
    val groups: List<Group> = emptyList(),
    val workspaceRoles: List<Role> = emptyList(),
    val workspaceGroups: List<Group> = emptyList(),
) {
    private val groupsById by lazy { workspaceGroups.associateBy { it.id } }
    private val rolesById by lazy { workspaceRoles.associateBy { it.id } }

    /** The roles [group] adds to its members: its own and those of every group above it. */
    fun rolesAddedBy(group: Group): List<Role> {
        val seen = mutableSetOf<GroupId>()
        val roleIds = mutableSetOf<com.kauth.domain.model.RoleId>()
        var current: Group? = groupsById[group.id] ?: group
        while (current != null && current.id != null && seen.add(current.id!!)) {
            roleIds += current.roleIds
            current = current.parentGroupId?.let { groupsById[it] }
        }
        return roleIds.mapNotNull { rolesById[it] }.sortedBy { it.name.lowercase() }
    }

    val assignableRoles: List<Role>
        get() {
            val held = directRoles.mapNotNull { it.id }.toSet()
            return workspaceRoles.filter { it.id !in held }.sortedBy { it.name.lowercase() }
        }

    val joinableGroups: List<Group>
        get() {
            val joined = groups.mapNotNull { it.id }.toSet()
            return workspaceGroups.filter { it.id !in joined }.sortedBy { it.name.lowercase() }
        }
}

/** How the user signs in, beyond what the user row carries. */
data class UserSignIn(
    val passkeys: List<WebAuthnCredential> = emptyList(),
    val linkedIdentities: List<SocialAccount> = emptyList(),
    /** Linked providers that are the user's last way to sign in; unlinking one warns first. */
    val onlyWayIn: Set<ProviderKey> = emptySet(),
    val canUnlink: Boolean = false,
)

data class UserDetailPage(
    val workspace: Tenant,
    val user: User,
    val allWorkspaces: List<WorkspaceStub>,
    val loggedInAs: String,
    val sessions: List<Session> = emptyList(),
    val access: UserAccess = UserAccess(),
    val signIn: UserSignIn = UserSignIn(),
    val attributes: Map<String, String> = emptyMap(),
    /** attribute_key -> claim_name for keys that have a mapper configured. */
    val mappedKeys: Map<String, String> = emptyMap(),
    /** Null when consent isn't wired; the section is left out. */
    val appAccess: List<ConsentedApplication>? = null,
    val applicationNames: Map<ApplicationId, String> = emptyMap(),
    val notices: UserDetailNotices = UserDetailNotices(),
    val recentImpersonations: List<ImpersonationRecord> = emptyList(),
    val recentOtpActivity: List<OtpActivityRecord> = emptyList(),
    /** True when the broker created this account on a first sign-in (see recordedJitProvisioning). */
    val brokeredOrigin: Boolean = false,
    val activeImpersonation: ActiveImpersonation? = null,
    val inviteApps: List<Application> = emptyList(),
) {
    val base: String get() = "/admin/workspaces/${workspace.slug}/users/${user.id?.value}"
    val invitePending: Boolean get() = RequiredAction.SET_PASSWORD in user.requiredActions
}

internal fun userDetailPageView(page: UserDetailPage): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "${page.user.username} · ${page.workspace.displayName}",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = page.allWorkspaces,
            workspaceName = page.workspace.displayName,
            workspaceSlug = page.workspace.slug,
            workspaceLogoUrl = page.workspace.theme.logoUrl,
            activeAppSection = "users",
            loggedInAs = page.loggedInAs,
            toastMessage = page.notices.toast,
        ) {
            pageBody(PageKind.WIDE) {
                userDetailHeader(page)
                userDetailNotices(page)
                // Above the profile, because the profile is what a sync overwrites.
                page.user.externalId?.let { idpManagedCard(it) }
                div("user-detail") {
                    div("user-detail__main") {
                        userProfileReadFragment(page.user)
                        rolesAndGroupsSection(page)
                        sessionsSection(page)
                    }
                    div("user-detail__aside") {
                        signInSection(page)
                        page.appAccess?.let { appAccessSection(page, it) }
                        attributesSection(page)
                    }
                }
                page.activeImpersonation?.let { activeImpersonationCard(it) }
                recentImpersonationsCard(page.recentImpersonations)
                recentOtpActivityCard(page.recentOtpActivity)
            }
        }
    }

// ─── Header ─────────────────────────────────────────────────────────────────

private fun DIV.userDetailHeader(page: UserDetailPage) {
    val user = page.user
    val slug = page.workspace.slug
    adminPage(
        "Workspaces" to "/admin",
        slug to "/admin/workspaces/$slug",
        "Users" to "/admin/workspaces/$slug/users",
        title = user.fullName.ifBlank { user.username },
        crumb = user.username,
        left = { div("user-header__avatar") { +userInitials(user.fullName, user.username) } },
        titleSuffix = { userHeaderBadges(page) },
        subtitleContent = { span("user-header__handle") { +"${user.username} · ${user.email}" } },
        actions = { userHeaderActions(page) },
    )
}

private fun FlowContent.userHeaderBadges(page: UserDetailPage) {
    userStatusBadge(page.user)
    if (page.invitePending) {
        span("badge badge--warn") {
            span("badge__dot") {}
            +EnglishStrings.BADGE_INVITE_PENDING
        }
    }
    when {
        page.user.externalId != null -> idpManagedBadge()
        page.brokeredOrigin -> idpManagedBadge(EnglishStrings.IDP_MANAGED_BROKERED_ORIGIN)
    }
}

private fun DIV.userHeaderActions(page: UserDetailPage) {
    button(type = ButtonType.button, classes = "btn btn--ghost") {
        attributes["hx-get"] = "${page.base}/edit-fragment"
        attributes["hx-target"] = "#profile-section"
        attributes["hx-swap"] = "outerHTML"
        +EnglishStrings.USER_EDIT_PROFILE
    }
    dropdownMenu(EnglishStrings.USER_RESET_PASSWORD_MENU) { resetPasswordItems(page) }
    dropdownMenu(EnglishStrings.USER_MORE_MENU) { moreItems(page) }
}

private fun MenuItems.resetPasswordItems(page: UserDetailPage) {
    post(
        "${page.base}/send-reset-email",
        EnglishStrings.USER_EMAIL_RESET_LINK,
        hint = EnglishStrings.USER_EMAIL_RESET_LINK_HINT,
        disabledReason = EnglishStrings.ADMIN_RESET_EMAIL_NEEDS_SMTP.takeUnless { page.workspace.isSmtpReady },
    )
    post(
        "${page.base}/set-temporary-password",
        EnglishStrings.USER_TEMP_PASSWORD,
        hint = EnglishStrings.USER_TEMP_PASSWORD_HINT,
        confirm = EnglishStrings.USER_TEMP_PASSWORD_CONFIRM,
        disabledReason = EnglishStrings.USER_TEMP_PASSWORD_INVITE_PENDING.takeIf { page.invitePending },
    )
}

private fun MenuItems.moreItems(page: UserDetailPage) {
    val user = page.user
    val smtpReady = page.workspace.isSmtpReady
    if (!page.workspace.isMaster) impersonateItem(page)
    post(
        "${page.base}/revoke-sessions",
        EnglishStrings.USER_REVOKE_ALL_SESSIONS,
        confirm = EnglishStrings.USER_REVOKE_ALL_SESSIONS_CONFIRM,
        disabledReason = EnglishStrings.USER_REVOKE_ALL_SESSIONS_NONE.takeIf { page.sessions.isEmpty() },
    )
    if (page.invitePending) {
        post(
            "${page.base}/resend-invite",
            EnglishStrings.INVITE_RESEND_BUTTON,
            disabledReason = EnglishStrings.USER_RESEND_INVITE_NEEDS_SMTP.takeUnless { smtpReady },
        )
    } else if (!user.emailVerified) {
        post(
            "${page.base}/send-verification",
            EnglishStrings.USER_SEND_VERIFICATION,
            disabledReason = EnglishStrings.USER_SEND_VERIFICATION_NEEDS_SMTP.takeUnless { smtpReady },
        )
    }
    if (user.isLocked) post("${page.base}/unlock", EnglishStrings.USER_UNLOCK, hint = EnglishStrings.USER_UNLOCK_HINT)
    divider()
    if (user.enabled) {
        post(
            "${page.base}/toggle",
            EnglishStrings.USER_DISABLE,
            confirm = EnglishStrings.USER_DISABLE_CONFIRM,
            danger = true,
        )
    } else {
        post("${page.base}/toggle", EnglishStrings.USER_ENABLE)
    }
}

private fun MenuItems.impersonateItem(page: UserDetailPage) {
    val active = page.activeImpersonation
    val confirm =
        if (active == null || active.targetUserId == page.user.id?.value) {
            EnglishStrings.IMPERSONATE_CONFIRM
        } else {
            EnglishStrings.impersonateReplaceConfirm(active.targetUsername)
        }
    post(
        "${page.base}/impersonate",
        EnglishStrings.IMPERSONATE_BUTTON,
        hint = EnglishStrings.USER_IMPERSONATE_HINT,
        confirm = confirm,
        disabledReason = impersonateBlockedReason(page),
    )
}

private fun impersonateBlockedReason(page: UserDetailPage): String? =
    when {
        !page.user.enabled -> EnglishStrings.IMPERSONATE_BLOCKED_DISABLED
        page.user.isLocked -> EnglishStrings.IMPERSONATE_BLOCKED_LOCKED
        page.invitePending -> EnglishStrings.IMPERSONATE_BLOCKED_PENDING
        else -> null
    }

// ─── Notices ────────────────────────────────────────────────────────────────

private fun DIV.userDetailNotices(page: UserDetailPage) {
    val notices = page.notices
    notices.created?.let { userCreatedNotice(page.workspace.slug, it.message) }
    notices.error?.let { errorNotice(it) }
    if (page.user.isLocked) {
        notice(title = EnglishStrings.USER_LOCKED_TITLE, description = EnglishStrings.USER_LOCKED_DESC)
    }
    notices.tempPasswordLink?.let { tempPasswordNotice(it) }
}

private fun FlowContent.userCreatedNotice(
    slug: String,
    message: String,
) {
    div("notice notice--success") {
        attributes["role"] = "status"
        span("notice__icon") { inlineSvgIcon("check-circle", "check-circle") }
        div("notice__body") { span("notice__title") { +message } }
        a("/admin/workspaces/$slug/users/new", classes = "notice__link") { +EnglishStrings.USER_CREATED_CREATE_ANOTHER }
    }
}

private fun FlowContent.tempPasswordNotice(link: String) {
    notice(modifier = "notice--success", iconName = "check-circle") {
        div("notice__title") { +EnglishStrings.USER_TEMP_LINK_TITLE }
        div("notice__desc") { +EnglishStrings.USER_TEMP_LINK_COPY_NOW }
        div("copy-field") {
            span("copy-field__value") { +link }
            button(type = ButtonType.button) {
                classes = setOf("copy-field__btn")
                attributes["data-copy"] = link
                title = EnglishStrings.USER_TEMP_LINK_COPY
                inlineSvgIcon("copy", EnglishStrings.USER_TEMP_LINK_COPY)
            }
        }
        div("notice__desc") { +EnglishStrings.USER_TEMP_LINK_SHARE }
    }
}

// ─── Profile (read mode — swapped via htmx) ─────────────────────────────────

/** Rendered in the full page and returned alone for the htmx swap back from Edit profile. */
internal fun DIV.userProfileReadFragment(
    user: User,
    successMessage: String? = null,
) {
    div {
        id = "profile-section"
        if (successMessage != null) {
            notice(modifier = "notice--success notice--tight", iconName = "check-circle") {
                span("notice__title") { +successMessage }
            }
        }
        div("ov-card") {
            ovSectionLabel(EnglishStrings.USER_PROFILE_HEADING)
            ovRowText(EnglishStrings.USER_FULL_NAME_LABEL, user.fullName.ifBlank { "—" })
            ovRowMono(EnglishStrings.USERNAME_LABEL, user.username, copyable = true)
            ovRow(EnglishStrings.USER_EMAIL_LABEL) {
                span("ov-card__value--mono") { +user.email }
                copyBtn(user.email)
                if (user.emailVerified) {
                    span("badge badge--active") { +EnglishStrings.USER_EMAIL_VERIFIED }
                } else {
                    span("badge badge--inactive") { +EnglishStrings.USER_EMAIL_NOT_VERIFIED }
                }
            }
            ovRowMono(EnglishStrings.USER_SUBJECT_LABEL, user.tokenSubject, copyable = true)
            user.givenName?.let { ovRowText(EnglishStrings.USER_GIVEN_NAME_LABEL, it) }
            user.familyName?.let { ovRowText(EnglishStrings.USER_FAMILY_NAME_LABEL, it) }
            ovRow(EnglishStrings.USER_MEMBER_SINCE) { timestampOr(user.createdAt, "—", dateOnly = true) }
        }
    }
}

/** Replaces #profile-section when the admin clicks Edit profile. */
internal fun DIV.userProfileEditFragment(
    workspace: Tenant,
    user: User,
    editError: String? = null,
) {
    div {
        id = "profile-section"
        if (editError != null) errorNotice(editError)
        div("ov-card") {
            ovSectionLabel(EnglishStrings.USER_EDIT_PROFILE)
            form(
                action = "/admin/workspaces/${workspace.slug}/users/${user.id?.value}/edit",
                encType = FormEncType.applicationXWwwFormUrlEncoded,
                method = FormMethod.post,
            ) {
                attributes["hx-post"] = "/admin/workspaces/${workspace.slug}/users/${user.id?.value}/edit"
                attributes["hx-target"] = "#profile-section"
                attributes["hx-swap"] = "outerHTML"
                editUsernameRow(user.username)
                editTextRow("field-email", "email", EnglishStrings.USER_EMAIL_LABEL, user.email, InputType.email)
                editTextRow("field-fullName", "fullName", EnglishStrings.USER_FULL_NAME_LABEL, user.fullName)
                namePartRows(givenName = user.givenName ?: "", familyName = user.familyName ?: "")
                div("edit-actions") {
                    button(type = ButtonType.submit, classes = "btn btn--primary btn--sm") {
                        +EnglishStrings.SAVE_BAR_SAVE
                    }
                    button(type = ButtonType.button, classes = "btn btn--ghost btn--sm") {
                        attributes["hx-get"] =
                            "/admin/workspaces/${workspace.slug}/users/${user.id?.value}/profile-fragment"
                        attributes["hx-target"] = "#profile-section"
                        attributes["hx-swap"] = "outerHTML"
                        +EnglishStrings.CREATE_USER_CANCEL
                    }
                }
            }
        }
    }
}

private fun FlowContent.editUsernameRow(username: String) {
    div("edit-row") {
        label("edit-row__label") {
            htmlFor = "field-username"
            +EnglishStrings.USERNAME_LABEL
        }
        div {
            input(classes = "edit-row__field edit-row__field--mono") {
                this.id = "field-username"
                type = InputType.text
                name = "username"
                value = username
                autoComplete = "off"
                attributes["spellcheck"] = "false"
                attributes["pattern"] = "[a-zA-Z0-9._@+-]+"
            }
            div("edit-row__hint") { +EnglishStrings.USERNAME_FORMAT_HINT }
            div("edit-row__hint") { +EnglishStrings.USERNAME_LOWERCASE_HINT }
        }
    }
}

private fun FlowContent.editTextRow(
    fieldId: String,
    fieldName: String,
    label: String,
    fieldValue: String,
    inputType: InputType = InputType.text,
) {
    div("edit-row") {
        label("edit-row__label") {
            htmlFor = fieldId
            +label
        }
        input(classes = "edit-row__field") {
            this.id = fieldId
            type = inputType
            name = fieldName
            value = fieldValue
        }
    }
}

// ─── Roles and groups ───────────────────────────────────────────────────────

private fun DIV.rolesAndGroupsSection(page: UserDetailPage) {
    val access = page.access
    div("ov-card user-access") {
        id = "roles"
        ovSectionLabel(EnglishStrings.USER_ACCESS_HEADING)
        // The toggle sits in the header row (CSS); the panel opens below it.
        details("user-access__manage") {
            if (page.notices.accessError != null) attributes["open"] = ""
            summary("btn btn--ghost btn--sm user-access__toggle") {
                span("user-access__when-closed") { +EnglishStrings.USER_ACCESS_MANAGE }
                span("user-access__when-open") { +EnglishStrings.USER_ACCESS_DONE }
            }
            div("user-access__panel") {
                page.notices.accessError?.let { errorNotice(it) }
                manageRoles(page)
                manageGroups(page)
            }
        }
        // Hidden while Manage is open: the panel above lists the same, with Remove.
        div("ov-card__row") {
            span("ov-card__label") { +EnglishStrings.USER_ACCESS_ROLES }
            div("ov-card__value user-access__badges") { roleBadges(access.directRoles, page.applicationNames) }
        }
        div("ov-card__row") {
            span("ov-card__label") { +EnglishStrings.USER_ACCESS_GROUPS }
            div("ov-card__value user-access__groups") { groupLines(page) }
        }
    }
}

private fun FlowContent.roleBadges(
    roles: List<Role>,
    appNames: Map<ApplicationId, String>,
) {
    if (roles.isEmpty()) {
        span("ov-card__value--muted") { +EnglishStrings.USER_ACCESS_NONE }
        return
    }
    roles.sortedBy { it.name.lowercase() }.forEach { span("badge badge--id-muted") { +roleLabel(it, appNames) } }
}

private fun FlowContent.groupLines(page: UserDetailPage) {
    val access = page.access
    if (access.groups.isEmpty()) {
        span("ov-card__value--muted") { +EnglishStrings.USER_ACCESS_NONE }
        return
    }
    access.groups.sortedBy { it.name.lowercase() }.forEach { group ->
        div("user-access__group") {
            span("badge badge--id-muted") { +group.name }
            groupAddsText(page, group)
        }
    }
}

private fun FlowContent.groupAddsText(
    page: UserDetailPage,
    group: Group,
) {
    val added = page.access.rolesAddedBy(group).map { roleLabel(it, page.applicationNames) }
    if (added.isNotEmpty()) {
        span("user-access__adds") { +EnglishStrings.USER_ACCESS_GROUP_ADDS.replace("{roles}", added.joinToString(", ")) }
    }
}

private fun roleLabel(
    role: Role,
    appNames: Map<ApplicationId, String>,
): String {
    val app = role.clientId?.let { appNames[it] }
    return if (role.scope == RoleScope.CLIENT && app != null) "${role.name} ($app)" else role.name
}

private fun DIV.manageRoles(page: UserDetailPage) {
    val access = page.access
    h3("user-access__subheading") { +EnglishStrings.USER_ACCESS_ROLES }
    div("item-list") {
        if (access.directRoles.isEmpty()) {
            p("item-list__empty") { +EnglishStrings.USER_ACCESS_NONE }
        }
        access.directRoles.sortedBy { it.name.lowercase() }.forEach { role ->
            div("item-list__row") {
                span("item-list__name") { +roleLabel(role, page.applicationNames) }
                postButton(
                    action = "${page.base}/roles/${role.id?.value}/remove",
                    label = EnglishStrings.USER_ACCESS_REMOVE,
                    btnClass = "btn btn--danger-text btn--sm",
                    confirmMessage = EnglishStrings.USER_ACCESS_REMOVE_ROLE_CONFIRM.replace("{role}", role.name),
                )
            }
        }
    }
    addRoleForm(page)
}

private fun DIV.addRoleForm(page: UserDetailPage) {
    val assignable = page.access.assignableRoles
    if (assignable.isEmpty()) {
        p("user-access__note") {
            +if (page.access.workspaceRoles.isEmpty()) EnglishStrings.EMPTY_ROLES else EnglishStrings.USER_ACCESS_NO_ROLES_LEFT
        }
        return
    }
    form(action = "${page.base}/roles", method = FormMethod.post, classes = "user-access__add") {
        label("user-access__add-label") {
            htmlFor = "add-role"
            +EnglishStrings.USER_ACCESS_ADD_ROLE
        }
        select("edit-row__field edit-row__field--select") {
            id = "add-role"
            name = "roleId"
            required = true
            option {
                value = ""
                +EnglishStrings.USER_ACCESS_CHOOSE_ROLE
            }
            roleOptions(assignable, page.applicationNames)
        }
        button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") { +EnglishStrings.USER_ACCESS_ADD }
    }
}

/** Workspace roles first, then each application's roles under its name. */
private fun SELECT.roleOptions(
    roles: List<Role>,
    appNames: Map<ApplicationId, String>,
) {
    val (workspaceRoles, appRoles) = roles.partition { it.scope != RoleScope.CLIENT }
    if (workspaceRoles.isNotEmpty()) {
        optGroup(EnglishStrings.USER_ACCESS_WORKSPACE_ROLES) {
            workspaceRoles.forEach { roleOption(it) }
        }
    }
    appRoles
        .groupBy { role -> role.clientId?.let { appNames[it] } ?: "—" }
        .toSortedMap(String.CASE_INSENSITIVE_ORDER)
        .forEach { (appName, rolesOfApp) ->
            optGroup(EnglishStrings.USER_ACCESS_APP_ROLES.replace("{app}", appName)) { rolesOfApp.forEach { roleOption(it) } }
        }
}

private fun OPTGROUP.roleOption(role: Role) {
    option {
        value = role.id?.value.toString()
        +role.name
    }
}

private fun DIV.manageGroups(page: UserDetailPage) {
    val access = page.access
    h3("user-access__subheading") { +EnglishStrings.USER_ACCESS_GROUPS }
    div("item-list") {
        if (access.groups.isEmpty()) {
            p("item-list__empty") { +EnglishStrings.USER_ACCESS_NONE }
        }
        access.groups.sortedBy { it.name.lowercase() }.forEach { group ->
            div("item-list__row") {
                div("item-list__main") {
                    span("item-list__name") { +group.name }
                    groupAddsText(page, group)
                }
                postButton(
                    action = "${page.base}/groups/${group.id?.value}/remove",
                    label = EnglishStrings.USER_ACCESS_REMOVE,
                    btnClass = "btn btn--danger-text btn--sm",
                    confirmMessage = EnglishStrings.USER_ACCESS_REMOVE_GROUP_CONFIRM.replace("{group}", group.name),
                )
            }
        }
    }
    addGroupForm(page)
    p("user-access__note") { +EnglishStrings.USER_ACCESS_GROUP_ROLES_HINT }
}

private fun DIV.addGroupForm(page: UserDetailPage) {
    val joinable = page.access.joinableGroups
    if (joinable.isEmpty()) {
        p("user-access__note") {
            +if (page.access.workspaceGroups.isEmpty()) EnglishStrings.EMPTY_GROUPS else EnglishStrings.USER_ACCESS_NO_GROUPS_LEFT
        }
        return
    }
    form(action = "${page.base}/groups", method = FormMethod.post, classes = "user-access__add") {
        label("user-access__add-label") {
            htmlFor = "add-group"
            +EnglishStrings.USER_ACCESS_ADD_GROUP
        }
        select("edit-row__field edit-row__field--select") {
            id = "add-group"
            name = "groupId"
            required = true
            option {
                value = ""
                +EnglishStrings.USER_ACCESS_CHOOSE_GROUP
            }
            joinable.forEach { group ->
                option {
                    value = group.id?.value.toString()
                    +group.name
                }
            }
        }
        button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") { +EnglishStrings.USER_ACCESS_ADD }
    }
}

// ─── Active sessions ────────────────────────────────────────────────────────

private fun DIV.sessionsSection(page: UserDetailPage) {
    div("ov-card") {
        id = "sessions"
        div("ov-card__section-label") {
            h2("ov-card__heading") {
                +EnglishStrings.USER_SESSIONS_HEADING
                span("user-detail__count") { +page.sessions.size.toString() }
            }
        }
        if (page.sessions.isEmpty()) {
            emptyLine(EnglishStrings.EMPTY_USER_SESSIONS)
        } else {
            sessionsTable(page)
        }
    }
}

private fun DIV.sessionsTable(page: UserDetailPage) {
    table("data-table") {
        thead {
            tr {
                th { +EnglishStrings.USER_SESSIONS_COL_STARTED }
                th { +EnglishStrings.COL_EXPIRES }
                th { +EnglishStrings.USER_SESSIONS_COL_APPLICATION }
                th { +EnglishStrings.USER_SESSIONS_COL_IP }
                th { span("sr-only") { +EnglishStrings.USER_SESSION_REVOKE } }
            }
        }
        tbody {
            page.sessions.forEach { session -> sessionRow(page, session) }
        }
    }
}

private fun TBODY.sessionRow(
    page: UserDetailPage,
    session: Session,
) {
    tr {
        td { timestamp(session.createdAt) }
        td { timestamp(session.expiresAt) }
        td { +(session.clientId?.let { page.applicationNames[it] } ?: "—") }
        td { span("data-table__meta") { +(session.ipAddress ?: "—") } }
        td {
            div("data-table__actions") {
                postButton(
                    action = "/admin/workspaces/${page.workspace.slug}/sessions/${session.id?.value}/revoke",
                    label = EnglishStrings.USER_SESSION_REVOKE,
                    btnClass = "btn btn--danger-text btn--sm",
                    confirmMessage = EnglishStrings.USER_SESSION_REVOKE_CONFIRM,
                )
            }
        }
    }
}

// ─── Sign-in ────────────────────────────────────────────────────────────────

private fun DIV.signInSection(page: UserDetailPage) {
    div("ov-card") {
        id = "sign-in"
        ovSectionLabel(EnglishStrings.USER_SIGN_IN_HEADING)
        passwordRow(page)
        authenticatorRow(page)
        passkeysRow(page)
        linkedAccountsRow(page)
        ovRow(EnglishStrings.USER_LAST_SIGN_IN_LABEL) {
            timestampOr(page.user.lastLoginAt, EnglishStrings.USERS_LAST_SIGN_IN_NEVER)
        }
    }
}

private val User.hasPassword: Boolean get() = passwordHash != User.SENTINEL_PASSWORD_HASH

private fun DIV.passwordRow(page: UserDetailPage) {
    val user = page.user
    stackedValueRow(EnglishStrings.USER_PASSWORD_LABEL) {
        div("item-list__summary") {
            span {
                when {
                    !user.hasPassword -> +EnglishStrings.USER_PASSWORD_NOT_SET
                    user.lastPasswordChangeAt == null -> +EnglishStrings.USER_PASSWORD_SET
                    else -> {
                        +"${EnglishStrings.USER_PASSWORD_SET_CHANGED} "
                        timestamp(user.lastPasswordChangeAt!!, dateOnly = true)
                    }
                }
            }
        }
        if (page.invitePending && page.workspace.isSmtpReady) resendInviteForm(page)
    }
}

/** The invite can be resent from More too; here it can also point the invite at another application. */
private fun DIV.resendInviteForm(page: UserDetailPage) {
    form(action = "${page.base}/resend-invite", method = FormMethod.post, classes = "user-access__add") {
        span("badge badge--warn") { +EnglishStrings.BADGE_INVITE_PENDING }
        if (page.inviteApps.isNotEmpty()) {
            inviteAppSelect(page.inviteApps, id = "resend-invite-app", emptyLabel = EnglishStrings.INVITE_APP_KEEP)
        }
        button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") { +EnglishStrings.INVITE_RESEND_BUTTON }
    }
}

private fun DIV.authenticatorRow(page: UserDetailPage) {
    ovRow(EnglishStrings.USER_AUTHENTICATOR_LABEL) {
        div("item-list__summary") {
            if (page.user.mfaEnabled) {
                span { +EnglishStrings.USER_AUTHENTICATOR_ENROLLED }
                postButton(
                    action = "/admin/workspaces/${page.workspace.slug}/users/${page.user.id?.value}/mfa/reset",
                    label = EnglishStrings.USER_AUTHENTICATOR_RESET,
                    btnClass = "btn btn--danger-text btn--sm",
                    confirmMessage = EnglishStrings.USER_AUTHENTICATOR_RESET_CONFIRM,
                )
            } else {
                span("ov-card__value--muted") { +EnglishStrings.USER_AUTHENTICATOR_NOT_ENROLLED }
            }
        }
    }
}

private fun DIV.passkeysRow(page: UserDetailPage) {
    val passkeys = page.signIn.passkeys
    stackedValueRow(EnglishStrings.USER_PASSKEYS_LABEL) {
        div("item-list__summary") {
            if (passkeys.isEmpty()) {
                span("ov-card__value--muted") { +EnglishStrings.USER_PASSKEYS_NONE }
            } else {
                span { +passkeyCount(passkeys.size) }
                postButton(
                    action = "${page.base}/passkeys/reset-all",
                    label = EnglishStrings.USER_PASSKEYS_RESET_ALL,
                    btnClass = "btn btn--danger-text btn--sm",
                    confirmMessage = EnglishStrings.USER_PASSKEYS_RESET_ALL_CONFIRM,
                )
            }
        }
        passkeys.forEach { passkeyItem(page, it) }
    }
}

private fun passkeyCount(count: Int): String =
    if (count == 1) EnglishStrings.USER_PASSKEY_COUNT_ONE else EnglishStrings.USER_PASSKEY_COUNT_MANY.replace("{count}", "$count")

private fun DIV.passkeyItem(
    page: UserDetailPage,
    credential: WebAuthnCredential,
) {
    div("item-list__row") {
        div("item-list__main") {
            span("item-list__name") { +credential.name }
            span("item-list__meta") {
                +"${AaguidLookup.displayName(credential.aaguid)} · "
                timestamp(credential.createdAt, dateOnly = true)
            }
        }
        postButton(
            action = "${page.base}/passkeys/${credential.id}/revoke",
            label = EnglishStrings.PORTAL_PASSKEYS_REVOKE,
            btnClass = "btn btn--danger-text btn--sm",
            confirmMessage = EnglishStrings.USER_PASSKEY_REVOKE_CONFIRM,
        )
    }
}

private fun DIV.linkedAccountsRow(page: UserDetailPage) {
    val accounts = page.signIn.linkedIdentities
    stackedValueRow(EnglishStrings.USER_LINKED_ACCOUNTS_LABEL) {
        if (accounts.isEmpty()) {
            span("ov-card__value--muted") {
                +if (page.user.hasPassword) {
                    EnglishStrings.USER_LINKED_ACCOUNTS_NONE_PASSWORD
                } else {
                    EnglishStrings.USER_LINKED_ACCOUNTS_NONE
                }
            }
        }
        accounts.sortedBy { it.provider.value }.forEach { linkedAccountItem(page, it) }
        if (accounts.isNotEmpty() && page.signIn.canUnlink) {
            span("item-list__meta") { +EnglishStrings.LINKED_IDENTITIES_HINT }
        }
    }
}

private fun DIV.linkedAccountItem(
    page: UserDetailPage,
    account: SocialAccount,
) {
    div("item-list__row") {
        div("item-list__main") {
            span("item-list__name") { +EnglishStrings.providerDisplayName(account.provider) }
            account.providerEmail?.takeIf { it.isNotBlank() }?.let { span("item-list__meta") { +it } }
            // The provider's subject is what the link is keyed on; the email beside it can change.
            span("item-list__meta item-list__meta--mono") { +account.providerUserId }
            span("item-list__meta") {
                +"${EnglishStrings.USER_LINKED_ACCOUNT_LINKED} "
                timestamp(account.linkedAt, dateOnly = true)
            }
        }
        if (page.signIn.canUnlink) {
            postButton(
                action = "${page.base}/identities/${account.provider.value}/unlink",
                label = EnglishStrings.LINKED_IDENTITIES_UNLINK,
                btnClass = "btn btn--danger-text btn--sm",
                confirmMessage =
                    if (account.provider in page.signIn.onlyWayIn) {
                        EnglishStrings.LINKED_IDENTITIES_UNLINK_LAST_CONFIRM
                    } else {
                        EnglishStrings.LINKED_IDENTITIES_UNLINK_CONFIRM
                    },
            )
        }
    }
}

/** A label-value row whose value stacks a summary line above a list of items. */
private fun DIV.stackedValueRow(
    label: String,
    value: DIV.() -> Unit,
) {
    div("ov-card__row") {
        span("ov-card__label") { +label }
        div("ov-card__value item-list") { value() }
    }
}

// ─── Application access ─────────────────────────────────────────────────────

private fun DIV.appAccessSection(
    page: UserDetailPage,
    grants: List<ConsentedApplication>,
) {
    div("ov-card") {
        id = "app-access"
        ovSectionLabel(EnglishStrings.APP_ACCESS_HEADING)
        if (grants.isEmpty()) {
            ovProse(EnglishStrings.APP_ACCESS_EMPTY)
            return@div
        }
        div("item-list item-list--padded") {
            grants.forEach { grant -> appAccessItem(page, grant) }
        }
        ovProse(EnglishStrings.APP_ACCESS_HINT)
    }
}

private fun DIV.appAccessItem(
    page: UserDetailPage,
    grant: ConsentedApplication,
) {
    div("item-list__row") {
        div("item-list__main") {
            span("item-list__name") { +grant.application.name }
            span("item-list__meta item-list__meta--mono") { +grant.consent.scopes.sorted().joinToString(" ") }
            span("item-list__meta") {
                +"${EnglishStrings.APP_ACCESS_COL_UPDATED} "
                timestamp(grant.consent.updatedAt)
            }
        }
        postButton(
            action = "${page.base}/app-access/${grant.application.id.value}/revoke",
            label = EnglishStrings.APP_ACCESS_REVOKE,
            btnClass = "btn btn--danger-text btn--sm",
            confirmMessage = EnglishStrings.APP_ACCESS_REVOKE_CONFIRM,
        )
    }
}

// ─── Custom attributes ──────────────────────────────────────────────────────

private fun DIV.attributesSection(page: UserDetailPage) {
    val base = "${page.base}/attributes"
    div("ov-card") {
        id = "attributes"
        div("ov-card__section-label") {
            h2("ov-card__heading") { +EnglishStrings.USER_ATTRIBUTES_HEADING }
            a(href = "$base/new", classes = "btn btn--ghost btn--sm") { +EnglishStrings.USER_ATTRIBUTES_ADD }
        }
        if (page.attributes.isEmpty()) {
            emptyLine(EnglishStrings.EMPTY_USER_ATTRIBUTES) {
                a("/admin/workspaces/${page.workspace.slug}/settings/claim-mappers", classes = "empty-line__action") {
                    +EnglishStrings.EMPTY_USER_ATTRIBUTES_ACTION
                }
                +"."
            }
        } else {
            attributesTable(page, base)
        }
    }
}

private fun DIV.attributesTable(
    page: UserDetailPage,
    base: String,
) {
    table("data-table") {
        thead {
            tr {
                th { +EnglishStrings.USER_ATTRIBUTES_COL_KEY }
                th { +EnglishStrings.USER_ATTRIBUTES_COL_VALUE }
                th { style = "width:80px;" }
                th { style = "width:32px;" }
            }
        }
        tbody {
            page.attributes.entries.sortedBy { it.key }.forEach { (key, value) ->
                attributeRow(page, base, key, value)
            }
        }
    }
}

private fun TBODY.attributeRow(
    page: UserDetailPage,
    base: String,
    key: String,
    value: String,
) {
    val claimName = page.mappedKeys[key]
    tr {
        td {
            a(href = "$base/${encodeUriComponent(key)}/edit", classes = "data-table__name") { +key }
            div("user-attr__mapping") {
                if (claimName != null) {
                    span("badge badge--id-muted") { +"→ $claimName" }
                } else {
                    a(href = "/admin/workspaces/${page.workspace.slug}/settings/claim-mappers/new?attributeKey=$key") {
                        +EnglishStrings.USER_ATTRIBUTE_CONFIGURE_MAPPING
                    }
                }
            }
        }
        td { +value }
        td {
            div("data-table__actions") {
                postButton(
                    action = "$base/${encodeUriComponent(key)}/delete",
                    label = EnglishStrings.USER_ATTRIBUTE_DELETE,
                    btnClass = "btn btn--danger-text btn--sm",
                    confirmMessage =
                        if (claimName != null) {
                            EnglishStrings.USER_ATTRIBUTE_DELETE_MAPPED_CONFIRM.replace("{key}", key).replace("{claim}", claimName)
                        } else {
                            EnglishStrings.USER_ATTRIBUTE_DELETE_CONFIRM.replace("{key}", key)
                        },
                )
            }
        }
        rowChevronCell()
    }
}

// ─── Impersonation and OTP activity ─────────────────────────────────────────

/**
 * The impersonation this admin session is holding, wherever they are in the console.
 *
 * Without it the only way to notice one was running was to start another and watch the first
 * disappear, which is the case the standing warning was written for and never wired to.
 */
private fun FlowContent.activeImpersonationCard(active: ActiveImpersonation) {
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.IMPERSONATION_ACTIVE_HEADING }
        div("ov-card__row") {
            span("ov-card__label") { +EnglishStrings.IMPERSONATION_ACTIVE_USER }
            span("ov-card__value ov-card__value--mono") {
                a(href = "/admin/workspaces/${active.targetWorkspaceSlug}/users/${active.targetUserId}") {
                    +active.targetUsername
                }
            }
        }
        div("ov-card__row") {
            span("ov-card__label") { +EnglishStrings.IMPERSONATION_ACTIVE_SINCE }
            span("ov-card__value ov-card__value--muted") { timestamp(active.startedAt) }
        }
        div("ov-card__actions") {
            postButton(
                action = "/admin/impersonation/${active.sessionId}/stop",
                label = EnglishStrings.IMPERSONATION_STOP_BUTTON,
                btnClass = "btn btn--danger btn--sm",
                confirmMessage = EnglishStrings.IMPERSONATION_STOP_CONFIRM,
            )
        }
    }
}

private fun FlowContent.recentImpersonationsCard(records: List<ImpersonationRecord>) {
    if (records.isEmpty()) return
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.USER_IMPERSONATIONS_HEADING }
        table("data-table") {
            thead {
                tr {
                    th { +EnglishStrings.USER_IMPERSONATIONS_COL_ADMIN }
                    th { +EnglishStrings.USER_IMPERSONATIONS_COL_STARTED }
                }
            }
            tbody {
                records.forEach { record ->
                    tr {
                        td { span("data-table__name") { +record.adminUsername } }
                        td { timestamp(record.startedAt) }
                    }
                }
            }
        }
    }
}

private fun FlowContent.recentOtpActivityCard(records: List<OtpActivityRecord>) {
    if (records.isEmpty()) return
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.USER_OTP_ACTIVITY_HEADING }
        table("data-table") {
            thead {
                tr {
                    th { +EnglishStrings.COL_EVENT }
                    th { +EnglishStrings.USER_OTP_ACTIVITY_COL_IP }
                    th { +EnglishStrings.USER_OTP_ACTIVITY_COL_REASON }
                    th { +EnglishStrings.USER_OTP_ACTIVITY_COL_WHEN }
                }
            }
            tbody {
                records.forEach { record ->
                    tr {
                        td { span("data-table__name") { +record.eventType.removePrefix("EMAIL_OTP_").lowercase() } }
                        td { +(record.ipAddress ?: "—") }
                        td { +(record.reason ?: "—") }
                        td { timestamp(record.occurredAt) }
                    }
                }
            }
        }
    }
}

internal fun userInitials(
    fullName: String,
    username: String,
): String {
    if (fullName.isBlank()) return username.take(2).uppercase()
    val parts = fullName.trim().split("\\s+".toRegex())
    return if (parts.size >= 2) {
        "${parts.first().first().uppercaseChar()}${parts.last().first().uppercaseChar()}"
    } else {
        fullName.take(2).uppercase()
    }
}
