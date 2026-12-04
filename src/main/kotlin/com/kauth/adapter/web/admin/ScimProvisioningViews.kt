package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.adapter.web.scim.ScimDialect
import com.kauth.adapter.web.scim.scimDialectFor
import com.kauth.adapter.web.scim.scimDialects
import com.kauth.domain.model.ApiKey
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.Tenant
import kotlinx.html.*

/**
 * Workspace provisioning page — the operator-facing surface for SCIM 2.0, laid out as the three
 * setup steps: copy the base URL, create a key, paste both into the identity provider.
 *
 * The dialect selector, the field names in step 3 and the per-provider notes are all derived
 * from the registered dialects, so a dialect added to the registry shows up here without a
 * second list to update. Vendor names arrive as copy on the dialect, never as a branch here.
 */
internal fun scimProvisioningPageImpl(
    workspace: Tenant,
    scimKeys: List<ApiKey>,
    endpointUrl: String,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    toastMessage: String? = null,
    keyForm: ScimKeyForm = ScimKeyForm(),
): HTML.() -> Unit = {
    val slug = workspace.slug
    val connected = scimKeys.any { it.enabled }

    adminShell(
        pageTitle = "${EnglishStrings.SCIM_PAGE_TITLE} · ${workspace.displayName}",
        activeRail = Rail.DIRECTORY,
        allWorkspaces = allWorkspaces,
        workspaceName = workspace.displayName,
        workspaceSlug = slug,
        workspaceLogoUrl = workspace.theme.logoUrl,
        loggedInAs = loggedInAs,
        activeAppSection = "provisioning",
        toastMessage = toastMessage,
    ) {
        pageBody(PageKind.WIDE) {
            adminPage(
                "Workspaces" to "/admin",
                slug to "/admin/workspaces/$slug",
                title = EnglishStrings.SCIM_PAGE_TITLE,
                subtitle = EnglishStrings.SCIM_PAGE_SUBTITLE,
                titleSuffix =
                    if (connected) {
                        null
                    } else {
                        { span("badge badge--inactive") { +EnglishStrings.SCIM_BADGE_NOT_CONNECTED } }
                    },
            )
            keyForm.error?.let { errorNotice(it) }
            div("detail-columns") {
                div("detail-columns__main") {
                    div("ov-card") {
                        detailCardHead(EnglishStrings.SCIM_SETUP_HEADING)
                        ol("setup-steps") {
                            setupStep(1, EnglishStrings.SCIM_STEP_URL_TITLE) {
                                copyField(endpointUrl)
                                p("setup-steps__hint") { +EnglishStrings.SCIM_STEP_URL_HINT }
                            }
                            setupStep(2, EnglishStrings.SCIM_STEP_KEY_TITLE) {
                                keyStep(slug, scimKeys, keyForm)
                            }
                            setupStep(3, EnglishStrings.SCIM_STEP_PASTE_TITLE) { pasteStep() }
                        }
                        p("setup-steps__status") {
                            +when {
                                scimKeys.isEmpty() -> EnglishStrings.SCIM_STATUS_NO_KEY
                                // The key table in step 2 lists these with a Revoked badge, so "no
                                // such key" would contradict the screen it sits on.
                                !connected -> EnglishStrings.SCIM_STATUS_KEYS_REVOKED
                                else -> EnglishStrings.SCIM_STATUS_UNKNOWN
                            }
                        }
                    }
                }
                div("detail-columns__aside") {
                    div("ov-card") {
                        detailCardHead(EnglishStrings.SCIM_BEHAVIOUR_HEADING)
                        ovProseTerm(EnglishStrings.SCIM_DOES_USERS_TITLE, EnglishStrings.SCIM_DOES_USERS_TEXT)
                        ovProseTerm(EnglishStrings.SCIM_DOES_GROUPS_TITLE, EnglishStrings.SCIM_DOES_GROUPS_TEXT)
                        ovProseTerm(
                            EnglishStrings.SCIM_DOES_GROUP_DELETE_TITLE,
                            EnglishStrings.SCIM_DOES_GROUP_DELETE_TEXT,
                        )
                    }
                    details("ov-card disclosure") {
                        summary("ov-card__section-label") { +EnglishStrings.SCIM_NOTES_HEADING }
                        ovProse(EnglishStrings.SCIM_NOTES_INTRO)
                        // Each dialect keeps its own name, so the notes do not run together.
                        scimDialects.forEach { dialect ->
                            dialect.setupNotes.forEachIndexed { index, note ->
                                if (index == 0) ovProseTerm(dialect.label, note) else ovProse(note)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun OL.setupStep(
    number: Int,
    title: String,
    body: DIV.() -> Unit,
) {
    li("setup-steps__step") {
        id = "step-$number"
        span("setup-steps__num") {
            attributes["aria-hidden"] = "true"
            +number.toString()
        }
        div("setup-steps__body") {
            h3("setup-steps__title") { +title }
            body()
        }
    }
}

private fun FlowContent.copyField(value: String) {
    div("copy-field") {
        span("copy-field__value") { +value }
        button(type = ButtonType.button, classes = "copy-field__btn") {
            attributes["data-copy"] = value
            title = "Copy"
            inlineSvgIcon("copy", "Copy")
        }
    }
}

/**
 * Step 2: the key just created, shown once; the workspace's SCIM keys; and the create form while
 * no key is active. Once one is, another key is a rotation, made where keys are managed.
 */
private fun DIV.keyStep(
    slug: String,
    scimKeys: List<ApiKey>,
    keyForm: ScimKeyForm,
) {
    val apiKeysHref = "/admin/workspaces/$slug/settings/api-keys"
    val newKey = keyForm.newKey
    if (newKey != null) {
        div("setup-steps__secret") { copyField(newKey) }
        p("setup-steps__hint setup-steps__hint--warn") {
            +"${EnglishStrings.SCIM_KEY_SHOWN_ONCE} ${EnglishStrings.SCIM_KEY_MANAGE_ONE}"
            a(apiKeysHref) { +EnglishStrings.SCIM_API_KEYS_LINK }
            +"."
        }
    }
    if (scimKeys.any { it.enabled }) {
        scimKeyTable(scimKeys, slug)
        p("setup-steps__hint") { +EnglishStrings.SCIM_STATUS_LAST_USE_HINT }
        if (newKey == null) {
            p("setup-steps__hint") {
                +EnglishStrings.SCIM_KEY_MANAGE_MANY
                a(apiKeysHref) { +EnglishStrings.SCIM_API_KEYS_LINK }
                +". "
                a("$apiKeysHref/new?scope=${ApiScope.SCIM}") { +EnglishStrings.SCIM_KEY_CREATE_ANOTHER }
            }
        }
        return
    }
    if (scimKeys.isNotEmpty()) scimKeyTable(scimKeys, slug)
    p("setup-steps__hint") {
        +EnglishStrings.SCIM_STEP_KEY_HINT_BEFORE
        code { +ApiScope.SCIM }
        +EnglishStrings.SCIM_STEP_KEY_HINT_AFTER
    }
    createKeyForm(slug, keyForm)
}

private fun DIV.createKeyForm(
    slug: String,
    keyForm: ScimKeyForm,
) {
    form(
        action = "/admin/workspaces/$slug/provisioning/keys",
        method = FormMethod.post,
        classes = "setup-steps__form",
    ) {
        label("setup-steps__field") {
            span("setup-steps__label") { +EnglishStrings.SCIM_KEY_NAME_LABEL }
            input(type = InputType.text, name = "name", classes = "edit-row__field") {
                value = keyForm.name.orEmpty()
                required = true
                maxLength = "128"
                attributes["autocomplete"] = "off"
            }
        }
        label("setup-steps__field") {
            span("setup-steps__label") { +EnglishStrings.SCIM_DIALECT_FIELD_LABEL }
            select("edit-row__field edit-row__field--select") {
                name = "dialect"
                scimDialects.forEach { dialect ->
                    option {
                        value = dialect.id
                        if (dialect.id == keyForm.dialect) selected = true
                        +dialect.label
                    }
                }
            }
        }
        button(type = ButtonType.submit, classes = "btn btn--primary") { +EnglishStrings.SCIM_KEY_CREATE_CTA }
    }
    p("setup-steps__hint") { +EnglishStrings.SCIM_KEY_DIALECT_HINT }
}

/** Step 3: where each value goes, in each identity provider's own words. */
private fun DIV.pasteStep() {
    div("table-scroll") {
        table("data-table") {
            thead {
                tr {
                    th { +EnglishStrings.SCIM_PASTE_COL_IDP }
                    th { +EnglishStrings.SCIM_PASTE_COL_URL }
                    th { +EnglishStrings.SCIM_PASTE_COL_KEY }
                }
            }
            tbody {
                scimDialects.forEach { dialect ->
                    tr {
                        td { span("data-table__name") { +dialect.label } }
                        td { +dialect.baseUrlField }
                        td { +dialect.keyField }
                    }
                }
            }
        }
    }
}

private fun DIV.scimKeyTable(
    scimKeys: List<ApiKey>,
    slug: String,
) {
    table("data-table") {
        thead {
            tr {
                th { +EnglishStrings.SCIM_KEYS_COL_NAME }
                th { +EnglishStrings.SCIM_KEYS_COL_DIALECT }
                th { +EnglishStrings.SCIM_KEYS_COL_LAST_USED }
                th { +EnglishStrings.SCIM_KEYS_COL_STATE }
            }
        }
        tbody {
            scimKeys.forEach { key ->
                tr {
                    td {
                        span("data-table__name") { +key.name }
                        span("data-table__meta") { +" ${key.keyPrefix}…" }
                    }
                    td { scimDialectCell(key, slug) }
                    td {
                        span("data-table__meta") {
                            timestampOr(key.lastUsedAt, EnglishStrings.SCIM_KEYS_NEVER_USED)
                        }
                    }
                    td {
                        val badgeCls = if (key.enabled) "badge badge--active" else "badge badge--inactive"
                        span(badgeCls) { +(if (key.enabled) "Active" else "Revoked") }
                    }
                }
            }
        }
    }
}

/**
 * The dialect of one key, editable in place.
 *
 * A bootstrapped key is read-only here for the same reason it is on the API keys list: its
 * configuration comes from `KAUTH_BOOTSTRAP_API_KEYS`, and a value edited here would be
 * overwritten the next time that environment is applied.
 */
private fun TD.scimDialectCell(
    key: ApiKey,
    slug: String,
) {
    if (key.bootstrapName != null) {
        span("data-table__meta") { +scimDialectFor(key.scimDialect).label }
        span("data-table__meta data-table__meta--with-icon") {
            attributes["aria-label"] = EnglishStrings.SCIM_DIALECT_ENV_MANAGED_HINT
            +" ${EnglishStrings.SCIM_DIALECT_ENV_MANAGED} "
            span("inline-help") {
                title = EnglishStrings.SCIM_DIALECT_ENV_MANAGED_HINT
                inlineSvgIcon("info", EnglishStrings.SCIM_DIALECT_ENV_MANAGED)
            }
        }
        return
    }
    // Resolved rather than compared raw, so the selection shown is the dialect the SCIM surface
    // would actually apply to this key.
    val current = scimDialectFor(key.scimDialect).id
    form(
        action = "/admin/workspaces/$slug/settings/api-keys/${key.id}/scim-dialect",
        method = FormMethod.post,
    ) {
        style = "display:flex; align-items:center; gap:8px;"
        select {
            classes = setOf("edit-row__field", "edit-row__field--select")
            name = "scimDialect"
            attributes["aria-label"] = EnglishStrings.SCIM_DIALECT_FIELD_LABEL
            scimDialects.forEach { dialect: ScimDialect ->
                option {
                    value = dialect.id
                    if (dialect.id == current) selected = true
                    +dialect.label
                }
            }
        }
        button(type = ButtonType.submit) {
            classes = setOf("btn", "btn--ghost", "btn--sm")
            +EnglishStrings.SCIM_DIALECT_SAVE_CTA
        }
    }
}

/** The dialect selector shared by the API key create form. Options come from the registry. */
internal fun DIV.scimDialectSelector(selectedId: String) {
    div("edit-row") {
        label("edit-row__label") {
            htmlFor = "field-scimDialect"
            +EnglishStrings.SCIM_DIALECT_FIELD_LABEL
        }
        div {
            select {
                this.id = "field-scimDialect"
                classes = setOf("edit-row__field")
                name = "scimDialect"
                attributes["form"] = "create-api-key-form"
                scimDialects.forEach { dialect: ScimDialect ->
                    option {
                        value = dialect.id
                        if (dialect.id == selectedId) selected = true
                        +dialect.label
                    }
                }
            }
            div("edit-row__hint") { +EnglishStrings.SCIM_DIALECT_FIELD_HINT }
        }
    }
}

/**
 * The badge that marks a record an identity provider owns.
 *
 * No provider name is available for either origin KotAuth records — a SCIM `externalId` or a
 * brokered first sign-in — so none is claimed. [reason] is the tooltip: the default is SCIM's,
 * and a brokered account passes its own, because no sync runs over one.
 */
internal fun FlowContent.idpManagedBadge(reason: String = EnglishStrings.SCIM_IDP_MANAGED_MAY_BE_OVERWRITTEN) {
    span("badge badge--info") {
        title = reason
        +EnglishStrings.SCIM_IDP_MANAGED_BADGE
    }
}

/**
 * The card that explains the badge, placed above whatever the operator is about to edit.
 *
 * [alsoEditable] carries the opposite message for the one field provisioning does not touch,
 * so the warning does not leave an operator afraid to change what only this UI can change.
 */
internal fun DIV.idpManagedCard(
    externalId: String,
    alsoEditable: String? = null,
) {
    ovCard {
        ovSectionLabel(EnglishStrings.SCIM_IDP_MANAGED_HEADING)
        notice(
            title = EnglishStrings.SCIM_IDP_MANAGED_BADGE,
            description = EnglishStrings.SCIM_IDP_MANAGED_MAY_BE_OVERWRITTEN,
            modifier = "notice--info",
            iconName = "info",
        )
        ovRowMono(EnglishStrings.SCIM_IDP_EXTERNAL_ID_LABEL, externalId, copyable = true)
        ovRowMuted("", EnglishStrings.SCIM_IDP_EXTERNAL_ID_HINT)
        if (alsoEditable != null) {
            ovRowMuted("", alsoEditable)
        }
    }
}
