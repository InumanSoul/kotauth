package com.kauth.adapter.web

/** A user agent reduced to "Chrome 142 on macOS". Not a parser: it names the common browsers and systems. */
object UserAgentSummary {
    const val UNKNOWN = "Unknown browser"

    private const val MAX_LENGTH = 512

    // Order matters: Edge and Opera carry "Chrome", Chrome carries "Safari", and Chrome on iOS is CriOS.
    private val browsers =
        listOf(
            "Edge" to Regex("""\bEdg(?:e|A|iOS)?/(\d+)"""),
            "Opera" to Regex("""\bOPR/(\d+)"""),
            "Firefox" to Regex("""\b(?:Firefox|FxiOS)/(\d+)"""),
            "Chrome" to Regex("""\b(?:Chrome|CriOS)/(\d+)"""),
            "Safari" to Regex("""\bVersion/(\d+)[^ ]* (?:Mobile/\S+ )?Safari/"""),
        )

    // iOS before macOS (its agent says "like Mac OS X") and Android before Linux.
    private val systems =
        listOf(
            "iOS" to Regex("""\b(?:iPhone|iPad|iPod)\b"""),
            "Android" to Regex("""\bAndroid\b"""),
            "Windows" to Regex("""\bWindows\b"""),
            "macOS" to Regex("""\b(?:Macintosh|Mac OS X)\b"""),
            "ChromeOS" to Regex("""\bCrOS\b"""),
            "Linux" to Regex("""\b(?:Linux|X11)\b"""),
        )

    fun of(userAgent: String?): String {
        val ua = userAgent?.take(MAX_LENGTH)?.takeIf { it.isNotBlank() } ?: return UNKNOWN
        val browser =
            browsers.firstNotNullOfOrNull { (name, regex) ->
                regex.find(ua)?.let { "$name ${it.groupValues[1]}" }
            } ?: return UNKNOWN
        val system = systems.firstOrNull { (_, regex) -> regex.containsMatchIn(ua) }?.first
        return if (system == null) browser else "$browser on $system"
    }
}
