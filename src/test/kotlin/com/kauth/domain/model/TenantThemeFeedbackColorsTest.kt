package com.kauth.domain.model

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class TenantThemeFeedbackColorsTest {
    @Test
    fun `a light surface gets dark error and success colors that read on white`() {
        assertEquals("#B42318", TenantTheme.LIGHT.resolvedErrorColor)
        assertEquals("#067647", TenantTheme.LIGHT.resolvedSuccessColor)
    }

    @Test
    fun `a dark surface gets light error and success colors`() {
        assertEquals("#FF8A9B", TenantTheme.DEFAULT.resolvedErrorColor)
        assertEquals("#81C784", TenantTheme.DEFAULT.resolvedSuccessColor)
    }

    @Test
    fun `colors the workspace chose win over the defaults`() {
        val theme = TenantTheme.LIGHT.copy(errorColor = "#9A1B1B", successColor = "#1B5E20")

        assertEquals("#9A1B1B", theme.resolvedErrorColor)
        assertEquals("#1B5E20", theme.resolvedSuccessColor)
    }

    @Test
    fun `the pages get both colors as CSS variables`() {
        val css = TenantTheme.LIGHT.toCssVars()

        assertContains(css, "--color-error:        #B42318;")
        assertContains(css, "--color-success:      #067647;")
    }
}
