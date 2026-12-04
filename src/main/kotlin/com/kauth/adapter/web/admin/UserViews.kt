package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.adapter.webauthn.AaguidLookup
import com.kauth.domain.model.Application
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.Group
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.Role
import com.kauth.domain.model.Session
import com.kauth.domain.model.SocialAccount
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.UserStatusFilter
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.ConsentedApplication
import io.ktor.http.encodeURLParameter
import kotlinx.html.*
import java.time.Instant

/**
 * The impersonation this admin session currently holds, if any.
 *
 * Starting a second impersonation revokes the first, which the route has always done and the
 * page could never say, because nothing told it one was running. Tracking it lets the button
 * warn before it clobbers, and gives the admin somewhere to end a session deliberately rather
 * than by starting another.
 */
data class ActiveImpersonation(
    val targetUserId: Int,
    val targetUsername: String,
    val targetWorkspaceSlug: String,
    val sessionId: Int,
    val startedAt: Instant,
)

/** One row in the user-detail "Recent impersonations" panel. */
data class ImpersonationRecord(
    val adminUsername: String,
    val startedAt: Instant,
)

data class OtpActivityRecord(
    val eventType: String,
    val ipAddress: String?,
    val reason: String?,
    val occurredAt: Instant,
)

internal fun FlowContent.namePartRows(
    givenName: String,
    familyName: String,
) {
    div("edit-row") {
        label("edit-row__label") {
            htmlFor = "field-givenName"
            +EnglishStrings.USER_GIVEN_NAME_LABEL
        }
        div {
            input(classes = "edit-row__field") {
                this.id = "field-givenName"
                type = InputType.text
                name = "givenName"
                value = givenName
                placeholder = "John"
            }
            div("edit-row__hint") { +EnglishStrings.USER_NAME_PARTS_HINT }
        }
    }
    div("edit-row") {
        label("edit-row__label") {
            htmlFor = "field-familyName"
            +EnglishStrings.USER_FAMILY_NAME_LABEL
        }
        input(classes = "edit-row__field") {
            this.id = "field-familyName"
            type = InputType.text
            name = "familyName"
            value = familyName
            placeholder = "Doe"
        }
    }
}

/**
 * Holds create-user form values for prefill after a failed submission.
 */
data class UserPrefill(
    val username: String = "",
    val email: String = "",
    val fullName: String = "",
    val givenName: String = "",
    val familyName: String = "",
    /** `invite` or `password`; null picks the default for the workspace. */
    val setupMode: String? = null,
)

/** The user list's filter and the page of it being shown. */
data class UserListPaging(
    val search: String? = null,
    val status: UserStatusFilter? = null,
    val page: Int = 1,
    val totalPages: Int = 1,
    val totalCount: Long = 0,
    val pageSize: Int = DEFAULT_USER_PAGE_SIZE,
) {
    val filtered: Boolean get() = search != null || status != null

    /** The list URL for [status], keeping the search term. */
    fun href(
        slug: String,
        status: UserStatusFilter? = this.status,
    ): String {
        val params =
            listOfNotNull(
                search?.let { "q=${it.encodeURLParameter()}" },
                status?.let { "status=${it.name.lowercase()}" },
            )
        val base = "/admin/workspaces/$slug/users"
        return if (params.isEmpty()) base else "$base?${params.joinToString("&")}"
    }
}

// User list page.
internal fun userListPageImpl(
    workspace: Tenant,
    users: List<User>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    paging: UserListPaging = UserListPaging(),
    passkeyUserIds: Set<UserId> = emptySet(),
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "Users · ${workspace.displayName}",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "users",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    workspace.slug to "/admin/workspaces/${workspace.slug}",
                    title = "Users",
                    actions = {
                        primaryLink(
                            "/admin/workspaces/${workspace.slug}/users/new",
                            EnglishStrings.CREATE_USER_TITLE,
                            "plus",
                        )
                    },
                )
                userListToolbar(workspace.slug, paging)
                // htmx swap target for the search box
                div {
                    id = "user-list-content"
                    if (users.isEmpty()) {
                        userListEmpty(workspace.slug, paging)
                    } else {
                        userTable(workspace.slug, users, passkeyUserIds)
                    }
                    userListFooter(workspace.slug, paging, users.size)
                }
            }
        }
    }

private fun DIV.userListToolbar(
    slug: String,
    paging: UserListPaging,
) {
    val listUrl = "/admin/workspaces/$slug/users"
    div("list-toolbar") {
        form(action = listUrl, method = FormMethod.get, classes = "list-toolbar__search") {
            div("filter-bar") {
                inlineSvgIcon("search", "search", cssClass = "filter-bar__icon")
                input(type = InputType.search, name = "q", classes = "filter-bar__input") {
                    placeholder = EnglishStrings.ADMIN_USERS_FILTER_PLACEHOLDER
                    attributes["aria-label"] = EnglishStrings.ADMIN_USERS_FILTER_LABEL
                    value = paging.search ?: ""
                    attributes["hx-get"] = listUrl
                    attributes["hx-include"] = "closest form"
                    attributes["hx-target"] = "#user-list-content"
                    attributes["hx-trigger"] = "input changed delay:300ms, search"
                    attributes["hx-replace-url"] = "true"
                    attributes["hx-select"] = "#user-list-content"
                    attributes["hx-select-oob"] = "#user-status-filter"
                    attributes["hx-indicator"] = ".htmx-loader"
                }
                span("htmx-loader") { +"Loading…" }
            }
            paging.status?.let { status ->
                input(type = InputType.hidden, name = "status") { value = status.name.lowercase() }
            }
        }
        nav("segmented") {
            id = "user-status-filter"
            attributes["aria-label"] = EnglishStrings.USERS_STATUS_FILTER_LABEL
            listOf(
                null to EnglishStrings.USERS_STATUS_ALL,
                UserStatusFilter.ACTIVE to EnglishStrings.USERS_STATUS_ACTIVE,
                UserStatusFilter.DISABLED to EnglishStrings.USERS_STATUS_DISABLED,
            ).forEach { (status, label) ->
                a(paging.href(slug, status), classes = "segmented__item") {
                    if (status == paging.status) attributes["aria-current"] = "true"
                    +label
                }
            }
        }
    }
}

private fun DIV.userListEmpty(
    slug: String,
    paging: UserListPaging,
) {
    if (!paging.filtered) {
        emptyLine(EnglishStrings.EMPTY_USERS)
        return
    }
    val text = paging.search?.let { EnglishStrings.emptyUsersSearch(it) } ?: EnglishStrings.EMPTY_USERS_FILTERED
    emptyLine(text) {
        a("/admin/workspaces/$slug/users", classes = "empty-line__action") { +EnglishStrings.EMPTY_USERS_CLEAR_FILTER }
    }
}

private fun DIV.userTable(
    slug: String,
    users: List<User>,
    passkeyUserIds: Set<UserId>,
) {
    scrollingDataTable {
        thead {
            tr {
                th { +EnglishStrings.USERS_COL_USER }
                th { +EnglishStrings.COL_EMAIL }
                th { +EnglishStrings.USERS_COL_SECOND_FACTOR }
                th { +EnglishStrings.USERS_COL_LAST_SIGN_IN }
                th { style = "width:110px;"; +EnglishStrings.USERS_COL_STATUS }
                th { style = "width:32px;" }
            }
        }
        tbody {
            id = "user-table-body"
            users.forEach { user ->
                tr {
                    td {
                        a(href = "/admin/workspaces/$slug/users/${user.id?.value}", classes = "data-table__name") {
                            +user.fullName.ifBlank { user.username }
                        }
                        if (user.fullName.isNotBlank()) {
                            span("data-table__meta data-table__sub") { +user.username }
                        }
                    }
                    td { span("data-table__email") { +user.email } }
                    td { secondFactorCell(user, user.id in passkeyUserIds) }
                    td {
                        span("data-table__meta") {
                            timestampOr(user.lastLoginAt, EnglishStrings.USERS_LAST_SIGN_IN_NEVER)
                        }
                    }
                    td { userStatusBadge(user) }
                    rowChevronCell()
                }
            }
        }
    }
}

private fun FlowContent.secondFactorCell(
    user: User,
    hasPasskey: Boolean,
) {
    when {
        user.mfaEnabled && hasPasskey -> +EnglishStrings.USERS_SECOND_FACTOR_BOTH
        user.mfaEnabled -> +EnglishStrings.USERS_SECOND_FACTOR_AUTHENTICATOR
        hasPasskey -> +EnglishStrings.USERS_SECOND_FACTOR_PASSKEY
        else -> span("td-muted") { +EnglishStrings.USERS_SECOND_FACTOR_NONE }
    }
}

/** A locked account is still active, so it is badged Locked but counted under Active. */
internal fun FlowContent.userStatusBadge(user: User) {
    val (modifier, label) =
        when {
            !user.enabled -> "badge--inactive" to EnglishStrings.USERS_STATUS_DISABLED
            user.isLocked -> "badge--warn" to EnglishStrings.USERS_STATUS_LOCKED
            else -> "badge--active" to EnglishStrings.USERS_STATUS_ACTIVE
        }
    span("badge $modifier") {
        span("badge__dot") {}
        +label
    }
}

private fun DIV.userListFooter(
    slug: String,
    paging: UserListPaging,
    rows: Int,
) {
    if (rows > 0) {
        div("list-footer") {
            val start = (paging.page - 1) * paging.pageSize + 1
            span("list-footer__summary") {
                +EnglishStrings.usersShowing(start.toLong(), (start + rows - 1).toLong(), paging.totalCount)
            }
            if (paging.filtered) {
                a("/admin/workspaces/$slug/users", classes = "list-footer__action") {
                    +EnglishStrings.EMPTY_USERS_CLEAR_FILTER
                }
            }
        }
    }
    val href = paging.href(slug)
    paginationControls(
        currentPage = paging.page,
        totalPages = paging.totalPages,
        baseUrl = href + if (href.contains('?')) "&" else "?",
        htmxTarget = "#user-list-content",
    )
}

// Create user form.
internal fun createUserPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
    prefill: UserPrefill = UserPrefill(),
    inviteApps: List<Application> = emptyList(),
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "${EnglishStrings.CREATE_USER_TITLE} · ${workspace.displayName}",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "users",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    workspace.slug to "/admin/workspaces/${workspace.slug}",
                    "Users" to "/admin/workspaces/${workspace.slug}/users",
                    title = EnglishStrings.CREATE_USER_TITLE,
                    crumb = EnglishStrings.CREATE_USER_CRUMB,
                    sticky = true,
                    actions = {
                        a(href = "/admin/workspaces/${workspace.slug}/users", classes = "btn btn--ghost") {
                            +EnglishStrings.CREATE_USER_CANCEL
                        }
                        button(type = ButtonType.submit, classes = "btn btn--primary") {
                            attributes["form"] = "create-user-form"
                            +EnglishStrings.CREATE_USER_TITLE
                        }
                    },
                )
                if (error != null) errorNotice(error)
                form(
                    action = "/admin/workspaces/${workspace.slug}/users",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = "create-user-form"
                    attributes["data-username-suggest"] = ""
                    div("ov-card") {
                        ovSectionLabel(EnglishStrings.CREATE_USER_WHO_HEADING)
                        createUserNameRows(workspace.nameFormat, prefill)
                        createUserEmailRow(prefill.email)
                        createUserUsernameRow(prefill.username)
                    }
                    div("ov-card") {
                        ovSectionLabel(EnglishStrings.CREATE_USER_ACCESS_HEADING)
                        createUserAccessOptions(workspace, prefill, inviteApps)
                    }
                }
            }
        }
    }

private fun FlowContent.createUserTextRow(
    fieldId: String,
    fieldName: String,
    label: String,
    fieldValue: String,
    type: InputType = InputType.text,
    hints: List<String> = emptyList(),
    configure: INPUT.() -> Unit = {},
) {
    div("edit-row") {
        label("edit-row__label") {
            htmlFor = fieldId
            +label
        }
        div {
            input(classes = "edit-row__field") {
                this.id = fieldId
                this.type = type
                name = fieldName
                value = fieldValue
                configure()
            }
            hints.forEach { div("edit-row__hint") { +it } }
        }
    }
}

/** One full name, or first and last name, as the workspace's sign-up asks for it. */
private fun FlowContent.createUserNameRows(
    format: NameFormat,
    prefill: UserPrefill,
) {
    when (format) {
        NameFormat.FULL_NAME ->
            createUserTextRow("field-fullName", "fullName", EnglishStrings.ADMIN_NAME_FORMAT_FULL_LABEL, prefill.fullName) {
                autoComplete = "off"
            }
        NameFormat.GIVEN_FAMILY -> {
            createUserTextRow("field-givenName", "givenName", EnglishStrings.NAME_GIVEN, prefill.givenName) {
                autoComplete = "off"
            }
            createUserTextRow("field-familyName", "familyName", EnglishStrings.NAME_FAMILY, prefill.familyName) {
                autoComplete = "off"
            }
        }
    }
}

private fun FlowContent.createUserEmailRow(email: String) {
    createUserTextRow("field-email", "email", EnglishStrings.COL_EMAIL, email, type = InputType.email) {
        required = true
        autoComplete = "off"
        attributes["data-username-source"] = ""
    }
}

private fun FlowContent.createUserUsernameRow(username: String) {
    createUserTextRow(
        "field-username",
        "username",
        EnglishStrings.USERNAME_LABEL,
        username,
        hints = listOf(EnglishStrings.USERNAME_SUGGEST_HINT, EnglishStrings.USERNAME_FORMAT_HINT),
    ) {
        classes = classes + "edit-row__field--mono"
        autoComplete = "off"
        attributes["spellcheck"] = "false"
        attributes["pattern"] = "[a-zA-Z0-9._@+-]+"
        attributes["data-username-target"] = ""
        // A username already on the form is the admin's; the email no longer rewrites it.
        if (username.isNotBlank()) attributes["data-edited"] = "true"
    }
}

/** Invite or password, the application an invitee returns to, and the password itself. */
private fun FlowContent.createUserAccessOptions(
    workspace: Tenant,
    prefill: UserPrefill,
    inviteApps: List<Application>,
) {
    val invite = workspace.isSmtpReady && prefill.setupMode != "password"
    div("radio-group") {
        label("radio-row") {
            input(type = InputType.radio, name = "setupMode") {
                value = "invite"
                id = "setupMode_invite"
                if (!workspace.isSmtpReady) disabled = true
                checked = invite
                attributes["data-setup-toggle"] = "invite"
            }
            div("radio-row__body") {
                span("radio-row__label") { +EnglishStrings.INVITE_RADIO_SEND }
                span("radio-row__desc") {
                    +(if (workspace.isSmtpReady) EnglishStrings.INVITE_RADIO_SEND_HINT else EnglishStrings.INVITE_RADIO_SMTP_HINT)
                }
            }
        }
        label("radio-row") {
            input(type = InputType.radio, name = "setupMode") {
                value = "password"
                id = "setupMode_password"
                checked = !invite
                attributes["data-setup-toggle"] = "password"
            }
            div("radio-row__body") {
                span("radio-row__label") { +EnglishStrings.INVITE_RADIO_PASSWORD }
                span("radio-row__desc") { +EnglishStrings.INVITE_RADIO_PASSWORD_HINT }
            }
        }
    }
    if (inviteApps.isNotEmpty()) {
        div("edit-row") {
            id = "inviteAppField"
            if (!invite) style = "display:none;"
            label("edit-row__label") {
                htmlFor = "field-invite-app"
                +EnglishStrings.INVITE_APP_LABEL
            }
            div {
                inviteAppSelect(inviteApps, id = "field-invite-app", emptyLabel = EnglishStrings.INVITE_APP_NONE)
                div("edit-row__hint") { +EnglishStrings.INVITE_APP_HINT }
            }
        }
    }
    div {
        id = "passwordField"
        if (invite) style = "display:none;"
        createUserPasswordRow(workspace)
    }
}

private fun FlowContent.createUserPasswordRow(workspace: Tenant) {
    val policy = workspace.securityConfig
    createUserTextRow("field-password", "password", EnglishStrings.PASSWORD, "", type = InputType.password) {
        placeholder = EnglishStrings.passwordMinPlaceholder(policy.passwordMinLength)
        autoComplete = "new-password"
        attributes["data-pw-min-length"] = policy.passwordMinLength.toString()
        if (policy.passwordRequireUppercase) attributes["data-pw-require-upper"] = "true"
        if (policy.passwordRequireNumber) attributes["data-pw-require-number"] = "true"
        if (policy.passwordRequireSpecial) attributes["data-pw-require-special"] = "true"
    }
}

internal fun userAttributeFormPageImpl(
    workspace: Tenant,
    user: User,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    existingKey: String? = null,
    prefillKey: String = "",
    prefillValue: String = "",
    error: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        val userIdValue = user.id?.value ?: 0
        val isEdit = existingKey != null

        adminShell(
            pageTitle = "${if (isEdit) "Edit attribute" else "Create attribute"} · ${user.username}",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "users",
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    "Users" to "/admin/workspaces/$slug/users",
                    user.username to "/admin/workspaces/$slug/users/$userIdValue",
                    title = if (isEdit) "Edit attribute" else "Create attribute",
                    subtitleContent = {
                        +"Attribute values are stored as strings. They appear in JWTs only when a "
                        +"claim mapper is configured for the key."
                    },
                    sticky = true,
                    actions = {
                        if (isEdit) {
                            saveBarActions("attribute-form", saved = false)
                        } else {
                            button(type = ButtonType.submit, classes = "btn btn--primary") {
                                attributes["form"] = "attribute-form"
                                +"Create attribute"
                            }
                        }
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                div("ov-card") {
                    h2("ov-card__section-label") { +"Attribute details" }
                    form(
                        action =
                            if (isEdit) {
                                "/admin/workspaces/$slug/users/$userIdValue/attributes/" +
                                    encodeUriComponent(existingKey)
                            } else {
                                "/admin/workspaces/$slug/users/$userIdValue/attributes"
                            },
                        method = FormMethod.post,
                        encType = FormEncType.applicationXWwwFormUrlEncoded,
                    ) {
                        id = "attribute-form"
                        if (isEdit) attributes["data-dirty-form"] = ""

                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-key"
                                +"Key"
                            }
                            div {
                                input(type = InputType.text, name = "key") {
                                    this.id = "field-key"
                                    classes = setOf("edit-row__field")
                                    required = true
                                    maxLength = "64"
                                    placeholder = "department"
                                    value = prefillKey
                                    if (isEdit) readonly = true
                                }
                                div("edit-row__hint") {
                                    +"Any string key. Common examples: department, tier, region, employee_id. "
                                    +"Keys are opaque to KotAuth."
                                }
                            }
                        }

                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-value"
                                +"Value"
                            }
                            div {
                                textArea {
                                    this.id = "field-value"
                                    classes = setOf("edit-row__field")
                                    name = "value"
                                    rows = "3"
                                    attributes["maxlength"] = "1024"
                                    placeholder = "e.g. engineering, premium, us-east-1"
                                    +prefillValue
                                }
                                div("edit-row__hint") {
                                    +"Stored as plain text (max 1024 characters). Callers serialize their own types."
                                }
                            }
                        }
                    }
                }
            }
        }
    }

internal fun encodeUriComponent(input: String): String =
    java.net.URLEncoder.encode(input, "UTF-8").replace("+", "%20")

internal fun FlowContent.inviteAppSelect(
    apps: List<Application>,
    id: String,
    emptyLabel: String,
) {
    select {
        classes = setOf("edit-row__field", "edit-row__field--select")
        this.id = id
        name = "invite_client_id"
        attributes["aria-label"] = EnglishStrings.INVITE_APP_LABEL
        option {
            value = ""
            +emptyLabel
        }
        apps.forEach { app ->
            option {
                value = app.clientId
                +app.name
            }
        }
    }
}
