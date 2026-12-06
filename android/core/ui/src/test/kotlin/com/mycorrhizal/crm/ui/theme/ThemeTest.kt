package com.mycorrhizal.crm.ui.theme

import android.content.Context
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.TopAppBarColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import kotlin.math.pow
import kotlin.math.sqrt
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

    // --- #3109: one radius scale (web #3047) ---------------------------------------------

    @Test
    fun `controls use a 10dp radius, cards and dialogs 20dp`() {
        lateinit var shapes: Shapes
        composeTestRule.setContent { MycorrhizalTheme { shapes = MaterialTheme.shapes } }
        composeTestRule.waitForIdle()
        val ten = RoundedCornerShape(10.dp)
        val twenty = RoundedCornerShape(20.dp)
        assertEquals("extraSmall", ten, shapes.extraSmall)
        assertEquals("small", ten, shapes.small)
        // M3 Card uses medium; AlertDialog uses extraLarge (20dp stays a rectangle, not a circle).
        assertEquals("medium", twenty, shapes.medium)
        assertEquals("large", twenty, shapes.large)
        assertEquals("extraLarge", twenty, shapes.extraLarge)
    }

    // --- #3114: the top bar keeps the light brand colour in both modes --------------------

    private fun lightBrandBar(palette: ThemePalette) = BrandBarColors(
        container = palette.light.primaryMain,
        content = palette.light.primaryContrastText,
        contentMuted = palette.light.textOnBrandMuted
    )

    @Test
    fun `the brand bar is the light palette's primary in both modes for every theme`() {
        val bars = mutableMapOf<Pair<String, Boolean>, BrandBarColors>()
        composeTestRule.setContent {
            GeneratedThemes.keys.forEach { id ->
                listOf(false, true).forEach { dark ->
                    MycorrhizalTheme(themeId = id, darkTheme = dark) {
                        bars[id to dark] = LocalBrandBarColors.current
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        GeneratedThemes.forEach { (id, palette) ->
            assertEquals("$id dark", palette.light.primaryMain, bars.getValue(id to true).container)
            assertEquals("$id dark", lightBrandBar(palette), bars[id to true])
            assertEquals("$id light", lightBrandBar(palette), bars[id to false])
        }
    }

    @Test
    fun `brandBarColorsFor is the light pair and falls back for unknown ids`() {
        // Non-composable callers (MainActivity's launch status bar) read the same colours.
        GeneratedThemes.forEach { (id, palette) ->
            assertEquals(id, lightBrandBar(palette), brandBarColorsFor(id))
        }
        assertEquals(
            lightBrandBar(GeneratedThemes.getValue(DEFAULT_THEME_ID)),
            brandBarColorsFor("no-such-theme")
        )
    }

    @Test
    fun `brandTopAppBarColors paints the brand bar in dark mode for every theme`() {
        val seen = mutableMapOf<String, TopAppBarColors>()
        composeTestRule.setContent {
            GeneratedThemes.keys.forEach { id ->
                MycorrhizalTheme(
                    themeId = id,
                    darkTheme = true
                ) { seen[id] = brandTopAppBarColors() }
            }
        }
        composeTestRule.waitForIdle()
        GeneratedThemes.forEach { (id, palette) ->
            val c = seen.getValue(id)
            assertEquals("$id container", palette.light.primaryMain, c.containerColor)
            assertEquals("$id scrolled", palette.light.primaryMain, c.scrolledContainerColor)
            assertEquals("$id title", palette.light.primaryContrastText, c.titleContentColor)
            assertEquals(
                "$id nav icon",
                palette.light.primaryContrastText,
                c.navigationIconContentColor
            )
            assertEquals("$id actions", palette.light.primaryContrastText, c.actionIconContentColor)
        }
    }

    // --- #3118: dedicated selected / hover colours (web #3100) ----------------------------

    @Test
    fun `selected and hover resolve from GeneratedThemes for every theme and mode`() {
        val seen = mutableMapOf<Pair<String, Boolean>, ThemeExtras>()
        composeTestRule.setContent {
            (GeneratedThemes.keys + "no-such-theme").forEach { id ->
                listOf(false, true).forEach { dark ->
                    MycorrhizalTheme(themeId = id, darkTheme = dark) {
                        seen[id to dark] = LocalThemeExtras.current
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        GeneratedThemes.forEach { (id, palette) ->
            listOf(false to palette.light, true to palette.dark).forEach { (dark, c) ->
                val extras = seen.getValue(id to dark)
                assertEquals("$id dark=$dark selected", c.actionSelected, extras.selected)
                assertEquals("$id dark=$dark hover", c.actionHover, extras.hover)
            }
        }
        val default = GeneratedThemes.getValue(DEFAULT_THEME_ID)
        assertEquals(default.dark.actionSelected, seen.getValue("no-such-theme" to true).selected)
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
            assertMapping(
                palette.light,
                colorSchemeFor(palette.light, darkTheme = false, palette.dark)
            )
            assertMapping(
                palette.dark,
                colorSchemeFor(palette.dark, darkTheme = true, palette.light)
            )
            assertEquals(id, resolveThemeId(id))
        }
    }

    /**
     * #3112: a Snackbar draws inverseSurface / inverseOnSurface / inversePrimary. They were never
     * mapped, so every theme's snackbars rendered Material's baseline grey with a purple action
     * (a purple "Undo" in the greyscale theme). They come from the palette: the text colour as the
     * container, the page colour as the message, and the other mode's primary (adjusted toward the message colour only as far as its contrast target needs) as the action,
     * because that is the primary tuned for the opposite ground.
     */
    @Test
    fun `snackbar inverse roles come from the theme palette in every theme and mode`() {
        GeneratedThemes.forEach { (id, palette) ->
            listOf(
                Triple("light", palette.light, palette.dark),
                Triple("dark", palette.dark, palette.light)
            ).forEach { (mode, c, other) ->
                val s = colorSchemeFor(c, darkTheme = mode == "dark", other)
                assertEquals("$id/$mode inverseSurface", c.textPrimary, s.inverseSurface)
                assertEquals("$id/$mode inverseOnSurface", c.backgroundDefault, s.inverseOnSurface)
                assertEquals(
                    "$id/$mode inversePrimary",
                    readableAccent(other.primaryMain, c.textPrimary, c.backgroundDefault),
                    s.inversePrimary
                )
            }
        }
    }

    @Test
    fun `the snackbar action is the other mode's primary, moved only as far as its target needs`() {
        val readable = Color(0xFFFFFFFF)
        val dark = Color(0xFF000000)
        // Already readable: untouched.
        assertEquals(readable, readableAccent(readable, on = dark, toward = readable))
        // Not readable: moved toward the readable colour, and no further than needed.
        val mid = Color(0xFF3355AA)
        val moved = readableAccent(mid, on = dark, toward = readable)
        assertTrue(moved != mid)
        assertTrue(moved.luminance() > mid.luminance())
    }

    private fun snackbarCases() = GeneratedThemes.flatMap { (id, palette) ->
        listOf(
            Triple("$id/light", palette.light, palette.dark),
            Triple("$id/dark", palette.dark, palette.light)
        )
    }

    private fun contrast(a: Color, b: Color): Double {
        val x = a.luminance() + 0.05
        val y = b.luminance() + 0.05
        return maxOf(x, y) / minOf(x, y)
    }

    @Test
    fun `the snackbar action reaches its target contrast in every theme and mode`() {
        snackbarCases().forEach { (name, c, other) ->
            val s = colorSchemeFor(c, name.endsWith("dark"), other)
            val target = accentTarget(c.textPrimary, c.backgroundDefault)
            assertTrue(
                "$name action ${contrast(s.inversePrimary, c.textPrimary)}:1 is below $target:1",
                contrast(s.inversePrimary, c.textPrimary) >= target
            )
        }
    }

    @Test
    fun `the snackbar action is adjusted no further than its target needs`() {
        snackbarCases().forEach { (name, c, other) ->
            val s = colorSchemeFor(c, name.endsWith("dark"), other)
            val target = accentTarget(c.textPrimary, c.backgroundDefault)
            val step = (0..ACCENT_STEPS).firstOrNull {
                lerp(
                    other.primaryMain,
                    c.backgroundDefault,
                    it / ACCENT_STEPS.toFloat()
                ) == s.inversePrimary
            }
            assertTrue("$name: the action is not a step toward the message colour", step != null)
            if (step!! > 0) {
                val previous = lerp(
                    other.primaryMain,
                    c.backgroundDefault,
                    (step - 1) / ACCENT_STEPS.toFloat()
                )
                assertTrue(
                    "$name: one step less ($step - 1) would already reach $target:1",
                    contrast(previous, c.textPrimary) < target
                )
            }
        }
    }

    @Test
    fun `the snackbar action stays distinguishable from the message in every theme and mode`() {
        snackbarCases().forEach { (name, c, other) ->
            val s = colorSchemeFor(c, name.endsWith("dark"), other)
            val a = s.inversePrimary.convert(ColorSpaces.Oklab)
            val m = s.inverseOnSurface.convert(ColorSpaces.Oklab)
            val distance = sqrt(
                (a.component1() - m.component1()).pow(2) +
                    (a.component2() - m.component2()).pow(2) +
                    (a.component3() - m.component3()).pow(2)
            )
            assertTrue(
                "$name: action is indistinguishable from the message (OKLab distance $distance)",
                distance >= 0.03
            )
        }
    }

    @Test
    fun `the greyscale theme's snackbar action has no hue`() {
        listOf(false, true).forEach { dark ->
            val c = themeColors("inkcap", dark)
            val s = colorSchemeFor(c, dark, themeColors("inkcap", !dark))
            val a = s.inversePrimary
            assertEquals(a.red, a.green, 0.01f)
            assertEquals(a.green, a.blue, 0.01f)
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

    @Test
    fun `theme extras default to the default light theme outside MycorrhizalTheme`() {
        lateinit var seen: ThemeExtras
        composeTestRule.setContent { seen = LocalThemeExtras.current }
        composeTestRule.waitForIdle()
        assertEquals(DefaultTheme.light.actionSelected, seen.selected)
        assertEquals(DefaultTheme.light.actionHover, seen.hover)
    }
}
