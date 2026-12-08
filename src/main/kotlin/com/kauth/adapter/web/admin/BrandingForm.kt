package com.kauth.adapter.web.admin

import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.TenantTheme
import io.ktor.http.Parameters

/** The theme a branding form describes; a field the form does not carry keeps its [stored] value. */
internal fun Parameters.brandingDraft(
    stored: TenantTheme,
    availableLocales: Set<String>,
): TenantTheme {
    val locale =
        this["themeDefaultLocale"]
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotBlank() && availableLocales.contains(it) }
    return TenantTheme(
        accentColor = this["themeAccentColor"]?.trim() ?: stored.accentColor,
        accentHoverColor = this["themeAccentHover"]?.trim() ?: stored.accentHoverColor,
        accentForeground = this["themeAccentForeground"]?.trim() ?: stored.accentForeground,
        bgDeep = this["themeBgDeep"]?.trim() ?: stored.bgDeep,
        surface = this["themeSurface"]?.trim() ?: stored.surface,
        fontFamily = this["themeFontFamily"]?.trim() ?: stored.fontFamily,
        bgInput = this["themeBgInput"]?.trim() ?: stored.bgInput,
        borderColor = this["themeBorderColor"]?.trim() ?: stored.borderColor,
        borderRadius = radiusDraft(stored.borderRadius),
        textPrimary = this["themeTextPrimary"]?.trim() ?: stored.textPrimary,
        textMuted = this["themeTextMuted"]?.trim() ?: stored.textMuted,
        logoUrl = submittedImageUrl("themeLogoUrl", stored.logoUrl)?.takeIf { it.isNotBlank() },
        faviconUrl = submittedImageUrl("themeFaviconUrl", stored.faviconUrl)?.takeIf { it.isNotBlank() },
        defaultLocale = locale,
        loginLayout =
            this["themeLoginLayout"]?.let {
                runCatching { LoginLayout.valueOf(it.uppercase()) }.getOrNull()
            } ?: stored.loginLayout,
        loginBackgroundUrl =
            submittedImageUrl("themeLoginBackgroundUrl", stored.loginBackgroundUrl)?.takeIf { it.isNotBlank() },
        loginTagline = this["themeLoginTagline"]?.trim()?.takeIf { it.isNotBlank() },
        errorColor = this["themeErrorColor"]?.trim() ?: stored.errorColor,
        successColor = this["themeSuccessColor"]?.trim() ?: stored.successColor,
        // A checkbox: absent from the form means off.
        showSignInApp = this["themeShowSignInApp"] == "true",
    )
}

// The corners field is a number of pixels; a blank one keeps a stored radius in other units.
private fun Parameters.radiusDraft(stored: String): String {
    val raw = this["themeBorderRadius"]?.trim()?.takeIf { it.isNotEmpty() } ?: return stored
    return if (BARE_NUMBER.matches(raw)) "${raw}px" else raw
}

private val BARE_NUMBER = Regex("""^[0-9]+(\.[0-9]+)?$""")

internal fun Parameters.supportEmailDraft(): String? = this["emailSupportEmail"]?.trim()?.takeIf { it.isNotBlank() }
