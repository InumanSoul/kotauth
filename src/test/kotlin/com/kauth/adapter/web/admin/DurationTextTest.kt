package com.kauth.adapter.web.admin

import kotlin.test.Test
import kotlin.test.assertEquals

class DurationTextTest {
    @Test
    fun `a duration reads in the largest unit it divides into`() {
        val cases =
            mapOf(
                0L to "0 seconds",
                1L to "1 second",
                45L to "45 seconds",
                60L to "1 minute",
                90L to "90 seconds",
                3600L to "1 hour",
                5400L to "90 minutes",
                7200L to "2 hours",
                86400L to "1 day",
                172800L to "2 days",
                2592000L to "30 days",
            )
        cases.forEach { (seconds, text) -> assertEquals("= $text", durationNote(seconds), "$seconds seconds") }
    }

    @Test
    fun `a missing or negative count has no note`() {
        assertEquals("", durationNote(null))
        assertEquals("", durationNote(-5))
    }
}
