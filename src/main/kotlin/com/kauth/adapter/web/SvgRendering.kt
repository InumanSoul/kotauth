package com.kauth.adapter.web

import com.kauth.domain.model.ProviderKey
import kotlinx.html.HTMLTag
import kotlinx.html.unsafe
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

private const val RESOURCE_BASE_PATH = "static/icons"
private val SVG_RESOURCE_CACHE = ConcurrentHashMap<String, String>()

private fun loadSvgResource(resourcePath: String): String =
    SVG_RESOURCE_CACHE.getOrPut(resourcePath) {
        SvgRendering::class.java.classLoader
            .getResourceAsStream(resourcePath)
            ?.bufferedReader(StandardCharsets.UTF_8)
            ?.use { it.readText().trim() }
            .orEmpty()
    }

private fun String.escapeHtmlAttribute(): String =
    this
        .replace("&", "&amp;")
        .replace("\"", "&quot;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

object SvgRendering {
    fun inlineSvgIconMarkup(
        iconName: String,
        ariaLabel: String,
        cssClass: String = "",
        decorative: Boolean = false,
    ): String {
        val resourcePath = "$RESOURCE_BASE_PATH/$iconName.svg"
        val rawSvg = loadSvgResource(resourcePath)
        if (rawSvg.isBlank()) return ""

        val classAttribute = if (cssClass.isBlank()) "" else " class=\"${cssClass.escapeHtmlAttribute()}\""
        // Beside visible text an icon says nothing new, so it is hidden rather than labelled twice.
        val a11y =
            if (decorative) {
                "aria-hidden=\"true\""
            } else {
                "role=\"img\" aria-label=\"${ariaLabel.escapeHtmlAttribute()}\""
            }
        return rawSvg.replaceFirst("<svg", "<svg$classAttribute $a11y focusable=\"false\"")
    }
}

/**
 * The icon file for a provider.
 *
 * Brand marks ship only for the two built-in adapters. Composing a name from the key —
 * `"${provider.value}-logo"` — resolves to nothing for every brokered provider, and a missing
 * icon renders as blank rather than as an error, so the gap is invisible in review.
 */
fun providerIconName(provider: ProviderKey): String =
    when (provider) {
        ProviderKey.GOOGLE -> "google-logo"
        ProviderKey.GITHUB -> "github-logo"
        else -> "globe"
    }

fun HTMLTag.inlineSvgIcon(
    iconName: String,
    ariaLabel: String,
    cssClass: String = "",
    decorative: Boolean = false,
) {
    val svgMarkup = SvgRendering.inlineSvgIconMarkup(iconName, ariaLabel, cssClass, decorative)
    if (svgMarkup.isBlank()) return
    unsafe {
        +svgMarkup
    }
}
