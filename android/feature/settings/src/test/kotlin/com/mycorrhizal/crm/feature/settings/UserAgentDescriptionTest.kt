package com.mycorrhizal.crm.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #3896: the active-session rows show web's short device description
 * (`frontend/src/utils/userAgent.ts`), not the raw user agent. These cases mirror
 * `frontend/src/utils/userAgent.test.ts` so the two clients cannot drift.
 */
class UserAgentDescriptionTest {

    @Test
    fun `browser and platform tokens become web's short labels`() {
        assertEquals(
            "Chrome 153 on Linux",
            formatUserAgent(
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "HeadlessChrome/153.0.0.0 Safari/537.36"
            )
        )
        assertEquals(
            "Firefox 120 on Linux",
            formatUserAgent(
                "Mozilla/5.0 (X11; Linux x86_64; rv:120.0) Gecko/20100101 " +
                    "Firefox/120.0"
            )
        )
        assertEquals(
            "Edge 120 on Windows",
            formatUserAgent(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/120.0.0.0 Safari/537.36 Edg/120.0.0.0"
            )
        )
        assertEquals(
            "Safari 17 on macOS",
            formatUserAgent(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
                    "(KHTML, like Gecko) Version/17.0 Safari/605.1.15"
            )
        )
        assertEquals(
            "Chrome 120 on Android",
            formatUserAgent(
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/120.0.0.0 Mobile Safari/537.36"
            )
        )
        assertEquals(
            "Safari 17 on iPhone",
            formatUserAgent(
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 " +
                    "(KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
            )
        )
        assertEquals(
            "Samsung Internet 23 on Android",
            formatUserAgent(
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "SamsungBrowser/23.0 Chrome/115.0.0.0 Mobile Safari/537.36"
            )
        )
        assertEquals(
            "Chrome 120 on iPhone",
            formatUserAgent(
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 " +
                    "(KHTML, like Gecko) CriOS/120.0.6099.119 Mobile/15E148 Safari/604.1"
            )
        )
        assertEquals(
            "Firefox 121 on iPhone",
            formatUserAgent(
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 " +
                    "(KHTML, like Gecko) FxiOS/121.0 Mobile/15E148 Safari/605.1.15"
            )
        )
        assertEquals(
            "Edge 120 on iPad",
            formatUserAgent(
                "Mozilla/5.0 (iPad; CPU OS 17_0 like Mac OS X) AppleWebKit/605.1.15 " +
                    "(KHTML, like Gecko) EdgiOS/120.0.2210.126 Version/17.0 Mobile/15E148 " +
                    "Safari/604.1"
            )
        )
    }

    @Test
    fun `the app's own agent reads as the app name and major-minor version`() {
        assertEquals(
            "Mycorrhizal 1.10 on Android",
            formatUserAgent("Mycorrhizal/1.10.0 (Android 16)")
        )
        assertEquals(
            "Mycorrhizal 2.0 on Android",
            formatUserAgent("Mycorrhizal/2.0.0-rc.1 (Android)")
        )
        assertEquals("Mycorrhizal 2 on Android", formatUserAgent("Mycorrhizal/2 (Android 14)"))
        assertEquals("Mycorrhizal on Android", formatUserAgent("Mycorrhizal/dev (Android 14)"))
    }

    @Test
    fun `a platform-only or unrecognised agent falls back like web`() {
        assertEquals("Linux", formatUserAgent("Mozilla/5.0 (X11; Linux x86_64) SomeEngine/1.0"))
        assertEquals("Safari", formatUserAgent("Safari/604.1"))
        assertEquals("", formatUserAgent("Some Completely Unknown Agent/1.0"))
        assertEquals("", formatUserAgent(""))
    }
}
