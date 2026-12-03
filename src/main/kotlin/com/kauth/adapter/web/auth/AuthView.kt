package com.kauth.adapter.web.auth

import com.kauth.domain.service.ResetLinkState
import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.JsIntegrity
import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.demoBanner
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.service.JitRefusal
import kotlinx.html.*

/**
 * View layer for the auth module.
 *
 * Pure functions: data in → HTML out.
 * No HTTP context, no service calls, no side effects.
 *
 * Theming strategy:
 *   1. The tenant's TenantTheme is serialized to a :root { } CSS variable block.
 *   2. That block is injected as an inline <style> BEFORE the base stylesheet link.
 *   3. The base stylesheet (kotauth-auth.css) uses var(--token) throughout.
 *   Result: full white-label theming from the database, zero recompile.
 */
object AuthView {
    // -------------------------------------------------------------------------
    // Shared <head> builder
    // -------------------------------------------------------------------------

    private fun HEAD.authHead(
        pageTitle: String,
        theme: TenantTheme,
    ) {
        title { +pageTitle }
        meta(charset = "UTF-8")
        meta(name = "viewport", content = "width=device-width, initial-scale=1.0")

        // Favicon — tenant custom URL takes precedence; fallback to bundled static assets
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

        // 1. Google Fonts for the tenant's chosen font family
        link(rel = "preconnect", href = "https://fonts.googleapis.com")
        link(rel = "preconnect", href = "https://fonts.gstatic.com") { attributes["crossorigin"] = "" }
        link(rel = "stylesheet", href = theme.googleFontsUrl)

        // 2. Inject theme variables — base CSS reads from these
        style { unsafe { +theme.toCssVars() } }

        // 3. Base stylesheet that uses var(--token) exclusively
        link(rel = "stylesheet", href = "/static/kotauth-auth.css?v=${AppInfo.assetVersion}")

        script(src = "/static/js/kotauth-auth.min.js?v=${AppInfo.assetVersion}") {
            attributes["defer"] = "true"
            JsIntegrity.auth?.let { attributes["integrity"] = it }
            attributes["crossorigin"] = "anonymous"
        }
    }

    // -------------------------------------------------------------------------
    // Login page
    // -------------------------------------------------------------------------

    /*
     * loginPage params:
     * @param tenantSlug  Used to build form action URLs.
     * @param theme       Visual identity — injected as CSS variables.
     * @param error       Inline error message, or null for a clean form.
     * @param success     True when arriving from a successful registration.
     */

    /**
     * OAuth2 passthrough parameters — preserved across the login form submission
     * so the authorization endpoint can issue a code and redirect after login.
     */
    data class OAuthParams(
        val responseType: String? = null,
        val clientId: String? = null,
        val redirectUri: String? = null,
        val scope: String? = null,
        val state: String? = null,
        val codeChallenge: String? = null,
        val codeChallengeMethod: String? = null,
        val nonce: String? = null,
        val resources: List<String> = emptyList(),
        val acrValues: String? = null,
        /** The client sent `prompt=consent`: ask again even when the user already allowed these scopes. */
        val forceConsent: Boolean = false,
        /**
         * What the person typed on the identifier step of an identifier-first sign-in. It travels
         * in the signed auth-context cookie only: never in the query string, so [toQueryString]
         * leaves it out.
         */
        val loginIdentifier: String? = null,
    ) {
        val isOAuthFlow: Boolean get() = !responseType.isNullOrBlank()

        /** Whether the client asked for a multi-factor sign-in through `acr_values`. */
        val requiresMultiFactor: Boolean get() = com.kauth.domain.model.AuthMethods.requestsMultiFactor(acrValues)

        /** Serializes non-null OAuth params to a query string (with leading '?'). */
        fun toQueryString(): String {
            val parts = mutableListOf<String>()
            fun add(
                name: String,
                value: String?,
            ) {
                value?.let { parts += name + "=" + java.net.URLEncoder.encode(it, "UTF-8") }
            }
            add("response_type", responseType)
            add("oauth_client_id", clientId)
            add("redirect_uri", redirectUri)
            add("scope", scope)
            add("state", state)
            add("code_challenge", codeChallenge)
            add("code_challenge_method", codeChallengeMethod)
            add("nonce", nonce)
            resources.forEach { add("resource", it) }
            add("acr_values", acrValues)
            if (forceConsent) add("prompt", "consent")
            return if (parts.isEmpty()) "" else "?" + parts.joinToString("&")
        }
    }

    fun loginPage(
        tenantSlug: String,
        ctx: ViewContext,
        error: String? = null,
        success: Boolean = false,
        oauthParams: OAuthParams = OAuthParams(),
        enabledProviders: List<LoginProvider> = emptyList(),
        registrationEnabled: Boolean = true,
        magicLinkEnabled: Boolean = false,
        passwordLoginEnabled: Boolean = true,
        emailOtpLoginEnabled: Boolean = false,
        passkeysEnabled: Boolean = false,
        loginIdentifierMode: LoginIdentifierMode,
        /** Ask for the identifier on its own first; [OAuthParams.loginIdentifier] holds it once given. */
        identifierFirst: Boolean = false,
    ): HTML.() -> Unit =
        {
            val identifier = oauthParams.loginIdentifier?.takeIf { identifierFirst }
            val secondStep = identifier != null
            head { authHead(ctx.t("AUTH_PAGE_TITLE_LOGIN", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        h1("card-title") { +ctx.t("LOGIN_WELCOME_BACK") }
                        p("card-subtitle") { +ctx.t(loginSubtitleKey(secondStep, passwordLoginEnabled)) }

                        if (success) {
                            div("alert alert-success") {
                                +ctx.t("LOGIN_REGISTRATION_SUCCESS")
                            }
                        }
                        if (error != null) {
                            div("alert alert-error") { +error }
                        }

                        when {
                            identifier != null ->
                                credentialStep(
                                    tenantSlug = tenantSlug,
                                    ctx = ctx,
                                    identifier = identifier,
                                    passwordLoginEnabled = passwordLoginEnabled,
                                    magicLinkEnabled = magicLinkEnabled,
                                    emailOtpLoginEnabled = emailOtpLoginEnabled,
                                )
                            identifierFirst ->
                                identifierStep(
                                    tenantSlug = tenantSlug,
                                    ctx = ctx,
                                    loginIdentifierMode = loginIdentifierMode,
                                    passwordLoginEnabled = passwordLoginEnabled,
                                    passkeysEnabled = passkeysEnabled,
                                )
                            passwordLoginEnabled ->
                                form(
                                    action = "/t/$tenantSlug/authorize",
                                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                                    method = FormMethod.post,
                                ) {
                                    identifierField(ctx, loginIdentifierMode, passkeysEnabled, name = "username")
                                    passwordField(ctx, autofocus = false)
                                    button(type = ButtonType.submit, classes = "btn") { +ctx.t("LOGIN_SUBMIT") }
                                }
                            else ->
                                form(
                                    action = "/t/$tenantSlug/magic-link/send",
                                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                                    method = FormMethod.post,
                                ) {
                                    passwordlessEmailField(ctx, name = "email", passkeysEnabled = false)
                                    button(type = ButtonType.submit, classes = "btn") {
                                        +ctx.t("LOGIN_PASSWORDLESS_SUBMIT")
                                    }
                                }
                        }

                        // Passkey and providers sit together under one divider, right after the form.
                        // Passwordless drops the divider: email, passkey and providers are co-equal.
                        if (!secondStep) {
                            otherWaysToSignIn(
                                tenantSlug = tenantSlug,
                                ctx = ctx,
                                passkeysEnabled = passkeysEnabled,
                                providers = enabledProviders,
                                oauthParams = oauthParams,
                                withDivider = passwordLoginEnabled || identifierFirst,
                            )
                        }

                        if (!secondStep && !identifierFirst) {
                            singleStepLinks(tenantSlug, ctx, passwordLoginEnabled, magicLinkEnabled, emailOtpLoginEnabled)
                        }
                        // The second step is about the account already named; signing up or
                        // switching to a provider starts over from the first.
                        if (registrationEnabled && !secondStep) {
                            div("footer-link") {
                                +ctx.t("LOGIN_NO_ACCOUNT")
                                a(href = "/t/$tenantSlug/register") { +ctx.t("LOGIN_CREATE_ONE") }
                            }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }

                if (passkeysEnabled && !secondStep) {
                    script(src = "/static/js/kotauth-passkeys.min.js?v=${AppInfo.assetVersion}") {
                        JsIntegrity.passkeys?.let { attributes["integrity"] = it }
                        attributes["crossorigin"] = "anonymous"
                        attributes["data-passkey-base"] = "/t/$tenantSlug/passkeys"
                        attributes["data-passkey-mode"] = "login"
                        attributes["data-passkey-error-generic"] = ctx.t("PASSKEY_ERROR_GENERIC")
                        attributes["data-passkey-error-cancelled"] = ctx.t("PASSKEY_ERROR_CANCELLED")
                        attributes["data-passkey-error-verification"] = ctx.t("PASSKEY_ERROR_VERIFICATION")
                        attributes["data-passkey-error-already-enrolled"] = ctx.t("PASSKEY_ERROR_ALREADY_ENROLLED")
                        attributes["data-passkey-error-unsupported"] = ctx.t("PASSKEY_ERROR_UNSUPPORTED")
                    }
                }
            }
        }

    private fun loginSubtitleKey(
        secondStep: Boolean,
        passwordLoginEnabled: Boolean,
    ): String =
        when {
            secondStep && passwordLoginEnabled -> "LOGIN_STEP_PASSWORD_SUBTITLE"
            secondStep -> "LOGIN_STEP_PASSWORDLESS_SUBTITLE"
            passwordLoginEnabled -> "LOGIN_SUBTITLE"
            else -> "LOGIN_PASSWORDLESS_SUBTITLE"
        }

    private fun FlowContent.singleStepLinks(
        tenantSlug: String,
        ctx: ViewContext,
        passwordLoginEnabled: Boolean,
        magicLinkEnabled: Boolean,
        emailOtpLoginEnabled: Boolean,
    ) {
        if (passwordLoginEnabled) {
            div("footer-link") {
                a(href = "/t/$tenantSlug/forgot-password") { +ctx.t("LOGIN_FORGOT_PASSWORD") }
            }
            passwordlessLinks(tenantSlug, ctx, magicLinkEnabled, emailOtpLoginEnabled)
        } else if (emailOtpLoginEnabled) {
            div("footer-link") {
                a(href = "/t/$tenantSlug/email-otp") { +ctx.t("LOGIN_EMAIL_OTP_LINK") }
            }
        }
    }

    private fun FlowContent.otherWaysToSignIn(
        tenantSlug: String,
        ctx: ViewContext,
        passkeysEnabled: Boolean,
        providers: List<LoginProvider>,
        oauthParams: OAuthParams,
        withDivider: Boolean,
    ) {
        if (!passkeysEnabled && providers.isEmpty()) return
        if (withDivider) {
            div("social-divider") {
                span { +ctx.t("LOGIN_OR_CONTINUE_WITH") }
            }
        }
        if (passkeysEnabled) passkeyButton(ctx)
        if (providers.isEmpty()) return
        div("social-buttons") {
            val qs = oauthParams.toQueryString()
            for (prov in providers) {
                a(href = "/t/$tenantSlug/auth/social/${prov.key.value}/redirect$qs", classes = "btn-social") {
                    socialProviderButton(prov, ctx)
                }
            }
        }
    }

    /** First step of an identifier-first sign-in: the identifier alone, plus passkeys. */
    private fun FlowContent.identifierStep(
        tenantSlug: String,
        ctx: ViewContext,
        loginIdentifierMode: LoginIdentifierMode,
        passwordLoginEnabled: Boolean,
        passkeysEnabled: Boolean,
    ) {
        form(
            action = "/t/$tenantSlug/authorize/identifier",
            encType = FormEncType.applicationXWwwFormUrlEncoded,
            method = FormMethod.post,
        ) {
            // Without passwords the second step sends email, so only an address will do.
            if (passwordLoginEnabled) {
                identifierField(ctx, loginIdentifierMode, passkeysEnabled, name = "identifier")
            } else {
                passwordlessEmailField(ctx, name = "identifier", passkeysEnabled = passkeysEnabled)
            }
            button(type = ButtonType.submit, classes = "btn") { +ctx.t("LOGIN_CONTINUE") }
        }
    }

    /**
     * Second step: the identifier as a chip with a way back, then what the workspace signs in
     * with. It looks the same whether or not an account exists for the identifier.
     */
    private fun FlowContent.credentialStep(
        tenantSlug: String,
        ctx: ViewContext,
        identifier: String,
        passwordLoginEnabled: Boolean,
        magicLinkEnabled: Boolean,
        emailOtpLoginEnabled: Boolean,
    ) {
        div("identity-chip") {
            span("identity-chip__value") { +identifier }
            a(href = "/t/$tenantSlug/authorize/change-identifier", classes = "identity-chip__change") {
                attributes["aria-label"] = ctx.t("LOGIN_CHANGE_IDENTIFIER_LABEL")
                +ctx.t("LOGIN_CHANGE_IDENTIFIER")
            }
        }
        if (passwordLoginEnabled) {
            form(
                action = "/t/$tenantSlug/authorize",
                encType = FormEncType.applicationXWwwFormUrlEncoded,
                method = FormMethod.post,
            ) {
                // For password managers only; the server reads the identifier from the auth context.
                input(type = InputType.text, name = "username") {
                    value = identifier
                    attributes["autocomplete"] = "username"
                    attributes["hidden"] = "hidden"
                    attributes["readonly"] = "readonly"
                }
                passwordField(ctx, autofocus = true)
                button(type = ButtonType.submit, classes = "btn") { +ctx.t("LOGIN_SUBMIT") }
            }
            div("footer-link") {
                a(href = "/t/$tenantSlug/forgot-password") { +ctx.t("LOGIN_FORGOT_PASSWORD") }
            }
            passwordlessLinks(tenantSlug, ctx, magicLinkEnabled, emailOtpLoginEnabled)
        } else {
            if (magicLinkEnabled) {
                sendToIdentifierForm("/t/$tenantSlug/magic-link/send", identifier, "btn") {
                    +ctx.t("LOGIN_PASSWORDLESS_SUBMIT")
                }
            }
            if (emailOtpLoginEnabled) {
                val classes = if (magicLinkEnabled) "btn btn--ghost" else "btn"
                sendToIdentifierForm("/t/$tenantSlug/email-otp/send", identifier, classes) {
                    +ctx.t("LOGIN_SEND_EMAIL_CODE")
                }
            }
        }
    }

    private fun FlowContent.sendToIdentifierForm(
        action: String,
        identifier: String,
        buttonClasses: String,
        label: BUTTON.() -> Unit,
    ) {
        form(
            action = action,
            encType = FormEncType.applicationXWwwFormUrlEncoded,
            method = FormMethod.post,
            classes = "form-step",
        ) {
            input(type = InputType.hidden, name = "email") { value = identifier }
            button(type = ButtonType.submit, classes = buttonClasses) { label() }
        }
    }

    private fun FlowContent.identifierField(
        ctx: ViewContext,
        loginIdentifierMode: LoginIdentifierMode,
        passkeysEnabled: Boolean,
        name: String,
    ) {
        val identifierLabel =
            when (loginIdentifierMode) {
                LoginIdentifierMode.USERNAME -> ctx.t("LOGIN_USERNAME")
                LoginIdentifierMode.EMAIL -> ctx.t("LOGIN_IDENTIFIER_EMAIL")
                LoginIdentifierMode.EITHER -> ctx.t("LOGIN_IDENTIFIER_EITHER")
            }
        val identifierPlaceholder =
            when (loginIdentifierMode) {
                LoginIdentifierMode.USERNAME -> ctx.t("LOGIN_USERNAME_PLACEHOLDER")
                LoginIdentifierMode.EMAIL -> ctx.t("LOGIN_IDENTIFIER_EMAIL_PLACEHOLDER")
                LoginIdentifierMode.EITHER -> ctx.t("LOGIN_IDENTIFIER_EITHER_PLACEHOLDER")
            }
        // EITHER stays type=text: type=email would let native validation
        // block a legitimate username from being submitted at all.
        val identifierType =
            if (loginIdentifierMode == LoginIdentifierMode.EMAIL) InputType.email else InputType.text
        val autocompleteBase = if (loginIdentifierMode == LoginIdentifierMode.EMAIL) "email" else "username"
        div("field") {
            label {
                htmlFor = "username"
                +identifierLabel
            }
            input(type = identifierType, name = name) {
                id = "username"
                placeholder = identifierPlaceholder
                attributes["autocomplete"] = if (passkeysEnabled) "$autocompleteBase webauthn" else autocompleteBase
                if (loginIdentifierMode == LoginIdentifierMode.EMAIL) {
                    attributes["inputmode"] = "email"
                }
                required = true
                attributes["autofocus"] = "true"
            }
        }
    }

    private fun FlowContent.passwordlessEmailField(
        ctx: ViewContext,
        name: String,
        passkeysEnabled: Boolean,
    ) {
        div("field") {
            label {
                htmlFor = "email"
                +ctx.t("LOGIN_PASSWORDLESS_EMAIL_LABEL")
            }
            input(type = InputType.email, name = name) {
                id = "email"
                placeholder = ctx.t("LOGIN_PASSWORDLESS_EMAIL_PLACEHOLDER")
                attributes["autocomplete"] = if (passkeysEnabled) "email webauthn" else "email"
                required = true
                attributes["autofocus"] = "true"
            }
        }
    }

    private fun FlowContent.passwordField(
        ctx: ViewContext,
        autofocus: Boolean,
    ) {
        div("field") {
            label {
                htmlFor = "password"
                +ctx.t("PASSWORD")
            }
            div("field__input-wrap") {
                input(type = InputType.password, name = "password") {
                    id = "password"
                    placeholder = ctx.t("LOGIN_PASSWORD_PLACEHOLDER")
                    attributes["autocomplete"] = "current-password"
                    required = true
                    if (autofocus) attributes["autofocus"] = "true"
                }
                button(type = ButtonType.button, classes = "field__toggle-pw") {
                    attributes["data-toggle-password"] = "password"
                    attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
                    attributes["aria-pressed"] = "false"
                    attributes["data-visible"] = "false"
                    inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
                    inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
                }
            }
        }
    }

    private fun FlowContent.passkeyButton(ctx: ViewContext) {
        div("alert alert-error") {
            id = "passkey-error"
            attributes["hidden"] = "hidden"
            attributes["role"] = "alert"
        }
        button(classes = "btn btn--ghost passkey-signin-btn") {
            +ctx.t("AUTH_LOGIN_PASSKEY_BUTTON")
        }
    }

    private fun FlowContent.passwordlessLinks(
        tenantSlug: String,
        ctx: ViewContext,
        magicLinkEnabled: Boolean,
        emailOtpLoginEnabled: Boolean,
    ) {
        if (!magicLinkEnabled && !emailOtpLoginEnabled) return
        div("passwordless-options") {
            if (magicLinkEnabled) {
                div("footer-link") {
                    a(href = "/t/$tenantSlug/magic-link") { +ctx.t("LOGIN_MAGIC_LINK_LINK") }
                }
            }
            if (emailOtpLoginEnabled) {
                div("footer-link") {
                    a(href = "/t/$tenantSlug/email-otp") { +ctx.t("LOGIN_EMAIL_OTP_LINK") }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Registration page
    // -------------------------------------------------------------------------

    fun registrationClosedPage(
        tenantSlug: String,
        ctx: ViewContext,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_REGISTER", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        h1("card-title") { +ctx.t("REGISTER_CLOSED_TITLE") }
                        p("card-subtitle") { +ctx.t("REGISTER_CLOSED_BODY", ctx.workspaceName) }
                        div("footer-link") {
                            a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                        }
                    }
                }
            }
        }

    fun registerPage(
        tenantSlug: String,
        ctx: ViewContext,
        error: String? = null,
        prefill: RegisterPrefill = RegisterPrefill(),
        enabledProviders: List<LoginProvider> = emptyList(),
        passwordPolicy: SecurityConfig = SecurityConfig(),
        passwordLoginEnabled: Boolean = true,
        /** The per-browser form token; signing up inside an OAuth flow signs the browser in. */
        csrf: String = "",
        /** The bot check's widget, when the workspace has one on. */
        botCheck: BotCheckWidget? = null,
        /** The open flow, carried on the provider links as the login page does. */
        oauthParams: OAuthParams = OAuthParams(),
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_REGISTER", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        h1("card-title") { +ctx.t("REGISTER_TITLE") }
                        p("card-subtitle") {
                            +ctx.t(if (passwordLoginEnabled) "REGISTER_SUBTITLE" else "REGISTER_PASSWORDLESS_SUBTITLE")
                        }

                        if (error != null) {
                            div("alert alert-error") { +error }
                        }

                        form(
                            action = "/t/$tenantSlug/register",
                            encType = FormEncType.applicationXWwwFormUrlEncoded,
                            method = FormMethod.post,
                        ) {
                            input(type = InputType.hidden, name = "csrf") { value = csrf }
                            div("field") {
                                label {
                                    htmlFor = "fullName"
                                    +ctx.t("REGISTER_FULL_NAME")
                                }
                                input(type = InputType.text, name = "fullName") {
                                    id = "fullName"
                                    placeholder = ctx.t("REGISTER_FULL_NAME_PLACEHOLDER")
                                    attributes["autocomplete"] = "name"
                                    value = prefill.fullName
                                    required = true
                                }
                            }
                            div("field") {
                                label {
                                    htmlFor = "email"
                                    +ctx.t("REGISTER_EMAIL")
                                }
                                input(type = InputType.email, name = "email") {
                                    id = "email"
                                    placeholder = ctx.t("REGISTER_EMAIL_PLACEHOLDER")
                                    attributes["autocomplete"] = "email"
                                    value = prefill.email
                                    required = true
                                }
                            }
                            div("field") {
                                label {
                                    htmlFor = "username"
                                    +ctx.t("REGISTER_USERNAME")
                                }
                                input(type = InputType.text, name = "username") {
                                    id = "username"
                                    placeholder = ctx.t("REGISTER_USERNAME_PLACEHOLDER")
                                    attributes["autocomplete"] = "username"
                                    value = prefill.username
                                    required = true
                                }
                            }
                            if (passwordLoginEnabled) {
                                div("divider") {}
                                div("field") {
                                    label {
                                        htmlFor = "password"
                                        +ctx.t("PASSWORD")
                                    }
                                    div("field__input-wrap") {
                                        input(type = InputType.password, name = "password") {
                                            id = "password"
                                            placeholder =
                                                ctx.t(
                                                    "PASSWORD_MIN_PLACEHOLDER",
                                                    passwordPolicy.passwordMinLength,
                                                )
                                            attributes["autocomplete"] = "new-password"
                                            required = true
                                            attributes["data-pw-min-length"] =
                                                passwordPolicy.passwordMinLength.toString()
                                            if (passwordPolicy.passwordRequireUppercase) {
                                                attributes["data-pw-require-upper"] = "true"
                                            }
                                            if (passwordPolicy.passwordRequireNumber) {
                                                attributes["data-pw-require-number"] = "true"
                                            }
                                            if (passwordPolicy.passwordRequireSpecial) {
                                                attributes["data-pw-require-special"] = "true"
                                            }
                                        }
                                        button(type = ButtonType.button, classes = "field__toggle-pw") {
                                            attributes["data-toggle-password"] = "password"
                                            attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
                                            attributes["aria-pressed"] = "false"
                                            attributes["data-visible"] = "false"
                                            inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
                                            inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
                                        }
                                    }
                                }
                                div("field") {
                                    label {
                                        htmlFor = "confirmPassword"
                                        +ctx.t("CONFIRM_PASSWORD")
                                    }
                                    div("field__input-wrap") {
                                        input(type = InputType.password, name = "confirmPassword") {
                                            id = "confirmPassword"
                                            placeholder = ctx.t("CONFIRM_PASSWORD_PLACEHOLDER")
                                            attributes["autocomplete"] = "new-password"
                                            attributes["data-pw-mismatch-msg"] = ctx.t("PASSWORDS_DO_NOT_MATCH")
                                            required = true
                                        }
                                        button(type = ButtonType.button, classes = "field__toggle-pw") {
                                            attributes["data-toggle-password"] = "confirmPassword"
                                            attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
                                            attributes["aria-pressed"] = "false"
                                            attributes["data-visible"] = "false"
                                            inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
                                            inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
                                        }
                                    }
                                }
                            }
                            if (botCheck != null) botCheckFields(ctx, botCheck)
                            button(type = ButtonType.submit, classes = "btn") { +ctx.t("REGISTER_SUBMIT") }
                        }

                        div("footer-link") {
                            +ctx.t("REGISTER_HAS_ACCOUNT")
                            a(href = signInHref(tenantSlug)) { +ctx.t("REGISTER_SIGN_IN") }
                        }

                        // Social login buttons — same providers as the login page.
                        // Clicking one initiates the OAuth flow; if the account doesn't exist
                        // yet the callback redirects to complete-registration automatically.
                        if (enabledProviders.isNotEmpty()) {
                            div("social-divider") {
                                span { +ctx.t("REGISTER_OR_SIGN_UP_WITH") }
                            }
                            div("social-buttons") {
                                for (prov in enabledProviders) {
                                    a(
                                        href =
                                            "/t/$tenantSlug/auth/social/${prov.key.value}/redirect" +
                                                oauthParams.toQueryString(),
                                        classes = "btn-social",
                                    ) {
                                        socialProviderButton(prov, ctx)
                                    }
                                }
                            }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
                if (botCheck != null) {
                    // The provider's own script, which changes without notice, so it carries no SRI hash.
                    script(src = botCheck.scriptUrl) {
                        async = true
                        defer = true
                    }
                }
            }
        }

    /** The provider's widget, which puts its token in the form, and a field only a bot fills in. */
    private fun FlowContent.botCheckFields(
        ctx: ViewContext,
        botCheck: BotCheckWidget,
    ) {
        div("field bot-check") {
            p("bot-check__notice") { +ctx.t("BOT_CHECK_NOTICE") }
            div(botCheck.widgetClass) {
                attributes["data-sitekey"] = botCheck.siteKey
                attributes["data-action"] = botCheck.action
                attributes["data-language"] = ctx.locale
                attributes["data-theme"] = "auto"
                attributes["data-size"] = "flexible"
            }
        }
        div("hp-field") {
            attributes["aria-hidden"] = "true"
            label {
                htmlFor = "hp-fax"
                +ctx.t("BOT_CHECK_HONEYPOT_LABEL")
            }
            input(type = InputType.text, name = BotCheckWidget.HONEYPOT_FIELD) {
                id = "hp-fax"
                tabIndex = "-1"
                attributes["autocomplete"] = "off"
                attributes["data-1p-ignore"] = "true"
                attributes["data-lpignore"] = "true"
                attributes["data-bwignore"] = "true"
            }
        }
    }

    // -------------------------------------------------------------------------
    // Forgot password — request a reset link
    // -------------------------------------------------------------------------

    /**
     * @param sent  True after the form has been submitted — shows the generic
     *              "if an account exists…" message to prevent email enumeration.
     */
    fun forgotPasswordPage(
        tenantSlug: String,
        ctx: ViewContext,
        error: String? = null,
        sent: Boolean = false,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_FORGOT", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        h1("card-title") { +ctx.t("FORGOT_TITLE") }

                        if (sent) {
                            p("card-subtitle") { +ctx.t("FORGOT_SENT_MESSAGE") }
                            div("footer-link") {
                                a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                            }
                        } else {
                            p("card-subtitle") { +ctx.t("FORGOT_SUBTITLE") }

                            if (error != null) {
                                div("alert alert-error") { +error }
                            }

                            form(
                                action = "/t/$tenantSlug/forgot-password",
                                encType = FormEncType.applicationXWwwFormUrlEncoded,
                                method = FormMethod.post,
                            ) {
                                div("field") {
                                    label {
                                        htmlFor = "email"
                                        +ctx.t("FORGOT_EMAIL_LABEL")
                                    }
                                    input(type = InputType.email, name = "email") {
                                        id = "email"
                                        placeholder = ctx.t("FORGOT_EMAIL_PLACEHOLDER")
                                        attributes["autocomplete"] = "email"
                                        required = true
                                        attributes["autofocus"] = "true"
                                    }
                                }
                                button(type = ButtonType.submit, classes = "btn") { +ctx.t("FORGOT_SEND_RESET") }
                            }

                            div("footer-link") {
                                a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                            }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    // -------------------------------------------------------------------------
    // Reset password — set a new password via token link
    // -------------------------------------------------------------------------

    /**
     * @param token    The raw token from the query parameter — passed as a hidden field.
     * @param success  True after a successful password reset.
     */
    fun resetPasswordPage(
        tenantSlug: String,
        ctx: ViewContext,
        token: String,
        error: String? = null,
        success: Boolean = false,
        passwordPolicy: SecurityConfig = SecurityConfig(),
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_RESET", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    brandBlock(ctx.theme, ctx.workspaceName, app = ctx.app)
                    div("card") {
                        h1("card-title") { +ctx.t("RESET_TITLE") }

                        if (success) {
                            div("alert alert-success") { +ctx.t("RESET_SUCCESS") }
                            div("footer-link") {
                                a(href = signInHref(tenantSlug)) { +ctx.t("RESET_SIGN_IN_NEW") }
                            }
                        } else {
                            p("card-subtitle") { +ctx.t("RESET_SUBTITLE") }

                            if (error != null) {
                                div("alert alert-error") { +error }
                            }

                            form(
                                action = "/t/$tenantSlug/reset-password",
                                encType = FormEncType.applicationXWwwFormUrlEncoded,
                                method = FormMethod.post,
                            ) {
                                input(type = InputType.hidden, name = "token") { value = token }

                                div("field") {
                                    label {
                                        htmlFor = "new_password"
                                        +ctx.t("NEW_PASSWORD")
                                    }
                                    div("field__input-wrap") {
                                        input(type = InputType.password, name = "new_password") {
                                            id = "new_password"
                                            placeholder =
                                                ctx.t("PASSWORD_MIN_PLACEHOLDER", passwordPolicy.passwordMinLength)
                                            attributes["autocomplete"] = "new-password"
                                            required = true
                                            attributes["autofocus"] = "true"
                                            attributes["data-pw-min-length"] =
                                                passwordPolicy.passwordMinLength.toString()
                                            if (passwordPolicy.passwordRequireUppercase) {
                                                attributes["data-pw-require-upper"] = "true"
                                            }
                                            if (passwordPolicy.passwordRequireNumber) {
                                                attributes["data-pw-require-number"] = "true"
                                            }
                                            if (passwordPolicy.passwordRequireSpecial) {
                                                attributes["data-pw-require-special"] = "true"
                                            }
                                        }
                                        button(type = ButtonType.button, classes = "field__toggle-pw") {
                                            attributes["data-toggle-password"] = "new_password"
                                            attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
                                            attributes["aria-pressed"] = "false"
                                            attributes["data-visible"] = "false"
                                            inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
                                            inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
                                        }
                                    }
                                }
                                div("field") {
                                    label {
                                        htmlFor = "confirm_password"
                                        +ctx.t("CONFIRM_NEW_PASSWORD")
                                    }
                                    div("field__input-wrap") {
                                        input(type = InputType.password, name = "confirm_password") {
                                            id = "confirm_password"
                                            placeholder = ctx.t("CONFIRM_PASSWORD_PLACEHOLDER")
                                            attributes["autocomplete"] = "new-password"
                                            attributes["data-pw-mismatch-msg"] =
                                                ctx.t("PASSWORDS_DO_NOT_MATCH")
                                            required = true
                                        }
                                        button(type = ButtonType.button, classes = "field__toggle-pw") {
                                            attributes["data-toggle-password"] = "confirm_password"
                                            attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
                                            attributes["aria-pressed"] = "false"
                                            attributes["data-visible"] = "false"
                                            inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
                                            inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
                                        }
                                    }
                                }
                                button(type = ButtonType.submit, classes = "btn") { +ctx.t("RESET_CHANGE_BUTTON") }
                            }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    // -------------------------------------------------------------------------
    // Accept invite — branded page where invited users set their password
    // -------------------------------------------------------------------------

    fun acceptInvitePage(
        tenantSlug: String,
        ctx: ViewContext,
        token: String,
        csrf: String,
        error: String? = null,
        success: Boolean = false,
        passwordPolicy: SecurityConfig = SecurityConfig(),
        continueUrl: String = "/t/$tenantSlug/account/login",
        continueAppName: String? = null,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_INVITE", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    brandBlock(ctx.theme, ctx.workspaceName, app = ctx.app)
                    div("card") {
                        h1("card-title") { +"${ctx.t("INVITE_WELCOME_TITLE")} ${ctx.workspaceName}" }

                        if (success) {
                            div("alert alert-success") { +ctx.t("INVITE_ACCEPT_SIGNED_IN") }
                            a(href = continueUrl, classes = "btn") {
                                +(
                                    continueAppName?.let { ctx.t("INVITE_ACCEPT_CONTINUE_TO_APP", it) }
                                        ?: ctx.t("INVITE_ACCEPT_SIGN_IN")
                                )
                            }
                        } else {
                            p("card-subtitle") { +ctx.t("INVITE_ACCEPT_SUBTITLE") }

                            if (error != null) {
                                div("alert alert-error") { +error }
                            }

                            form(
                                action = "/t/$tenantSlug/accept-invite",
                                encType = FormEncType.applicationXWwwFormUrlEncoded,
                                method = FormMethod.post,
                            ) {
                                input(type = InputType.hidden, name = "token") { value = token }
                                input(type = InputType.hidden, name = "csrf") { value = csrf }

                                div("field") {
                                    label {
                                        htmlFor = "new_password"
                                        +ctx.t("NEW_PASSWORD")
                                    }
                                    div("field__input-wrap") {
                                        input(type = InputType.password, name = "new_password") {
                                            id = "new_password"
                                            placeholder =
                                                ctx.t("PASSWORD_MIN_PLACEHOLDER", passwordPolicy.passwordMinLength)
                                            attributes["autocomplete"] = "new-password"
                                            required = true
                                            attributes["autofocus"] = "true"
                                            attributes["data-pw-min-length"] =
                                                passwordPolicy.passwordMinLength.toString()
                                            if (passwordPolicy.passwordRequireUppercase) {
                                                attributes["data-pw-require-upper"] = "true"
                                            }
                                            if (passwordPolicy.passwordRequireNumber) {
                                                attributes["data-pw-require-number"] = "true"
                                            }
                                            if (passwordPolicy.passwordRequireSpecial) {
                                                attributes["data-pw-require-special"] = "true"
                                            }
                                        }
                                        button(type = ButtonType.button, classes = "field__toggle-pw") {
                                            attributes["data-toggle-password"] = "new_password"
                                            attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
                                            attributes["aria-pressed"] = "false"
                                            attributes["data-visible"] = "false"
                                            inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
                                            inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
                                        }
                                    }
                                }
                                div("field") {
                                    label {
                                        htmlFor = "confirm_password"
                                        +ctx.t("CONFIRM_NEW_PASSWORD")
                                    }
                                    div("field__input-wrap") {
                                        input(type = InputType.password, name = "confirm_password") {
                                            id = "confirm_password"
                                            placeholder = ctx.t("CONFIRM_PASSWORD_PLACEHOLDER")
                                            attributes["autocomplete"] = "new-password"
                                            attributes["data-pw-mismatch-msg"] =
                                                ctx.t("PASSWORDS_DO_NOT_MATCH")
                                            required = true
                                        }
                                        button(type = ButtonType.button, classes = "field__toggle-pw") {
                                            attributes["data-toggle-password"] = "confirm_password"
                                            attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
                                            attributes["aria-pressed"] = "false"
                                            attributes["data-visible"] = "false"
                                            inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
                                            inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
                                        }
                                    }
                                }
                                button(type = ButtonType.submit, classes = "btn") {
                                    +ctx.t("INVITE_ACCEPT_SUBMIT")
                                }
                            }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    // -------------------------------------------------------------------------
    // Magic link — passwordless sign-in request + error pages
    // -------------------------------------------------------------------------

    /**
     * @param sent   True after the send endpoint runs — shows the "check your inbox" copy.
     *               Always `true` on redirect (user enumeration protection), regardless of
     *               whether an email was actually dispatched.
     */
    fun magicLinkPage(
        tenantSlug: String,
        ctx: ViewContext,
        error: String? = null,
        sent: Boolean = false,
        linkTtlMinutes: Int = SecurityConfig().magicLinkTtlMinutes,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_MAGIC_LINK", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        h1("card-title") { +ctx.t("MAGIC_LINK_TITLE") }

                        if (sent) {
                            p("card-subtitle") { +ctx.t("MAGIC_LINK_SUBTITLE_SENT", linkTtlMinutes) }
                            div("footer-link") {
                                a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                            }
                        } else {
                            p("card-subtitle") { +ctx.t("MAGIC_LINK_SUBTITLE_FORM") }

                            if (error != null) {
                                div("alert alert-error") { +error }
                            }

                            form(
                                action = "/t/$tenantSlug/magic-link/send",
                                encType = FormEncType.applicationXWwwFormUrlEncoded,
                                method = FormMethod.post,
                            ) {
                                div("field") {
                                    label {
                                        htmlFor = "email"
                                        +ctx.t("MAGIC_LINK_EMAIL_LABEL")
                                    }
                                    input(type = InputType.email, name = "email") {
                                        id = "email"
                                        placeholder = ctx.t("MAGIC_LINK_EMAIL_PLACEHOLDER")
                                        attributes["autocomplete"] = "email"
                                        required = true
                                        attributes["autofocus"] = "true"
                                    }
                                }
                                button(type = ButtonType.submit, classes = "btn") { +ctx.t("MAGIC_LINK_SUBMIT") }
                            }

                            div("footer-link") {
                                a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                            }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    fun emailOtpEnterEmailPage(
        tenantSlug: String,
        ctx: ViewContext,
        error: String? = null,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_EMAIL_OTP", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    brandBlock(ctx.theme, ctx.workspaceName, app = ctx.app)
                    div("card") {
                        h1("card-title") { +ctx.t("EMAIL_OTP_TITLE") }
                        p("card-subtitle") { +ctx.t("EMAIL_OTP_SUBTITLE_FORM") }
                        if (error != null) {
                            div("alert alert-error") { +error }
                        }
                        form(
                            action = "/t/$tenantSlug/email-otp/send",
                            encType = FormEncType.applicationXWwwFormUrlEncoded,
                            method = FormMethod.post,
                        ) {
                            div("field") {
                                label {
                                    htmlFor = "email"
                                    +ctx.t("EMAIL_OTP_EMAIL_LABEL")
                                }
                                input(type = InputType.email, name = "email") {
                                    id = "email"
                                    placeholder = ctx.t("EMAIL_OTP_EMAIL_PLACEHOLDER")
                                    attributes["autocomplete"] = "email"
                                    required = true
                                    attributes["autofocus"] = "true"
                                }
                            }
                            button(type = ButtonType.submit, classes = "btn") { +ctx.t("EMAIL_OTP_SEND_SUBMIT") }
                        }
                        div("footer-link") {
                            a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    fun emailOtpEnterCodePage(
        tenantSlug: String,
        ctx: ViewContext,
        email: String,
        error: String? = null,
        resent: Boolean = false,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_EMAIL_OTP", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    brandBlock(ctx.theme, ctx.workspaceName, app = ctx.app)
                    div("card") {
                        h1("card-title") { +ctx.t("EMAIL_OTP_VERIFY_TITLE") }
                        p("card-subtitle") {
                            +ctx.t("EMAIL_OTP_VERIFY_SUBTITLE")
                            +" "
                            span { style = "font-weight:500;"; +email }
                        }
                        if (resent) {
                            div("alert alert-success") { +ctx.t("EMAIL_OTP_VERIFY_RESENT") }
                        }
                        if (error != null) {
                            div("alert alert-error") { +error }
                        }
                        form(
                            action = "/t/$tenantSlug/email-otp/verify",
                            encType = FormEncType.applicationXWwwFormUrlEncoded,
                            method = FormMethod.post,
                        ) {
                            div("field") {
                                label {
                                    htmlFor = "code"
                                    +ctx.t("EMAIL_OTP_CODE_LABEL")
                                }
                                input(type = InputType.text, name = "code") {
                                    id = "code"
                                    placeholder = ctx.t("EMAIL_OTP_CODE_PLACEHOLDER")
                                    attributes["autocomplete"] = "one-time-code"
                                    attributes["inputmode"] = "numeric"
                                    attributes["pattern"] = "\\d{6}"
                                    attributes["maxlength"] = "6"
                                    required = true
                                    attributes["autofocus"] = "true"
                                }
                            }
                            button(type = ButtonType.submit, classes = "btn") { +ctx.t("EMAIL_OTP_VERIFY_SUBMIT") }
                        }
                        form(
                            action = "/t/$tenantSlug/email-otp/send",
                            encType = FormEncType.applicationXWwwFormUrlEncoded,
                            method = FormMethod.post,
                        ) {
                            style = "margin-top:16px;text-align:center;"
                            input(type = InputType.hidden, name = "email") { value = email }
                            input(type = InputType.hidden, name = "resend") { value = "true" }
                            button(type = ButtonType.submit, classes = "btn-link") { +ctx.t("EMAIL_OTP_RESEND") }
                        }
                        div("footer-link") {
                            a(href = "/t/$tenantSlug/email-otp") { +ctx.t("EMAIL_OTP_USE_DIFFERENT_EMAIL") }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    fun emailOtpErrorPage(
        tenantSlug: String,
        ctx: ViewContext,
        error: String,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_EMAIL_OTP", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    brandBlock(ctx.theme, ctx.workspaceName, app = ctx.app)
                    div("card") {
                        h1("card-title") { +ctx.t("EMAIL_OTP_ERROR_TITLE") }
                        div("alert alert-error") { +error }
                        div("footer-link") {
                            a(href = "/t/$tenantSlug/email-otp") { +ctx.t("EMAIL_OTP_USE_DIFFERENT_EMAIL") }
                        }
                        div("footer-link") {
                            a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    /**
     * Shown when a magic-link consumption fails — expired, used, revoked, or
     * the user has a pending `CHANGE_PASSWORD` required action.
     */
    /** GET /authorize refusal. Deliberately links nowhere: the only place to send the person is untrusted. */
    fun authorizeErrorPage(
        ctx: ViewContext,
        messageKey: String,
        developerDetail: String,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_AUTHORIZE_ERROR", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        h1("card-title") { +ctx.t("AUTHORIZE_ERROR_TITLE") }
                        div("alert alert-error") { +ctx.t(messageKey, ctx.workspaceName) }
                        p("card-subtitle") { +ctx.t("AUTHORIZE_ERROR_DETAIL", developerDetail) }
                    }
                }
            }
        }

    /** A password-reset link that can't be used, said before the person types a new password. */
    fun resetLinkErrorPage(
        tenantSlug: String,
        ctx: ViewContext,
        state: ResetLinkState,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_RESET", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    brandBlock(ctx.theme, ctx.workspaceName, app = ctx.app)
                    div("card") {
                        h1("card-title") {
                            +ctx.t(if (state == ResetLinkState.EXPIRED) "RESET_LINK_EXPIRED_TITLE" else "RESET_TITLE")
                        }
                        div("alert alert-error") {
                            +ctx.t(
                                when (state) {
                                    ResetLinkState.EXPIRED -> "RESET_LINK_EXPIRED"
                                    ResetLinkState.USED -> "RESET_LINK_USED"
                                    else -> "RESET_LINK_INVALID"
                                },
                            )
                        }
                        a(href = "/t/$tenantSlug/forgot-password", classes = "btn") { +ctx.t("RESET_REQUEST_NEW") }
                        div("footer-link") {
                            a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                        }
                    }
                }
            }
        }

    fun magicLinkErrorPage(
        tenantSlug: String,
        ctx: ViewContext,
        error: String,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_MAGIC_LINK", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    brandBlock(ctx.theme, ctx.workspaceName, app = ctx.app)
                    div("card") {
                        h1("card-title") { +ctx.t("MAGIC_LINK_ERROR_TITLE") }
                        div("alert alert-error") { +error }
                        div("footer-link") {
                            a(href = "/t/$tenantSlug/magic-link") { +ctx.t("MAGIC_LINK_REQUEST_NEW") }
                        }
                        div("footer-link") {
                            a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    /**
     * Shown when a provider signed the person in and the workspace refused to create an account.
     *
     * The sequence is what the copy has to survive: the person typed nothing wrong, authenticated
     * somewhere else, and came back rejected — so the page says the sign-in worked, says the
     * workspace is what refused, and names which of the two rules applied. It renders no password
     * field and offers no credential reset, because a page that looks like a wrong-password page
     * sends someone to change a credential that was never involved.
     */
    fun jitRefusedPage(
        tenantSlug: String,
        ctx: ViewContext,
        providerName: String,
        refusal: JitRefusal,
        reference: String,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_ACCESS_REFUSED", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        h1("card-title") { +ctx.t("JIT_REFUSED_TITLE") }
                        p("card-subtitle") {
                            +ctx.t("JIT_REFUSED_AUTHENTICATED", providerName, ctx.workspaceName)
                        }
                        div("alert alert-error") {
                            p {
                                strong {
                                    +ctx.t(
                                        when (refusal) {
                                            JitRefusal.EMAIL_NOT_VERIFIED -> "JIT_REFUSED_EMAIL_NOT_VERIFIED_HEADING"
                                            JitRefusal.DOMAIN_NOT_ALLOWED -> "JIT_REFUSED_DOMAIN_NOT_ALLOWED_HEADING"
                                            JitRefusal.USERNAME_CONFLICT -> "JIT_REFUSED_USERNAME_CONFLICT_HEADING"
                                        },
                                    )
                                }
                            }
                            p {
                                +ctx.t(
                                    when (refusal) {
                                        JitRefusal.EMAIL_NOT_VERIFIED -> "JIT_REFUSED_EMAIL_NOT_VERIFIED_BODY"
                                        JitRefusal.DOMAIN_NOT_ALLOWED -> "JIT_REFUSED_DOMAIN_NOT_ALLOWED_BODY"
                                        JitRefusal.USERNAME_CONFLICT -> "JIT_REFUSED_USERNAME_CONFLICT_BODY"
                                    },
                                    providerName,
                                    ctx.workspaceName,
                                )
                            }
                        }
                        p("card-subtitle") { +ctx.t("JIT_REFUSED_REFERENCE", reference) }
                        div("footer-link") {
                            a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    // -------------------------------------------------------------------------
    // Forced password change — admin-triggered temporary password flow
    // -------------------------------------------------------------------------

    /**
     * Consumes a TEMP_PASSWORD token. Shape mirrors [acceptInvitePage] —
     * different target URL, different copy.
     */
    fun forceChangePasswordPage(
        tenantSlug: String,
        ctx: ViewContext,
        token: String,
        error: String? = null,
        success: Boolean = false,
        passwordPolicy: SecurityConfig = SecurityConfig(),
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_FORCE_CHANGE", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    brandBlock(ctx.theme, ctx.workspaceName, app = ctx.app)
                    div("card") {
                        h1("card-title") { +ctx.t("FORCE_CHANGE_TITLE") }

                        if (success) {
                            div("alert alert-success") { +ctx.t("FORCE_CHANGE_SUCCESS") }
                            div("footer-link") {
                                a(href = signInHref(tenantSlug)) { +ctx.t("FORCE_CHANGE_GO_SIGN_IN") }
                            }
                        } else {
                            p("card-subtitle") {
                                +ctx.t("FORCE_CHANGE_SUBTITLE_LINE1")
                                +ctx.t("FORCE_CHANGE_SUBTITLE_LINE2")
                            }

                            if (error != null) {
                                div("alert alert-error") { +error }
                            }

                            form(
                                action = "/t/$tenantSlug/change-password",
                                encType = FormEncType.applicationXWwwFormUrlEncoded,
                                method = FormMethod.post,
                            ) {
                                input(type = InputType.hidden, name = "token") { value = token }

                                div("field") {
                                    label {
                                        htmlFor = "new_password"
                                        +ctx.t("NEW_PASSWORD")
                                    }
                                    div("field__input-wrap") {
                                        input(type = InputType.password, name = "new_password") {
                                            id = "new_password"
                                            placeholder =
                                                ctx.t(
                                                    "PASSWORD_MIN_PLACEHOLDER",
                                                    passwordPolicy.passwordMinLength,
                                                )
                                            attributes["autocomplete"] = "new-password"
                                            required = true
                                            attributes["autofocus"] = "true"
                                            attributes["data-pw-min-length"] =
                                                passwordPolicy.passwordMinLength.toString()
                                            if (passwordPolicy.passwordRequireUppercase) {
                                                attributes["data-pw-require-upper"] = "true"
                                            }
                                            if (passwordPolicy.passwordRequireNumber) {
                                                attributes["data-pw-require-number"] = "true"
                                            }
                                            if (passwordPolicy.passwordRequireSpecial) {
                                                attributes["data-pw-require-special"] = "true"
                                            }
                                        }
                                        button(type = ButtonType.button, classes = "field__toggle-pw") {
                                            attributes["data-toggle-password"] = "new_password"
                                            attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
                                            attributes["aria-pressed"] = "false"
                                            attributes["data-visible"] = "false"
                                            inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
                                            inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
                                        }
                                    }
                                }
                                div("field") {
                                    label {
                                        htmlFor = "confirm_password"
                                        +ctx.t("CONFIRM_NEW_PASSWORD")
                                    }
                                    div("field__input-wrap") {
                                        input(type = InputType.password, name = "confirm_password") {
                                            id = "confirm_password"
                                            placeholder = ctx.t("CONFIRM_PASSWORD_PLACEHOLDER")
                                            attributes["autocomplete"] = "new-password"
                                            attributes["data-pw-mismatch-msg"] = ctx.t("PASSWORDS_DO_NOT_MATCH")
                                            required = true
                                        }
                                        button(type = ButtonType.button, classes = "field__toggle-pw") {
                                            attributes["data-toggle-password"] = "confirm_password"
                                            attributes["aria-label"] = ctx.t("AUTH_SHOW_PASSWORD")
                                            attributes["aria-pressed"] = "false"
                                            attributes["data-visible"] = "false"
                                            inlineSvgIcon("eye", ctx.t("AUTH_ICON_SHOW"), cssClass = "icon-eye")
                                            inlineSvgIcon("eye-off", ctx.t("AUTH_ICON_HIDE"), cssClass = "icon-eye-off")
                                        }
                                    }
                                }
                                button(type = ButtonType.submit, classes = "btn") { +ctx.t("FORCE_CHANGE_SUBMIT") }
                            }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    // -------------------------------------------------------------------------
    // Email verification — result page after clicking the verification link
    // -------------------------------------------------------------------------

    /**
     * @param success  True when verification succeeded, false on any error.
     * @param message  Shown to the user — success confirmation or error reason.
     */
    /**
     * "Check your email": the link is on its way to [email]. It reads the same whether an account
     * was created, a sign-in is waiting, or the sign-up hit a taken email or username.
     */
    fun checkEmailPage(
        tenantSlug: String,
        ctx: ViewContext,
        email: String,
        resent: Boolean = false,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_VERIFY_EMAIL", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        h1("card-title") { +ctx.t("CHECK_EMAIL_TITLE") }
                        p("card-subtitle") { +ctx.t("CHECK_EMAIL_BODY", email) }
                        if (resent) {
                            div("alert alert-success") { +ctx.t("CHECK_EMAIL_RESENT") }
                        } else {
                            p("hint") { +ctx.t("CHECK_EMAIL_HINT") }
                        }
                        form(
                            action = "/t/$tenantSlug/verify-email/resend",
                            encType = FormEncType.applicationXWwwFormUrlEncoded,
                            method = FormMethod.post,
                        ) {
                            button(type = ButtonType.submit, classes = "btn") { +ctx.t("CHECK_EMAIL_RESEND") }
                        }
                        form(
                            action = "/t/$tenantSlug/verify-email/change",
                            encType = FormEncType.applicationXWwwFormUrlEncoded,
                            method = FormMethod.post,
                            classes = "footer-link",
                        ) {
                            button(type = ButtonType.submit, classes = "btn-link") { +ctx.t("CHECK_EMAIL_USE_ANOTHER") }
                        }
                    }
                }
            }
        }

    fun verifyEmailPage(
        tenantSlug: String,
        ctx: ViewContext,
        success: Boolean,
        message: String,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_VERIFY_EMAIL", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    brandBlock(ctx.theme, ctx.workspaceName, app = ctx.app)
                    div("card") {
                        h1("card-title") {
                            +ctx.t(if (success) "VERIFY_EMAIL_CONFIRMED_TITLE" else "VERIFY_EMAIL_TITLE")
                        }

                        if (success) {
                            div("alert alert-success") { +message }
                            div("footer-link") {
                                a(href = signInHref(tenantSlug)) { +ctx.t("VERIFY_EMAIL_SIGN_IN") }
                            }
                        } else {
                            p("card-subtitle") { +ctx.t("VERIFY_EMAIL_PROBLEM") }
                            div("alert alert-error") { +message }
                            div("footer-link") {
                                a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                            }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    // -------------------------------------------------------------------------
    // Social registration completion page
    // -------------------------------------------------------------------------

    /**
     * Shown when a social login arrives but no existing account matches the provider identity
     * or email. The user confirms (or adjusts) their username before the account is created.
     *
     * @param prefillUsername  Derived from the provider email prefix — user can change it.
     * @param prefillFullName  From the provider profile name — user can change it.
     * @param email            From the provider — read-only (cannot be changed here).
     * @param providerName     Display name of the provider (e.g. "Google").
     */
    fun socialRegistrationPage(
        tenantSlug: String,
        ctx: ViewContext,
        providerName: String,
        email: String,
        prefillUsername: String = "",
        prefillFullName: String = "",
        error: String? = null,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_REGISTER", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                div("shell") {
                    appBrandVars(ctx.app)
                    div("brand") {
                        div("brand-name") { +ctx.workspaceName }
                        ctx.app?.takeIf { ctx.theme.showSignInApp }?.let { appBadge(it) }
                    }
                    div("card") {
                        h1("card-title") { +ctx.t("SOCIAL_REG_TITLE") }
                        p("card-subtitle") { +ctx.t("SOCIAL_REG_SUBTITLE", providerName) }

                        if (error != null) {
                            div("alert alert-error") { +error }
                        }

                        form(
                            action = "complete-registration",
                            encType = FormEncType.applicationXWwwFormUrlEncoded,
                            method = FormMethod.post,
                        ) {
                            // Email is read-only — it comes from the provider and is shown for context
                            div("field") {
                                label {
                                    htmlFor = "email_display"
                                    +ctx.t("SOCIAL_REG_EMAIL_FROM", providerName)
                                }
                                input(type = InputType.email, name = "email_display") {
                                    id = "email_display"
                                    value = email
                                    disabled = true
                                }
                            }
                            div("field") {
                                label {
                                    htmlFor = "full_name"
                                    +ctx.t("REGISTER_FULL_NAME")
                                }
                                input(type = InputType.text, name = "full_name") {
                                    id = "full_name"
                                    placeholder = ctx.t("SOCIAL_REG_FULL_NAME_PLACEHOLDER")
                                    value = prefillFullName
                                    attributes["autocomplete"] = "name"
                                }
                            }
                            div("field") {
                                label {
                                    htmlFor = "username"
                                    +ctx.t("REGISTER_USERNAME")
                                }
                                input(type = InputType.text, name = "username") {
                                    id = "username"
                                    placeholder = ctx.t("SOCIAL_REG_USERNAME_PLACEHOLDER")
                                    value = prefillUsername
                                    attributes["autocomplete"] = "username"
                                    attributes["autofocus"] = "true"
                                    attributes["pattern"] = "[a-zA-Z0-9_]+"
                                    required = true
                                }
                            }
                            button(type = ButtonType.submit, classes = "btn") { +ctx.t("SOCIAL_REG_SUBMIT") }
                        }

                        div("footer-link") {
                            +ctx.t("REGISTER_HAS_ACCOUNT")
                            a(href = signInHref(tenantSlug)) { +ctx.t("REGISTER_SIGN_IN") }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    // -------------------------------------------------------------------------
    // MFA Challenge page
    // -------------------------------------------------------------------------

    /** The consent screen: what [request]'s application asks for, with Allow and Deny. */
    fun consentPage(
        tenantSlug: String,
        ctx: ViewContext,
        request: com.kauth.domain.service.ConsentRequest,
        nonce: String,
    ): HTML.() -> Unit =
        {
            val app = request.application
            head { authHead(ctx.t("CONSENT_PAGE_TITLE", app.name), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        div("consent-app") {
                            val icon = app.iconUrl
                            if (icon != null) {
                                img(alt = "", src = icon, classes = "consent-app-icon")
                            } else {
                                span("consent-app-icon") { +app.name.take(1).uppercase() }
                            }
                            h1("card-title") { +ctx.t("CONSENT_TITLE", app.name) }
                        }
                        p("card-subtitle") {
                            +ctx.t("CONSENT_SIGNED_IN_AS", request.user.email.ifBlank { request.user.username })
                        }
                        p("consent-lead") { +ctx.t("CONSENT_WILL_ALLOW", app.name) }
                        ul("consent-scopes") {
                            request.scopes.forEach { item ->
                                li("consent-scope") {
                                    when {
                                        item.isIdentity -> +ctx.t("CONSENT_SCOPE_${item.scope.uppercase()}")
                                        item.description != null -> +item.description
                                        else -> code { +item.scope }
                                    }
                                    item.apiName?.let { span("consent-scope-api") { +it } }
                                }
                            }
                        }
                        form(action = "/t/$tenantSlug/consent", method = FormMethod.post) {
                            input(type = InputType.hidden, name = "nonce") { value = nonce }
                            div("consent-actions") {
                                button(type = ButtonType.submit, classes = "btn btn--ghost") {
                                    name = "decision"
                                    value = "deny"
                                    +ctx.t("CONSENT_DENY")
                                }
                                button(type = ButtonType.submit, classes = "btn") {
                                    name = "decision"
                                    value = "allow"
                                    +ctx.t("CONSENT_ALLOW")
                                }
                            }
                        }
                        p("consent-note") { +ctx.t("CONSENT_NOTE") }
                    }
                }
            }
        }

    /** The consent request is gone: it expired, was already answered, or its application was disabled. */
    fun consentExpiredPage(
        ctx: ViewContext,
        detail: String? = null,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("CONSENT_EXPIRED_TITLE"), ctx.theme) }
            body {
                demoBanner()
                authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                    div("card") {
                        h1("card-title") { +ctx.t("CONSENT_EXPIRED_TITLE") }
                        p("card-subtitle") { +ctx.t("CONSENT_EXPIRED_BODY") }
                        if (detail != null) div("alert alert-error") { +detail }
                    }
                }
            }
        }

    fun mfaChallengePage(
        tenantSlug: String,
        ctx: ViewContext,
        error: String? = null,
    ): HTML.() -> Unit =
        {
            head { authHead(ctx.t("AUTH_PAGE_TITLE_MFA", ctx.workspaceName), ctx.theme) }
            body {
                demoBanner()
                authShell(
                    ctx.workspaceName,
                    ctx.theme,
                    ctx.app,
                    brandExtra = { div("brand-tagline") { +ctx.t("MFA_TAGLINE") } },
                ) {
                    div("card") {
                        h1("card-title") { +ctx.t("MFA_VERIFY_IDENTITY") }
                        p("card-subtitle") { +ctx.t("MFA_SUBTITLE") }

                        if (error != null) {
                            div("alert alert-error") { +error }
                        }

                        form(action = "/t/$tenantSlug/mfa-challenge", method = FormMethod.post) {
                            div("field") {
                                label {
                                    htmlFor = "code"
                                    +ctx.t("MFA_CODE_LABEL")
                                }
                                input(type = InputType.text, name = "code") {
                                    id = "code"
                                    placeholder = ctx.t("MFA_CODE_PLACEHOLDER")
                                    autoComplete = "off"
                                    autoFocus = true
                                    attributes["inputmode"] = "numeric"
                                    attributes["pattern"] = "[0-9a-fA-F]*"
                                }
                            }

                            button(type = ButtonType.submit, classes = "btn") { +ctx.t("MFA_VERIFY_BUTTON") }
                        }

                        div("footer-link") {
                            a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") }
                        }
                    }
                    p("copyright") {
                        +ctx.t(
                            "AUTH_COPYRIGHT_TEMPLATE",
                            java.time.Year.now().toString(),
                            ctx.workspaceName,
                        )
                        a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                    }
                }
            }
        }

    // -------------------------------------------------------------------------
    // Second-factor setup inside the sign-in (workspace requires MFA, user has none)
    // -------------------------------------------------------------------------

    private fun HTML.mfaEnrollShell(
        ctx: ViewContext,
        withSetupScript: Boolean = false,
        content: DIV.() -> Unit,
    ) {
        head { authHead(ctx.t("AUTH_PAGE_TITLE_MFA_ENROLL", ctx.workspaceName), ctx.theme) }
        body {
            demoBanner()
            authShell(
                ctx.workspaceName,
                ctx.theme,
                ctx.app,
                brandExtra = { div("brand-tagline") { +ctx.t("MFA_TAGLINE") } },
            ) {
                div("card") { content() }
                p("copyright") {
                    +ctx.t("AUTH_COPYRIGHT_TEMPLATE", java.time.Year.now().toString(), ctx.workspaceName)
                    a(href = "https://kotauth.com", target = "_blank") { +ctx.t("AUTH_KOTAUTH_LINK") }
                }
            }
            if (withSetupScript) {
                script(src = "/static/js/kotauth-mfa-setup.min.js?v=${AppInfo.assetVersion}") {
                    attributes["defer"] = "true"
                    JsIntegrity.mfaSetup?.let { attributes["integrity"] = it }
                    attributes["crossorigin"] = "anonymous"
                }
            }
        }
    }

    private fun FlowContent.backToSignIn(
        tenantSlug: String,
        ctx: ViewContext,
    ) {
        div("footer-link") { a(href = signInHref(tenantSlug)) { +ctx.t("AUTH_BACK_TO_SIGN_IN") } }
    }

    fun mfaEnrollIntroPage(
        tenantSlug: String,
        ctx: ViewContext,
    ): HTML.() -> Unit =
        {
            mfaEnrollShell(ctx) {
                h1("card-title") { +ctx.t("MFA_ENROLL_TITLE") }
                p("card-subtitle") { +ctx.t("MFA_ENROLL_INTRO", ctx.workspaceName) }
                p("mfa-enroll-apps") { +ctx.t("MFA_ENROLL_APPS") }
                form(action = "/t/$tenantSlug/mfa-enroll/start", method = FormMethod.post) {
                    button(type = ButtonType.submit, classes = "btn") { +ctx.t("MFA_ENROLL_START_BUTTON") }
                }
                backToSignIn(tenantSlug, ctx)
            }
        }

    fun mfaEnrollSetupPage(
        tenantSlug: String,
        ctx: ViewContext,
        totpUri: String,
        error: String? = null,
    ): HTML.() -> Unit =
        {
            val secret = Regex("[?&]secret=([A-Z2-7]+)", RegexOption.IGNORE_CASE).find(totpUri)?.groupValues?.get(1)
            mfaEnrollShell(ctx, withSetupScript = true) {
                h1("card-title") { +ctx.t("MFA_ENROLL_SCAN_TITLE") }
                p("card-subtitle") { +ctx.t("MFA_ENROLL_SCAN_SUBTITLE") }
                if (error != null) {
                    div("alert alert-error") { +error }
                }
                div("mfa-qr") {
                    id = "mfa-qr"
                    attributes["data-totp-uri"] = totpUri
                    attributes["role"] = "img"
                    attributes["aria-label"] = ctx.t("MFA_ENROLL_QR_LABEL")
                }
                if (secret != null) {
                    p("mfa-manual-key") {
                        +ctx.t("MFA_ENROLL_MANUAL_KEY")
                        +" "
                        code { +secret }
                    }
                }
                form(action = "/t/$tenantSlug/mfa-enroll/verify", method = FormMethod.post) {
                    div("field") {
                        label {
                            htmlFor = "code"
                            +ctx.t("MFA_ENROLL_CODE_LABEL")
                        }
                        input(type = InputType.text, name = "code") {
                            id = "code"
                            placeholder = "000000"
                            autoComplete = "one-time-code"
                            autoFocus = true
                            required = true
                            maxLength = "6"
                            attributes["inputmode"] = "numeric"
                            attributes["pattern"] = "[0-9]{6}"
                        }
                    }
                    button(type = ButtonType.submit, classes = "btn") { +ctx.t("MFA_ENROLL_VERIFY_BUTTON") }
                }
                backToSignIn(tenantSlug, ctx)
            }
        }

    /**
     * Shown once the new factor is verified. [recoveryCodes] are shown only here, once; a reload
     * lands on this page without them. With [error] the sign-in could not be finished.
     */
    fun mfaEnrollDonePage(
        tenantSlug: String,
        ctx: ViewContext,
        recoveryCodes: List<String> = emptyList(),
        error: String? = null,
    ): HTML.() -> Unit =
        {
            mfaEnrollShell(ctx, withSetupScript = recoveryCodes.isNotEmpty()) {
                h1("card-title") { +ctx.t("MFA_ENROLL_DONE_TITLE") }
                if (error != null) {
                    div("alert alert-error") { +error }
                    backToSignIn(tenantSlug, ctx)
                    return@mfaEnrollShell
                }
                if (recoveryCodes.isEmpty()) {
                    p("card-subtitle") { +ctx.t("MFA_ENROLL_DONE_NO_CODES") }
                } else {
                    p("card-subtitle") { +ctx.t("MFA_ENROLL_RECOVERY_INTRO") }
                    ul("mfa-recovery-codes") {
                        id = "mfa-recovery-codes"
                        recoveryCodes.forEach { li { code { +it } } }
                    }
                    button(type = ButtonType.button, classes = "btn btn--ghost mfa-copy-codes") {
                        attributes["data-action"] = "copy-recovery-codes"
                        attributes["data-copied-label"] = ctx.t("MFA_ENROLL_COPIED")
                        hidden = true
                        +ctx.t("MFA_ENROLL_COPY_CODES")
                    }
                }
                form(action = "/t/$tenantSlug/mfa-enroll/complete", method = FormMethod.post) {
                    if (recoveryCodes.isNotEmpty()) {
                        label("mfa-codes-saved") {
                            input(type = InputType.checkBox, name = "saved") { required = true }
                            +" "
                            +ctx.t("MFA_ENROLL_CODES_SAVED")
                        }
                    }
                    button(type = ButtonType.submit, classes = "btn") { +ctx.t("MFA_ENROLL_CONTINUE") }
                }
            }
        }

    /**
     * The contents of one social sign-in button. A provider key is an open string, so the
     * compiler cannot check this for exhaustiveness.
     *
     * This fallback is live as of Phase 2: [enabledProviders] is read from
     * identityProviderRepository, and the admin save route now writes any well-formed key, so a
     * brokered OIDC provider reaches this branch and is rendered from the operator's display
     * name, or from its own key when they set none.
     */
    private fun FlowContent.socialProviderButton(
        provider: LoginProvider,
        ctx: ViewContext,
    ) {
        val chosen = provider.displayName?.takeIf { it.isNotBlank() }
        val icon =
            when (provider.key) {
                ProviderKey.GOOGLE -> "google-logo"
                ProviderKey.GITHUB -> "github-logo"
                else -> "globe"
            }
        val fallbackName =
            when (provider.key) {
                ProviderKey.GOOGLE -> ctx.t("LOGIN_PROVIDER_GOOGLE")
                ProviderKey.GITHUB -> ctx.t("LOGIN_PROVIDER_GITHUB")
                else -> EnglishStrings.providerDisplayName(provider.key)
            }
        val label =
            when {
                chosen != null -> ctx.t("LOGIN_CONTINUE_GENERIC").replace("{provider}", chosen)
                provider.key == ProviderKey.GOOGLE -> ctx.t("LOGIN_CONTINUE_GOOGLE")
                provider.key == ProviderKey.GITHUB -> ctx.t("LOGIN_CONTINUE_GITHUB")
                else -> ctx.t("LOGIN_CONTINUE_GENERIC").replace("{provider}", fallbackName)
            }
        span("social-icon") { inlineSvgIcon(iconName = icon, ariaLabel = chosen ?: fallbackName) }
        +label
    }
}

/**
 * One provider as the sign-in page needs it: the key that builds the URL, and the label the
 * operator chose for it. Narrowing to [ProviderKey] at the call sites is what left
 * `IDP_DISPLAY_NAME_HINT` promising a label the button never showed.
 */
data class LoginProvider(
    val key: ProviderKey,
    val displayName: String? = null,
)

/** The enabled rows of a tenant, as the sign-in and registration pages want them. */
internal fun List<IdentityProvider>.asLoginProviders(): List<LoginProvider> =
    map { LoginProvider(it.provider, it.displayName) }

/**
 * Holds form values to re-populate the registration form after a failed submission.
 * Passwords are intentionally excluded — never re-populate password fields.
 */
data class RegisterPrefill(
    val username: String = "",
    val email: String = "",
    val fullName: String = "",
)

/**
 * Where "sign in" links on the hosted pages go. GET /authorize resumes the application's sign-in
 * from the auth-context cookie while one is open, and sends the browser to the account portal's
 * sign-in otherwise, so the link never drops an application's flow.
 */
internal fun signInHref(tenantSlug: String): String = "/t/$tenantSlug/authorize"
