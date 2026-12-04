package com.kauth.adapter.web.admin

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The shared dropdown menu: a `<details>` that works without JS, with links and POST items in order. */
class AdminMenuRenderTest {
    private fun menu(
        align: MenuAlign = MenuAlign.END,
        items: MenuItems.() -> Unit,
    ): String = renderFragment { dropdownMenu("More", align, items) }

    @Test
    fun `the menu is a details element whose summary is a ghost button named by its label`() {
        val html = menu { link("/a", "Open") }

        assertTrue(html.startsWith("""<details class="menu">"""), html)
        val summary = html.substringAfter("<summary").substringBefore("</summary>")
        assertContains(summary, """class="btn btn--ghost menu__trigger"""")
        assertTrue(summary.substringAfter(">").startsWith("More"), "the label comes first: $summary")
        assertContains(summary, """<span class="menu__caret" aria-hidden="true">▾</span>""")
        assertContains(html, """<div class="menu__list menu__list--end">""")
    }

    @Test
    fun `the menu is a disclosure, not an ARIA menu, because it has no arrow-key navigation`() {
        val html =
            menu {
                link("/a", "Open")
                divider()
                post("/b", "Run")
                post("/c", "Off", disabledReason = "Not now.")
            }

        assertFalse(html.contains("role="), "no menu, menuitem, none or separator roles: $html")
        assertFalse(html.contains("aria-haspopup"), html)
    }

    @Test
    fun `start alignment anchors the list to the left edge`() {
        assertContains(menu(MenuAlign.START) { link("/a", "Open") }, "menu__list--start")
    }

    @Test
    fun `items render in declaration order with dividers between`() {
        val html =
            menu {
                link("/one", "First", hint = "The first item")
                divider()
                post("/two", "Second")
                link("/three", "Third")
            }

        val labels = Regex("""<span class="menu__label">([^<]+)</span>""").findAll(html).map { it.groupValues[1] }
        assertEquals(listOf("First", "Second", "Third"), labels.toList())
        assertTrue(html.indexOf("First") < html.indexOf("menu__divider"))
        assertTrue(html.indexOf("menu__divider") < html.indexOf("Second"))
        assertContains(html, """<hr class="menu__divider">""")
        assertContains(html, """<a href="/one" class="menu__item">""")
        assertContains(html, """<span class="menu__hint">The first item</span>""")
    }

    @Test
    fun `a post item is a form posting to its action, confirming when asked`() {
        val html =
            menu {
                post("/reset", "Send reset link")
                post("/delete", "Delete user", confirm = "Delete user alice?", danger = true)
            }

        val reset = html.substringAfter("""action="/reset"""").substringBefore("</form>")
        assertContains(html, """<form action="/reset" method="post" class="menu__form">""")
        assertContains(reset, """<button type="submit" class="menu__item">""")
        assertFalse(reset.contains("data-confirm"), "an item without confirm submits directly")

        val delete = html.substringAfter("""action="/delete"""").substringBefore("</form>")
        assertContains(delete, """class="menu__item menu__item--danger"""")
        assertContains(delete, """data-confirm="Delete user alice?"""")
    }

    @Test
    fun `a disabled post item renders an inert button stating the reason and no form`() {
        val html = menu { post("/reset", "Send reset link", disabledReason = "Email delivery is off.") }

        assertFalse(html.contains("<form"), "a disabled item must not be able to submit")
        assertContains(html, """<button type="button" class="menu__item menu__item--disabled"""")
        assertContains(html, """aria-disabled="true"""")
        assertContains(html, """<span class="menu__hint">Email delivery is off.</span>""")
    }
}
