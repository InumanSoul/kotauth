package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.Role
import com.kauth.domain.model.Tenant
import com.kauth.domain.service.ConsentService
import kotlinx.html.*

/** Everything the application detail page shows. */
data class ApplicationDetailPage(
    val workspace: Tenant,
    val application: Application,
    val allWorkspaces: List<WorkspaceStub>,
    val loggedInAs: String,
    /** The client secret just issued, shown once. */
    val newSecret: String? = null,
    val defaultRoles: List<Role> = emptyList(),
    // Tenant-scoped + this app's client-scoped roles, minus those already set.
    val availableDefaultRoles: List<Role> = emptyList(),
    // Null when the resource-server feature is disabled: the card is left out.
    val authorizedApis: List<ResourceServer>? = null,
    /** Why an inline redirect URI change was refused, and the URI typed, kept in the input. */
    val redirectUriError: String? = null,
    val redirectUriDraft: String? = null,
    /** Why the application can't be deleted; the menu item is disabled with it. */
    val deleteRefusal: String? = null,
) {
    val slug: String get() = workspace.slug
    val base: String get() = "/admin/workspaces/${workspace.slug}/applications/${application.clientId}"
    val interactive: Boolean get() = GrantType.AUTHORIZATION_CODE in application.grantTypes
}

/** The typed-confirmation page for deleting an application. */
data class ApplicationDeletePage(
    val workspace: Tenant,
    val application: Application,
    val allWorkspaces: List<WorkspaceStub>,
    val loggedInAs: String,
    val error: String? = null,
    val refusal: String? = null,
    val typed: String = "",
) {
    val base: String get() = "/admin/workspaces/${workspace.slug}/applications/${application.clientId}"
}

internal fun applicationDetailPageView(page: ApplicationDetailPage): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "${page.application.name} · ${page.workspace.displayName}",
            activeRail = Rail.APPS,
            allWorkspaces = page.allWorkspaces,
            workspaceName = page.workspace.displayName,
            workspaceSlug = page.slug,
            workspaceLogoUrl = page.workspace.theme.logoUrl,
            activeAppSection = "applications",
            loggedInAs = page.loggedInAs,
        ) {
            pageBody(PageKind.WIDE) {
                applicationDetailHeader(page)
                div("detail-columns") {
                    div("detail-columns__main") {
                        applicationOverviewCard(page)
                        if (page.interactive) redirectUrisCard(page)
                    }
                    div("detail-columns__aside") {
                        clientSecretCard(page)
                        page.authorizedApis?.let { authorizedApisCard(page, it) }
                        if (page.interactive) {
                            launcherCard(page)
                            signInPageCard(page)
                            defaultRolesCard(page)
                        }
                    }
                }
            }
        }
    }

// ─── Header ─────────────────────────────────────────────────────────────────

private fun DIV.applicationDetailHeader(page: ApplicationDetailPage) {
    val app = page.application
    adminPage(
        "Workspaces" to "/admin",
        page.slug to "/admin/workspaces/${page.slug}",
        EnglishStrings.ADMIN_NAV_APPLICATIONS to "/admin/workspaces/${page.slug}/applications",
        title = app.name,
        titleSuffix = {
            if (app.enabled) {
                span("badge badge--active") {
                    span("badge__dot") {}
                    +EnglishStrings.APP_STATUS_ACTIVE
                }
            } else {
                span("badge badge--warn") { +EnglishStrings.APP_STATUS_DISABLED }
            }
        },
        subtitleContent = {
            span("app-header__handle") { +"${app.clientId} · ${app.accessType.value.replace('_', '-')}" }
        },
        actions = {
            loginPreviewUrl(page.slug, app)?.let { ghostLinkExternal(it, EnglishStrings.APP_OPEN_SIGN_IN) }
            a("${page.base}/edit", classes = "btn btn--ghost") { +EnglishStrings.APP_EDIT }
            dropdownMenu(EnglishStrings.APP_MORE_MENU) { applicationMoreItems(page) }
        },
    )
}

private fun MenuItems.applicationMoreItems(page: ApplicationDetailPage) {
    val app = page.application
    if (app.enabled) {
        post(
            "${page.base}/toggle",
            EnglishStrings.APP_DISABLE,
            hint = EnglishStrings.APP_DISABLE_HINT,
            confirm = EnglishStrings.APP_DISABLE_CONFIRM.replace("{app}", app.name),
        )
    } else {
        post("${page.base}/toggle", EnglishStrings.APP_ENABLE, hint = EnglishStrings.APP_ENABLE_HINT)
    }
    divider()
    link(
        "${page.base}/delete",
        EnglishStrings.APP_DELETE_MENU,
        danger = true,
        disabledReason = page.deleteRefusal,
    )
}

// ─── Overview ───────────────────────────────────────────────────────────────

private fun DIV.applicationOverviewCard(page: ApplicationDetailPage) {
    val app = page.application
    div("ov-card") {
        id = "overview"
        detailCardHead(EnglishStrings.APP_OVERVIEW)
        ovRowMono(EnglishStrings.APP_CLIENT_ID, app.clientId, copyable = true)
        if (app.description.isNullOrBlank()) {
            ovRowMuted(EnglishStrings.APP_DESCRIPTION, EnglishStrings.APP_NO_DESCRIPTION)
        } else {
            ovRowText(EnglishStrings.APP_DESCRIPTION, app.description)
        }
        ovRow(EnglishStrings.APP_ACCESS_TYPE) {
            val (label, meaning) = accessTypeText(app.accessType)
            +label
            span("ov-card__value--muted") { +meaning }
        }
        ovRow(EnglishStrings.GRANT_TYPES_LABEL) { grantTypeBadges(app) }
        if (!page.interactive) {
            ovRowMuted(EnglishStrings.APP_SIGN_IN_LABEL, EnglishStrings.APP_NO_INTERACTIVE_SIGN_IN)
        }
        if (page.interactive && !ConsentService.isBuiltIn(app.clientId)) {
            ovRowText(
                EnglishStrings.APP_CONSENT_SCREEN,
                if (app.consentRequired) EnglishStrings.APP_CONSENT_SHOWN else EnglishStrings.APP_CONSENT_NOT_SHOWN,
            )
        }
        tokenLifetimesRow(page)
    }
}

private fun accessTypeText(accessType: AccessType): Pair<String, String> =
    when (accessType) {
        AccessType.PUBLIC -> EnglishStrings.APP_ACCESS_PUBLIC to EnglishStrings.APP_ACCESS_PUBLIC_MEANING
        AccessType.CONFIDENTIAL -> EnglishStrings.APP_ACCESS_CONFIDENTIAL to EnglishStrings.APP_ACCESS_CONFIDENTIAL_MEANING
        AccessType.BEARER_ONLY -> EnglishStrings.APP_ACCESS_BEARER_ONLY to EnglishStrings.APP_ACCESS_BEARER_ONLY_MEANING
    }

private fun DIV.grantTypeBadges(app: Application) {
    if (app.grantTypes.isEmpty()) {
        span("ov-card__value--muted") { +EnglishStrings.APP_GRANT_TYPES_NONE }
        return
    }
    div("badge-row") {
        app.grantTypes.forEach { grant -> span("badge badge--muted") { +grant.label } }
    }
}

private fun DIV.tokenLifetimesRow(page: ApplicationDetailPage) {
    val own = page.application.tokenExpiryOverride
    val access = readableDuration(own?.toLong() ?: page.workspace.tokenExpirySeconds)
    val refresh = readableDuration(page.workspace.refreshTokenExpirySeconds)
    ovRow(EnglishStrings.APP_TOKEN_LIFETIMES) {
        a("/admin/workspaces/${page.slug}/settings", classes = "app-lifetimes__source") {
            +if (own != null) EnglishStrings.APP_TOKEN_LIFETIMES_OWN else EnglishStrings.APP_TOKEN_LIFETIMES_WORKSPACE
        }
        span("ov-card__value--muted") {
            +EnglishStrings.APP_TOKEN_LIFETIMES_DETAIL.replace("{access}", access).replace("{refresh}", refresh)
        }
    }
}

/** A lifetime in the largest whole unit it divides into: "2 hours", "90 minutes", "45 seconds". */
internal fun readableDuration(seconds: Long): String {
    val units =
        listOf(
            86_400L to (EnglishStrings.DURATION_DAY to EnglishStrings.DURATION_DAYS),
            3_600L to (EnglishStrings.DURATION_HOUR to EnglishStrings.DURATION_HOURS),
            60L to (EnglishStrings.DURATION_MINUTE to EnglishStrings.DURATION_MINUTES),
        )
    val (size, names) =
        units.firstOrNull { (size, _) -> seconds >= size && seconds % size == 0L }
            ?: (1L to (EnglishStrings.DURATION_SECOND to EnglishStrings.DURATION_SECONDS))
    val count = seconds / size
    return if (count == 1L) names.first else names.second.replace("{n}", count.toString())
}

// ─── Redirect URIs ──────────────────────────────────────────────────────────

private fun DIV.redirectUrisCard(page: ApplicationDetailPage) {
    val uris = page.application.redirectUris
    div("ov-card") {
        id = "redirect-uris"
        detailCardHead(EnglishStrings.APP_REDIRECT_URIS, uris.size, EnglishStrings.APP_REDIRECT_URIS_HINT)
        if (uris.isEmpty()) {
            p("detail-card__empty detail-card__empty--warn") {
                attributes["role"] = "alert"
                +EnglishStrings.EMPTY_REDIRECT_URIS
            }
        } else {
            div { uris.forEach { redirectUriRow(page, it) } }
        }
        redirectUriAddForm(page)
    }
}

private fun DIV.redirectUriRow(
    page: ApplicationDetailPage,
    uri: String,
) {
    div("detail-list__row") {
        span("detail-list__name detail-list__name--mono app-uri") { +uri }
        form(action = "${page.base}/redirect-uris/remove", method = FormMethod.post, classes = "inline-form") {
            input(type = InputType.hidden, name = "uri") { value = uri }
            button(type = ButtonType.submit, classes = "btn btn--danger-text btn--sm") {
                attributes["data-confirm"] = EnglishStrings.APP_REDIRECT_URI_REMOVE_CONFIRM.replace("{uri}", uri)
                attributes["aria-label"] = "${EnglishStrings.APP_REDIRECT_URI_REMOVE} $uri"
                +EnglishStrings.APP_REDIRECT_URI_REMOVE
            }
        }
    }
}

private fun DIV.redirectUriAddForm(page: ApplicationDetailPage) {
    val error = page.redirectUriError
    div("detail-card__foot") {
        form(action = "${page.base}/redirect-uris", method = FormMethod.post, classes = "detail-add") {
            input(type = InputType.text, name = "uri") {
                id = "redirect-uri-input"
                classes = setOf("edit-row__field", "edit-row__field--mono")
                attributes["inputmode"] = "url"
                attributes["autocomplete"] = "off"
                attributes["aria-label"] = EnglishStrings.APP_REDIRECT_URI_INPUT_LABEL
                attributes["aria-describedby"] = if (error != null) "redirect-uri-error" else "redirect-uri-hint"
                if (error != null) attributes["aria-invalid"] = "true"
                required = true
                placeholder = EnglishStrings.APP_REDIRECT_URI_PLACEHOLDER
                value = page.redirectUriDraft.orEmpty()
            }
            button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") { +EnglishStrings.APP_REDIRECT_URI_ADD }
        }
    }
    if (error != null) {
        p("detail-card__note detail-card__note--error") {
            id = "redirect-uri-error"
            attributes["role"] = "alert"
            +error
        }
    }
    p("detail-card__note") {
        id = "redirect-uri-hint"
        +EnglishStrings.APP_REDIRECT_URI_HINT
    }
}

// ─── Client secret ──────────────────────────────────────────────────────────

private fun DIV.clientSecretCard(page: ApplicationDetailPage) {
    val app = page.application
    div("ov-card secret-card") {
        id = "client-secret"
        detailCardHead(EnglishStrings.APP_SECRET_TITLE)
        when (app.accessType) {
            AccessType.PUBLIC -> p("detail-card__empty") { +EnglishStrings.APP_SECRET_NONE_PUBLIC }
            AccessType.BEARER_ONLY -> p("detail-card__empty") { +EnglishStrings.APP_SECRET_NONE_BEARER_ONLY }
            AccessType.CONFIDENTIAL -> {
                regenerateDisclosure(page)
                val secret = page.newSecret
                if (secret != null) newSecretBlock(secret) else maskedSecret()
            }
        }
    }
}

// A disclosure, so the confirmation works without JS. Its summary sits in the card head (CSS).
private fun DIV.regenerateDisclosure(page: ApplicationDetailPage) {
    details("secret-regen") {
        summary("secret-regen__toggle") { +EnglishStrings.APP_SECRET_REGENERATE }
        div("secret-regen__panel") {
            attributes["role"] = "alertdialog"
            attributes["aria-label"] = EnglishStrings.APP_SECRET_REGENERATE_SUBMIT
            p("secret-regen__warning") { +EnglishStrings.APP_SECRET_REGENERATE_WARNING }
            form(action = "${page.base}/regenerate-secret", method = FormMethod.post, classes = "secret-regen__actions") {
                a(page.base, classes = "btn btn--ghost btn--sm") { +EnglishStrings.APP_SECRET_CANCEL }
                button(type = ButtonType.submit, classes = "btn btn--danger btn--sm") {
                    +EnglishStrings.APP_SECRET_REGENERATE_SUBMIT
                }
            }
        }
    }
}

private fun DIV.maskedSecret() {
    p("detail-card__body secret-card__masked") {
        span("secret-card__dots") {
            attributes["aria-label"] = EnglishStrings.APP_SECRET_MASKED_LABEL
            +"••••••••••••••••"
        }
    }
}

private fun DIV.newSecretBlock(secret: String) {
    div("secret-card__new") {
        attributes["role"] = "status"
        span("secret-card__new-label") { +EnglishStrings.APP_SECRET_NEW_LABEL }
        div("copy-field") {
            span("copy-field__value") { +secret }
            button(type = ButtonType.button) {
                classes = setOf("copy-field__btn")
                attributes["data-copy"] = secret
                title = "Copy"
                inlineSvgIcon("copy", "Copy")
            }
        }
        p("secret-card__warning") { +EnglishStrings.APP_SECRET_SHOWN_ONCE }
    }
}

// ─── Authorized APIs ────────────────────────────────────────────────────────

private fun DIV.authorizedApisCard(
    page: ApplicationDetailPage,
    authorizedApis: List<ResourceServer>,
) {
    div("ov-card") {
        id = "authorized-apis"
        detailCardHead(EnglishStrings.AUTHORIZED_APIS_CARD_TITLE) {
            a("${page.base}/authorized-apis", classes = "btn btn--ghost btn--sm") {
                +EnglishStrings.AUTHORIZED_APIS_CARD_ACTION
            }
        }
        if (authorizedApis.isEmpty()) {
            emptyLine("${EnglishStrings.AUTHORIZED_APIS_CARD_EMPTY_TITLE}. ${EnglishStrings.AUTHORIZED_APIS_CARD_EMPTY}")
            return@div
        }
        div {
            authorizedApis.forEach { rs ->
                div("detail-list__row") {
                    div("detail-list__main") {
                        span("detail-list__name") { +rs.name }
                        span("detail-list__meta detail-list__name--mono") { +rs.identifier }
                    }
                }
            }
        }
    }
}

// ─── Launcher ───────────────────────────────────────────────────────────────

private fun DIV.launcherCard(page: ApplicationDetailPage) {
    val app = page.application
    div("ov-card") {
        id = "launcher"
        detailCardHead(EnglishStrings.APP_LAUNCHER) {
            a("${page.base}/edit#launcher", classes = "btn btn--ghost btn--sm") { +EnglishStrings.APP_LAUNCHER_CONFIGURE }
        }
        val launcherUrl = app.launcherUrl
        if (launcherUrl.isNullOrBlank()) {
            emptyLine(EnglishStrings.EMPTY_LAUNCHER)
            return@div
        }
        ovRowMono(EnglishStrings.APP_LAUNCHER_URL, launcherUrl, copyable = true)
        val iconUrl = app.iconUrl
        if (iconUrl.isNullOrBlank()) {
            ovRowMuted(EnglishStrings.APP_LAUNCHER_ICON, EnglishStrings.APP_LAUNCHER_ICON_FALLBACK)
        } else {
            ovRowMono(EnglishStrings.APP_LAUNCHER_ICON, iconUrl, copyable = true)
        }
        ovRowText(
            EnglishStrings.APP_LAUNCHER_VISIBILITY,
            if (app.launcherVisible) EnglishStrings.APP_LAUNCHER_VISIBLE else EnglishStrings.APP_LAUNCHER_HIDDEN,
        )
        ovRowText(EnglishStrings.APP_LAUNCHER_ORDER, app.launcherDisplayOrder.toString())
    }
}

// ─── Sign-in page ───────────────────────────────────────────────────────────

private fun DIV.signInPageCard(page: ApplicationDetailPage) {
    val app = page.application
    val ownBranding = !app.loginTagline.isNullOrBlank() || !app.brandColor.isNullOrBlank()
    div("ov-card") {
        id = "sign-in-page"
        detailCardHead(EnglishStrings.APP_SIGN_IN_PAGE) {
            a("${page.base}/edit#sign-in-page", classes = "btn btn--ghost btn--sm") {
                +EnglishStrings.APP_SIGN_IN_PAGE_CUSTOMIZE
            }
        }
        p("detail-card__body") {
            +if (ownBranding) EnglishStrings.APP_SIGN_IN_PAGE_OWN else EnglishStrings.APP_SIGN_IN_PAGE_WORKSPACE_BEFORE
            a("/admin/workspaces/${page.slug}/settings/branding") { +EnglishStrings.APP_SIGN_IN_PAGE_WORKSPACE_LINK }
            +EnglishStrings.APP_SIGN_IN_PAGE_WORKSPACE_AFTER
        }
    }
}

// ─── Default roles ──────────────────────────────────────────────────────────

private fun DIV.defaultRolesCard(page: ApplicationDetailPage) {
    div("ov-card") {
        id = "default-roles"
        detailCardHead(EnglishStrings.APP_DEFAULT_ROLES, hint = EnglishStrings.APP_DEFAULT_ROLES_HINT)
        if (page.defaultRoles.isEmpty()) {
            p("detail-card__empty") { +EnglishStrings.APP_DEFAULT_ROLES_EMPTY }
        } else {
            div { page.defaultRoles.forEach { defaultRoleRow(page, it) } }
        }
        if (page.availableDefaultRoles.isNotEmpty()) defaultRoleAddForm(page)
    }
}

private fun DIV.defaultRoleRow(
    page: ApplicationDetailPage,
    role: Role,
) {
    div("detail-list__row") {
        span("detail-list__name") { +role.name }
        form(action = "${page.base}/default-roles/remove", method = FormMethod.post, classes = "inline-form") {
            input(type = InputType.hidden, name = "roleId") { value = role.id?.value.toString() }
            button(type = ButtonType.submit, classes = "btn btn--danger-text btn--sm") {
                +EnglishStrings.APP_DEFAULT_ROLES_REMOVE
            }
        }
    }
}

private fun DIV.defaultRoleAddForm(page: ApplicationDetailPage) {
    div("detail-card__foot") {
        form(action = "${page.base}/default-roles", method = FormMethod.post, classes = "detail-add") {
            select("edit-row__field edit-row__field--select") {
                name = "roleId"
                required = true
                attributes["aria-label"] = EnglishStrings.APP_DEFAULT_ROLE_SELECT_LABEL
                option {
                    value = ""
                    disabled = true
                    selected = true
                    +EnglishStrings.APP_DEFAULT_ROLE_PLACEHOLDER
                }
                page.availableDefaultRoles.forEach { role ->
                    option {
                        value = role.id?.value.toString()
                        +role.name
                    }
                }
            }
            button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") { +EnglishStrings.APP_DEFAULT_ROLES_ADD }
        }
    }
}

// ─── Delete ─────────────────────────────────────────────────────────────────

internal fun applicationDeletePageView(page: ApplicationDeletePage): HTML.() -> Unit =
    {
        val app = page.application
        val slug = page.workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.APP_DELETE_TITLE} · ${app.name}",
            activeRail = Rail.APPS,
            allWorkspaces = page.allWorkspaces,
            workspaceName = page.workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = page.workspace.theme.logoUrl,
            activeAppSection = "applications",
            loggedInAs = page.loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_NAV_APPLICATIONS to "/admin/workspaces/$slug/applications",
                    app.name to page.base,
                    title = EnglishStrings.APP_DELETE_TITLE,
                    subtitle = EnglishStrings.APP_DELETE_INTRO.replace("{app}", app.name),
                )
                page.error?.let { errorNotice(it) }
                page.refusal?.let { errorNotice(it) }
                applicationDeleteCard(page)
            }
        }
    }

private fun DIV.applicationDeleteCard(page: ApplicationDeletePage) {
    val clientId = page.application.clientId
    div("ov-card danger-zone") {
        ul("app-delete__effects") {
            li { +EnglishStrings.APP_DELETE_EFFECT_REFUSED }
            li { +EnglishStrings.APP_DELETE_EFFECT_TOKENS }
            li { +EnglishStrings.APP_DELETE_EFFECT_CLIENT_ID }
            li { +EnglishStrings.APP_DELETE_EFFECT_AUDIT }
        }
        if (page.refusal != null) return@div
        form(action = "${page.base}/delete", method = FormMethod.post, classes = "app-delete__form") {
            label("app-delete__label") {
                htmlFor = "field-confirmClientId"
                +EnglishStrings.APP_DELETE_CONFIRM_LABEL.replace("{clientId}", clientId)
            }
            input(type = InputType.text, name = "confirmClientId") {
                id = "field-confirmClientId"
                classes = setOf("edit-row__field", "edit-row__field--mono")
                attributes["pattern"] = escapeForHtmlPattern(clientId)
                attributes["autocomplete"] = "off"
                attributes["data-confirm-slug"] = clientId
                attributes["data-confirm-target"] = "#app-delete-button"
                if (page.error != null) attributes["aria-invalid"] = "true"
                required = true
                placeholder = clientId
                value = page.typed
            }
            div("app-delete__actions") {
                a(page.base, classes = "btn btn--ghost") { +EnglishStrings.APP_DELETE_CANCEL }
                button(type = ButtonType.submit, classes = "btn btn--danger") {
                    id = "app-delete-button"
                    +EnglishStrings.APP_DELETE_BUTTON
                }
            }
        }
    }
}
