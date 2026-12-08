package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.JsIntegrity
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantTheme
import kotlinx.html.*
import java.util.Locale

private const val FORM_ID = "branding-form"
private const val MIN_READABLE_RATIO = 4.5
private val FONTS = listOf("Inter", "Montserrat", "IBM Plex Sans", "DM Sans", "Source Sans 3")
private const val MAX_RADIUS_PX = 40

private val PX_RADIUS = Regex("""^([0-9]+(\.[0-9]+)?)px$""")

/** One editable color: the key the page's script uses, its label, its form field and its saved value. */
private class BrandingColor(val key: String, val label: String, val field: String, val value: (TenantTheme) -> String)

private val ACCENT = BrandingColor("accent", EnglishStrings.BRANDING_COLOR_ACCENT, "themeAccentColor") { it.accentColor }

private val ALL_COLORS =
    listOf(
        BrandingColor("accentHover", EnglishStrings.BRANDING_COLOR_ACCENT_HOVER, "themeAccentHover") { it.accentHoverColor },
        BrandingColor("accentFg", EnglishStrings.BRANDING_COLOR_BUTTON_TEXT, "themeAccentForeground") { it.accentForeground },
        BrandingColor("bg", EnglishStrings.BRANDING_COLOR_PAGE_BG, "themeBgDeep") { it.bgDeep },
        BrandingColor("surface", EnglishStrings.BRANDING_COLOR_SURFACE, "themeSurface") { it.surface },
        BrandingColor("input", EnglishStrings.BRANDING_COLOR_INPUT_BG, "themeBgInput") { it.bgInput },
        BrandingColor("border", EnglishStrings.BRANDING_COLOR_BORDER, "themeBorderColor") { it.borderColor },
        BrandingColor("text", EnglishStrings.BRANDING_COLOR_TEXT, "themeTextPrimary") { it.textPrimary },
        BrandingColor("muted", EnglishStrings.BRANDING_COLOR_MUTED, "themeTextMuted") { it.textMuted },
        BrandingColor("error", EnglishStrings.BRANDING_COLOR_ERROR, "themeErrorColor") { it.resolvedErrorColor },
        BrandingColor("success", EnglishStrings.BRANDING_COLOR_SUCCESS, "themeSuccessColor") { it.resolvedSuccessColor },
    )

private val COLOR_BY_KEY = (ALL_COLORS + ACCENT).associateBy { it.key }

/** One readability check: [fg] text on [bg], both color keys. */
private class ContrastCheck(val id: String, val label: String, val fg: String, val bg: String)

private val CONTRAST_CHECKS =
    listOf(
        ContrastCheck("button", EnglishStrings.BRANDING_CHECK_BUTTON, "accentFg", "accent"),
        ContrastCheck("body", EnglishStrings.BRANDING_CHECK_BODY, "text", "surface"),
        ContrastCheck("muted", EnglishStrings.BRANDING_CHECK_MUTED, "muted", "surface"),
        ContrastCheck("error", EnglishStrings.BRANDING_CHECK_ERROR, "error", "surface"),
        ContrastCheck("link", EnglishStrings.BRANDING_CHECK_LINK, "accent", "surface"),
    )

/** The artboard's presets: every color key and the corner radius in px. */
private val PRESETS: Map<String, Pair<String, Map<String, String>>> =
    mapOf(
        "dark" to (
            EnglishStrings.BRANDING_PRESET_DARK to
                preset(
                    "#1fbcff", "#0aaee8", "#05080a", "#0c0c0e", "#1e1e24", "#2a2a32",
                    "#2e2e36", "#ededef", "#9494a0", "#ff8a9b", "#81c784", "8",
                )
        ),
        "light" to (
            EnglishStrings.BRANDING_PRESET_LIGHT to
                preset(
                    "#0a6ebd", "#085fa3", "#ffffff", "#f4f5f7", "#ffffff", "#f0f1f3",
                    "#d5d7dc", "#111114", "#5f5f6b", "#b3261e", "#1b6e3a", "8",
                )
        ),
        "simple" to (
            EnglishStrings.BRANDING_PRESET_SIMPLE to
                preset(
                    "#111114", "#333336", "#ffffff", "#ffffff", "#fafafa", "#f4f4f6",
                    "#d0d0d5", "#111114", "#5f5f6b", "#b3261e", "#1b6e3a", "0",
                )
        ),
    )

private fun preset(vararg values: String): Map<String, String> =
    listOf("accent", "accentHover", "accentFg", "bg", "surface", "input", "border", "text", "muted", "error", "success", "radius")
        .zip(values)
        .toMap()

/** The WCAG 2.x contrast ratio of [fg] on [bg], unrounded, and whether it reaches 4.5 : 1. */
internal fun contrastVerdict(fg: String, bg: String): Pair<Double, Boolean> {
    val a = TenantTheme.relativeLuminance(fg) ?: return 1.0 to false
    val b = TenantTheme.relativeLuminance(bg) ?: return 1.0 to false
    val ratio = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    return ratio to (ratio >= MIN_READABLE_RATIO)
}

/** The verdict as shown: the ratio to one decimal, pass or fail decided on the unrounded ratio. */
internal fun contrastText(ratio: Double, passes: Boolean): String =
    (if (passes) EnglishStrings.BRANDING_CONTRAST_PASSES else EnglishStrings.BRANDING_CONTRAST_TOO_LOW)
        .replace("{ratio}", String.format(Locale.ROOT, "%.1f", ratio))

private fun TenantTheme.color(key: String): String = COLOR_BY_KEY.getValue(key).value(this)

private fun TenantTheme.radiusPx(): String? = PX_RADIUS.find(borderRadius.trim())?.groupValues?.get(1)

private fun TenantTheme.activePreset(): String? =
    PRESETS.entries
        .firstOrNull { (_, preset) ->
            preset.second.all { (key, value) ->
                if (key == "radius") radiusPx() == value else color(key).equals(value, ignoreCase = true)
            }
        }?.key

private fun localeLabel(code: String): String {
    val locale = Locale.forLanguageTag(code)
    val name = locale.getDisplayName(locale).ifBlank { code }
    return "${name.replaceFirstChar { it.titlecase(locale) }} ($code)"
}

// The <title> of the rendered hosted page, as text.
private fun documentTitle(html: String): String =
    Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
        .find(html)
        ?.groupValues
        ?.get(1)
        .orEmpty()
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")

// Branding page: three tabs of fields beside the real hosted page, drawn with the saved theme.
internal fun brandingPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    previewHtml: String,
    availableLocales: Set<String> = setOf("en"),
    error: String? = null,
    saved: Boolean = false,
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "Branding · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            activeAppSection = "branding",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = if (saved) EnglishStrings.TOAST_BRANDING_SAVED else null,
        ) {
            // Wide despite being a settings form: the preview sits beside the fields.
            pageBody(PageKind.WIDE) {
                val slug = workspace.slug
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    "Settings" to "/admin/workspaces/$slug/settings",
                    title = "Branding",
                    sticky = true,
                    actions = { saveBarActions(FORM_ID, saved = saved, statusId = "branding-status") },
                )
                if (error != null) errorNotice(error)

                // Empty on purpose: the image slots carry forms of their own, so fields join by form=.
                form(
                    action = "/admin/workspaces/$slug/settings/branding",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = FORM_ID
                    attributes["data-dirty-form"] = ""
                }

                div("branding") {
                    section("branding__controls") {
                        attributes["aria-label"] = EnglishStrings.BRANDING_TABS_LABEL
                        brandingTabs()
                        brandingPanel("theme", selected = true) { themePanel(workspace.theme) }
                        brandingPanel("brand", selected = false) { brandAssetsPanel(workspace) }
                        brandingPanel("layout", selected = false) { layoutPanel(workspace, availableLocales) }
                    }
                    previewSection(workspace, previewHtml)
                }

                script(src = "/static/js/branding.min.js?v=${AppInfo.assetVersion}") {
                    attributes["defer"] = "true"
                    JsIntegrity.branding?.let { attributes["integrity"] = it }
                    attributes["crossorigin"] = "anonymous"
                }
            }
        }
    }

private val TABS =
    listOf(
        "theme" to EnglishStrings.BRANDING_TAB_THEME,
        "brand" to EnglishStrings.BRANDING_TAB_BRAND,
        "layout" to EnglishStrings.BRANDING_TAB_LAYOUT,
    )

private fun FlowContent.brandingTabs() {
    div("branding-tabs") {
        attributes["role"] = "tablist"
        attributes["aria-label"] = EnglishStrings.BRANDING_TABS_LABEL
        for ((id, label) in TABS) {
            val selected = id == "theme"
            button(type = ButtonType.button, classes = "branding-tabs__tab") {
                this.id = "branding-tab-$id"
                attributes["role"] = "tab"
                attributes["aria-selected"] = selected.toString()
                attributes["aria-controls"] = "branding-panel-$id"
                attributes["tabindex"] = if (selected) "0" else "-1"
                attributes["data-branding-tab"] = id
                +label
            }
        }
    }
}

private fun FlowContent.brandingPanel(
    id: String,
    selected: Boolean,
    block: DIV.() -> Unit,
) {
    div("branding-panel") {
        this.id = "branding-panel-$id"
        attributes["role"] = "tabpanel"
        attributes["aria-labelledby"] = "branding-tab-$id"
        attributes["data-branding-panel"] = id
        if (!selected) hidden = true
        block()
    }
}

private fun FlowContent.groupLabel(id: String, text: String) {
    span("branding-label") {
        this.id = id
        +text
    }
}

private fun FlowContent.hint(text: String, id: String? = null) {
    p("branding-hint") {
        if (id != null) this.id = id
        +text
    }
}

// ── Theme tab ─────────────────────────────────────────────────────────

private fun DIV.themePanel(theme: TenantTheme) {
    val active = theme.activePreset()
    div("branding-row") {
        groupLabel("branding-presets-label", EnglishStrings.BRANDING_PRESETS)
        div("branding-presets") {
            attributes["role"] = "group"
            attributes["aria-labelledby"] = "branding-presets-label"
            for ((id, entry) in PRESETS) presetButton(id, entry.first, entry.second, id == active)
        }
        p("branding-hint") {
            id = "preset-note"
            attributes["data-match"] = EnglishStrings.BRANDING_PRESET_NOTE
            attributes["data-custom"] = EnglishStrings.BRANDING_PRESET_NOTE_CUSTOM
            +(if (active != null) EnglishStrings.BRANDING_PRESET_NOTE else EnglishStrings.BRANDING_PRESET_NOTE_CUSTOM)
        }
    }
    div("branding-row") {
        label("branding-label") {
            htmlFor = "hex-accent"
            +EnglishStrings.BRANDING_ACCENT
        }
        colorPicker(ACCENT, theme)
        hint(EnglishStrings.BRANDING_ACCENT_HINT)
    }
    cornersRow(theme)
    div("branding-row") {
        label("branding-label") {
            htmlFor = "field-themeFontFamily"
            +EnglishStrings.BRANDING_FONT
        }
        select("edit-row__field") {
            id = "field-themeFontFamily"
            name = "themeFontFamily"
            attributes["form"] = FORM_ID
            for (font in FONTS) {
                option {
                    value = font
                    selected = theme.fontFamily == font
                    +font
                }
            }
        }
    }
    readabilityRow(theme)
    allColors(theme)
}

private fun FlowContent.presetButton(
    id: String,
    name: String,
    values: Map<String, String>,
    active: Boolean,
) {
    button(type = ButtonType.button, classes = "branding-preset") {
        attributes["data-preset"] = id
        attributes["aria-pressed"] = active.toString()
        // The thumbnail draws the preset's own colors, so they travel as custom properties.
        style =
            "--preset-bg:${values["bg"]};--preset-surface:${values["surface"]};" +
            "--preset-border:${values["border"]};--preset-text:${values["text"]};" +
            "--preset-accent:${values["accent"]};--preset-radius:${if (values["radius"] == "0") "0" else "3px"};"
        span("branding-preset__art") {
            attributes["aria-hidden"] = "true"
            span("branding-preset__card") {
                span("branding-preset__line") {}
                span("branding-preset__button") {}
            }
        }
        span("branding-preset__name") { +name }
    }
}

private fun FlowContent.colorPicker(color: BrandingColor, theme: TenantTheme) {
    val value = color.value(theme)
    div("branding-color") {
        span("branding-swatch") {
            attributes["data-swatch-key"] = color.key
            style = "background:$value;"
            input(type = InputType.color, name = color.field) {
                attributes["form"] = FORM_ID
                attributes["aria-label"] = "${color.label} ${EnglishStrings.BRANDING_COLOR_PICKER_SUFFIX}"
                attributes["data-color-key"] = color.key
                this.value = value
            }
        }
        input(type = InputType.text, classes = "branding-hex") {
            id = "hex-${color.key}"
            attributes["aria-label"] = "${color.label} ${EnglishStrings.BRANDING_COLOR_HEX_SUFFIX}"
            attributes["data-hex-key"] = color.key
            attributes["spellcheck"] = "false"
            maxLength = "7"
            this.value = value.uppercase()
        }
    }
}

private val RADII =
    listOf(
        "0" to EnglishStrings.BRANDING_CORNERS_SHARP,
        "8" to EnglishStrings.BRANDING_CORNERS_ROUNDED,
        "40" to EnglishStrings.BRANDING_CORNERS_PILL,
    )

private fun DIV.cornersRow(theme: TenantTheme) {
    val px = theme.radiusPx()
    div("branding-row") {
        groupLabel("branding-corners-label", EnglishStrings.BRANDING_CORNERS)
        div("branding-corners") {
            div("branding-seg") {
                attributes["role"] = "group"
                attributes["aria-labelledby"] = "branding-corners-label"
                for ((value, label) in RADII) {
                    button(type = ButtonType.button, classes = "branding-seg__option") {
                        attributes["data-radius"] = value
                        attributes["aria-pressed"] = (px == value).toString()
                        +label
                    }
                }
            }
            div("branding-corners__custom") {
                // A blank field keeps a radius saved in other units; see brandingDraft.
                input(type = InputType.number, name = "themeBorderRadius", classes = "edit-row__field") {
                    id = "field-radius"
                    attributes["form"] = FORM_ID
                    attributes["data-radius-input"] = ""
                    attributes["aria-label"] = EnglishStrings.BRANDING_CORNERS_CUSTOM
                    min = "0"
                    // An older theme may hold more than the script's clamp; its own value must still save.
                    max = px?.toDoubleOrNull()?.takeIf { it > MAX_RADIUS_PX }?.let { px } ?: MAX_RADIUS_PX.toString()
                    step = "any"
                    value = px.orEmpty()
                    if (px == null) placeholder = theme.borderRadius
                }
                span("branding-corners__unit") { +EnglishStrings.BRANDING_CORNERS_UNIT }
            }
        }
    }
}

private fun DIV.readabilityRow(theme: TenantTheme) {
    div("branding-row") {
        groupLabel("readability-label", EnglishStrings.BRANDING_READABILITY)
        div("branding-checks") {
            id = "readability"
            attributes["role"] = "group"
            attributes["aria-labelledby"] = "readability-label"
            attributes["data-passes"] = EnglishStrings.BRANDING_CONTRAST_PASSES
            attributes["data-too-low"] = EnglishStrings.BRANDING_CONTRAST_TOO_LOW
            for (check in CONTRAST_CHECKS) {
                val fg = theme.color(check.fg)
                val bg = theme.color(check.bg)
                val (ratio, passes) = contrastVerdict(fg, bg)
                div("branding-check") {
                    attributes["data-contrast"] = check.id
                    attributes["data-contrast-fg"] = check.fg
                    attributes["data-contrast-bg"] = check.bg
                    span("branding-check__name") {
                        span("branding-check__sample") {
                            attributes["aria-hidden"] = "true"
                            attributes["data-contrast-sample"] = ""
                            style = "color:$fg;background:$bg;"
                            +EnglishStrings.BRANDING_CHECK_SAMPLE
                        }
                        +check.label
                    }
                    span("branding-check__verdict") {
                        attributes["data-contrast-verdict"] = ""
                        attributes["data-state"] = if (passes) "pass" else "fail"
                        +contrastText(ratio, passes)
                    }
                }
            }
        }
        hint(EnglishStrings.BRANDING_READABILITY_HINT)
    }
}

private fun contrastSummary(theme: TenantTheme): String {
    val failing = CONTRAST_CHECKS.count { !contrastVerdict(theme.color(it.fg), theme.color(it.bg)).second }
    val warnings =
        when (failing) {
            0 -> null
            1 -> EnglishStrings.BRANDING_CONTRAST_WARNING_ONE
            else -> EnglishStrings.BRANDING_CONTRAST_WARNING_MANY.replace("{count}", failing.toString())
        }
    return listOfNotNull(warnings, EnglishStrings.BRANDING_ALL_COLORS_MORE).joinToString(" · ")
}

private fun DIV.allColors(theme: TenantTheme) {
    details("branding-all-colors") {
        id = "all-colors"
        summary("branding-all-colors__summary") {
            +EnglishStrings.BRANDING_ALL_COLORS
            span("branding-all-colors__note") {
                attributes["data-contrast-summary"] = ""
                attributes["data-one"] = EnglishStrings.BRANDING_CONTRAST_WARNING_ONE
                attributes["data-many"] = EnglishStrings.BRANDING_CONTRAST_WARNING_MANY
                attributes["data-more"] = EnglishStrings.BRANDING_ALL_COLORS_MORE
                attributes["data-hide"] = EnglishStrings.BRANDING_ALL_COLORS_HIDE
                +contrastSummary(theme)
            }
        }
        div("branding-colors") {
            for (color in ALL_COLORS) {
                div("branding-colors__item") {
                    label("branding-label") {
                        htmlFor = "hex-${color.key}"
                        +color.label
                    }
                    colorPicker(color, theme)
                }
            }
        }
    }
}

// ── Brand assets tab ──────────────────────────────────────────────────

private fun DIV.brandAssetsPanel(workspace: Tenant) {
    val theme = workspace.theme
    val imageBase = "/admin/workspaces/${workspace.slug}/settings/branding/image"
    div("branding-row") {
        imageSlot(
            label = EnglishStrings.IMAGE_LOGO_FIELD,
            currentUrl = theme.logoUrl,
            uploadAction = "$imageBase/logo",
            removeAction = "$imageBase/logo/remove",
            urlFieldName = "themeLogoUrl",
            urlFormId = FORM_ID,
            hint = EnglishStrings.IMAGE_LOGO_HINT,
        )
    }
    div("branding-row") {
        imageSlot(
            label = EnglishStrings.IMAGE_FAVICON_FIELD,
            currentUrl = theme.faviconUrl,
            uploadAction = "$imageBase/favicon",
            removeAction = "$imageBase/favicon/remove",
            urlFieldName = "themeFaviconUrl",
            urlFormId = FORM_ID,
            hint = EnglishStrings.IMAGE_FAVICON_HINT,
        )
    }
    div("branding-row") {
        label("branding-label") {
            htmlFor = "field-emailSupportEmail"
            +EnglishStrings.BRANDING_SUPPORT_EMAIL
        }
        input(type = InputType.email, name = "emailSupportEmail", classes = "edit-row__field") {
            id = "field-emailSupportEmail"
            attributes["form"] = FORM_ID
            placeholder = "support@example.com"
            value = workspace.emailBranding?.supportEmail.orEmpty()
        }
        hint(EnglishStrings.BRANDING_SUPPORT_EMAIL_HINT)
    }
}

// ── Sign-in layout tab ────────────────────────────────────────────────

private fun DIV.layoutPanel(
    workspace: Tenant,
    availableLocales: Set<String>,
) {
    val theme = workspace.theme
    fieldSet("branding-row branding-layouts") {
        legend("branding-label") { +EnglishStrings.BRANDING_LAYOUT }
        div("branding-layouts__options") {
            for (layout in LoginLayout.entries) {
                val name = layout.name.lowercase()
                label("branding-choice") {
                    input(type = InputType.radio, name = "themeLoginLayout", classes = "branding-choice__input") {
                        attributes["form"] = FORM_ID
                        value = layout.name
                        checked = theme.loginLayout == layout
                    }
                    span("branding-choice__art branding-choice__art--$name") {
                        attributes["aria-hidden"] = "true"
                        span("branding-choice__panel") {}
                        span("branding-choice__card") {}
                    }
                    span("branding-choice__name") {
                        +(if (layout == LoginLayout.SPLIT) EnglishStrings.BRANDING_LAYOUT_SPLIT else EnglishStrings.BRANDING_LAYOUT_CENTERED)
                    }
                }
            }
        }
        hint(EnglishStrings.BRANDING_LAYOUT_HINT)
    }
    div("branding-split-only") {
        attributes["data-split-only"] = ""
        if (theme.loginLayout != LoginLayout.SPLIT) hidden = true
        div("branding-row") {
            label("branding-label") {
                htmlFor = "field-login-tagline"
                +EnglishStrings.BRANDING_TAGLINE
            }
            input(type = InputType.text, name = "themeLoginTagline", classes = "edit-row__field") {
                id = "field-login-tagline"
                attributes["form"] = FORM_ID
                attributes["maxlength"] = "200"
                placeholder = workspace.displayName
                value = theme.loginTagline.orEmpty()
            }
            hint(EnglishStrings.BRANDING_TAGLINE_HINT)
        }
        div("branding-row") {
            imageSlot(
                label = EnglishStrings.BRANDING_PANEL_BG,
                currentUrl = theme.loginBackgroundUrl,
                uploadAction = "/admin/workspaces/${workspace.slug}/settings/branding/image/background",
                removeAction = "/admin/workspaces/${workspace.slug}/settings/branding/image/background/remove",
                urlFieldName = "themeLoginBackgroundUrl",
                urlFormId = FORM_ID,
                hint = EnglishStrings.BRANDING_PANEL_BG_HINT,
            )
        }
    }
    div("branding-row") {
        switchRow(
            name = "themeShowSignInApp",
            checked = theme.showSignInApp,
            label = EnglishStrings.BRANDING_SHOW_SIGN_IN_APP,
            description = EnglishStrings.BRANDING_SHOW_SIGN_IN_APP_HINT,
            form = FORM_ID,
        )
    }
    div("branding-row") {
        label("branding-label") {
            htmlFor = "field-themeDefaultLocale"
            +EnglishStrings.BRANDING_LOCALE
        }
        select("edit-row__field") {
            id = "field-themeDefaultLocale"
            name = "themeDefaultLocale"
            attributes["form"] = FORM_ID
            option {
                value = ""
                selected = theme.defaultLocale.isNullOrBlank()
                +EnglishStrings.BRANDING_LOCALE_BROWSER
            }
            for (code in availableLocales.sorted()) {
                option {
                    value = code
                    selected = theme.defaultLocale == code
                    +localeLabel(code)
                }
            }
        }
        hint(EnglishStrings.BRANDING_LOCALE_HINT)
    }
}

// ── Preview ───────────────────────────────────────────────────────────

private fun FlowContent.previewToggles(
    attr: String,
    groupLabel: String,
    options: List<Pair<String, String>>,
) {
    div("branding-seg") {
        attributes["role"] = "group"
        attributes["aria-label"] = groupLabel
        options.forEachIndexed { i, (value, label) ->
            button(type = ButtonType.button, classes = "branding-seg__option") {
                attributes[attr] = value
                attributes["aria-pressed"] = (i == 0).toString()
                +label
            }
        }
    }
}

private fun FlowContent.previewSection(
    workspace: Tenant,
    previewHtml: String,
) {
    section("branding__preview") {
        attributes["aria-label"] = EnglishStrings.BRANDING_PREVIEW_LABEL
        div("branding-preview__bar") {
            previewToggles(
                "data-preview-page",
                EnglishStrings.BRANDING_PREVIEW_PAGES,
                listOf(
                    "signin" to EnglishStrings.BRANDING_PREVIEW_SIGNIN,
                    "register" to EnglishStrings.BRANDING_PREVIEW_REGISTER,
                    "code" to EnglishStrings.BRANDING_PREVIEW_CODE,
                ),
            )
            div("branding-preview__bar-end") {
                previewToggles(
                    "data-preview-state",
                    EnglishStrings.BRANDING_PREVIEW_STATES,
                    listOf(
                        "default" to EnglishStrings.BRANDING_PREVIEW_DEFAULT,
                        "error" to EnglishStrings.BRANDING_PREVIEW_ERROR,
                        "success" to EnglishStrings.BRANDING_PREVIEW_SUCCESS,
                    ),
                )
                previewToggles(
                    "data-preview-device",
                    EnglishStrings.BRANDING_PREVIEW_DEVICES,
                    listOf(
                        "desktop" to EnglishStrings.BRANDING_PREVIEW_DESKTOP,
                        "phone" to EnglishStrings.BRANDING_PREVIEW_PHONE,
                    ),
                )
            }
        }
        div("branding-preview__strip") {
            span("branding-preview__tab") {
                span("branding-preview__favicon") {
                    id = "preview-favicon"
                    workspace.theme.faviconUrl?.let { img(src = it, alt = "") }
                }
                span {
                    id = "preview-tab-title"
                    +documentTitle(previewHtml)
                }
            }
            span("branding-preview__live") { +EnglishStrings.BRANDING_PREVIEW_CAPTION }
        }
        div("branding-preview__stage") {
            id = "preview-stage"
            attributes["data-device"] = "desktop"
            iframe(classes = "branding-preview__frame") {
                id = "preview-frame"
                // Empty sandbox: no scripts, forms or popups; the preview's base target makes every link a popup.
                attributes["sandbox"] = ""
                attributes["srcdoc"] = previewHtml
                attributes["title"] = EnglishStrings.BRANDING_PREVIEW_FRAME_TITLE
                attributes["data-preview-url"] = "/admin/workspaces/${workspace.slug}/settings/branding/preview"
            }
        }
        p("branding-preview__error") {
            id = "preview-error"
            attributes["role"] = "status"
        }
    }
}
