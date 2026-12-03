package com.kauth.adapter.web

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * The hosted pages and the portal get their error and success colors from the workspace theme's
 * inline `:root` block (TenantTheme.toCssVars). A bundle that defines them again loads later and
 * wins, so every theme would get the same, possibly unreadable, colors.
 */
class ThemedBundleColorsTest {
    private val themedBundles =
        listOf("kotauth-auth.css", "kotauth-portal-sidenav.css", "kotauth-portal-tabnav.css")

    @Test
    fun `themed bundles leave the error and success colors to the theme`() {
        themedBundles.forEach { name ->
            val css = assertNotNull(javaClass.getResource("/static/$name"), name).readText()
            listOf("--color-error", "--color-success").forEach { token ->
                assertFalse(Regex("""${Regex.escape(token)}\s*:""").containsMatchIn(css), "$name defines $token")
            }
        }
    }
}
