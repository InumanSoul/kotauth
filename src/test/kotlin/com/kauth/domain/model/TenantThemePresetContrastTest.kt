package com.kauth.domain.model

import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertTrue

/** Muted text carries hints, labels and the "or" divider; on a preset it must meet WCAG AA (4.5:1). */
class TenantThemePresetContrastTest {
    private fun luminance(hex: String): Double {
        val channels =
            (0..2).map { i ->
                val c = hex.removePrefix("#").substring(i * 2, i * 2 + 2).toInt(16) / 255.0
                if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
            }
        return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]
    }

    private fun contrast(
        a: String,
        b: String,
    ): Double {
        val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun assertMutedReads(
        name: String,
        theme: TenantTheme,
    ) {
        for ((where, background) in listOf(
            "surface" to theme.surface,
            "page" to theme.bgDeep,
            "input" to theme.bgInput,
        )) {
            val ratio = contrast(theme.textMuted, background)
            assertTrue(ratio >= 4.5, "$name muted ${theme.textMuted} on $where $background is $ratio:1")
        }
    }

    @Test
    fun `the light preset's muted text reads on its surface, page and inputs`() =
        assertMutedReads("LIGHT", TenantTheme.LIGHT)

    @Test
    fun `the dark preset's muted text reads on its surface, page and inputs`() =
        assertMutedReads("DEFAULT", TenantTheme.DEFAULT)
}
