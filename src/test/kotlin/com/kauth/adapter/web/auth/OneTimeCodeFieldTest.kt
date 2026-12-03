package com.kauth.adapter.web.auth

import com.kauth.adapter.web.ViewContext
import com.kauth.domain.model.TenantTheme
import com.kauth.infrastructure.EnglishOnlyTranslation
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class OneTimeCodeFieldTest {
    private val ctx =
        ViewContext(
            theme = TenantTheme.LIGHT,
            workspaceName = "Acme",
            locale = "en",
            translator = EnglishOnlyTranslation(),
        )

    private fun codePage(error: String? = null): String =
        createHTML().html { AuthView.emailOtpEnterCodePage("acme", ctx, "ada@example.com", error = error)() }

    @Test
    fun `the email code page keeps one real input that works without script`() {
        val html = codePage()

        assertContains(html, "data-code-cells=\"6\"")
        assertContains(html, "data-code-checking=\"Checking your code…\"")
        val input = assertNotNull(Regex("<input[^>]*name=\"code\"[^>]*>").find(html)).value
        for (attribute in listOf(
            "type=\"text\"",
            "autocomplete=\"one-time-code\"",
            "inputmode=\"numeric\"",
            "pattern=\"\\d{6}\"",
            "maxlength=\"6\"",
            "required",
            "autofocus",
        )) {
            assertContains(input, attribute)
        }
        assertEquals(1, Regex("name=\"code\"").findAll(html).count(), "the cells are drawn by script, not posted")
        assertContains(html, "<p class=\"code-field__status\" role=\"status\" aria-live=\"polite\"></p>")
        assertContains(html, ">Sign in</button>")
    }

    @Test
    fun `a wrong code renders the error with an empty, focused input`() {
        val html = codePage(error = "That code is not valid.")

        assertContains(html, "That code is not valid.")
        val input = assertNotNull(Regex("<input[^>]*name=\"code\"[^>]*>").find(html)).value
        assertContains(input, "autofocus")
        assertEquals(false, input.contains("value="))
    }
}
