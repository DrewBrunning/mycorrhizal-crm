package com.mycorrhizal.crm.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * #3111 (web `prefers-contrast: more` parity): with no stored theme, a device whose system
 * contrast level is high (Android 14+ `UiModeManager.getContrast() >= 1.0`) gets the first
 * high-contrast-tier theme. An explicit pick, a lower contrast level, or an older Android
 * keeps the stored theme.
 */
class EffectiveThemeIdTest {

    private val stored = DEFAULT_THEME_ID

    private fun effective(sdk: Int, contrast: Float, chosen: Boolean = false, id: String = stored) =
        resolveEffectiveThemeId(stored = id, chosen = chosen, sdk = sdk, contrast = contrast)

    @Test
    fun `the high-contrast theme is the first high-contrast tier in catalog order`() {
        val expected = themesByGroup()
            .flatMap { (_, ids) -> ids }
            .first { GeneratedThemes.getValue(it).tier == ThemeTier.HIGH_CONTRAST }

        assertEquals(expected, highContrastThemeId())
    }

    @Test
    fun `the shipped catalog's high-contrast theme is high-contrast`() {
        val id = highContrastThemeId()
        assertNotNull(id)
        assertEquals("high-contrast", id)
    }

    @Test
    fun `a chosen theme wins over a high system contrast`() {
        val picked = effective(sdk = 34, contrast = 1.0f, chosen = true, id = "professional")
        assertEquals("professional", picked)
        assertEquals(stored, effective(sdk = 35, contrast = 1.0f, chosen = true))
    }

    @Test
    fun `no choice, Android 14 and high contrast gives the high-contrast theme`() {
        assertEquals("high-contrast", effective(sdk = 34, contrast = 1.0f))
        assertEquals("high-contrast", effective(sdk = 36, contrast = 1.0f))
    }

    @Test
    fun `medium or standard contrast keeps the stored theme`() {
        assertEquals(stored, effective(sdk = 34, contrast = 0.5f))
        assertEquals(stored, effective(sdk = 34, contrast = 0.99f))
        assertEquals(stored, effective(sdk = 34, contrast = 0.0f))
        assertEquals(stored, effective(sdk = 34, contrast = -1.0f))
    }

    @Test
    fun `below Android 14 the system contrast is ignored`() {
        assertEquals(stored, effective(sdk = 33, contrast = 1.0f))
        assertEquals(stored, effective(sdk = 26, contrast = 1.0f))
    }
}
