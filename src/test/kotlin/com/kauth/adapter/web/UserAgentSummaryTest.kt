package com.kauth.adapter.web

import kotlin.test.Test
import kotlin.test.assertEquals

class UserAgentSummaryTest {
    @Test
    fun `Chrome on macOS`() =
        assertEquals(
            "Chrome 142 on macOS",
            UserAgentSummary.of(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/142.0.0.0 Safari/537.36",
            ),
        )

    @Test
    fun `Edge is not reported as Chrome`() =
        assertEquals(
            "Edge 141 on Windows",
            UserAgentSummary.of(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/141.0.0.0 Safari/537.36 Edg/141.0.3537.57",
            ),
        )

    @Test
    fun `Opera is not reported as Chrome`() =
        assertEquals(
            "Opera 120 on Linux",
            UserAgentSummary.of(
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/136.0.0.0 Safari/537.36 OPR/120.0.0.0",
            ),
        )

    @Test
    fun `Firefox on Linux`() =
        assertEquals(
            "Firefox 133 on Linux",
            UserAgentSummary.of("Mozilla/5.0 (X11; Ubuntu; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0"),
        )

    @Test
    fun `Safari is not reported as Chrome`() =
        assertEquals(
            "Safari 18 on macOS",
            UserAgentSummary.of(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) " +
                    "Version/18.1 Safari/605.1.15",
            ),
        )

    @Test
    fun `Safari on iOS`() =
        assertEquals(
            "Safari 18 on iOS",
            UserAgentSummary.of(
                "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 " +
                    "(KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1",
            ),
        )

    @Test
    fun `Chrome on iOS is Chrome on iOS`() =
        assertEquals(
            "Chrome 131 on iOS",
            UserAgentSummary.of(
                "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 " +
                    "(KHTML, like Gecko) CriOS/131.0.6778.73 Mobile/15E148 Safari/604.1",
            ),
        )

    @Test
    fun `Chrome on Android`() =
        assertEquals(
            "Chrome 142 on Android",
            UserAgentSummary.of(
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/142.0.0.0 Mobile Safari/537.36",
            ),
        )

    @Test
    fun `null, blank and garbage are an unknown browser`() {
        assertEquals("Unknown browser", UserAgentSummary.of(null))
        assertEquals("Unknown browser", UserAgentSummary.of("  "))
        assertEquals("Unknown browser", UserAgentSummary.of("curl/8.4.0"))
        assertEquals("Unknown browser", UserAgentSummary.of("\u0000�%%%"))
    }

    @Test
    fun `a known browser on an unknown system names the browser alone`() =
        assertEquals("Firefox 133", UserAgentSummary.of("Mozilla/5.0 (PlayStation) Gecko/20100101 Firefox/133.0"))
}
