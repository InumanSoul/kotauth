package com.kauth.adapter.web.auth

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.adapter.web.providerIconName
import com.kauth.domain.model.ProviderKey
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.FlowOrPhrasingContent
import kotlinx.html.FormEncType
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.p
import kotlinx.html.span

/** The id of the form holding a typed email address, so a second submit elsewhere can post it. */
internal const val EMAIL_SIGN_IN_FORM_ID = "email-sign-in"

/** How a workspace offers email sign-in, which decides one label and one target for it. */
internal enum class EmailSignIn(
    val labelKey: String,
    val pagePath: String,
    val sendPath: String,
) {
    LINK("LOGIN_EMAIL_LINK", "/magic-link", "/magic-link/send"),
    CODE("LOGIN_EMAIL_CODE", "/email-otp", "/email-otp/send"),

    /** Both on: the code page, which offers the link as a second submit. */
    BOTH("LOGIN_EMAIL_CONTINUE", "/email-otp", "/email-otp/send"),
    ;

    companion object {
        fun of(
            magicLink: Boolean,
            emailCode: Boolean,
        ): EmailSignIn? =
            when {
                magicLink && emailCode -> BOTH
                emailCode -> CODE
                magicLink -> LINK
                else -> null
            }
    }
}

/** The email entry in the methods list. */
internal sealed interface EmailMethod {
    /** A link to the email page. */
    data class Page(
        val signIn: EmailSignIn,
    ) : EmailMethod

    /**
     * A form of its own sending to the account [identifier] names, for a step that already has it:
     * a code where the workspace sends codes, else a link.
     */
    data class SendToIdentifier(
        val identifier: String,
        val signIn: EmailSignIn,
    ) : EmailMethod

    /** A second submit of the form [formId], posting the address typed there to the link endpoint. */
    data class LinkInstead(
        val formId: String = EMAIL_SIGN_IN_FORM_ID,
    ) : EmailMethod
}

/**
 * The alternatives to the page's primary block, as one list of equal buttons: passkey, email,
 * then providers in operator order. [afterPrimary] puts a single "or" above them; without a
 * primary block the list sits directly under the header.
 */
internal fun FlowContent.signInMethods(
    tenantSlug: String,
    ctx: ViewContext,
    afterPrimary: Boolean,
    passkey: Boolean = false,
    email: EmailMethod? = null,
    providers: List<LoginProvider> = emptyList(),
    oauthParams: AuthView.OAuthParams = AuthView.OAuthParams(),
) {
    if (!passkey && email == null && providers.isEmpty()) return
    if (afterPrimary) {
        div("auth-divider") { span { +ctx.t("AUTH_OR") } }
    }
    if (passkey) {
        div("alert alert-error") {
            id = "passkey-error"
            attributes["hidden"] = "hidden"
            attributes["role"] = "alert"
        }
    }
    div("auth-methods") {
        if (passkey) {
            // passkey-signin-btn is the script's hook; it has no styles of its own.
            button(type = ButtonType.button, classes = "btn-method passkey-signin-btn") {
                methodIcon(iconName = "key")
                span { +ctx.t("AUTH_LOGIN_PASSKEY_BUTTON") }
            }
        }
        when (email) {
            is EmailMethod.Page ->
                a(href = "/t/$tenantSlug${email.signIn.pagePath}", classes = "btn-method") {
                    methodIcon(iconName = "mail")
                    span { +ctx.t(email.signIn.labelKey) }
                }
            is EmailMethod.LinkInstead ->
                button(type = ButtonType.submit, classes = "btn-method") {
                    attributes["form"] = email.formId
                    attributes["formaction"] = "/t/$tenantSlug${EmailSignIn.LINK.sendPath}"
                    methodIcon(iconName = "mail")
                    span { +ctx.t("AUTH_EMAIL_LINK_INSTEAD") }
                }
            is EmailMethod.SendToIdentifier ->
                // display: contents, so the button lays out as one of the list's own.
                form(
                    action = "/t/$tenantSlug${email.signIn.sendPath}",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                    classes = "auth-methods__form",
                ) {
                    input(type = InputType.hidden, name = "identifier") { value = email.identifier }
                    button(type = ButtonType.submit, classes = "btn-method") {
                        methodIcon(iconName = "mail")
                        val key =
                            if (email.signIn ==
                                EmailSignIn.LINK
                            ) {
                                "AUTH_EMAIL_LINK_INSTEAD"
                            } else {
                                "AUTH_EMAIL_CODE_INSTEAD"
                            }
                        span { +ctx.t(key) }
                    }
                }
            null -> Unit
        }
        providerButtons(tenantSlug, ctx, providers, oauthParams)
    }
}

/** One provider reads "Continue with X" at full width; several share a grid, labelled by name. */
private fun FlowContent.providerButtons(
    tenantSlug: String,
    ctx: ViewContext,
    providers: List<LoginProvider>,
    oauthParams: AuthView.OAuthParams,
) {
    val query = oauthParams.toQueryString()

    fun href(provider: LoginProvider) = "/t/$tenantSlug/auth/social/${provider.key.value}/redirect$query"

    val single = providers.singleOrNull()
    if (single != null) {
        a(href = href(single), classes = "btn-method") {
            methodIcon(iconName = providerIconName(single.key))
            span { +providerContinueLabel(single, ctx) }
        }
        return
    }
    if (providers.isEmpty()) return
    div("auth-methods__grid") {
        for (provider in providers) {
            a(href = href(provider), classes = "btn-method") {
                attributes["aria-label"] = providerContinueLabel(provider, ctx)
                methodIcon(iconName = providerIconName(provider.key))
                span { +providerName(provider, ctx) }
            }
        }
    }
}

internal fun FlowOrPhrasingContent.methodIcon(iconName: String) {
    span("btn-method__icon") { inlineSvgIcon(iconName = iconName, ariaLabel = "", decorative = true) }
}

/** The provider's name: the operator's label, else the built-in brand, else the key title-cased. */
internal fun providerName(
    provider: LoginProvider,
    ctx: ViewContext,
): String =
    provider.displayName?.takeIf { it.isNotBlank() }
        ?: when (provider.key) {
            ProviderKey.GOOGLE -> ctx.t("LOGIN_PROVIDER_GOOGLE")
            ProviderKey.GITHUB -> ctx.t("LOGIN_PROVIDER_GITHUB")
            else -> EnglishStrings.providerDisplayName(provider.key)
        }

/** "Continue with X", using the built-in phrasing for the two brands when the operator set no label. */
internal fun providerContinueLabel(
    provider: LoginProvider,
    ctx: ViewContext,
): String =
    when {
        provider.displayName.isNullOrBlank() && provider.key == ProviderKey.GOOGLE -> ctx.t("LOGIN_CONTINUE_GOOGLE")
        provider.displayName.isNullOrBlank() && provider.key == ProviderKey.GITHUB -> ctx.t("LOGIN_CONTINUE_GITHUB")
        else -> ctx.t("LOGIN_CONTINUE_GENERIC").replace("{provider}", providerName(provider, ctx))
    }

/** The line under the card that switches between signing in and signing up. */
internal fun FlowContent.authSwitch(
    prompt: String,
    linkText: String,
    href: String,
) {
    p("auth-switch") {
        +prompt
        a(href = href) { +linkText }
    }
}
