package com.kauth.domain.model

/**
 * Value object holding the visual identity of a tenant's auth screens.
 *
 * These values are serialized as CSS custom property declarations and injected
 * into the <head> of every auth page for this tenant.
 *
 * Design contract:
 *   - Brand colors (accent, backgrounds, borders, text) -- tenant-customizable
 *   - Functional colors (error, success, warning states) -- fixed in base CSS
 *   - Structural layout (spacing, typography scale) -- fixed in base CSS
 *
 * Token naming: follows the --color-* / --radius convention defined in
 * frontend/css/base/tokens.css. Auth CSS uses these exact names via var().
 */
data class TenantTheme(
    val accentColor: String = "#1FBCFF",
    val accentHoverColor: String = "#0AAEE8",
    val accentForeground: String = "#05080a",
    val bgDeep: String = "#0C0C0E",
    val surface: String = "#1E1E24",
    val bgInput: String = "#2A2A32",
    val borderColor: String = "#2E2E36",
    val borderRadius: String = "8px",
    val textPrimary: String = "#EDEDEF",
    val textMuted: String = "#6B6B75",
    val fontFamily: String = "Inter",
    val logoUrl: String? = null,
    val faviconUrl: String? = null,
    /**
     * Tenant's preferred UI locale code (e.g. "en", "es"). Resolution order is
     * `Accept-Language` header > this value > "en". Null means no preference.
     * Only locales actually loaded by `TranslationPort.availableLocales` apply —
     * a stale value referring to an unmounted bundle silently falls back to English.
     */
    val defaultLocale: String? = null,
    val loginLayout: LoginLayout = LoginLayout.CENTERED,
    /** Optional URL for the SPLIT layout's left-panel background image. */
    val loginBackgroundUrl: String? = null,
    /** Optional tagline text shown on the SPLIT layout's left panel. Falls back to the workspace name. */
    val loginTagline: String? = null,
    /** Error alert text and accent. Null: a shade that reads on [surface] ([resolvedErrorColor]). */
    val errorColor: String? = null,
    /** Success alert text and accent. Null: a shade that reads on [surface] ([resolvedSuccessColor]). */
    val successColor: String? = null,
    /** Name the application being signed in to ("to continue to …") on the hosted pages. Off by default. */
    val showSignInApp: Boolean = false,
) {
    /** True when [surface] is light, so feedback colors need to be dark to read on it. */
    val hasLightSurface: Boolean get() = relativeLuminance(surface)?.let { it > LIGHT_SURFACE_LUMINANCE } ?: false

    val resolvedErrorColor: String get() = errorColor ?: if (hasLightSurface) ERROR_ON_LIGHT else ERROR_ON_DARK

    val resolvedSuccessColor: String get() = successColor ?: if (hasLightSurface) SUCCESS_ON_LIGHT else SUCCESS_ON_DARK

    /**
     * Emits a CSS :root block injected as an inline <style> tag before the auth
     * stylesheet link in every auth page. The auth CSS (kotauth-auth.css) uses
     * var(--token) throughout and has no :root defaults of its own -- these
     * injected values are the sole source of truth for the tenant's visual identity.
     *
     * Token names match the --color-* convention used in frontend/css/auth/.css.
     * The admin console uses tokens.css (hardcoded defaults) and is not themed.
     */
    fun toCssVars(): String =
        buildString {
            appendLine(":root {")
            appendLine("  --color-accent:       $accentColor;")
            appendLine("  --color-accent-hover: $accentHoverColor;")
            appendLine("  --color-accent-fg:    $accentForeground;")
            appendLine("  --color-bg:           $bgDeep;")
            appendLine("  --color-surface:      $surface;")
            appendLine("  --color-input:        $bgInput;")
            appendLine("  --color-border:       $borderColor;")
            appendLine("  --color-text:         $textPrimary;")
            appendLine("  --color-muted:        $textMuted;")
            appendLine("  --color-error:        $resolvedErrorColor;")
            appendLine("  --color-success:      $resolvedSuccessColor;")
            appendLine("  --radius:             $borderRadius;")
            appendLine(
                "  --font-sans:          '$fontFamily', system-ui, -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;",
            )
            append("}")
        }

    val googleFontsUrl: String
        get() {
            val family = fontFamily.replace(" ", "+")
            return "https://fonts.googleapis.com/css2?family=$family:wght@400;500;600&display=swap"
        }

    companion object {
        // Both pairs reach WCAG AA (4.5:1) on the matching LIGHT and DEFAULT surfaces.
        const val ERROR_ON_LIGHT = "#B42318"
        const val SUCCESS_ON_LIGHT = "#067647"
        const val ERROR_ON_DARK = "#FF8A9B"
        const val SUCCESS_ON_DARK = "#81C784"
        private const val LIGHT_SURFACE_LUMINANCE = 0.5

        /** WCAG relative luminance of a `#rgb[a]` / `#rrggbb[aa]` color; null when it isn't one. */
        fun relativeLuminance(hex: String): Double? {
            val digits = hex.removePrefix("#")
            val rgb =
                when (digits.length) {
                    3, 4 -> digits.take(3).map { "$it$it" }
                    6, 8 -> digits.take(6).chunked(2)
                    else -> return null
                }.map { it.toIntOrNull(16) ?: return null }
            val (r, g, b) =
                rgb.map {
                    val c = it / 255.0
                    if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
                }
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }

        /** KotAuth default dark theme. */
        val DEFAULT =
            TenantTheme(
                accentColor = "#1FBCFF",
                accentHoverColor = "#0AAEE8",
                accentForeground = "#05080a",
                bgDeep = "#0C0C0E",
                surface = "#1E1E24",
                bgInput = "#2A2A32",
                borderColor = "#2E2E36",
                borderRadius = "8px",
                textPrimary = "#EDEDEF",
                textMuted = "#9494A0",
            )

        /** A light theme preset for tenants that want a clean white login page. */
        val LIGHT =
            TenantTheme(
                accentColor = "#0A6EBD",
                accentHoverColor = "#085FA3",
                accentForeground = "#FFFFFF",
                bgDeep = "#F4F5F7",
                surface = "#FFFFFF",
                bgInput = "#F0F1F3",
                borderColor = "#E0E1E4",
                borderRadius = "8px",
                textPrimary = "#111114",
                textMuted = "#6B6B75",
            )
    }
}
