package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.ApiKey
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.DEFAULT_OIDC_SCOPES
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.ProviderKind
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.socialCallbackUrl
import com.kauth.domain.model.socialCallbackUrlTemplate
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.DiscoveryProbe
import kotlinx.html.*

/**
 * The identity providers on the sign-in methods page: what is configured, each with a way to its own
 * page and its own switch, and a menu of what can be added.
 *
 * Configuration lives on a per-provider route rather than expanded inline: the save idiom is
 * POST-redirect-GET, which would collapse an inline disclosure on every save. Each row carries a
 * recent-failure count, since a list that hides a broken provider is worse than none. A switch is
 * its own write, so the rows sit outside the page's dirty form.
 */
internal fun FlowContent.identityProvidersSection(
    slug: String,
    providers: List<IdentityProvider>,
    failures: Map<ProviderKey, List<SignInFailureRow>>,
) {
    val base = "/admin/workspaces/$slug/settings/identity-providers"
    val configured = providers.sortedBy { it.provider.value }
    div("ov-card ov-card--menu") {
        id = "providers"
        div("ov-card__section-label") {
            h2("ov-card__title") { +EnglishStrings.SIGN_IN_METHODS_PROVIDERS_SECTION }
            addProviderMenu(base, configured.map { it.provider }.toSet())
        }
        p("ov-card__intro") { +EnglishStrings.SIGN_IN_METHODS_PROVIDERS_HINT }
        p("ov-card__intro provider-held") {
            attributes["data-provider-held"] = ""
            attributes["role"] = "status"
            hidden = true
            +EnglishStrings.SIGN_IN_METHODS_PROVIDER_HELD
        }
        if (configured.isEmpty()) {
            emptyLine(EnglishStrings.SIGN_IN_METHODS_PROVIDERS_NONE)
        } else {
            configured.forEach { provider ->
                providerRow(base, provider, failures[provider.provider].orEmpty())
            }
        }
        p("ov-card__footer") { +EnglishStrings.SIGN_IN_METHODS_PROVIDERS_FOOTER }
    }
}

/**
 * The reserved keys are a fixed set, so their items go straight to the provider's own page; once
 * configured they are in the list instead. Anything else needs a key, which the add page asks for.
 */
private fun FlowContent.addProviderMenu(
    base: String,
    configuredKeys: Set<ProviderKey>,
) {
    dropdownMenu(EnglishStrings.SIGN_IN_METHODS_ADD_PROVIDER) {
        listOf(ProviderKey.GOOGLE, ProviderKey.GITHUB)
            .filter { it !in configuredKeys }
            .forEach { key ->
                link(
                    "$base/${key.value}",
                    EnglishStrings.providerDisplayName(key),
                    hint = EnglishStrings.IDP_TILE_OAUTH2_HINT,
                )
            }
        link("$base/new", EnglishStrings.IDP_KIND_OIDC, hint = EnglishStrings.IDP_TILE_OIDC_HINT)
    }
}

/** One configured provider: its name and what it is, any recent failures, Configure, and its switch. */
private fun FlowContent.providerRow(
    base: String,
    provider: IdentityProvider,
    failures: List<SignInFailureRow>,
) {
    val href = "$base/${provider.provider.value}"
    val name = provider.displayName?.takeIf { it.isNotBlank() } ?: EnglishStrings.providerDisplayName(provider.provider)
    div("toggle-row provider-row") {
        attributes["data-provider"] = provider.provider.value
        div("toggle-row__body") {
            span("toggle-row__title") {
                +name
                if (failures.isNotEmpty()) {
                    +" "
                    span("badge badge--danger") { +EnglishStrings.recentFailures(failures.size) }
                }
            }
            div("toggle-row__desc") { +providerSummary(provider) }
        }
        a(href, classes = "btn btn--ghost btn--sm") { +EnglishStrings.SIGN_IN_METHODS_CONFIGURE }
        providerEnabledSwitch("$href/enabled", provider, name)
    }
}

/** Which issuer this is (a display name is operator-chosen and can read as anything), and what JIT does. */
private fun providerSummary(provider: IdentityProvider): String {
    val issuerHost = provider.issuer?.let { runCatching { java.net.URI(it).host }.getOrNull() ?: it }
    val jit =
        if (provider.jitEnabled) {
            EnglishStrings.jitOnWithDomains(provider.jitAllowedDomains.size)
        } else {
            EnglishStrings.IDP_JIT_OFF
        }
    return "${issuerHost ?: EnglishStrings.IDP_BUILT_IN} · $jit"
}

/** The provider page's own Enable or Disable button; the sign-in methods list uses a switch instead. */
private fun FlowContent.providerEnabledToggle(
    action: String,
    existing: IdentityProvider,
) {
    form(
        action = action,
        encType = FormEncType.applicationXWwwFormUrlEncoded,
        method = FormMethod.post,
    ) {
        hiddenInput(name = "enabled") { value = (!existing.enabled).toString() }
        button(type = ButtonType.submit) {
            classes = setOf("btn", "btn--ghost", "btn--sm")
            +(if (existing.enabled) EnglishStrings.IDP_DISABLE_ACTION else EnglishStrings.IDP_ENABLE_ACTION)
        }
    }
}

/**
 * A switch that saves on its own: it posts the opposite of the stored state to [action] the moment
 * it changes (settings.js, `data-autosubmit`). Without JS a visible button does the same.
 */
private fun FlowContent.providerEnabledSwitch(
    action: String,
    existing: IdentityProvider,
    name: String,
) {
    form(
        action = action,
        encType = FormEncType.applicationXWwwFormUrlEncoded,
        method = FormMethod.post,
        classes = "provider-row__switch",
    ) {
        hiddenInput(name = "enabled") { value = (!existing.enabled).toString() }
        hiddenInput(name = "from") { value = "sign-in-methods" }
        switchControl(
            name = "switch",
            checked = existing.enabled,
            value = null,
            ariaLabel = name,
            inputAttrs = mapOf("data-autosubmit" to ""),
        )
        noScript {
            button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") {
                +(if (existing.enabled) EnglishStrings.IDP_DISABLE_ACTION else EnglishStrings.IDP_ENABLE_ACTION)
            }
        }
    }
}

/**
 * Three states, not two: a provider that exists but is switched off is not the same as one that
 * was never set up, and reading them as one grey badge hid the difference.
 */
private fun FlowContent.providerStatusBadge(provider: IdentityProvider?) {
    when {
        provider == null -> span("badge badge--inactive") { +EnglishStrings.IDP_STATUS_NOT_CONFIGURED }
        provider.enabled -> span("badge badge--active") { +EnglishStrings.IDP_STATUS_ENABLED }
        else -> span("badge badge--warn") { +EnglishStrings.IDP_STATUS_DISABLED }
    }
}

/**
 * One identity provider's own page — the configuration surface the index links to.
 *
 * Serves three cases from one function: a reserved key with a compiled-in OAuth2 adapter, a
 * brokered OIDC provider, and the add form for a new brokered key. They differ in which fields
 * they carry, not in how they are laid out, and splitting them produced two forms that drifted.
 *
 * [existing] is null for a provider that has not been configured yet, including a reserved one.
 */
internal fun identityProviderDetailPageImpl(
    workspace: Tenant,
    provider: ProviderKey?,
    existing: IdentityProvider?,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
    saved: Boolean = false,
    failures: List<SignInFailureRow> = emptyList(),
    baseUrl: String = "",
    probe: AdminResult<DiscoveryProbe>? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        val indexUrl = "/admin/workspaces/$slug/settings/identity-providers"
        val isReserved = provider != null && provider in ProviderKey.RESERVED
        val isNew = provider == null
        val heading =
            when {
                isNew -> EnglishStrings.IDP_ADD_TITLE
                else -> existing?.displayName?.takeIf { it.isNotBlank() }
                    ?: EnglishStrings.providerDisplayName(provider!!)
            }
        // A new provider has no key yet, so its callback cannot be resolved server-side. The
        // template carries the placeholder and the key field rewrites it as the operator types —
        // without it they must register a throwaway redirect URI, save here, then go back and
        // correct it at the issuer.
        val callbackUrl = provider?.let { socialCallbackUrl(baseUrl, slug, it) }
        val callbackTemplate = socialCallbackUrlTemplate(baseUrl, slug)
        val formId = "idp-form"

        adminShell(
            pageTitle = "$heading · ${workspace.displayName}",
            activeRail = Rail.AUTHENTICATION,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "sign-in-methods",
            toastMessage = if (saved) EnglishStrings.TOAST_IDP_SAVED else null,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    // One crumb per page: "Authentication" would lead to the same page as this one.
                    EnglishStrings.ADMIN_NAV_SIGN_IN_METHODS to "/admin/workspaces/$slug/authentication/sign-in-methods",
                    title = heading,
                    titleSuffix = { providerStatusBadge(existing) },
                    sticky = true,
                    actions = {
                        // Its own one-field POST, so the switch means what it looks like it means.
                        // As a field of the edit form it did nothing until a Save.
                        if (existing != null) {
                            providerEnabledToggle("$indexUrl/${provider!!.value}/enabled", existing)
                        }
                        if (isNew) {
                            button(type = ButtonType.submit, classes = "btn btn--primary") {
                                attributes["form"] = formId
                                +EnglishStrings.IDP_ADD_BUTTON
                            }
                        } else {
                            saveBarActions(formId, saved = saved)
                        }
                    },
                )

                if (error != null) errorNotice(error)

                form(
                    action = if (isNew) indexUrl else "$indexUrl/${provider!!.value}",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = formId
                    if (!isNew) attributes["data-dirty-form"] = ""
                    // An existing provider's enabled state is owned by the toggle above; without
                    // this the edit form would post an unchecked box and switch it off on save.
                    hiddenInput(name = "enabled") { value = (existing?.enabled ?: true).toString() }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.IDP_CONNECTION_HEADING }

                        div("setup-row") {
                            div("setup-row__text") { providerSetupInstructions(provider, heading) }
                            div("copy-field") {
                                span("copy-field__value") {
                                    attributes["data-callback-template"] = callbackTemplate
                                    +(callbackUrl ?: callbackTemplate)
                                }
                                button(type = ButtonType.button) {
                                    classes = setOf("copy-field__btn")
                                    attributes["data-copy"] = callbackUrl ?: callbackTemplate
                                    title = "Copy"
                                    inlineSvgIcon("copy", "Copy")
                                }
                            }
                        }

                        if (isNew) {
                            hiddenInput(name = "kind") { value = ProviderKind.OIDC.value }
                            div("edit-row") {
                                label("edit-row__label") {
                                    htmlFor = "field-providerKey"
                                    +EnglishStrings.IDP_KEY_LABEL
                                }
                                div {
                                    input(type = InputType.text, name = "providerKey") {
                                        this.id = "field-providerKey"
                                        classes = setOf("edit-row__field")
                                        placeholder = EnglishStrings.IDP_KEY_PLACEHOLDER
                                        required = true
                                        attributes["autocomplete"] = "off"
                                        attributes["data-callback-key-input"] = ""
                                    }
                                    div("edit-row__hint") { +EnglishStrings.IDP_KEY_HINT }
                                }
                            }
                        }

                        if (!isReserved) {
                            idpTextRow(
                                label = EnglishStrings.IDP_DISPLAY_NAME_LABEL,
                                fieldName = "displayName",
                                value = existing?.displayName,
                                hint = EnglishStrings.IDP_DISPLAY_NAME_HINT,
                                placeholder = EnglishStrings.IDP_DISPLAY_NAME_PLACEHOLDER,
                            )
                            idpTextRow(
                                label = EnglishStrings.IDP_ISSUER_LABEL,
                                fieldName = "issuer",
                                value = existing?.issuer,
                                hint = EnglishStrings.IDP_ISSUER_HINT,
                                placeholder = EnglishStrings.IDP_ISSUER_PLACEHOLDER,
                                required = true,
                            )
                        }

                        idpTextRow(
                            label = EnglishStrings.IDP_CLIENT_ID_LABEL,
                            fieldName = "clientId",
                            value = existing?.clientId,
                            hint = null,
                            placeholder = EnglishStrings.IDP_CLIENT_ID_PLACEHOLDER,
                            required = true,
                        )

                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-clientSecret"
                                +EnglishStrings.IDP_CLIENT_SECRET_LABEL
                            }
                            div {
                                input(type = InputType.password, name = "clientSecret") {
                                    this.id = "field-clientSecret"
                                    classes = setOf("edit-row__field")
                                    placeholder = "••••••••••"
                                    attributes["autocomplete"] = "new-password"
                                }
                                div("edit-row__hint") {
                                    if (existing == null) {
                                        +EnglishStrings.IDP_SECRET_NEW_HINT
                                    } else {
                                        +EnglishStrings.IDP_SECRET_STORED_HINT
                                    }
                                }
                            }
                        }

                        // Discovery fills these in. Collapsing them on redirect is correct for an
                        // advanced section, which is why <details> is right here and not for a
                        // whole provider.
                        if (!isReserved) {
                            details("disclosure") {
                                summary { +EnglishStrings.IDP_ADVANCED_SUMMARY }
                                idpTextRow(
                                    label = EnglishStrings.IDP_SCOPES_LABEL,
                                    fieldName = "scopes",
                                    value = existing?.scopes ?: DEFAULT_OIDC_SCOPES,
                                    hint = EnglishStrings.IDP_SCOPES_HINT,
                                    placeholder = DEFAULT_OIDC_SCOPES,
                                )
                                idpTextRow(
                                    label = EnglishStrings.IDP_AUTHORIZATION_ENDPOINT_LABEL,
                                    fieldName = "authorizationEndpoint",
                                    value = existing?.authorizationEndpoint,
                                    hint = EnglishStrings.IDP_ENDPOINT_OVERRIDE_HINT,
                                    placeholder = "",
                                )
                                idpTextRow(
                                    label = EnglishStrings.IDP_TOKEN_ENDPOINT_LABEL,
                                    fieldName = "tokenEndpoint",
                                    value = existing?.tokenEndpoint,
                                    hint = EnglishStrings.IDP_ENDPOINT_OVERRIDE_HINT,
                                    placeholder = "",
                                )
                                idpTextRow(
                                    label = EnglishStrings.IDP_JWKS_URI_LABEL,
                                    fieldName = "jwksUri",
                                    value = existing?.jwksUri,
                                    hint = EnglishStrings.IDP_ENDPOINT_OVERRIDE_HINT,
                                    placeholder = "",
                                )
                            }
                        }

                        // Posts elsewhere: a discovery test writes nothing and must not carry a
                        // secret typed but not yet saved.
                        if (existing?.issuer != null) {
                            div("ov-card__actions") {
                                button(type = ButtonType.submit) {
                                    classes = setOf("btn", "btn--ghost", "btn--sm")
                                    attributes["form"] = "idp-discovery-form"
                                    +EnglishStrings.IDP_DISCOVERY_BUTTON
                                }
                            }
                        }
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.IDP_JIT_TITLE }
                        jitControls(existing)
                    }
                }

                if (existing?.issuer != null) {
                    form(
                        action = "$indexUrl/${provider!!.value}/test-discovery",
                        encType = FormEncType.applicationXWwwFormUrlEncoded,
                        method = FormMethod.post,
                    ) { id = "idp-discovery-form" }
                }

                if (probe != null && callbackUrl != null) {
                    discoveryProbePanel(probe, callbackUrl)
                }

                if (existing != null) {
                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.IDP_FAILURES_HEADING }
                        identityProviderFailuresPanel(failures)
                    }

                    dangerZone {
                        dangerZoneCard(
                            title = EnglishStrings.IDP_DELETE_BUTTON,
                            description = EnglishStrings.IDP_DELETE_DESCRIPTION,
                        ) {
                            postButton(
                                action = "$indexUrl/${provider!!.value}/delete",
                                label = EnglishStrings.IDP_DELETE_BUTTON,
                                btnClass = "btn btn--danger btn--sm",
                                confirmMessage = EnglishStrings.IDP_DELETE_CONFIRM,
                            )
                        }
                    }
                }
            }
        }
    }

/** Where to register the callback, in the issuer's own words where we know them. */
private fun FlowContent.providerSetupInstructions(
    provider: ProviderKey?,
    providerName: String,
) {
    when (provider) {
        ProviderKey.GOOGLE -> {
            +"Create credentials in "
            a(href = "https://console.cloud.google.com/apis/credentials", target = "_blank") {
                +"Google Cloud Console"
            }
            +". Set the authorized redirect URI to:"
        }
        ProviderKey.GITHUB -> {
            +"Register an OAuth App in "
            a(href = "https://github.com/settings/developers", target = "_blank") {
                +"GitHub Developer Settings"
            }
            +". Set the callback URL to:"
        }
        null -> +EnglishStrings.IDP_CALLBACK_HINT_NEW
        else -> +"Register this workspace with $providerName. Set the callback URL to:"
    }
}

/**
 * The two just-in-time columns: whether a brokered sign-in may create an account here, and which
 * email domains it may create one for.
 *
 * The domains are the same chip grid the API-key scopes use — one chip per domain, ticked. An
 * unticked chip is a removal, which is what lets the control express the empty list at all. The
 * service normalises what is posted (trimmed, lower-cased, de-duplicated), so the chip an operator
 * sees afterwards is the string that was stored, not the string they typed.
 */
private fun FlowContent.jitControls(existing: IdentityProvider?) {
    val domains = existing?.jitAllowedDomains.orEmpty()

    div("edit-row") {
        span("edit-row__label") { +EnglishStrings.IDP_JIT_TITLE }
        div {
            switchControl(name = "jitEnabled", checked = existing?.jitEnabled == true) {
                span("toggle__label toggle__label--muted") { +EnglishStrings.IDP_JIT_ENABLE_LABEL }
            }
            div("edit-row__hint") { +EnglishStrings.IDP_JIT_HINT }
        }
    }

    div("edit-row") {
        span("edit-row__label") { +EnglishStrings.IDP_TRUST_EMAIL_LABEL }
        div {
            switchControl(name = "trustEmailClaim", checked = existing?.trustEmailClaim == true) {
                span("toggle__label toggle__label--muted") { +EnglishStrings.IDP_TRUST_EMAIL_TOGGLE }
            }
            div("edit-row__hint") { +EnglishStrings.IDP_TRUST_EMAIL_HINT }
        }
    }

    div("edit-row") {
        span("edit-row__label") { +EnglishStrings.IDP_JIT_DOMAINS_LABEL }
        div {
            if (domains.isEmpty()) {
                // Only for a row that exists. Empty on a saved provider means auto-creation is off;
                // empty on the add form means not configured yet, and those are opposite meanings.
                // Saying "off" about a provider nobody has saved would state the wrong one.
                if (existing != null) {
                    notice {
                        div("notice__desc") { +EnglishStrings.IDP_JIT_DOMAINS_EMPTY }
                    }
                }
            } else {
                div("chip-grid") {
                    domains.forEach { domain ->
                        label("scope-chip") {
                            input(type = InputType.checkBox, name = "jitAllowedDomains") {
                                value = domain
                                checked = true
                            }
                            span("scope-chip__label") { +domain }
                        }
                    }
                }
                div("edit-row__hint") { +EnglishStrings.IDP_JIT_DOMAINS_HINT }
            }
        }
    }

    div("edit-row") {
        label("edit-row__label") {
            htmlFor = "field-jitAllowedDomainToAdd"
            +EnglishStrings.IDP_JIT_DOMAIN_ADD_LABEL
        }
        div {
            input(type = InputType.text, name = "jitAllowedDomainToAdd") {
                this.id = "field-jitAllowedDomainToAdd"
                classes = setOf("edit-row__field")
                placeholder = EnglishStrings.IDP_JIT_DOMAIN_ADD_PLACEHOLDER
                attributes["autocomplete"] = "off"
            }
            div("edit-row__hint") { +EnglishStrings.IDP_JIT_DOMAIN_ADD_HINT }
        }
    }
}

/**
 * The result of a discovery test, stated as the half of setup it is.
 *
 * The "did not verify" half is not a caveat appended to a success — it is the part an operator has
 * to act on, because the failure it names (a redirect URI the provider does not recognise) is
 * invisible from this side and surfaces only when a real person is turned away at the provider.
 * A tick that quietly covered both halves would convert an operator's uncertainty into false
 * confidence, which is worse than no tick at all.
 */
private fun FlowContent.discoveryProbePanel(
    probe: AdminResult<DiscoveryProbe>,
    callbackUrl: String,
) {
    div("edit-row") {
        span("edit-row__label") { +EnglishStrings.IDP_DISCOVERY_TITLE }
        div {
            when (probe) {
                is AdminResult.Failure -> {
                    notice(modifier = "notice--error") {
                        div("notice__title") { +EnglishStrings.IDP_DISCOVERY_FAILED_TITLE }
                        div("notice__desc") { +probe.error.message }
                    }
                }
                is AdminResult.Success -> {
                    val report = probe.value
                    div("edit-row__hint") { +EnglishStrings.IDP_DISCOVERY_VERIFIED_TITLE }
                    table("data-table") {
                        tbody {
                            probeRow(EnglishStrings.IDP_ISSUER_LABEL, report.issuer)
                            probeRow(EnglishStrings.IDP_AUTHORIZATION_ENDPOINT_LABEL, report.authorizationEndpoint)
                            probeRow(EnglishStrings.IDP_TOKEN_ENDPOINT_LABEL, report.tokenEndpoint)
                            probeRow(EnglishStrings.IDP_JWKS_URI_LABEL, report.jwksUri)
                            probeRow(
                                EnglishStrings.IDP_DISCOVERY_KEYS_LABEL,
                                report.verificationKeyCount?.toString()
                                    ?: (report.keySetProblem ?: EnglishStrings.IDP_DISCOVERY_KEYS_UNREAD),
                            )
                        }
                    }
                }
            }

            // Rendered on both outcomes: a resolved document is exactly when an operator is most
            // likely to believe setup is finished, and a failed one still leaves this to register.
            notice {
                div("notice__title") { +EnglishStrings.IDP_DISCOVERY_NOT_VERIFIED_TITLE }
                div("notice__desc") { +EnglishStrings.IDP_DISCOVERY_NOT_VERIFIED_REDIRECT }
                div("notice__desc") { +EnglishStrings.IDP_DISCOVERY_NOT_VERIFIED_CREDENTIALS }
            }
            div("edit-row__hint") { +EnglishStrings.IDP_DISCOVERY_CALLBACK_LABEL }
            div("copy-field") {
                span("copy-field__value") { +callbackUrl }
                button(type = ButtonType.button) {
                    classes = setOf("copy-field__btn")
                    attributes["data-copy"] = callbackUrl
                    title = "Copy"
                    inlineSvgIcon("copy", "Copy")
                }
            }
        }
    }
}

private fun TBODY.probeRow(
    label: String,
    value: String,
) {
    tr {
        td { +label }
        td { +value }
    }
}

private fun FlowContent.idpTextRow(
    label: String,
    fieldName: String,
    value: String?,
    hint: String?,
    placeholder: String,
    required: Boolean = false,
) {
    div("edit-row") {
        label("edit-row__label") {
            htmlFor = "field-$fieldName"
            +label
        }
        div {
            input(type = InputType.text, name = fieldName) {
                this.id = "field-$fieldName"
                classes = setOf("edit-row__field")
                this.placeholder = placeholder
                this.required = required
                this.value = value ?: ""
                attributes["autocomplete"] = "off"
            }
            if (hint != null) {
                div("edit-row__hint") { +hint }
            }
        }
    }
}

// ─── API Keys ───────────────────────────────────────────────────────────────

internal fun apiKeysListPageImpl(
    workspace: Tenant,
    apiKeys: List<ApiKey>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    newKeyRaw: String? = null,
    error: String? = null,
    toastMessage: String? = null,
): HTML.() -> Unit = {
    val slug = workspace.slug

    adminShell(
        pageTitle = "${EnglishStrings.ADMIN_NAV_API_KEYS} · ${workspace.displayName}",
        activeRail = Rail.SETTINGS,
        allWorkspaces = allWorkspaces,
        workspaceName = workspace.displayName,
        workspaceSlug = slug,
        workspaceLogoUrl = workspace.theme.logoUrl,
        loggedInAs = loggedInAs,
        activeAppSection = "api-keys",
        toastMessage = toastMessage,
    ) {
            pageBody(PageKind.WIDE) {
        adminPage(
            "Workspaces" to "/admin",
            slug to "/admin/workspaces/$slug",
            EnglishStrings.ADMIN_RAIL_SETTINGS to "/admin/workspaces/$slug/settings",
            title = EnglishStrings.ADMIN_NAV_API_KEYS,
            subtitleContent = {
                +EnglishStrings.API_KEYS_SUBTITLE
                +" "
                +EnglishStrings.API_KEY_SHOWN_ONCE
            },
            actions = {
                primaryLink(
                    "/admin/workspaces/$slug/settings/api-keys/new",
                    EnglishStrings.API_KEYS_CREATE,
                    "plus",
                )
            },
        )

        // ── One-time key reveal ──────────────────────────────────
        if (newKeyRaw != null) {
            notice(modifier = "notice--success", iconName = "check-circle") {
                p {
                    +EnglishStrings.API_KEYS_CREATED
                    +" "
                    +EnglishStrings.SECRET_SHOWN_ONCE
                }
                div("copy-field") {
                    span("copy-field__value") { +newKeyRaw }
                    button(type = ButtonType.button) {
                        classes = setOf("copy-field__btn")
                        attributes["data-copy"] = newKeyRaw
                        title = EnglishStrings.API_KEYS_COPY
                        inlineSvgIcon("copy", EnglishStrings.API_KEYS_COPY)
                    }
                }
            }
        }

        if (error != null) {
            errorNotice(error)
        }

        // ── Keys table / empty state ─────────────────────────────
        if (apiKeys.isEmpty() && newKeyRaw == null) {
            emptyLine(EnglishStrings.EMPTY_API_KEYS)
        } else {
            scrollingDataTable {
                thead {
                    tr {
                        th { +EnglishStrings.COL_NAME }
                        th { +EnglishStrings.API_KEYS_COL_PREFIX }
                        th { +EnglishStrings.API_KEYS_COL_SCOPES }
                        th { +EnglishStrings.API_KEYS_COL_LAST_USED }
                        th { +EnglishStrings.COL_EXPIRES }
                        th { +EnglishStrings.COL_STATUS }
                        th(classes = "data-table__col--actions") {}
                    }
                }
                tbody {
                    apiKeys.forEach { key ->
                        tr {
                            td {
                                span("data-table__name") { +key.name }
                                if (key.bootstrapName != null) {
                                    span("badge badge--muted badge--inline") { +EnglishStrings.API_KEYS_BOOTSTRAPPED }
                                }
                            }
                            td { span("data-table__meta") { +"${key.keyPrefix}\u2026" } }
                            td {
                                span("data-table__meta") { +key.scopes.joinToString(", ") }
                            }
                            td {
                                span("data-table__meta") {
                                    timestampOr(key.lastUsedAt, EnglishStrings.API_KEYS_NEVER, dateOnly = true)
                                }
                            }
                            td {
                                span("data-table__meta") {
                                    timestampOr(key.expiresAt, EnglishStrings.API_KEYS_NEVER, dateOnly = true)
                                }
                            }
                            td {
                                val badgeCls = if (key.enabled) "badge badge--active" else "badge badge--inactive"
                                span(badgeCls) { +(if (key.enabled) EnglishStrings.API_KEYS_ACTIVE else EnglishStrings.API_KEYS_REVOKED) }
                            }
                            td("data-table__actions") {
                                when {
                                    key.bootstrapName != null -> {
                                        val bootstrapHint = EnglishStrings.API_KEYS_ENV_MANAGED_HINT
                                        span("data-table__meta data-table__meta--with-icon") {
                                            attributes["aria-label"] = bootstrapHint
                                            +"${EnglishStrings.API_KEYS_ENV_MANAGED} "
                                            span("inline-help") {
                                                title = bootstrapHint
                                                inlineSvgIcon("info", EnglishStrings.API_KEYS_ENV_MANAGED_ICON)
                                            }
                                        }
                                    }
                                    key.enabled ->
                                        div {
                                            postButton(
                                                action = "/admin/workspaces/$slug/settings/api-keys/${key.id}/revoke",
                                                label = EnglishStrings.API_KEYS_REVOKE,
                                                btnClass = "btn btn--danger-text btn--sm",
                                                confirmMessage = EnglishStrings.API_KEYS_REVOKE_CONFIRM,
                                            )
                                        }
                                    else ->
                                        div {
                                            postButton(
                                                action = "/admin/workspaces/$slug/settings/api-keys/${key.id}/delete",
                                                label = EnglishStrings.API_KEYS_DELETE,
                                                btnClass = "btn btn--danger-text btn--sm",
                                                confirmMessage = EnglishStrings.API_KEYS_DELETE_CONFIRM,
                                            )
                                        }
                                }
                            }
                        }
                    }
                }
            }
        }
                }
}
}

internal fun createApiKeyPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
    scopes: List<String> = ApiScope.ALL,
    preselectedScopes: Set<String> = emptySet(),
    selectedDialect: String = com.kauth.domain.model.ApiKey.DEFAULT_SCIM_DIALECT,
): HTML.() -> Unit = {
    val slug = workspace.slug
    val totalScopes = scopes.size

    adminShell(
        pageTitle = "${EnglishStrings.API_KEYS_CREATE} · ${workspace.displayName}",
        activeRail = Rail.SETTINGS,
        allWorkspaces = allWorkspaces,
        workspaceName = workspace.displayName,
        workspaceSlug = slug,
        workspaceLogoUrl = workspace.theme.logoUrl,
        loggedInAs = loggedInAs,
        activeAppSection = "api-keys",
    ) {
            pageBody(PageKind.FORM) {
        adminPage(
            "Workspaces" to "/admin",
            slug to "/admin/workspaces/$slug",
            EnglishStrings.ADMIN_RAIL_SETTINGS to "/admin/workspaces/$slug/settings",
            "API keys" to "/admin/workspaces/$slug/settings/api-keys",
            title = EnglishStrings.API_KEYS_CREATE,
            subtitle = EnglishStrings.API_KEY_SHOWN_ONCE,
            sticky = true,
            actions = {
                button(type = ButtonType.submit, classes = "btn btn--primary") {
                    attributes["form"] = "create-api-key-form"
                    +EnglishStrings.API_KEYS_CREATE
                }
            },
        )

        if (error != null) {
            errorNotice(error)
        }

        // ── Form ─────────────────────────────────────────────────
        div("ov-card") {
            h2("ov-card__section-label") { +EnglishStrings.API_KEYS_DETAILS_SECTION }
            form(
                action = "/admin/workspaces/$slug/settings/api-keys",
                method = FormMethod.post,
                encType = FormEncType.applicationXWwwFormUrlEncoded,
            ) {
                id = "create-api-key-form"

                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "field-name"
                        +EnglishStrings.API_KEYS_NAME
                    }
                    div {
                        input(type = InputType.text, name = "name") {
                            this.id = "field-name"
                            classes = setOf("edit-row__field")
                            placeholder = EnglishStrings.API_KEYS_NAME_PLACEHOLDER
                            required = true
                            maxLength = "128"
                        }
                        div("edit-row__hint") { +EnglishStrings.API_KEYS_NAME_HINT }
                    }
                }

                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "field-expiresAt"
                        +EnglishStrings.API_KEYS_EXPIRY
                    }
                    div {
                        input(type = InputType.date, name = "expiresAt") {
                            this.id = "field-expiresAt"
                            classes = setOf("edit-row__field")
                        }
                        div("edit-row__hint") { +EnglishStrings.API_KEYS_EXPIRY_HINT }
                    }
                }
            }
        }

        // ── Scopes card ──────────────────────────────────────────
        div("ov-card") {
            h2("ov-card__section-label") { +EnglishStrings.API_KEYS_SCOPES_SECTION }
            div {
                div("chip-grid__header") {
                    span("chip-grid__header-label") { +EnglishStrings.API_KEYS_SCOPES_PROMPT }
                    div("chip-grid__header-actions") {
                        span("chip-grid__count") {
                            id = "scopes-count"
                            +EnglishStrings.API_KEYS_SCOPES_COUNT.replace("{selected}", "0").replace("{total}", "$totalScopes")
                        }
                        button(type = ButtonType.button) {
                            classes = setOf("chip-grid__toggle")
                            attributes["data-chips-all"] = "scopes-grid"
                            +EnglishStrings.API_KEYS_SCOPES_ALL
                        }
                        button(type = ButtonType.button) {
                            classes = setOf("chip-grid__toggle")
                            attributes["data-chips-none"] = "scopes-grid"
                            +EnglishStrings.API_KEYS_SCOPES_NONE
                        }
                    }
                }
                div("chip-grid") {
                    id = "scopes-grid"
                    scopes.forEach { scope ->
                        label("scope-chip") {
                            input(type = InputType.checkBox, name = "scopes") {
                                value = scope
                                checked = scope in preselectedScopes
                                attributes["form"] = "create-api-key-form"
                            }
                            span("scope-chip__label") { +scope }
                        }
                    }
                }
            }
        }

        // ── Provisioning dialect ─────────────────────────────────
        div("ov-card") {
            ovSectionLabel(com.kauth.adapter.web.EnglishStrings.SCIM_DIALECT_FIELD_LABEL)
            scimDialectSelector(selectedDialect)
        }
                }
}
}
