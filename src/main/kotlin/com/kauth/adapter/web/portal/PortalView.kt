package com.kauth.adapter.web.portal

import com.kauth.adapter.web.auth.passwordHintText
import com.kauth.adapter.web.auth.passwordToggle
import kotlinx.html.FlowContent
import com.kauth.domain.model.NameFormat
import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.JsIntegrity
import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.demoBanner
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.adapter.web.providerIconName
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.Application
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.SocialAccount
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.WebAuthnCredential
import kotlinx.html.*

/** What the MFA page's recovery codes card shows: codes [left], and which factor can confirm a new set. */
data class RecoveryCodesCard(
    val left: Int,
    val byCode: Boolean,
    val byPasskey: Boolean,
)

sealed class PortalNavItem {
    data class Leaf(
        val activeKey: String,
        val labelKey: String,
        val href: (slug: String) -> String,
    ) : PortalNavItem()

    data class Group(
        val activeKeyPrefix: String,
        val labelKey: String,
        val children: List<Leaf>,
    ) : PortalNavItem()
}

/**
 * Self-service portal HTML views.
 *
 * Theme tokens (--color-accent, --color-text, etc.) are injected at runtime by
 * TenantTheme.toCssVars() before the portal CSS bundle is linked.
 *
 * Layout variants (selected per-tenant via PortalConfig.layout):
 *   SIDEBAR  — fixed 220px sidebar left, scrollable centered content right
 *   CENTERED — sticky topbar with horizontal tab strip, content below
 *
 * Login / MFA-challenge pages always use the auth card layout (kotauth-auth.css).
 */
object PortalView {
    private val portalNavItems: List<PortalNavItem> = listOf(
        PortalNavItem.Leaf(
            activeKey = "launcher",
            labelKey = "LAUNCHER_NAV",
            href = { slug -> "/t/$slug/launcher" },
        ),
        PortalNavItem.Leaf(
            activeKey = "profile",
            labelKey = "PORTAL_NAV_PROFILE",
            href = { slug -> "/t/$slug/account/profile" },
        ),
        PortalNavItem.Group(
            activeKeyPrefix = "security",
            labelKey = "PORTAL_NAV_SECURITY",
            children = listOf(
                PortalNavItem.Leaf(
                    activeKey = "security/mfa",
                    labelKey = "PORTAL_NAV_MFA",
                    href = { slug -> "/t/$slug/account/mfa" },
                ),
                PortalNavItem.Leaf(
                    activeKey = "security/passkeys",
                    labelKey = "PORTAL_NAV_PASSKEYS",
                    href = { slug -> "/t/$slug/account/passkeys" },
                ),
                PortalNavItem.Leaf(
                    activeKey = "security/sessions",
                    labelKey = "PORTAL_NAV_SESSIONS",
                    href = { slug -> "/t/$slug/account/sessions" },
                ),
                PortalNavItem.Leaf(
                    activeKey = "security/apps",
                    labelKey = "PORTAL_NAV_APP_ACCESS",
                    href = { slug -> "/t/$slug/account/apps" },
                ),
            ),
        ),
    )

    // =========================================================================
    // Portal login — matches AuthView card layout exactly
    // =========================================================================

    fun loginPage(
        slug: String,
        ctx: ViewContext,
        error: String?,
        loginIdentifierMode: LoginIdentifierMode,
    ): HTML.() -> Unit =
        {
            head { authPageHead("${ctx.workspaceName} | ${ctx.t("PORTAL_LOGIN_SUBMIT")}", ctx.theme) }
            body {
                demoBanner()
                div("brand") {
                    div("brand-name") { +ctx.workspaceName }
                }
                div("card") {
                    h1("card-title") { +ctx.t("PORTAL_LOGIN_TITLE") }
                    p("card-subtitle") { +ctx.t("PORTAL_LOGIN_SUBTITLE") }

                    if (!error.isNullOrBlank()) {
                        div("alert alert-error") { +error }
                    }

                    form(
                        action = "/t/$slug/account/login",
                        encType = FormEncType.applicationXWwwFormUrlEncoded,
                        method = FormMethod.post,
                    ) {
                        val identifierLabel =
                            when (loginIdentifierMode) {
                                LoginIdentifierMode.USERNAME -> ctx.t("PORTAL_LOGIN_USERNAME")
                                LoginIdentifierMode.EMAIL -> ctx.t("LOGIN_IDENTIFIER_EMAIL")
                                LoginIdentifierMode.EITHER -> ctx.t("LOGIN_IDENTIFIER_EITHER")
                            }
                        val identifierPlaceholder =
                            when (loginIdentifierMode) {
                                LoginIdentifierMode.USERNAME -> ctx.t("PORTAL_LOGIN_USERNAME_PLACEHOLDER")
                                LoginIdentifierMode.EMAIL -> ctx.t("LOGIN_IDENTIFIER_EMAIL_PLACEHOLDER")
                                LoginIdentifierMode.EITHER -> ctx.t("LOGIN_IDENTIFIER_EITHER_PLACEHOLDER")
                            }
                        // EITHER stays type=text: type=email would let native validation
                        // block a legitimate username from being submitted at all.
                        val identifierType =
                            if (loginIdentifierMode == LoginIdentifierMode.EMAIL) InputType.email else InputType.text
                        val autocompleteBase =
                            if (loginIdentifierMode == LoginIdentifierMode.EMAIL) "email" else "username"
                        div("field") {
                            label {
                                htmlFor = "username"
                                +identifierLabel
                            }
                            input(type = identifierType, name = "username") {
                                id = "username"
                                placeholder = identifierPlaceholder
                                attributes["autocomplete"] = autocompleteBase
                                if (loginIdentifierMode == LoginIdentifierMode.EMAIL) {
                                    attributes["inputmode"] = "email"
                                }
                                required = true
                                attributes["autofocus"] = "true"
                            }
                        }
                        div("field") {
                            label {
                                htmlFor = "password"
                                +ctx.t("PORTAL_LOGIN_PASSWORD")
                            }
                            input(type = InputType.password, name = "password") {
                                id = "password"
                                placeholder = ctx.t("PORTAL_LOGIN_PASSWORD_PLACEHOLDER")
                                attributes["autocomplete"] = "current-password"
                                required = true
                            }
                        }
                        button(type = ButtonType.submit, classes = "btn") { +ctx.t("PORTAL_LOGIN_SUBMIT") }
                    }

                    div("footer-link") {
                        a(href = "/t/$slug/forgot-password") { +ctx.t("PORTAL_LOGIN_FORGOT") }
                    }
                }
            }
        }

    // =========================================================================
    // Profile page
    // =========================================================================

    fun profilePage(
        slug: String,
        session: PortalSession,
        ctx: ViewContext,
        layout: PortalLayout = PortalLayout.SIDEBAR,
        successMsg: String?,
        errorMsg: String?,
        email: String = "",
        fullName: String = "",
        connectedAccounts: List<SocialAccount> = emptyList(),
        /** Under GIVEN_FAMILY the form asks for both parts; [fullName] stays in the header until saved. */
        nameFormat: NameFormat = NameFormat.FULL_NAME,
        givenName: String = "",
        familyName: String = "",
        /** EMAIL workspaces assign a username nobody chose, so the page doesn't show it. */
        showUsername: Boolean = true,
        /** Accounts the user can't disconnect, because each is their last way to sign in. */
        onlyWayIn: Set<ProviderKey> = emptySet(),
        canDisconnect: Boolean = false,
        /** Null when the workspace keeps usernames to administrators. */
        usernameChange: UsernameChangeState? = null,
    ): HTML.() -> Unit =
        {
            head { portalPageHead("${ctx.t("PORTAL_PROFILE_TITLE")} — ${ctx.workspaceName}", ctx.theme, layout) }
            body {
                if (successMsg != null) {
                    attributes["data-toast-msg"] = profileToast(successMsg, ctx)
                }
                portalShell(slug, ctx, session.account, "profile", layout) {
                    div(classes = "page-header") {
                        h1(classes = "page-header__title") { +ctx.t("PORTAL_PROFILE_TITLE") }
                        p(classes = "page-header__subtitle") { +ctx.t("PORTAL_PROFILE_SUBTITLE") }
                    }
                    if (!errorMsg.isNullOrBlank()) {
                        div(classes = "alert alert-error") { +errorMsg }
                    }

                    div(classes = "portal-section") {
                        profileIdentity(fullName, session.username.takeIf { showUsername })
                        div(classes = "portal-section__body") {
                            if (usernameChange != null) usernameChangeForm(slug, session, ctx, usernameChange)
                            form(
                                action = "/t/$slug/account/profile",
                                encType = FormEncType.applicationXWwwFormUrlEncoded,
                                method = FormMethod.post,
                                classes = "portal-form",
                            ) {
                                if (usernameChange == null && showUsername) readOnlyUsernameField(ctx, session)
                                div(classes = "edit-field") {
                                    label(classes = "edit-field__label") {
                                        htmlFor = "email"
                                        +ctx.t("PORTAL_PROFILE_EMAIL")
                                    }
                                    input(type = InputType.email, name = "email") {
                                        classes = setOf("edit-field__input")
                                        id = "email"
                                        value = email
                                        placeholder = "you@example.com"
                                        attributes["autocomplete"] = "email"
                                        required = true
                                    }
                                }
                                profileNameFields(ctx, nameFormat, fullName, givenName, familyName)
                                div(classes = "edit-actions") {
                                    button(type = ButtonType.submit, classes = "btn btn--primary") {
                                        +ctx.t("PORTAL_PROFILE_SAVE")
                                    }
                                }
                            }
                        }
                    }

                    // ── Connected social accounts ───────────────────────
                    div(classes = "portal-section") {
                        attributes["aria-labelledby"] = "connected-accounts-title"
                        div(classes = "portal-section__header") {
                            div(classes = "portal-section__header-left") {
                                span(classes = "portal-section__title") {
                                    id = "connected-accounts-title"
                                    +ctx.t("CONNECTED_ACCOUNTS_TITLE")
                                }
                                span(classes = "portal-section__subtitle") {
                                    +ctx.t("CONNECTED_ACCOUNTS_SUBTITLE")
                                }
                            }
                        }
                        if (connectedAccounts.isEmpty()) {
                            div(classes = "portal-section__body") {
                                p(classes = "portal-empty") {
                                    +ctx.t("CONNECTED_ACCOUNTS_EMPTY")
                                }
                            }
                        } else {
                            ul(classes = "social-accounts-list") {
                                attributes["aria-label"] = ctx.t("CONNECTED_ACCOUNTS_SUBTITLE")
                                for (account in connectedAccounts) {
                                    li(classes = "social-accounts-list__item") {
                                        div(classes = "social-accounts-list__provider") {
                                            span(classes = "social-accounts-list__icon") {
                                                inlineSvgIcon(
                                                    iconName = providerIconName(account.provider),
                                                    ariaLabel = EnglishStrings.providerDisplayName(account.provider),
                                                )
                                            }
                                            div(classes = "social-accounts-list__info") {
                                                span(classes = "social-accounts-list__name") {
                                                    +EnglishStrings.providerDisplayName(account.provider)
                                                }
                                                if (!account.providerEmail.isNullOrBlank()) {
                                                    span(classes = "social-accounts-list__email") {
                                                        +account.providerEmail
                                                    }
                                                }
                                            }
                                        }
                                        if (canDisconnect) {
                                            val blockedReason =
                                                when {
                                                    ctx.impersonation != null -> ctx.t("IMPERSONATION_DISABLED_TOOLTIP")
                                                    account.provider in onlyWayIn -> ctx.t("CONNECTED_ACCOUNTS_ONLY_WAY")
                                                    else -> null
                                                }
                                            if (blockedReason != null) {
                                                span(classes = "tooltip-wrap") {
                                                    attributes["data-tooltip"] = blockedReason
                                                    button(type = ButtonType.button, classes = "btn btn--ghost btn--sm") {
                                                        disabled = true
                                                        +ctx.t("CONNECTED_ACCOUNTS_DISCONNECT")
                                                    }
                                                }
                                            } else {
                                                form(
                                                    action =
                                                        "/t/$slug/account/connected-accounts/" +
                                                            "${account.provider.value}/disconnect",
                                                    method = FormMethod.post,
                                                ) {
                                                    button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") {
                                                        attributes["data-confirm"] =
                                                            ctx.t("CONNECTED_ACCOUNTS_DISCONNECT_CONFIRM")
                                                        +ctx.t("CONNECTED_ACCOUNTS_DISCONNECT")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    div(classes = "danger-zone") {
                        div(classes = "danger-zone__header") {
                            span(classes = "danger-zone__header-title") { +ctx.t("PORTAL_DANGER_ZONE") }
                        }
                        div(classes = "danger-zone__item") {
                            div(classes = "danger-zone__item-info") {
                                div(classes = "danger-zone__item-title") {
                                    +ctx.t("PORTAL_DELETE_ACCOUNT_TITLE")
                                }
                                div(classes = "danger-zone__item-desc") {
                                    +ctx.t("PORTAL_DELETE_ACCOUNT_DESC")
                                }
                            }
                            if (ctx.impersonation != null) {
                                span(classes = "tooltip-wrap") {
                                    attributes["data-tooltip"] = ctx.t("IMPERSONATION_DISABLED_TOOLTIP")
                                    button(
                                        type = ButtonType.button,
                                        classes = "btn btn--danger",
                                    ) {
                                        disabled = true
                                        +ctx.t("PORTAL_DELETE_ACCOUNT_BUTTON")
                                    }
                                }
                            } else {
                                button(
                                    type = ButtonType.button,
                                    classes = "btn btn--danger",
                                ) {
                                    attributes["data-action"] = "toggle-delete-confirm"
                                    +ctx.t("PORTAL_DELETE_ACCOUNT_BUTTON")
                                }
                            }
                        }
                        if (ctx.impersonation == null) {
                            div(classes = "confirm-block") {
                                id = "delete-confirm"
                                p(classes = "confirm-block__label") {
                                    +ctx.t("PORTAL_DELETE_CONFIRM_PREFIX")
                                    code { +session.account.name }
                                    +" to confirm deletion"
                                }
                                form(
                                    action = "/t/$slug/account/delete",
                                    method = FormMethod.post,
                                ) {
                                    div(classes = "confirm-block__row") {
                                        input(type = InputType.text, name = "confirm_username") {
                                            classes = setOf("confirm-block__input")
                                            placeholder = session.account.name
                                            required = true
                                            attributes["autocomplete"] = "off"
                                        }
                                        button(
                                            type = ButtonType.submit,
                                            classes = "btn btn--danger",
                                        ) { +ctx.t("PORTAL_DELETE_CONFIRM_BUTTON") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    // =========================================================================
    // Security page (change password only — sessions are on /account/sessions)
    // =========================================================================

    fun securityPage(
        slug: String,
        session: PortalSession,
        ctx: ViewContext,
        layout: PortalLayout = PortalLayout.SIDEBAR,
        errorMsg: String?,
        passwordPolicy: SecurityConfig = SecurityConfig(),
    ): HTML.() -> Unit =
        {
            head { portalPageHead("${ctx.t("PORTAL_SECURITY_TITLE")} — ${ctx.workspaceName}", ctx.theme, layout) }
            body {
                portalShell(slug, ctx, session.account, "security/change-password", layout) {
                    div(classes = "page-header") {
                        h1(classes = "page-header__title") { +ctx.t("PORTAL_SECURITY_CHANGE_PASSWORD") }
                        p(classes = "page-header__subtitle") { +ctx.t("PORTAL_CHANGE_PASSWORD_SUBTITLE") }
                    }
                    if (!errorMsg.isNullOrBlank()) {
                        div(classes = "alert alert-error") { +errorMsg }
                    }

                    div(classes = "portal-section") {
                        div(classes = "portal-section__header") {
                            div(classes = "portal-section__header-left") {
                                span(classes = "portal-section__title") {
                                    +ctx.t("PORTAL_SECURITY_CHANGE_PASSWORD")
                                }
                            }
                        }
                        div(classes = "portal-section__body") {
                            form(
                                action = "/t/$slug/account/change-password",
                                encType = FormEncType.applicationXWwwFormUrlEncoded,
                                method = FormMethod.post,
                                classes = "portal-form",
                            ) {
                                div(classes = "edit-field") {
                                    label(classes = "edit-field__label") {
                                        htmlFor = "current_password"
                                        +ctx.t("PORTAL_SECURITY_CURRENT_PASSWORD")
                                    }
                                    input(type = InputType.password, name = "current_password") {
                                        classes = setOf("edit-field__input")
                                        id = "current_password"
                                        required = true
                                        attributes["autocomplete"] = "current-password"
                                    }
                                }
                                div(classes = "edit-field") {
                                    label(classes = "edit-field__label") {
                                        htmlFor = "new_password"
                                        +ctx.t("NEW_PASSWORD")
                                    }
                                    div(classes = "field__input-wrap") {
                                        input(type = InputType.password, name = "new_password") {
                                            classes = setOf("edit-field__input")
                                            id = "new_password"
                                            required = true
                                            attributes["autocomplete"] = "new-password"
                                            attributes["aria-describedby"] = "new_password-hint"
                                            attributes["data-pw-min-length"] = passwordPolicy.passwordMinLength.toString()
                                            if (passwordPolicy.passwordRequireUppercase) attributes["data-pw-require-upper"] = "true"
                                            if (passwordPolicy.passwordRequireNumber) attributes["data-pw-require-number"] = "true"
                                            if (passwordPolicy.passwordRequireSpecial) attributes["data-pw-require-special"] = "true"
                                        }
                                        passwordToggle(ctx, "new_password")
                                    }
                                    p(classes = "edit-field__hint") {
                                        id = "new_password-hint"
                                        +passwordHintText(ctx, passwordPolicy)
                                    }
                                }
                                div(classes = "edit-actions") {
                                    span(classes = "edit-actions__note") {
                                        +ctx.t("PORTAL_SECURITY_SIGNOUT_NOTE")
                                    }
                                    if (ctx.impersonation != null) {
                                        span(classes = "tooltip-wrap") {
                                            attributes["data-tooltip"] =
                                                ctx.t("IMPERSONATION_DISABLED_TOOLTIP")
                                            button(type = ButtonType.submit, classes = "btn btn--primary") {
                                                disabled = true
                                                +ctx.t("PORTAL_SECURITY_CHANGE_PASSWORD")
                                            }
                                        }
                                    } else {
                                        button(type = ButtonType.submit, classes = "btn btn--primary") {
                                            +ctx.t("PORTAL_SECURITY_CHANGE_PASSWORD")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    // =========================================================================
    // App launcher page
    // =========================================================================

    fun launcherPage(
        slug: String,
        session: PortalSession,
        ctx: ViewContext,
        layout: PortalLayout = PortalLayout.SIDEBAR,
        apps: List<Application>,
    ): HTML.() -> Unit = {
        head { portalPageHead("${ctx.t("LAUNCHER_PAGE_TITLE")} — ${ctx.workspaceName}", ctx.theme, layout) }
        body {
            portalShell(slug, ctx, session.account, "launcher", layout) {
                div(classes = "page-header") {
                    h1(classes = "page-header__title") { +ctx.t("LAUNCHER_PAGE_TITLE") }
                    p(classes = "page-header__subtitle") { +ctx.t("LAUNCHER_PAGE_SUBTITLE") }
                }

                if (apps.isEmpty()) {
                    div(classes = "launcher-empty") {
                        div(classes = "launcher-empty__title") { +ctx.t("LAUNCHER_EMPTY_TITLE") }
                        div(classes = "launcher-empty__body") { +ctx.t("LAUNCHER_EMPTY_BODY") }
                    }
                } else {
                    div(classes = "launcher-grid") {
                        apps.forEach { app -> launcherTile(app, ctx) }
                    }
                }
            }
        }
    }

    private fun FlowContent.launcherTile(
        app: Application,
        ctx: ViewContext,
    ) {
        val launcherUrl = app.launcherUrl ?: return
        a(href = launcherUrl, classes = "launcher-tile") {
            target = "_blank"
            attributes["rel"] = "noopener noreferrer"
            attributes["aria-label"] = "${app.name} — ${ctx.t("LAUNCHER_OPEN_IN_NEW_TAB")}"
            div(classes = "launcher-tile__icon") {
                if (!app.iconUrl.isNullOrBlank()) {
                    img(src = app.iconUrl, alt = "") {
                        attributes["onerror"] =
                            "this.replaceWith(Object.assign(document.createElement('span')," +
                            "{textContent:this.dataset.fallback}))"
                        attributes["data-fallback"] =
                            (app.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?")
                    }
                } else {
                    +(app.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?")
                }
            }
            div(classes = "launcher-tile__name") { +app.name }
        }
    }

    // =========================================================================
    // MFA management page
    //   mfaEnabled = false  →  setup flow (QR + recovery codes + verification)
    //   mfaEnabled = true   →  active state + disable option
    // =========================================================================

    fun mfaPage(
        slug: String,
        session: PortalSession,
        ctx: ViewContext,
        layout: PortalLayout = PortalLayout.SIDEBAR,
        mfaEnabled: Boolean,
        recoveryCodes: RecoveryCodesCard? = null,
        successMsg: String? = null,
        errorMsg: String? = null,
        noticeMsg: String? = null,
    ): HTML.() -> Unit = {
        head {
            portalPageHead("${ctx.t("PORTAL_NAV_MFA")} — ${ctx.workspaceName}", ctx.theme, layout)
        }
        body {
            attributes["data-tenant-slug"] = slug
            if (successMsg != null) {
                attributes["data-toast-msg"] = EnglishStrings.TOAST_MFA_SETUP
            }
            portalShell(slug, ctx, session.account, "security/mfa", layout) {
                div(classes = "page-header") {
                    h1(classes = "page-header__title") { +ctx.t("PORTAL_MFA_TITLE") }
                    p(classes = "page-header__subtitle") { +ctx.t("PORTAL_MFA_SUBTITLE") }
                }

                if (!noticeMsg.isNullOrBlank()) {
                    div(classes = "alert alert-warning") {
                        style = "font-size:14px; padding:12px 16px;"
                        +noticeMsg
                    }
                }
                if (!errorMsg.isNullOrBlank()) {
                    div(classes = "alert alert-error") { +errorMsg }
                }

                if (mfaEnabled) {
                    div(classes = "portal-section") {
                        div(classes = "portal-section__header") {
                            div {
                                div(classes = "portal-section__title") {
                                    +ctx.t("PORTAL_MFA_AUTHENTICATOR_APP")
                                }
                            }
                            span(classes = "badge badge--active") {
                                span(classes = "badge__dot") {}
                                +ctx.t("PORTAL_MFA_ACTIVE")
                            }
                        }
                        div(classes = "portal-section__body") {
                            p { +ctx.t("PORTAL_MFA_PROTECTING") }
                            p {
                                style = "margin-top:6px"
                                +ctx.t("PORTAL_MFA_SIGNIN_HINT")
                            }

                            div(classes = "divider") {}

                            div {
                                id = "disable-btn-row"
                                factorButton(ctx, "btn btn--danger") {
                                    attributes["data-action"] = "show-disable-confirm"
                                    +ctx.t("PORTAL_MFA_REMOVE")
                                }
                            }
                            div {
                                id = "disable-confirm"
                                style = "display:none"
                                div(classes = "alert-warning") {
                                    +ctx.t("PORTAL_MFA_REMOVE_WARNING")
                                }
                                div(classes = "mfa-action-row") {
                                    button(classes = "btn btn--danger") {
                                        id = "disable-btn"
                                        attributes["data-action"] = "disable-mfa"
                                        +ctx.t("PORTAL_MFA_REMOVE_CONFIRM")
                                    }
                                    button(classes = "btn btn--ghost") {
                                        attributes["data-action"] = "hide-disable-confirm"
                                        +ctx.t("PORTAL_MFA_CANCEL")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    div(classes = "portal-section") {
                        div(classes = "portal-section__header") {
                            div {
                                div(classes = "portal-section__title") {
                                    +ctx.t("PORTAL_MFA_AUTHENTICATOR_APP")
                                }
                            }
                            span(classes = "badge badge--warning") {
                                span(classes = "badge__dot") {}
                                +ctx.t("PORTAL_MFA_NOT_CONFIGURED")
                            }
                        }
                        div(classes = "portal-section__body") {
                            div {
                                id = "mfa-step-1"
                                p(classes = "form-hint") {
                                    +ctx.t("PORTAL_MFA_SETUP_INTRO")
                                }
                                div(classes = "compatible-apps") {
                                    p {
                                        +ctx.t("PORTAL_MFA_COMPATIBLE_APPS")
                                    }
                                    ul(classes = "compatible-apps__list") {
                                        span(classes = "compatible-apps__item") { +"Google Authenticator" }
                                        span(classes = "compatible-apps__item") { +"Authy" }
                                        span(classes = "compatible-apps__item") { +"Microsoft Authenticator" }
                                        span(classes = "compatible-apps__item") { +"1Password" }
                                        span(classes = "compatible-apps__item") { +"Bitwarden" }
                                    }
                                }
                                factorButton(ctx, "btn btn--primary") {
                                    id = "start-btn"
                                    attributes["data-action"] = "start-enrollment"
                                    +ctx.t("PORTAL_MFA_SETUP_BUTTON")
                                }
                                div(classes = "alert alert-error") {
                                    id = "enroll-error"
                                    style = "display:none;margin-top:14px"
                                }
                            }

                            div {
                                id = "mfa-step-2"
                                style = "display:none"

                                mfaStepHeading("1. ", ctx.t("PORTAL_MFA_STEP_SCAN"))
                                p(classes = "form-hint") {
                                    +ctx.t("PORTAL_MFA_SCAN_INSTRUCTION")
                                }
                                div(classes = "qr-container") { id = "qr-code" }
                                p(classes = "form-hint") {
                                    +ctx.t("PORTAL_MFA_MANUAL_KEY")
                                    span(classes = "mfa-secret-key") { id = "setup-key" }
                                }

                                div(classes = "divider") {}

                                div {
                                    id = "mfa-codes-step"
                                    mfaStepHeading("2. ", ctx.t("PORTAL_MFA_STEP_SAVE_CODES"))
                                    p {
                                        +ctx.t("PORTAL_MFA_RECOVERY_CODES_INTRO")
                                    }
                                    div(classes = "alert-warning") {
                                        +ctx.t("PORTAL_MFA_SAVE_CODES")
                                    }
                                    div(classes = "recovery-codes-grid") { id = "recovery-codes" }
                                    button(classes = "btn btn--ghost") {
                                        id = "copy-codes-btn"
                                        style = "margin-bottom: 4px;"
                                        attributes["data-action"] = "copy-codes"
                                        +ctx.t("PORTAL_MFA_COPY_CODES")
                                    }

                                    label(classes = "mfa-confirm-label") {
                                        input(type = InputType.checkBox) {
                                            id = "codes-saved"
                                            attributes["data-action"] = "codes-saved-toggle"
                                        }
                                        +" ${ctx.t("PORTAL_MFA_CODES_SAVED")}"
                                    }
                                }

                                div {
                                    id = "mfa-step-2b"
                                    style = "display:none"
                                    div(classes = "divider") {}
                                    mfaStepHeading("3. ", ctx.t("PORTAL_MFA_STEP_VERIFY"))
                                    p {
                                        +ctx.t("PORTAL_MFA_VERIFY_INSTRUCTION")
                                    }
                                    div(classes = "edit-field") {
                                        label(classes = "edit-field__label") {
                                            htmlFor = "totp-code"
                                            +ctx.t("PORTAL_MFA_VERIFICATION_CODE")
                                        }
                                        input(type = InputType.text, name = "code") {
                                            classes = setOf("edit-field__input", "edit-field__input--mono")
                                            id = "totp-code"
                                            placeholder = "000000"
                                            attributes["inputmode"] = "numeric"
                                            attributes["pattern"] = "[0-9]*"
                                            maxLength = "6"
                                            attributes["autocomplete"] = "one-time-code"
                                        }
                                    }
                                    div(classes = "alert alert-error") {
                                        id = "verify-error"
                                        style = "display:none"
                                    }
                                    button(classes = "btn btn--primary") {
                                        id = "verify-btn"
                                        attributes["data-action"] = "verify-enrollment"
                                        +ctx.t("PORTAL_MFA_CONFIRM_SETUP")
                                    }
                                }
                            }
                        }
                    }
                }

                // An impersonating admin never sees or replaces the user's codes.
                if (recoveryCodes != null && !session.isImpersonation) {
                    recoveryCodesSection(slug, ctx, recoveryCodes)
                    if (recoveryCodes.byPasskey) passkeysScript()
                }
            }
        }
    }

    /** A button that changes a sign-in factor; an impersonating admin sees it disabled, with the reason. */
    private fun FlowContent.factorButton(
        ctx: ViewContext,
        classes: String,
        content: BUTTON.() -> Unit,
    ) {
        if (ctx.impersonation == null) {
            button(classes = classes) { content() }
            return
        }
        span(classes = "tooltip-wrap") {
            attributes["data-tooltip"] = ctx.t("IMPERSONATION_DISABLED_TOOLTIP")
            button(classes = classes) {
                disabled = true
                content()
            }
        }
    }

    /** A setup step's heading. Its number is hidden when setup skips the recovery codes step. */
    private fun FlowContent.mfaStepHeading(
        number: String,
        title: String,
    ) {
        p(classes = "mfa-step-heading") {
            span(classes = "mfa-step-number") { +number }
            +title
        }
    }

    /** How many recovery codes are left, and a new set once the user confirms it's them again. */
    private fun FlowContent.recoveryCodesSection(
        slug: String,
        ctx: ViewContext,
        card: RecoveryCodesCard,
    ) {
        div(classes = "portal-section") {
            id = "recovery-codes-card"
            attributes["data-tenant-slug"] = slug
            attributes["data-error"] = ctx.t("PORTAL_RECOVERY_CODES_ERROR")
            attributes["data-rate-limited"] = ctx.t("MFA_ENROLL_TOO_MANY_ATTEMPTS")
            div(classes = "portal-section__header") {
                div(classes = "portal-section__title") { +ctx.t("PORTAL_RECOVERY_CODES_TITLE") }
            }
            div(classes = "portal-section__body") {
                div {
                    attributes["data-step"] = "summary"
                    p { +ctx.t("PORTAL_RECOVERY_CODES_LEFT", card.left) }
                    button(classes = "btn") {
                        type = ButtonType.button
                        attributes["data-recovery-action"] = "show"
                        +ctx.t("PORTAL_RECOVERY_CODES_GENERATE")
                    }
                }
                div {
                    attributes["data-step"] = "confirm"
                    hidden = true
                    div(classes = "alert-warning") { +ctx.t("PORTAL_RECOVERY_CODES_CONFIRM") }
                    if (card.byCode) {
                        div(classes = "edit-field") {
                            label(classes = "edit-field__label") {
                                htmlFor = "regen-code"
                                +ctx.t("PORTAL_MFA_VERIFICATION_CODE")
                            }
                            input(type = InputType.text, name = "code") {
                                classes = setOf("edit-field__input", "edit-field__input--mono")
                                id = "regen-code"
                                placeholder = "000000"
                                attributes["inputmode"] = "numeric"
                                attributes["pattern"] = "[0-9]*"
                                maxLength = "6"
                                attributes["autocomplete"] = "one-time-code"
                            }
                        }
                    }
                    div(classes = "alert alert-error") {
                        attributes["data-regen-error"] = ""
                        attributes["role"] = "alert"
                        hidden = true
                    }
                    div(classes = "mfa-action-row") {
                        if (card.byCode) {
                            button(classes = "btn btn--primary") {
                                type = ButtonType.button
                                attributes["data-recovery-action"] = "code"
                                +ctx.t("PORTAL_RECOVERY_CODES_GENERATE")
                            }
                        }
                        if (card.byPasskey) {
                            button(classes = if (card.byCode) "btn btn--ghost" else "btn btn--primary") {
                                type = ButtonType.button
                                attributes["data-recovery-action"] = "passkey"
                                +ctx.t("MFA_PASSKEY_BUTTON")
                            }
                        }
                        button(classes = "btn btn--ghost") {
                            type = ButtonType.button
                            attributes["data-recovery-action"] = "cancel"
                            +ctx.t("PORTAL_MFA_CANCEL")
                        }
                    }
                }
                newRecoveryCodesPanel(ctx) {
                    attributes["data-step"] = "codes"
                }
            }
        }
    }

    /** The one-time codes view of authenticator setup, filled by script and shown once. */
    private fun FlowContent.newRecoveryCodesPanel(
        ctx: ViewContext,
        intro: String? = null,
        identify: DIV.() -> Unit,
    ) {
        div {
            identify()
            hidden = true
            if (intro != null) p { +intro }
            div(classes = "alert-warning") { +ctx.t("PORTAL_MFA_SAVE_CODES") }
            div(classes = "recovery-codes-grid") { attributes["data-codes-list"] = "" }
            div(classes = "mfa-action-row") {
                button(classes = "btn btn--ghost") {
                    type = ButtonType.button
                    attributes["data-copy-codes"] = ""
                    attributes["data-copied-label"] = ctx.t("MFA_ENROLL_COPIED")
                    +ctx.t("PORTAL_MFA_COPY_CODES")
                }
                button(classes = "btn btn--primary") {
                    type = ButtonType.button
                    attributes["data-codes-done"] = ""
                    +ctx.t("PORTAL_RECOVERY_CODES_DONE")
                }
            }
        }
    }

    /** The passkey script with no page mode: its helpers only, for the recovery codes card. */
    private fun FlowContent.passkeysScript() {
        script(src = "/static/js/kotauth-passkeys.min.js?v=${AppInfo.assetVersion}") {
            attributes["defer"] = "true"
            JsIntegrity.passkeys?.let { attributes["integrity"] = it }
            attributes["crossorigin"] = "anonymous"
        }
    }

    // =========================================================================
    // Passkeys management page
    // =========================================================================

    fun passkeysPage(
        slug: String,
        session: PortalSession,
        ctx: ViewContext,
        layout: PortalLayout = PortalLayout.SIDEBAR,
        credentials: List<WebAuthnCredential>,
        recoveryCodesRevoked: Boolean = false,
    ): HTML.() -> Unit = {
        head {
            portalPageHead("${ctx.t("PORTAL_NAV_PASSKEYS")} — ${ctx.workspaceName}", ctx.theme, layout)
        }
        body {
            attributes["data-tenant-slug"] = slug
            portalShell(slug, ctx, session.account, "security/passkeys", layout) {
                div(classes = "page-header") {
                    h1(classes = "page-header__title") { +ctx.t("PORTAL_PASSKEYS_TITLE") }
                    p(classes = "page-header__subtitle") { +ctx.t("PORTAL_PASSKEYS_INTRO") }
                }

                if (recoveryCodesRevoked) {
                    div(classes = "alert alert-warning") {
                        id = "recovery-codes-revoked"
                        attributes["role"] = "status"
                        +"${ctx.t("PORTAL_PASSKEYS_CODES_REVOKED")} "
                        a(href = "/t/$slug/account/mfa#recovery-codes-card") {
                            +ctx.t("PORTAL_PASSKEYS_CODES_REVOKED_LINK")
                        }
                    }
                }

                div(classes = "portal-section") {
                    div(classes = "portal-section__header") {
                        div(classes = "portal-section__title") { +ctx.t("PORTAL_PASSKEYS_TITLE") }
                        factorButton(ctx, "btn btn--sm") {
                            id = "add-passkey-btn"
                            +ctx.t("PORTAL_PASSKEYS_ADD_BUTTON")
                        }
                    }
                    div(classes = "portal-section__body") {
                        div(classes = "alert alert-error") {
                            id = "passkey-error"
                            attributes["hidden"] = "hidden"
                            attributes["role"] = "alert"
                        }
                        if (credentials.isEmpty()) {
                            p(classes = "form-hint") { +ctx.t("PORTAL_PASSKEYS_EMPTY_STATE") }
                        } else {
                            div(classes = "passkey-list") {
                                credentials.forEach { cred ->
                                    div(classes = "passkey-row") {
                                        attributes["data-passkey-id"] = (cred.id ?: 0).toString()
                                        div(classes = "passkey-row__info") {
                                            span { +cred.name }
                                            div(classes = "passkey-row__meta") {
                                                span {
                                                    +"${ctx.t("PORTAL_PASSKEYS_ADDED_ON")}: "
                                                    +cred.createdAt.toString().substring(0, 10)
                                                }
                                                if (cred.lastUsedAt != null) {
                                                    span { +" · " }
                                                    span {
                                                        +"${ctx.t("PORTAL_PASSKEYS_LAST_USED")}: "
                                                        +cred.lastUsedAt.toString().substring(0, 10)
                                                    }
                                                }
                                            }
                                        }
                                        div(classes = "passkey-row__actions") {
                                            button(classes = "btn btn--ghost btn--sm passkey-rename-btn") {
                                                attributes["data-passkey-name"] = cred.name
                                                attributes["data-passkey-id"] = (cred.id ?: 0).toString()
                                                +ctx.t("PORTAL_PASSKEYS_RENAME")
                                            }
                                            factorButton(ctx, "btn btn--danger btn--sm passkey-revoke-btn") {
                                                attributes["data-confirm"] =
                                                    ctx.t("PASSKEY_REMOVE_CONFIRM").replace("{name}", cred.name)
                                                attributes["data-passkey-id"] = (cred.id ?: 0).toString()
                                                +ctx.t("PORTAL_PASSKEYS_REVOKE")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                div(classes = "portal-section") {
                    id = "passkey-codes-panel"
                    hidden = true
                    div(classes = "portal-section__header") {
                        div(classes = "portal-section__title") { +ctx.t("PORTAL_RECOVERY_CODES_TITLE") }
                    }
                    div(classes = "portal-section__body") {
                        newRecoveryCodesPanel(ctx, intro = ctx.t("PASSKEY_RECOVERY_CODES_INTRO")) {
                            attributes["data-step"] = "codes"
                        }
                    }
                }

                script(src = "/static/js/kotauth-passkeys.min.js?v=${AppInfo.assetVersion}") {
                    attributes["defer"] = "true"
                    JsIntegrity.passkeys?.let { attributes["integrity"] = it }
                    attributes["crossorigin"] = "anonymous"
                    attributes["data-passkey-base"] = "/t/$slug/passkeys"
                    attributes["data-passkey-mode"] = "manage"
                    attributes["data-passkey-add-title"] = ctx.t("PASSKEY_ADD_DIALOG_TITLE")
                    attributes["data-passkey-rename-title"] = ctx.t("PASSKEY_RENAME_DIALOG_TITLE")
                    attributes["data-passkey-error-generic"] = ctx.t("PASSKEY_ERROR_GENERIC")
                    attributes["data-passkey-error-cancelled"] = ctx.t("PASSKEY_ERROR_CANCELLED")
                    attributes["data-passkey-error-verification"] = ctx.t("PASSKEY_ERROR_VERIFICATION")
                    attributes["data-passkey-error-already-enrolled"] = ctx.t("PASSKEY_ERROR_ALREADY_ENROLLED")
                    attributes["data-passkey-error-unsupported"] = ctx.t("PASSKEY_ERROR_UNSUPPORTED")
                }
            }
        }
    }

    // =========================================================================
    // Shared <head> — login page (centered card, same as auth pages)
    // =========================================================================

    /**
     * Used only for the portal login page. Injects theme vars and links the auth
     * stylesheet so the card/field/btn classes work identically to the auth pages.
     */
    private fun HEAD.authPageHead(
        title: String,
        theme: TenantTheme,
    ) {
        meta(charset = "UTF-8")
        meta(name = "viewport", content = "width=device-width, initial-scale=1.0")
        title { +title }
        // Favicon
        if (theme.faviconUrl != null) {
            link(rel = "icon", href = theme.faviconUrl)
        } else {
            link(rel = "icon", type = "image/x-icon", href = "/static/favicon/favicon.ico")
            link(rel = "icon", type = "image/png", href = "/static/favicon/favicon-32x32.png") {
                attributes["sizes"] =
                    "32x32"
            }
            link(rel = "icon", type = "image/png", href = "/static/favicon/favicon-16x16.png") {
                attributes["sizes"] =
                    "16x16"
            }
        }
        link(rel = "preconnect", href = "https://fonts.googleapis.com")
        link(rel = "preconnect", href = "https://fonts.gstatic.com") { attributes["crossorigin"] = "" }
        link(rel = "stylesheet", href = theme.googleFontsUrl)
        style { unsafe { +theme.toCssVars() } }
        link(rel = "stylesheet", href = "/static/kotauth-auth.css?v=${AppInfo.assetVersion}")
    }

    // =========================================================================
    // Shared <head> — authenticated portal pages
    // =========================================================================

    internal fun HEAD.portalPageHead(
        title: String,
        theme: TenantTheme,
        layout: PortalLayout,
    ) {
        meta(charset = "UTF-8")
        meta(name = "viewport", content = "width=device-width, initial-scale=1.0")
        title { +title }
        if (theme.faviconUrl != null) {
            link(rel = "icon", href = theme.faviconUrl)
        } else {
            link(rel = "icon", type = "image/x-icon", href = "/static/favicon/favicon.ico")
            link(rel = "icon", type = "image/png", href = "/static/favicon/favicon-32x32.png") {
                attributes["sizes"] = "32x32"
            }
            link(rel = "icon", type = "image/png", href = "/static/favicon/favicon-16x16.png") {
                attributes["sizes"] = "16x16"
            }
        }
        link(rel = "preconnect", href = "https://fonts.googleapis.com")
        link(rel = "preconnect", href = "https://fonts.gstatic.com") { attributes["crossorigin"] = "" }
        link(rel = "stylesheet", href = theme.googleFontsUrl)
        style { unsafe { +theme.toCssVars() } }
        val cssBundle = when (layout) {
            PortalLayout.SIDEBAR -> "/static/kotauth-portal-sidenav.css?v=${AppInfo.assetVersion}"
            PortalLayout.CENTERED -> "/static/kotauth-portal-tabnav.css?v=${AppInfo.assetVersion}"
        }
        link(rel = "stylesheet", href = cssBundle)
        script(src = "/static/js/kotauth-portal.min.js?v=${AppInfo.assetVersion}") {
            attributes["defer"] = "true"
            JsIntegrity.portal?.let { attributes["integrity"] = it }
            attributes["crossorigin"] = "anonymous"
        }
    }

    // =========================================================================
    // Shared layout — authenticated page shell (dispatches by layout)
    // =========================================================================

    internal fun BODY.portalShell(
        slug: String,
        ctx: ViewContext,
        account: PortalAccount,
        activePage: String,
        layout: PortalLayout,
        content: DIV.() -> Unit,
    ) {
        demoBanner()
        impersonationBanner(slug, ctx)
        when (layout) {
            PortalLayout.SIDEBAR -> portalShellSidenav(slug, ctx, account, activePage, content)
            PortalLayout.CENTERED -> portalShellTabnav(slug, ctx, account, activePage, content)
        }

        dialog("confirm-dialog") {
            id = "confirm-dialog"
            div("confirm-dialog__card") {
                div("confirm-dialog__body") {
                    p("confirm-dialog__title") {
                        id = "confirm-dialog-title"
                        +ctx.t("PORTAL_CONFIRM_TITLE")
                    }
                    p("confirm-dialog__message") {
                        id = "confirm-dialog-message"
                    }
                }
                div("confirm-dialog__actions") {
                    button(classes = "btn btn--ghost") {
                        id = "confirm-dialog-cancel"
                        +ctx.t("PORTAL_CONFIRM_CANCEL")
                    }
                    button(classes = "btn btn--danger") {
                        id = "confirm-dialog-ok"
                        +ctx.t("PORTAL_CONFIRM_OK")
                    }
                }
            }
        }
        dialog(classes = "confirm-dialog") {
            id = "passkey-name-dialog"
            div("confirm-dialog__card") {
                div("confirm-dialog__body") {
                    p("confirm-dialog__title") {
                        id = "passkey-name-dialog-title"
                    }
                    input(type = InputType.text, classes = "edit-field__input") {
                        id = "passkey-name-dialog-input"
                        maxLength = "64"
                        required = true
                    }
                }
                div("confirm-dialog__actions") {
                    button(classes = "btn btn--ghost") {
                        id = "passkey-name-dialog-cancel"
                        +ctx.t("PASSKEY_CANCEL_BUTTON")
                    }
                    button(classes = "btn") {
                        id = "passkey-name-dialog-save"
                        +ctx.t("PASSKEY_SAVE_BUTTON")
                    }
                }
            }
        }
    }

    private fun BODY.portalShellSidenav(
        slug: String,
        ctx: ViewContext,
        account: PortalAccount,
        activePage: String,
        content: DIV.() -> Unit,
    ) {
        val logoUrl = ctx.theme.logoUrl
        aside(classes = "portal-sidebar") {
            div(classes = "portal-sidebar__brand") {
                if (logoUrl != null) {
                    img(src = logoUrl, alt = ctx.workspaceName, classes = "portal-sidebar__brand-logo") {
                        width = "32"
                        height = "32"
                    }
                } else {
                    div(classes = "portal-sidebar__brand-mark") {
                        +workspaceInitials(ctx.workspaceName)
                    }
                }
                div(classes = "portal-sidebar__brand-info") {
                    span(classes = "portal-sidebar__org") { +ctx.workspaceName }
                    span(classes = "portal-sidebar__app") { +ctx.t("PORTAL_MY_ACCOUNT") }
                }
            }
            nav(classes = "portal-nav") {
                attributes["role"] = "navigation"
                attributes["aria-label"] = ctx.t("PORTAL_TOPBAR_TITLE")
                span(classes = "portal-nav__label") { +ctx.t("PORTAL_ACCOUNT") }
                portalNavTree(slug, ctx, activePage, "portal-nav__item", collapsible = true)
            }
            div(classes = "portal-sidebar__footer") {
                portalUserMenu(slug, ctx, account, openUpward = true)
            }
        }
        div(classes = "portal-main-wrap") {
            div(classes = "portal-main") { content() }
        }
    }

    private fun BODY.portalShellTabnav(
        slug: String,
        ctx: ViewContext,
        account: PortalAccount,
        activePage: String,
        content: DIV.() -> Unit,
    ) {
        val logoUrl = ctx.theme.logoUrl
        val initials = workspaceInitials(ctx.workspaceName)

        header(classes = "portal-topbar") {
            div(classes = "portal-topbar__inner") {
                div(classes = "portal-topbar__brand") {
                    if (logoUrl != null) {
                        img(src = logoUrl, alt = ctx.workspaceName, classes = "portal-topbar__brand-logo") {
                            width = "28"
                            height = "28"
                        }
                    } else {
                        div(classes = "portal-topbar__brand-mark") { +initials }
                    }
                    span(classes = "portal-topbar__org") { +ctx.workspaceName }
                }
                div(classes = "portal-topbar__spacer") {}
                portalUserMenu(slug, ctx, account, openUpward = false)
            }
        }
        nav(classes = "portal-tabnav") {
            attributes["role"] = "navigation"
            attributes["aria-label"] = ctx.t("PORTAL_TOPBAR_TITLE")
            div(classes = "portal-tabnav__inner") {
                portalNavTree(slug, ctx, activePage, "portal-tabnav__item")
            }
        }
        div(classes = "portal-content") { content() }
    }

    private fun FlowContent.portalNavTree(
        slug: String,
        ctx: ViewContext,
        activePage: String,
        linkClass: String,
        collapsible: Boolean = false,
    ) {
        for (item in portalNavItems) {
            when (item) {
                is PortalNavItem.Leaf -> {
                    a(
                        href = item.href(slug),
                        classes = "$linkClass${if (activePage == item.activeKey) " is-active" else ""}",
                    ) { +ctx.t(item.labelKey) }
                }
                is PortalNavItem.Group -> {
                    val groupActive = activePage.startsWith(item.activeKeyPrefix)
                    val groupClass = buildString {
                        append("portal-nav__group")
                        if (groupActive) append(" portal-nav__group--active")
                    }
                    val children: FlowContent.() -> Unit = {
                        div(classes = "portal-nav__children") {
                            for (child in item.children) {
                                a(
                                    href = child.href(slug),
                                    classes = "$linkClass portal-nav__child" +
                                        if (activePage == child.activeKey) " is-active" else "",
                                ) { +ctx.t(child.labelKey) }
                            }
                        }
                    }
                    if (collapsible) {
                        // Native disclosure: no script, open on the group's own pages.
                        details(classes = groupClass) {
                            if (groupActive) attributes["open"] = ""
                            summary(classes = "$linkClass portal-nav__group-label") {
                                span { +ctx.t(item.labelKey) }
                                span(classes = "portal-nav__chevron") { attributes["aria-hidden"] = "true" }
                            }
                            children()
                        }
                    } else {
                        div(classes = groupClass) {
                            span(classes = "$linkClass portal-nav__group-label") { +ctx.t(item.labelKey) }
                            children()
                        }
                    }
                }
            }
        }
    }

    // ─── Shared helpers ────────────────────────────────────────────────────

    private fun workspaceInitials(workspaceName: String): String =
        workspaceName
            .split(" ")
            .take(2)
            .mapNotNull { it.firstOrNull()?.uppercaseChar() }
            .joinToString("")
            .ifEmpty { "K" }

    /**
     * Sticky, full-width banner shown above the portal shell while the admin
     * is impersonating a user. No-op when [ViewContext.impersonation] is null.
     * The "End session" form posts to `/t/{slug}/account/impersonation/stop`.
     */
    private fun BODY.impersonationBanner(
        slug: String,
        ctx: ViewContext,
    ) {
        val info = ctx.impersonation ?: return
        div("impersonation-banner") {
            attributes["role"] = "status"
            div("impersonation-banner__inner") {
                div("impersonation-banner__copy") {
                    div("impersonation-banner__lead") {
                        +ctx.t("IMPERSONATION_BANNER_LEAD")
                        +" "
                        strong { +info.targetUsername }
                    }
                    div("impersonation-banner__sub") {
                        +ctx.t("IMPERSONATION_BANNER_SIGNED_IN_AS")
                        +" "
                        +info.adminUsername
                        +" — "
                        +ctx.t("IMPERSONATION_BANNER_AUDITED")
                    }
                }
                form(
                    action = "/t/$slug/account/impersonation/stop",
                    method = FormMethod.post,
                    classes = "impersonation-banner__form",
                ) {
                    button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") {
                        +ctx.t("IMPERSONATION_BANNER_END")
                    }
                }
            }
        }
    }

    private fun FlowContent.portalUserMenu(
        slug: String,
        ctx: ViewContext,
        account: PortalAccount,
        openUpward: Boolean,
    ) {
        val signOut = ctx.t("PORTAL_SIGN_OUT")
        val avatarChar = account.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        val rootClass =
            buildString {
                append("portal-user-menu")
                if (openUpward) append(" portal-user-menu--upward")
            }
        div(classes = rootClass) {
            attributes["data-user-menu"] = "true"
            button(
                type = ButtonType.button,
                classes = "portal-user-menu__trigger",
            ) {
                attributes["data-action"] = "toggle-user-menu"
                attributes["aria-haspopup"] = "menu"
                attributes["aria-expanded"] = "false"
                attributes["aria-label"] = ctx.t("PORTAL_USER_MENU_OPEN")
                div(classes = "portal-user-menu__avatar") {
                    attributes["aria-hidden"] = "true"
                    +avatarChar
                }
                div(classes = "portal-user-menu__info") {
                    span(classes = "portal-user-menu__name") { +account.name }
                    account.handle?.let { span(classes = "portal-user-menu__handle") { +it } }
                }
                span(classes = "portal-user-menu__chevron") {
                    attributes["aria-hidden"] = "true"
                    inlineSvgIcon("chevron-down", "")
                }
            }
            div(classes = "portal-user-menu__panel") {
                attributes["role"] = "menu"
                attributes["hidden"] = "hidden"
                form(action = "/t/$slug/account/logout", method = FormMethod.post) {
                    button(type = ButtonType.submit, classes = "portal-user-menu__item") {
                        attributes["role"] = "menuitem"
                        inlineSvgIcon("logout", signOut)
                        +signOut
                    }
                }
            }
        }
    }
}

/** The portal's view of self-service rename: [nextAllowedAt] is set while the cooldown runs. */
data class UsernameChangeState(
    val nextAllowedAt: java.time.Instant?,
) {
    companion object {
        fun dayOf(instant: java.time.Instant): String =
            java.time.LocalDate.ofInstant(instant, java.time.ZoneOffset.UTC).toString()
    }
}

private fun FlowContent.usernameChangeForm(
    slug: String,
    session: PortalSession,
    ctx: ViewContext,
    state: UsernameChangeState,
) {
    val blocked = state.nextAllowedAt != null || ctx.impersonation != null
    form(action = "/t/$slug/account/username", method = FormMethod.post, classes = "portal-form") {
        div(classes = "edit-field") {
            label(classes = "edit-field__label") {
                htmlFor = "username"
                +ctx.t("PORTAL_PROFILE_USERNAME")
            }
            input(type = InputType.text, name = "username") {
                classes = setOf("edit-field__input", "edit-field__input--mono")
                id = "username"
                value = session.username
                required = true
                disabled = blocked
                attributes["autocomplete"] = "username"
                attributes["maxlength"] = com.kauth.domain.service.UsernamePolicy.MAX_LENGTH.toString()
            }
            p(classes = "edit-field__hint") {
                +when {
                    state.nextAllowedAt != null ->
                        ctx.t("PORTAL_USERNAME_COOLDOWN", UsernameChangeState.dayOf(state.nextAllowedAt))
                    ctx.impersonation != null -> ctx.t("IMPERSONATION_DISABLED_TOOLTIP")
                    else -> ctx.t("PORTAL_USERNAME_HINT")
                }
            }
        }
        div(classes = "edit-actions") {
            button(type = ButtonType.submit, classes = "btn btn--ghost") {
                disabled = blocked
                attributes["data-confirm"] = ctx.t("PORTAL_USERNAME_CONFIRM")
                +ctx.t("PORTAL_USERNAME_SAVE")
            }
        }
    }
}

private fun profileToast(
    successMsg: String,
    ctx: ViewContext,
): String =
    when (successMsg) {
        "disconnected" -> ctx.t("CONNECTED_ACCOUNTS_DISCONNECTED")
        "username" -> ctx.t("PORTAL_USERNAME_CHANGED")
        else -> EnglishStrings.TOAST_PROFILE_UPDATED
    }

/** The header of the profile card; [username] is null where the workspace assigned it. */
private fun FlowContent.profileIdentity(
    fullName: String,
    username: String?,
) {
    div(classes = "profile-identity") {
        div(classes = "profile-identity__avatar") {
            +(fullName.firstOrNull()?.uppercaseChar()?.toString() ?: "?")
        }
        div(classes = "profile-identity__info") {
            div(classes = "profile-identity__name") { +fullName }
            if (username != null) div(classes = "profile-identity__username") { +"@$username" }
        }
    }
}

private fun FlowContent.readOnlyUsernameField(
    ctx: ViewContext,
    session: PortalSession,
) {
    div(classes = "edit-field") {
        label(classes = "edit-field__label") {
            htmlFor = "username"
            +ctx.t("PORTAL_PROFILE_USERNAME")
        }
        input(type = InputType.text, name = "username") {
            classes = setOf("edit-field__input", "edit-field__input--mono", "edit-field__input--disabled")
            id = "username"
            value = session.username
            disabled = true
            title = ctx.t("PORTAL_PROFILE_USERNAME_HINT")
        }
        p(classes = "edit-field__hint") { +ctx.t("PORTAL_PROFILE_USERNAME_HINT") }
    }
}

private fun FlowContent.profileNameFields(
    ctx: ViewContext,
    nameFormat: NameFormat,
    fullName: String,
    givenName: String,
    familyName: String,
) {
    when (nameFormat) {
        NameFormat.FULL_NAME ->
            profileTextField(ctx.t("PORTAL_PROFILE_FULL_NAME"), "full_name", "name", fullName)
        NameFormat.GIVEN_FAMILY -> {
            profileTextField(ctx.t("NAME_GIVEN"), "given_name", "given-name", givenName)
            profileTextField(ctx.t("NAME_FAMILY"), "family_name", "family-name", familyName)
        }
    }
}

private fun FlowContent.profileTextField(
    label: String,
    name: String,
    autocomplete: String,
    value: String,
) {
    div(classes = "edit-field") {
        label(classes = "edit-field__label") {
            htmlFor = name
            +label
        }
        input(type = InputType.text, name = name) {
            classes = setOf("edit-field__input")
            id = name
            this.value = value
            attributes["autocomplete"] = autocomplete
            required = true
        }
    }
}
