package com.mycorrhizal.crm.ui.theme

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun metricsUnder(themeId: String, darkTheme: Boolean = false): ThemeMetrics {
        lateinit var seen: ThemeMetrics
        composeTestRule.setContent {
            MycorrhizalTheme(
                themeId = themeId,
                darkTheme = darkTheme
            ) { seen = LocalThemeMetrics.current }
        }
        composeTestRule.waitForIdle()
        return seen
    }

    // #3107: the high-contrast tier's widths reach Android (web parity, #3045).
    @Test
    fun `high-contrast provides 2dp borders and a 3dp focus ring`() {
        assertEquals(ThemeMetrics(2.dp, 3.dp), metricsUnder("high-contrast"))
    }

    @Test
    fun `high-contrast dark provides the same widths`() {
        assertEquals(ThemeMetrics(2.dp, 3.dp), metricsUnder("high-contrast", darkTheme = true))
    }

    @Test
    fun `mycorrhizal provides the default 1dp borders and 2dp focus ring`() {
        assertEquals(ThemeMetrics(1.dp, 2.dp), metricsUnder("mycorrhizal"))
    }

    @Test
    fun `an unknown theme id provides the default theme's widths`() {
        assertEquals(ThemeMetrics(1.dp, 2.dp), metricsUnder("no-such-theme"))
    }

    @Test
    fun `every theme provides its generated widths and focus ring colour`() {
        val metrics = mutableMapOf<String, ThemeMetrics>()
        val rings = mutableMapOf<Pair<String, Boolean>, Color>()
        composeTestRule.setContent {
            GeneratedThemes.keys.forEach { id ->
                listOf(false, true).forEach { dark ->
                    MycorrhizalTheme(themeId = id, darkTheme = dark) {
                        metrics[id] = LocalThemeMetrics.current
                        rings[id to dark] = LocalFocusRingColor.current
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        GeneratedThemes.forEach { (id, palette) ->
            assertEquals(
                id,
                ThemeMetrics(palette.borderWidth.dp, palette.focusRingWidth.dp),
                metrics[id]
            )
            assertEquals("$id light", palette.light.focusRing, rings[id to false])
            assertEquals("$id dark", palette.dark.focusRing, rings[id to true])
        }
    }

    @Test
    fun `brand fonts are bundled as font resources`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // The three bundled brand-font files must resolve as raw resources; a
        // missing font file would resolve to 0 (and font rendering would fall
        // back to the system font). T99 removed a fourth, eb_garamond.
        assertEquals(
            0,
            context.resources.getIdentifier("font/eb_garamond", "raw", context.packageName)
        )
        assertNotEquals(
            0,
            context.resources.getIdentifier("font/ibm_plex_sans", "raw", context.packageName)
        )
        assertNotEquals(
            0,
            context.resources.getIdentifier(
                "font/ibm_plex_mono_regular",
                "raw",
                context.packageName
            )
        )
        assertNotEquals(
            0,
            context.resources.getIdentifier("font/ibm_plex_mono_medium", "raw", context.packageName)
        )
    }

    @Test
    fun `default theme id matches the repository constant and exists`() {
        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, DEFAULT_THEME_ID)
        assertTrue(GeneratedThemes.containsKey(DEFAULT_THEME_ID))
    }

    @Test
    fun `unknown theme ids resolve to the default theme`() {
        assertEquals(DEFAULT_THEME_ID, resolveThemeId(null))
        assertEquals(DEFAULT_THEME_ID, resolveThemeId("no-such-theme"))
        assertEquals(DEFAULT_THEME_ID, resolveThemeId(""))
        assertEquals(DEFAULT_THEME_ID, resolveThemeId(DEFAULT_THEME_ID))
    }

    /** The mapping table in Theme.kt's KDoc, asserted against the generated palette (no literals). */
    private fun assertMapping(c: ThemeColors, s: ColorScheme) {
        assertEquals(c.primaryMain, s.primary)
        assertEquals(c.primaryContrastText, s.onPrimary)
        assertEquals(c.secondaryMain, s.secondary)
        assertEquals(c.secondaryContrastText, s.onSecondary)
        assertEquals(c.successMain, s.tertiary)
        assertEquals(c.successContrastText, s.onTertiary)
        assertEquals(c.errorMain, s.error)
        assertEquals(c.errorContrastText, s.onError)
        assertEquals(c.backgroundDefault, s.background)
        assertEquals(c.backgroundDefault, s.surface)
        assertEquals(c.surfaceDefault, s.surfaceVariant)
        assertEquals(c.surfaceDefault, s.surfaceContainerLow)
        assertEquals(c.surfaceDefault, s.surfaceContainerHighest)
        assertEquals(c.surfaceRaised, s.surfaceContainer)
        assertEquals(c.surfaceRaised, s.surfaceContainerHigh)
        assertEquals(c.surfaceSunken, s.surfaceContainerLowest)
        assertEquals(c.textPrimary, s.onSurface)
        assertEquals(c.textPrimary, s.onBackground)
        assertEquals(c.textSecondary, s.onSurfaceVariant)
        assertEquals(c.borderStrong, s.outline)
        assertEquals(c.borderSubtle, s.outlineVariant)
    }

    @Test
    fun `every generated theme maps onto the Material colour scheme as documented`() {
        GeneratedThemes.forEach { (id, palette) ->
            assertMapping(palette.light, colorSchemeFor(palette.light, darkTheme = false))
            assertMapping(palette.dark, colorSchemeFor(palette.dark, darkTheme = true))
            assertEquals(id, resolveThemeId(id))
        }
    }

    @Test
    fun `warning colours come from the warning role`() {
        GeneratedThemes.values.forEach { palette ->
            listOf(palette.light, palette.dark).forEach { c ->
                val w = warningColorsFor(c)
                assertEquals(c.warningMain, w.container)
                assertEquals(c.warningContrastText, w.onContainer)
                assertEquals(c.warningMain, w.foreground)
            }
        }
    }

    @Test
    fun `themeColors picks the mode and falls back for unknown ids`() {
        val palette = GeneratedThemes.getValue(DEFAULT_THEME_ID)
        assertEquals(palette.light, themeColors(DEFAULT_THEME_ID, darkTheme = false))
        assertEquals(palette.dark, themeColors("no-such-theme", darkTheme = true))
    }

    @Test
    fun `the Mycorrhizal palette keeps the brand pins`() {
        // The shared JSON is the one source; these pin that a regeneration did not
        // silently move the brand colours (the web ThemeTest-equivalent for Android).
        assertEquals(Color(0xFF3E543E), DefaultTheme.light.primaryMain)
        // Web and Android share the theme file. The light canvas is the darker
        // warm tone now; the cream tone is the raised surface (sidebar, cards,
        // panels) so elevation reads by lightness instead of white cards.
        assertEquals(Color(0xFFEFE7D9), DefaultTheme.light.backgroundDefault)
        assertEquals(Color(0xFF30271F), DefaultTheme.light.textPrimary)
        assertEquals(Color(0xFF9EB698), DefaultTheme.dark.primaryMain)
        assertEquals(Color(0xFF1E1A13), DefaultTheme.dark.backgroundDefault)
        assertEquals(Color(0xFFEAE4DA), DefaultTheme.dark.textPrimary)
    }

    @Test
    fun `theme catalog lists every generated theme once, grouped and ordered`() {
        val listed = themesByGroup().flatMap { it.second }
        assertEquals(GeneratedThemes.keys, listed.toSet())
        assertEquals(listed.size, listed.toSet().size)
        val groups = themesByGroup().map { it.first }
        assertEquals(groups.sortedBy { it.ordinal }, groups)
        themesByGroup().forEach { (_, ids) ->
            val orders = ids.map { GeneratedThemes.getValue(it).sortOrder }
            assertEquals(orders.sorted(), orders)
        }
    }

    @Test
    fun `swatches are background, surface, primary, text`() {
        val c = DefaultTheme.light
        assertEquals(
            listOf(c.backgroundDefault, c.surfaceDefault, c.primaryMain, c.textPrimary),
            themeSwatches(c)
        )
    }

    // T99 dropped EB Garamond from Android, so titleLarge -- T63's one safe
    // brand-serif role -- is sans like everything else. The assertion is kept
    // rather than deleted: it is what stops a serif drifting back onto a role
    // that has no serif to carry.
    @Test
    fun `titleLarge is sans since T99 dropped the brand serif`() {
        assertSame(MycorrhizalFonts.sans, MycorrhizalTypography.titleLarge.fontFamily)
    }

    // headlineSmall must stay sans specifically because M3's AlertDialog
    // defaults its title slot to headlineSmall -- serif there was a real,
    // shipping bug (every dialog title rendered in Garamond) this test pins
    // against regressing, and would pin again if a brand face returned.
    @Test
    fun `headlineSmall stays sans so AlertDialog titles don't inherit serif`() {
        assertSame(MycorrhizalFonts.sans, MycorrhizalTypography.headlineSmall.fontFamily)
    }

    @Test
    fun `display and headline roles stay sans`() {
        assertSame(MycorrhizalFonts.sans, MycorrhizalTypography.displayLarge.fontFamily)
        assertSame(MycorrhizalFonts.sans, MycorrhizalTypography.displayMedium.fontFamily)
        assertSame(MycorrhizalFonts.sans, MycorrhizalTypography.displaySmall.fontFamily)
        assertSame(MycorrhizalFonts.sans, MycorrhizalTypography.headlineLarge.fontFamily)
        assertSame(MycorrhizalFonts.sans, MycorrhizalTypography.headlineMedium.fontFamily)
    }

    // labelLarge is also M3's default Button-label and Snackbar-action-label
    // font -- it must never carry a brand font or a size override globally.
    // The nav drawer's own 16sp bump (T100) is applied per-call-site in
    // MycorrhizalApp.kt for exactly this reason.
    @Test
    fun `labelLarge stays sans`() {
        assertSame(MycorrhizalFonts.sans, MycorrhizalTypography.labelLarge.fontFamily)
    }
}
