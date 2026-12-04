package com.kauth.domain.util

import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.isAssetPath

private val COLOR_PATTERN = Regex("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
private val FONT_FAMILY_PATTERN = Regex("^[A-Za-z0-9 .,'_-]+$")
private val BORDER_RADIUS_PATTERN = Regex("^[0-9]+(\\.[0-9]+)?(px|rem|em|%)$")
private val LOCALE_PATTERN = Regex("^[a-z]{2}(-[a-zA-Z]{2})?$")

fun validateTenantTheme(theme: TenantTheme): String? {
    validateColor(theme.accentColor, "accentColor")?.let { return it }
    validateColor(theme.accentHoverColor, "accentHoverColor")?.let { return it }
    validateColor(theme.accentForeground, "accentForeground")?.let { return it }
    validateColor(theme.bgDeep, "bgDeep")?.let { return it }
    validateColor(theme.surface, "surface")?.let { return it }
    validateColor(theme.bgInput, "bgInput")?.let { return it }
    validateColor(theme.borderColor, "borderColor")?.let { return it }
    validateColor(theme.textPrimary, "textPrimary")?.let { return it }
    validateColor(theme.textMuted, "textMuted")?.let { return it }
    theme.errorColor?.let { validateColor(it, "errorColor") }?.let { return it }
    theme.successColor?.let { validateColor(it, "successColor") }?.let { return it }
    if (!FONT_FAMILY_PATTERN.matches(theme.fontFamily)) {
        return "fontFamily must contain only letters, digits, spaces, and . , ' _ -"
    }
    if (!BORDER_RADIUS_PATTERN.matches(theme.borderRadius)) {
        return "borderRadius must be a number followed by px, rem, em, or % (e.g. \"8px\")"
    }
    if (theme.logoUrl != null && !isImageUrl(theme.logoUrl)) {
        return "logoUrl must be an http or https URL or an uploaded image"
    }
    if (theme.faviconUrl != null && !isImageUrl(theme.faviconUrl)) {
        return "faviconUrl must be an http or https URL or an uploaded image"
    }
    if (theme.loginBackgroundUrl != null && !isImageUrl(theme.loginBackgroundUrl)) {
        return "loginBackgroundUrl must be an http or https URL or an uploaded image"
    }
    if (theme.loginTagline != null && theme.loginTagline.length > 200) {
        return "loginTagline must be 200 characters or fewer"
    }
    if (theme.defaultLocale != null && !LOCALE_PATTERN.matches(theme.defaultLocale)) {
        return "defaultLocale must be a BCP-47 code like \"en\" or \"en-US\""
    }
    return null
}

private fun validateColor(
    value: String,
    field: String,
): String? = if (isHexColor(value)) null else "$field must be a hex color like \"#1FBCFF\""

/** True for `#rgb`, `#rgba`, `#rrggbb` or `#rrggbbaa` — the only colour form safe to inline into CSS. */
fun isHexColor(value: String): Boolean = COLOR_PATTERN.matches(value)

/** True for an absolute http(s) URL with a host — the only kind safe to render as a link. */
fun isHttpUrl(url: String): Boolean =
    try {
        val uri = java.net.URI(url)
        val scheme = uri.scheme?.lowercase()
        (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    } catch (_: Exception) {
        false
    }

/** An image may be an absolute http(s) URL or a workspace's own uploaded asset path. */
fun isImageUrl(url: String): Boolean = isHttpUrl(url) || isAssetPath(url)
