package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.AccessType
import kotlinx.html.*
import kotlinx.html.stream.createHTML

/**
 * Renders a [FlowContent.() -> Unit] lambda to an HTML string fragment.
 *
 * Used by htmx fragment endpoints that need to return partial HTML
 * (not a full `<!DOCTYPE html>` page). The lambda should render exactly
 * one root element (e.g. a `div("section") { ... }`) — that element
 * becomes the top-level of the returned string.
 *
 * Implementation note: we use a transparent `<div>` as the kotlinx.html
 * entry point, then strip it to return only the inner content.
 */
internal fun renderFragment(block: DIV.() -> Unit): String {
    val wrapped = createHTML(prettyPrint = false).div { block() }
    // Strip the outer <div>...</div> wrapper added by createHTML().div
    return wrapped.removePrefix("<div>").removeSuffix("</div>").trim()
}

/** How wide a page's content column runs: lists, details and status pages are wide; forms are narrow. */
enum class PageKind(
    internal val modifier: String,
) {
    WIDE("content-inner--wide"),
    FORM("content-inner--form"),
}

/** The content column every admin page renders into, at the width its [kind] calls for. */
fun FlowContent.pageBody(
    kind: PageKind,
    block: DIV.() -> Unit,
) {
    div("content-inner ${kind.modifier}") { block() }
}

private fun DIV.breadcrumb(crumbs: List<Pair<String, String?>>) {
    nav("breadcrumb") {
        attributes["aria-label"] = "Breadcrumb"
        crumbs.forEachIndexed { i, (label, href) ->
            if (i > 0) span("breadcrumb__sep") { +"›" }
            if (href != null) {
                a(href, classes = "breadcrumb__link") { +label }
            } else {
                span("breadcrumb__current") { +label }
            }
        }
    }
}

/**
 * Renders a page's breadcrumb and header together, from one source of truth.
 *
 * The trailing crumb defaults to [title], so the two cannot silently disagree. Pass [crumb] only
 * where a shorter trailing crumb is deliberate, such as "MFA" for "Multi-factor authentication".
 *
 * [ancestors] are the crumbs before this page, each a label and its href. Pages with a Save or
 * Create action pass [sticky] so the action stays in reach while the form scrolls.
 */
fun DIV.adminPage(
    vararg ancestors: Pair<String, String>,
    title: String,
    crumb: String = title,
    subtitle: String? = null,
    subtitleContent: (P.() -> Unit)? = null,
    left: (DIV.() -> Unit)? = null,
    titleSuffix: (DIV.() -> Unit)? = null,
    meta: (DIV.() -> Unit)? = null,
    actions: (DIV.() -> Unit)? = null,
    sticky: Boolean = false,
) {
    renderPageHeader(
        title = title,
        subtitle = subtitle,
        subtitleContent = subtitleContent,
        left = left,
        titleSuffix = titleSuffix,
        meta = meta,
        actions = actions,
        sticky = sticky,
        crumbs = ancestors.map { it.first to it.second as String? } + (crumb to null),
    )
}

/**
 * Renders a page header without a breadcrumb, for top-level pages that have no trail.
 *
 * subtitleContent takes precedence over subtitle when both are provided.
 */
fun DIV.pageHeader(
    title: String,
    subtitle: String? = null,
    subtitleContent: (P.() -> Unit)? = null,
    left: (DIV.() -> Unit)? = null,
    meta: (DIV.() -> Unit)? = null,
    actions: (DIV.() -> Unit)? = null,
    sticky: Boolean = false,
) {
    renderPageHeader(
        title = title,
        subtitle = subtitle,
        subtitleContent = subtitleContent,
        left = left,
        meta = meta,
        actions = actions,
        sticky = sticky,
    )
}

/** [titleSuffix] sits on the title's line, for a status badge. */
private fun DIV.renderPageHeader(
    title: String,
    subtitle: String? = null,
    subtitleContent: (P.() -> Unit)? = null,
    left: (DIV.() -> Unit)? = null,
    titleSuffix: (DIV.() -> Unit)? = null,
    meta: (DIV.() -> Unit)? = null,
    actions: (DIV.() -> Unit)? = null,
    sticky: Boolean = false,
    crumbs: List<Pair<String, String?>> = emptyList(),
) {
    div(if (sticky) "page-header page-header--sticky" else "page-header") {
        div("page-header__left") {
            left?.invoke(this)
            div("page-header__identity") {
                if (crumbs.isNotEmpty()) breadcrumb(crumbs)
                pageTitle(title, titleSuffix)
                when {
                    subtitleContent != null -> p("page-header__sub") { subtitleContent() }
                    subtitle != null -> p("page-header__sub") { +subtitle }
                }
                if (meta != null) {
                    div("page-header__meta") { meta() }
                }
            }
        }
        if (actions != null) {
            div("page-header__actions") { actions() }
        }
    }
}

/**
 * The status, Discard and Save for a settings form, in its page's sticky header or, for a second
 * form on the page, in its own card. The form itself carries `data-dirty-form`; dirty-form.js
 * counts its edits and shows Discard while there are any. [saved] is true when the page was
 * reached straight after a successful save of this form. Without JS the status is empty unless
 * saved: the script fills in "No unsaved changes", which only it can know.
 */
fun DIV.saveBarActions(
    formId: String,
    saved: Boolean,
    saveLabel: String = EnglishStrings.SAVE_BAR_SAVE,
    statusId: String = "$formId-status",
) {
    div("save-bar") {
        span("save-bar__status") {
            id = statusId
            attributes["aria-live"] = "polite"
            attributes["data-save-status"] = formId
            attributes["data-state"] = if (saved) "saved" else "clean"
            attributes["data-clean"] = EnglishStrings.SAVE_BAR_CLEAN
            attributes["data-one"] = EnglishStrings.SAVE_BAR_ONE_CHANGE
            attributes["data-many"] = EnglishStrings.SAVE_BAR_MANY_CHANGES
            attributes["data-invalid"] = EnglishStrings.SAVE_BAR_INVALID
            if (saved) +EnglishStrings.SAVE_BAR_SAVED
        }
        button(type = ButtonType.button, classes = "btn btn--ghost") {
            attributes["form"] = formId
            attributes["data-discard"] = ""
            hidden = true
            +EnglishStrings.SAVE_BAR_DISCARD
        }
        button(type = ButtonType.submit, classes = "btn btn--primary") {
            attributes["form"] = formId
            // While the form is invalid the status says why Save won't send it.
            attributes["aria-describedby"] = statusId
            +saveLabel
        }
    }
}

private fun DIV.pageTitle(
    title: String,
    suffix: (DIV.() -> Unit)?,
) {
    if (suffix == null) {
        h1("page-header__title") { +title }
    } else {
        div("page-header__title-row") {
            h1("page-header__title") { +title }
            suffix()
        }
    }
}

/** Starts an ov-card block. Content lambda receives the DIV to add rows. */
fun DIV.ovCard(content: DIV.() -> Unit) {
    div("ov-card") { content() }
}

/** Standard label-value row inside an ov-card. */
fun DIV.ovRow(
    label: String,
    value: DIV.() -> Unit,
) {
    div("ov-card__row") {
        span("ov-card__label") { +label }
        div("ov-card__value") { value() }
    }
}

/** Monospace accent value row with optional copy button. */
fun DIV.ovRowMono(
    label: String,
    value: String,
    copyable: Boolean = false,
) {
    div("ov-card__row") {
        span("ov-card__label") { +label }
        span("ov-card__value") {
            span("ov-card__value--mono") { +value }
            if (copyable) {
                copyBtn(value)
            }
        }
    }
}

/** Plain text value row. */
fun DIV.ovRowText(
    label: String,
    value: String,
) {
    ovRow(label) { +value }
}

/** Muted / secondary value row. */
fun DIV.ovRowMuted(
    label: String,
    value: String,
) {
    div("ov-card__row") {
        span("ov-card__label") { +label }
        span("ov-card__value ov-card__value--muted") { +value }
    }
}

/**
 * A full-width prose row inside an ov-card.
 *
 * The label-value row is a 152px grid. Passing it an empty label to carry a sentence left that
 * column blank on every such row, so a card of explanation read as a ragged gutter beside a
 * column of text rather than as prose.
 */
fun FlowContent.ovProse(text: String) {
    div("ov-card__row--stacked") {
        span("ov-card__value--muted") { +text }
    }
}

/** A prose row that keeps its lead-in, for a definition rather than a bare sentence. */
fun FlowContent.ovProseTerm(
    term: String,
    text: String,
) {
    div("ov-card__row--stacked") {
        span("ov-card__prose-term") { +term }
        span("ov-card__value--muted") { +text }
    }
}

/** Section label divider row inside an ov-card. */
fun FlowContent.ovSectionLabel(label: String) {
    h2("ov-card__section-label") { +label }
}

/** The field a delete confirmation asks to be typed, and the Delete button it enables. */
data class TypedDeleteField(
    val name: String,
    val confirmValue: String,
    val label: String,
    val buttonId: String,
    val typed: String,
    val invalid: Boolean,
)

/** A delete confirmation card: what happens, then a field that must hold the confirm value before Delete enables. */
fun FlowContent.typedDeleteCard(
    effects: List<String>,
    action: String,
    cancelHref: String,
    deleteLabel: String,
    field: TypedDeleteField,
    showForm: Boolean = true,
) {
    div("ov-card danger-zone") {
        ul("typed-delete__effects") { effects.forEach { li { +it } } }
        if (!showForm) return@div
        form(action = action, method = FormMethod.post, classes = "typed-delete__form") {
            label("typed-delete__label") {
                htmlFor = "field-${field.name}"
                +field.label
            }
            input(type = InputType.text, name = field.name) {
                id = "field-${field.name}"
                classes = setOf("edit-row__field", "edit-row__field--mono")
                attributes["pattern"] = escapeForHtmlPattern(field.confirmValue)
                attributes["autocomplete"] = "off"
                attributes["spellcheck"] = "false"
                attributes["data-confirm-slug"] = field.confirmValue
                attributes["data-confirm-target"] = "#${field.buttonId}"
                if (field.invalid) attributes["aria-invalid"] = "true"
                required = true
                placeholder = field.confirmValue
                value = field.typed
            }
            div("typed-delete__actions") {
                a(cancelHref, classes = "btn btn--ghost") { +EnglishStrings.FORM_CANCEL }
                button(type = ButtonType.submit, classes = "btn btn--danger") {
                    id = field.buttonId
                    +deleteLabel
                }
            }
        }
    }
}

// ─── Small Components ───────────────────────────────────────────────────────

/** Copy-to-clipboard button — CSP-safe, uses data-copy handled by settings.js. */
fun FlowOrInteractiveOrPhrasingContent.copyBtn(textToCopy: String) {
    button(classes = "btn btn--ghost btn--icon copy-btn") {
        type = ButtonType.button
        attributes["data-copy"] = textToCopy
        attributes["title"] = "Copy"
        inlineSvgIcon("copy", "Copy")
    }
}

/** Notice banner (amber warning by default). Pass modifier e.g. "notice--info" for semantic variants. */
fun FlowContent.notice(
    title: String,
    description: String,
    modifier: String? = null,
    iconName: String = "warning",
    linkHref: String? = null,
    linkText: String? = null,
) {
    div("notice${if (modifier != null) " $modifier" else ""}") {
        span("notice__icon") { inlineSvgIcon(iconName, iconName) }
        div("notice__body") {
            span("notice__title") { +title }
            span("notice__desc") { +description }
        }
        if (linkHref != null && linkText != null) {
            a(linkHref, classes = "notice__link") {
                +linkText
                inlineSvgIcon("arrow-small", "arrow")
            }
        }
    }
}

/**
 * Notice with a caller-supplied body — a bare message, a list, or mixed content.
 *
 * The title/description overload above cannot express those, which is why most notices
 * in the console were hand-rolled as a bare `div("notice notice--error")` holding raw
 * text. That renders without the icon slot and leaves the text unclassed, so it takes
 * the page's default colour rather than the notice's semantic one.
 */
fun FlowContent.notice(
    modifier: String? = null,
    iconName: String? = "warning",
    body: DIV.() -> Unit,
) {
    div("notice${if (modifier != null) " $modifier" else ""}") {
        if (iconName != null) span("notice__icon") { inlineSvgIcon(iconName, iconName) }
        div("notice__body") { body() }
    }
}

/** Single-message error banner — the shape most call sites were building by hand. */
fun FlowContent.errorNotice(message: String) {
    notice(modifier = "notice--error") {
        span("notice__title") { +message }
    }
}

/**
 * An application's access type, as plain text.
 *
 * It was a badge on three surfaces, two of which hardcoded the "public" modifier, so a
 * confidential application rendered the confidential word in the public colour. A type does not
 * vary per row the way a state does, and badging it spent the reader's attention on the column
 * that never changes.
 */
fun FlowContent.accessTypeLabel(accessType: AccessType) {
    span("data-table__meta") { +accessType.label }
}

/**
 * An application's enabled state.
 *
 * Only the exception is badged. A table where every row shouted ACTIVE in green spent its
 * loudest treatment on its least surprising fact.
 */
fun FlowContent.applicationStatus(enabled: Boolean) {
    if (enabled) {
        span("data-table__meta") { +"Active" }
    } else {
        span("badge badge--warn") { +"Disabled" }
    }
}

/** BEM empty state with icon, title, description, and optional CTA. */
fun DIV.emptyState(
    iconName: String,
    title: String,
    description: String,
    cta: (DIV.() -> Unit)? = null,
) {
    div("empty-state") {
        div("empty-state__icon") { inlineSvgIcon(iconName, title) }
        p("empty-state__title") { +title }
        p("empty-state__desc") { +description }
        cta?.invoke(this)
    }
}

/** An empty list: one muted line, with an optional inline action (a link styled `empty-line__action`). */
fun FlowContent.emptyLine(
    text: String,
    action: (P.() -> Unit)? = null,
) {
    p("empty-line") {
        +text
        action?.invoke(this)
    }
}

/** A data table placed directly in the page, scrolling in place when it is wider than the viewport. */
fun FlowContent.scrollingDataTable(block: TABLE.() -> Unit) {
    div("table-scroll") { table("data-table") { block() } }
}

/** Trailing cell that marks a linked row; the row link itself is the first column's `data-table__name`. */
fun TR.rowChevronCell() {
    td("data-table__chevron") { inlineSvgIcon("chevron-right", "", decorative = true) }
}

/**
 * A switch: a real checkbox with `role="switch"` inside its label, so the form posts without JS.
 * [value] null posts the browser default "on". [inputAttrs] are extra attributes on the checkbox
 * (data hooks for a page's script).
 */
fun FlowContent.switchControl(
    name: String,
    checked: Boolean,
    value: String? = "true",
    form: String? = null,
    disabled: Boolean = false,
    inputId: String? = null,
    ariaLabel: String? = null,
    describedBy: String? = null,
    inputAttrs: Map<String, String> = emptyMap(),
    visibleLabel: (LABEL.() -> Unit)? = null,
) {
    label("toggle") {
        input(type = InputType.checkBox, name = name) {
            if (inputId != null) id = inputId
            attributes["role"] = "switch"
            if (value != null) attributes["value"] = value
            if (form != null) attributes["form"] = form
            if (ariaLabel != null) attributes["aria-label"] = ariaLabel
            if (describedBy != null) attributes["aria-describedby"] = describedBy
            attributes.putAll(inputAttrs)
            if (checked) this.checked = true
            if (disabled) this.disabled = true
        }
        span("toggle__track") { span("toggle__thumb") {} }
        visibleLabel?.invoke(this)
    }
}

/**
 * One choice in a `.layout-choice-group`: a real radio inside its label, a sketch of the layout
 * ([sketchSvg] is trusted markup from the caller, never user input), a title and "Best when" copy.
 */
fun FlowContent.layoutChoice(
    name: String,
    value: String,
    checked: Boolean,
    title: String,
    description: String,
    sketchSvg: String,
) {
    label("layout-choice") {
        input(type = InputType.radio, name = name, classes = "layout-choice__input") {
            this.value = value
            this.checked = checked
        }
        span("layout-choice__figure") { unsafe { +sketchSvg } }
        span("layout-choice__title") { +title }
        span("layout-choice__desc") { +description }
    }
}

/** A setting that turns one feature on or off: title and optional description, switch on the right. */
fun FlowContent.switchRow(
    name: String,
    checked: Boolean,
    label: String,
    description: String? = null,
    disabled: Boolean = false,
    form: String? = null,
    inputAttrs: Map<String, String> = emptyMap(),
    descAttrs: Map<String, String> = emptyMap(),
) {
    val inputId = "switch-${form?.let { "$it-" }.orEmpty()}$name"
    val descId = description?.let { "$inputId-desc" }
    div("toggle-row") {
        div("toggle-row__body") {
            label("toggle-row__title") {
                htmlFor = inputId
                +label
            }
            if (descId != null) {
                div("toggle-row__desc") {
                    id = descId
                    attributes.putAll(descAttrs)
                    +description.orEmpty()
                }
            }
        }
        switchControl(
            name = name,
            checked = checked,
            form = form,
            disabled = disabled,
            inputId = inputId,
            describedBy = descId,
            inputAttrs = inputAttrs,
        )
    }
}

/** Disabling is destructive (red outline); enabling again is not (ghost). */
fun enableToggleButtonClass(currentlyEnabled: Boolean): String =
    if (currentlyEnabled) "btn btn--danger btn--sm" else "btn btn--ghost btn--sm"

/** The page's danger zone: a red-bordered card with a plain heading, holding [dangerZoneCard] items. */
fun FlowContent.dangerZone(items: DIV.() -> Unit) {
    div("ov-card danger-zone") {
        h2("ov-card__section-label") { +EnglishStrings.DANGER_ZONE_HEADING }
        items()
    }
}

/** One danger zone item: title and hint on the left, its action (a red outline button) on the right. */
fun DIV.dangerZoneCard(
    title: String,
    description: String,
    action: DIV.() -> Unit,
) {
    div("danger-zone__card") {
        div("danger-zone__body") {
            p("danger-zone__title") { +title }
            p("danger-zone__desc") { +description }
        }
        action()
    }
}

// ─── Button Helpers ─────────────────────────────────────────────────────────

/** Ghost button link with external-link arrow icon. */
fun DIV.ghostLinkExternal(
    href: String,
    label: String,
) {
    a(href, classes = "btn btn--ghost") {
        attributes["target"] = "_blank"
        +label
        inlineSvgIcon("external-link", "external link")
    }
}

/** Primary button link with optional icon. */
fun DIV.primaryLink(
    href: String,
    label: String,
    iconName: String? = null,
) {
    a(href, classes = "btn btn--primary") {
        if (iconName != null) inlineSvgIcon(iconName, label)
        +label
    }
}

/** POST form with a single button — for state-changing actions like toggle, revoke. */
fun DIV.postButton(
    action: String,
    label: String,
    btnClass: String = "btn btn--ghost btn--sm",
    confirmMessage: String? = null,
) {
    form(action = action, method = FormMethod.post, classes = "inline-form") {
        button(type = ButtonType.submit, classes = btnClass) {
            if (confirmMessage != null) attributes["data-confirm"] = confirmMessage
            +label
        }
    }
}

// ─── Pagination Controls ────────────────────────────────────────────────────

/**
 * Standard htmx-enhanced pagination control for data tables.
 *
 * Renders Prev / "Page N of N" / Next with htmx partial-page swaps.
 * The component only renders when [totalPages] > 1.
 *
 * @param currentPage  1-based current page number.
 * @param totalPages   Total number of pages.
 * @param baseUrl      URL prefix ending with '?' or '&', ready for `page=N` appended.
 * @param htmxTarget   CSS selector for the htmx swap target (e.g. "#user-list-content").
 */
fun DIV.paginationControls(
    currentPage: Int,
    totalPages: Int,
    baseUrl: String,
    htmxTarget: String,
) {
    if (totalPages <= 1) return
    div("data-table-pagination") {
        if (currentPage > 1) {
            val prevUrl = "${baseUrl}page=${currentPage - 1}"
            a(prevUrl, classes = "btn btn--ghost btn--sm") {
                attributes["hx-get"] = prevUrl
                attributes["hx-target"] = htmxTarget
                attributes["hx-select"] = htmxTarget
                attributes["hx-push-url"] = "true"
                +"\u2190 Prev"
            }
        }
        span("data-table-pagination__label") { +"Page $currentPage of $totalPages" }
        if (currentPage < totalPages) {
            val nextUrl = "${baseUrl}page=${currentPage + 1}"
            a(nextUrl, classes = "btn btn--ghost btn--sm") {
                attributes["hx-get"] = nextUrl
                attributes["hx-target"] = htmxTarget
                attributes["hx-select"] = htmxTarget
                attributes["hx-push-url"] = "true"
                +"Next \u2192"
            }
        }
    }
}

// ─── Entity Search Picker ───────────────────────────────────────────────────

/**
 * Reusable search-as-you-type picker for assigning entities (users to roles, users to groups).
 *
 * Renders a debounced search input whose results are htmx-loaded into a dropdown.
 * Each result is a form that POSTs the assignment. The page reloads with updated state.
 *
 * @param pickerId     Unique DOM id for this picker instance (e.g. "role-user-picker").
 * @param searchUrl    GET endpoint returning HTML result fragments (e.g. /roles/{id}/search-users).
 * @param placeholder  Input placeholder text.
 */
fun DIV.entityPicker(
    pickerId: String,
    searchUrl: String,
    placeholder: String = "Search by username or email\u2026",
) {
    div("entity-picker") {
        id = pickerId
        attributes["data-entity-picker"] = ""
        div("entity-picker__input-wrap") {
            input(type = InputType.search, name = "q", classes = "entity-picker__input") {
                this.placeholder = placeholder
                autoComplete = "off"
                attributes["spellcheck"] = "false"
                attributes["role"] = "combobox"
                attributes["aria-label"] = placeholder
                attributes["aria-autocomplete"] = "list"
                attributes["aria-expanded"] = "false"
                attributes["aria-controls"] = "$pickerId-results"
                attributes["hx-get"] = searchUrl
                attributes["hx-target"] = "#$pickerId-results"
                attributes["hx-trigger"] = "input changed delay:300ms, search"
                attributes["hx-swap"] = "innerHTML"
                attributes["hx-indicator"] = "#$pickerId-spinner"
            }
            span("entity-picker__spinner htmx-indicator") {
                id = "$pickerId-spinner"
                attributes["aria-hidden"] = "true"
            }
        }
        div("entity-picker__dropdown") {
            id = "$pickerId-results"
            attributes["role"] = "listbox"
            attributes["aria-label"] = "Search results"
        }
    }
}

/**
 * Renders search result items for an [entityPicker] dropdown.
 *
 * Called by the search endpoint to produce the HTML fragment that htmx swaps
 * into the dropdown's innerHTML. Each result wraps a form that POSTs the assignment.
 */
fun FlowContent.entityPickerResults(
    items: List<Pair<String, String>>,
    idField: String,
    actionUrl: String,
    emptyMessage: String = "No results found.",
) {
    if (items.isEmpty()) {
        div("entity-picker__empty") {
            attributes["role"] = "option"
            attributes["aria-disabled"] = "true"
            +emptyMessage
        }
        return
    }
    items.forEachIndexed { index, (id, label) ->
        div("entity-picker__item") {
            this.id = "ep-item-$index"
            attributes["role"] = "option"
            form(action = actionUrl, method = FormMethod.post) {
                input(type = InputType.hidden, name = idField) { value = id }
                button(type = ButtonType.submit, classes = "entity-picker__item-btn") {
                    attributes["data-entity-picker-item"] = ""
                    +label
                }
            }
        }
    }
}

// ─── Timestamp Formatting ───────────────────────────────────────────────────

private val TIMESTAMP_FMT =
    java.time.format.DateTimeFormatter
        .ofPattern("MMM d, yyyy HH:mm", java.util.Locale.ENGLISH)
        .withZone(java.time.ZoneOffset.UTC)

private val DATE_FMT =
    java.time.format.DateTimeFormatter
        .ofPattern("MMM d, yyyy", java.util.Locale.ENGLISH)
        .withZone(java.time.ZoneOffset.UTC)

/**
 * A point in time as `<time data-local-time>`: UTC text without JS, rewritten by local-time.js
 * into the viewer's zone. [dateOnly] drops the time of day.
 */
fun FlowContent.timestamp(
    instant: java.time.Instant,
    dateOnly: Boolean = false,
) {
    val iso =
        java.time.format.DateTimeFormatter.ISO_INSTANT.format(
            instant.truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
        )
    time {
        attributes["datetime"] = iso
        attributes["title"] = iso
        attributes["data-local-time"] = if (dateOnly) "date" else ""
        +(if (dateOnly) DATE_FMT.format(instant) else "${TIMESTAMP_FMT.format(instant)} UTC")
    }
}

/** [timestamp], or [fallback] text when there is no instant. */
fun FlowContent.timestampOr(
    instant: java.time.Instant?,
    fallback: String,
    dateOnly: Boolean = false,
) {
    if (instant != null) timestamp(instant, dateOnly) else +fallback
}

// ─── Dropdown Menu ──────────────────────────────────────────────────────────

enum class MenuAlign(
    internal val modifier: String,
) {
    START("menu__list--start"),
    END("menu__list--end"),
}

/** Items of a [dropdownMenu], rendered in the order they are declared. */
class MenuItems internal constructor(
    private val list: DIV,
) {
    fun link(
        href: String,
        label: String,
        hint: String? = null,
        danger: Boolean = false,
        disabledReason: String? = null,
    ) {
        val itemClass = if (danger) "menu__item menu__item--danger" else "menu__item"
        if (disabledReason != null) {
            disabledItem(itemClass, label, disabledReason)
            return
        }
        list.a(href, classes = itemClass) {
            itemText(label, hint)
        }
    }

    fun post(
        action: String,
        label: String,
        hint: String? = null,
        confirm: String? = null,
        danger: Boolean = false,
        disabledReason: String? = null,
        fields: Map<String, String> = emptyMap(),
    ) {
        val itemClass = if (danger) "menu__item menu__item--danger" else "menu__item"
        if (disabledReason != null) {
            disabledItem(itemClass, label, disabledReason)
            return
        }
        list.form(action = action, method = FormMethod.post, classes = "menu__form") {
            fields.forEach { (name, fieldValue) -> input(type = InputType.hidden, name = name) { value = fieldValue } }
            button(type = ButtonType.submit, classes = itemClass) {
                if (confirm != null) attributes["data-confirm"] = confirm
                itemText(label, hint)
            }
        }
    }

    /**
     * A danger item that opens its confirmation inside the menu: a disclosure, so it works without JS and never
     * needs a browser dialog.
     */
    fun confirmPost(
        action: String,
        label: String,
        message: String,
        submitLabel: String,
        cancelHref: String,
    ) {
        list.details("menu__confirm") {
            summary("menu__item menu__item--danger") { itemText(label, null) }
            div("menu__confirm-panel") {
                attributes["role"] = "alertdialog"
                attributes["aria-label"] = submitLabel
                p("menu__confirm-message") { +message }
                form(action = action, method = FormMethod.post, classes = "menu__confirm-actions") {
                    a(cancelHref, classes = "btn btn--ghost btn--sm") { +EnglishStrings.FORM_CANCEL }
                    button(type = ButtonType.submit, classes = "btn btn--danger btn--sm") { +submitLabel }
                }
            }
        }
    }

    fun divider() {
        list.hr("menu__divider")
    }

    private fun disabledItem(
        itemClass: String,
        label: String,
        reason: String,
    ) {
        list.button(type = ButtonType.button, classes = "$itemClass menu__item--disabled") {
            attributes["aria-disabled"] = "true"
            itemText(label, reason)
        }
    }

    private fun FlowOrPhrasingContent.itemText(
        label: String,
        hint: String?,
    ) {
        span("menu__label") { +label }
        if (hint != null) span("menu__hint") { +hint }
    }
}

/**
 * A `<details>` disclosure of actions, not an ARIA menu: there is no arrow-key navigation, so
 * Tab moves through the items. Works without JS; menu.js adds Esc, outside click and one-open-at-a-time.
 */
fun FlowContent.dropdownMenu(
    label: String,
    align: MenuAlign = MenuAlign.END,
    items: MenuItems.() -> Unit,
) {
    details("menu") {
        summary("btn btn--ghost menu__trigger") {
            +label
            span("menu__caret") {
                attributes["aria-hidden"] = "true"
                +"▾"
            }
        }
        div("menu__list ${align.modifier}") {
            MenuItems(this).items()
        }
    }
}
