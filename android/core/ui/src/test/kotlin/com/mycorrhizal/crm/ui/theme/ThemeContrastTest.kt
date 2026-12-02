package com.mycorrhizal.crm.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WCAG contrast over the actual token/surface pairings the app renders, plus a
 * generated-palette sweep. Issue #206 added the pinned surface pairings (the
 * three-tier bone/parchment/paper layering puts accents on a different ground
 * than the web check covered); #3076 adds the non-text, hover-label and
 * all-theme rules from scripts/themes/standard.mjs.
 *
 * Plain JUnit — the WCAG formula only needs the colours.
 */
class ThemeContrastTest {

    private fun luminance(c: Color): Double {
        fun lin(channel: Float): Double {
            val v = channel.toDouble()
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * lin(c.red) + 0.7152 * lin(c.green) + 0.0722 * lin(c.blue)
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = luminance(fg)
        val l2 = luminance(bg)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun assertContrast(fg: Color, bg: Color, minimum: Double, label: String) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label: contrast ${"%.2f".format(ratio)}:1 is below the " +
                "$minimum:1 minimum on $bg",
            ratio >= minimum
        )
    }

    // The app's three light grounds (Theme.kt: bone page / parchment cards /
    // paper dialogs). Cards render surfaceContainerLow; dialogs render
    // surfaceContainerHigh.
    private val page = LightColors.surface // bone
    private val card = LightColors.surfaceContainerLow // parchment
    private val dialog = LightColors.surfaceContainerHigh // paper

    private val darkPage = DarkColors.surface // boneDark
    private val darkCard = DarkColors.surfaceContainerLow // parchmentDark
    private val darkDialog = DarkColors.surfaceContainerHigh // paperDark

    @Test
    fun `accent tokens clear AA as text on the surfaces they are drawn on (light)`() {
        // OperationBadge labels and the #200 overdue text now use onSurface.
        assertContrast(LightColors.onSurface, card, 4.5, "onSurface on cards")
        assertContrast(LightColors.onSurface, dialog, 4.5, "onSurface in dialogs")
        // Link/section-header text in primary.
        assertContrast(LightColors.primary, page, 4.5, "primary on the page")
        assertContrast(LightColors.primary, card, 4.5, "primary on cards")
        // Success/"on track" text in tertiary — #206 darkened moss for exactly
        // this pairing (was 3.87:1).
        assertContrast(LightColors.tertiary, page, 4.5, "tertiary on the page")
        assertContrast(LightColors.tertiary, card, 4.5, "tertiary on cards")
        // Error text in the error role.
        assertContrast(LightColors.error, page, 4.5, "error on the page")
        // Info token (no M3 slot; used directly) — #206 darkened laccaria.
        assertContrast(DefaultTheme.light.infoMain, card, 4.5, "laccaria on cards")
        // Secondary text.
        assertContrast(LightColors.onSurfaceVariant, page, 4.5, "onSurfaceVariant on the page")
        assertContrast(LightColors.onSurfaceVariant, card, 4.5, "onSurfaceVariant on cards")
    }

    @Test
    fun `accent tokens clear AA as text on the surfaces they are drawn on (dark)`() {
        assertContrast(DarkColors.onSurface, darkCard, 4.5, "onSurface on cards")
        assertContrast(DarkColors.onSurface, darkDialog, 4.5, "onSurface in dialogs")
        assertContrast(DarkColors.primary, darkPage, 4.5, "primary on the page")
        assertContrast(DarkColors.onSurfaceVariant, darkCard, 4.5, "onSurfaceVariant on cards")
        // #206 lightened mossDark and russulaDark for dark dialogs
        // (surfaceContainerHigh) — the worst pairings in the app.
        assertContrast(DarkColors.tertiary, darkDialog, 4.5, "tertiary in dialogs")
        assertContrast(DarkColors.error, darkDialog, 4.5, "error in dialogs")
    }

    @Test
    fun `non-text accent pairings clear 3 to 1 (borders and icon tints)`() {
        // #200: the warning foreground (overdue borders/icon tints) is the
        // darkened amber, not the chip's container amber.
        assertContrast(
            DefaultTheme.light.warningMain,
            page,
            3.0,
            "warning border on the page"
        )
        assertContrast(
            DefaultTheme.light.warningMain,
            card,
            3.0,
            "warning border on cards"
        )
        assertContrast(
            DefaultTheme.dark.warningMain,
            darkCard,
            3.0,
            "warning border on dark cards"
        )
        // #206: OperationBadge's 1dp border is the accent at full opacity — a
        // non-text 3:1 bar on the card ground in both themes.
        assertContrast(LightColors.tertiary, card, 3.0, "badge border (tertiary) on cards")
        assertContrast(LightColors.primary, card, 3.0, "badge border (primary) on cards")
        assertContrast(LightColors.error, card, 3.0, "badge border (error) on cards")
        assertContrast(DarkColors.tertiary, darkCard, 3.0, "badge border (tertiary) on dark cards")
        assertContrast(DarkColors.primary, darkCard, 3.0, "badge border (primary) on dark cards")
        assertContrast(DarkColors.error, darkCard, 3.0, "badge border (error) on dark cards")
    }

    // --- #3076: the same floors over every generated palette -----------------

    // The tier floors live in ThemeContrastFloors (#3169) so the on-device rendered-text pass
    // reads the same numbers.
    private fun floorsFor(tier: ThemeTier) = ThemeContrastFloors.forTier(tier)

    private fun roleFills(c: ThemeColors) = mapOf(
        "primary" to (c.primaryMain to c.primaryContrastText),
        "secondary" to (c.secondaryMain to c.secondaryContrastText),
        "success" to (c.successMain to c.successContrastText),
        "warning" to (c.warningMain to c.warningContrastText),
        "error" to (c.errorMain to c.errorContrastText),
        "info" to (c.infoMain to c.infoContrastText)
    )

    private fun roleDarks(c: ThemeColors) = mapOf(
        "primary" to c.primaryDark,
        "secondary" to c.secondaryDark,
        "success" to c.successDark,
        "warning" to c.warningDark,
        "error" to c.errorDark,
        "info" to c.infoDark
    )

    private fun assertGroundPairs(
        id: String,
        mode: String,
        c: ThemeColors,
        f: ThemeContrastFloors
    ) {
        val grounds = listOf(
            "background.default" to c.backgroundDefault,
            "background.paper" to c.backgroundPaper,
            "surface.raised" to c.surfaceRaised,
            // #3099: inset wells (Surface variant="inset" on web) paint surface.sunken.
            "surface.sunken" to c.surfaceSunken,
            // #3100: selected and hovered rows paint these opaque colours.
            "action.selected" to c.actionSelected,
            "action.hover" to c.actionHover
        )
        // Outlined fields do not sit inside selected or hovered rows (#3100).
        val noBorderGrounds = setOf("action.selected", "action.hover")
        for ((groundName, ground) in grounds) {
            assertContrast(
                c.textPrimary,
                ground,
                f.textPrimary,
                "$id/$mode text.primary on $groundName"
            )
            assertContrast(
                c.textSecondary,
                ground,
                f.text,
                "$id/$mode text.secondary on $groundName"
            )
            for ((role, colors) in roleFills(c)) {
                // WCAG 1.4.11: the same fill is a chart mark, switch track or dot.
                assertContrast(
                    colors.first,
                    ground,
                    f.nonText,
                    "$id/$mode $role.main as element on $groundName"
                )
            }
            for ((role, dark) in roleDarks(c).filterKeys { it != "secondary" }) {
                assertContrast(
                    dark,
                    ground,
                    f.text,
                    "$id/$mode $role.dark as text on $groundName"
                )
            }
            assertContrast(
                c.focusRing,
                ground,
                f.nonText,
                "$id/$mode focus.ring on $groundName"
            )
            if (groundName !in noBorderGrounds) {
                assertContrast(
                    c.borderStrong,
                    ground,
                    f.border,
                    "$id/$mode border.strong on $groundName"
                )
            }
        }
    }

    private fun assertRoleLabels(id: String, mode: String, c: ThemeColors, f: ThemeContrastFloors) {
        val darks = roleDarks(c)
        for ((role, colors) in roleFills(c)) {
            val (main, label) = colors
            assertContrast(
                label,
                main,
                f.text,
                "$id/$mode $role.contrastText on $role.main"
            )
            assertContrast(
                label,
                darks.getValue(role),
                f.text,
                "$id/$mode $role.contrastText on $role.dark"
            )
        }
        assertContrast(
            c.textOnBrand,
            c.primaryMain,
            f.text,
            "$id/$mode text.onBrand on primary.main"
        )
        assertContrast(
            c.textOnBrandMuted,
            c.primaryMain,
            f.text,
            "$id/$mode text.onBrandMuted on primary.main"
        )
        assertContrast(
            c.borderSubtle,
            c.backgroundPaper,
            f.subtle,
            "$id/$mode border.subtle on background.paper"
        )
    }

    @Test
    fun `every generated theme meets its text, non-text, hover and border floors`() {
        GeneratedThemes.forEach { (id, palette) ->
            listOf("light" to palette.light, "dark" to palette.dark).forEach { (mode, c) ->
                val f = floorsFor(palette.tier)
                assertGroundPairs(id, mode, c, f)
                assertRoleLabels(id, mode, c, f)
            }
        }
    }

    // --- #3183: photo-less avatar fills ----------------------------------------

    @Test
    fun `every generated theme carries eight avatar fills that clear their tier's text floor`() {
        GeneratedThemes.forEach { (id, palette) ->
            val f = floorsFor(palette.tier)
            listOf("light" to palette.light, "dark" to palette.dark).forEach { (mode, _) ->
                val fills = if (mode == "light") palette.lightAvatar else palette.darkAvatar
                assertTrue("$id/$mode avatar palette size", fills.size == 8)
                fills.forEachIndexed { i, fill ->
                    assertContrast(
                        fill.contrastText,
                        fill.main,
                        f.text,
                        "$id/$mode avatar[$i] contrastText on main"
                    )
                }
            }
        }
    }

    // --- #3112: the Snackbar's inverse roles ---------------------------------

    @Test
    fun `every generated theme keeps snackbar text and its action legible`() {
        GeneratedThemes.forEach { (id, palette) ->
            listOf("light" to false, "dark" to true).forEach { (mode, dark) ->
                val scheme = if (dark) {
                    colorSchemeFor(palette.dark, true, palette.light)
                } else {
                    colorSchemeFor(palette.light, false, palette.dark)
                }
                val f = floorsFor(palette.tier)
                assertContrast(
                    scheme.inverseOnSurface,
                    scheme.inverseSurface,
                    f.text,
                    "$id/$mode snackbar message (inverseOnSurface on inverseSurface)"
                )
                assertContrast(
                    scheme.inversePrimary,
                    scheme.inverseSurface,
                    f.text,
                    "$id/$mode snackbar action (inversePrimary on inverseSurface)"
                )
            }
        }
    }

    // --- M3 containers: Android derives these in Theme.kt -------------------
    //
    // The JSON standard only knows the shared roles; the 30% accent tints and
    // the container slots are invented here, so a theme can pass
    // scripts/themes/standard.mjs and still render low-contrast text on an
    // Android container. Assert the composed ColorScheme the app actually
    // draws, for every shipped theme.

    @Test
    fun `every generated theme keeps text legible on the M3 container slots`() {
        GeneratedThemes.forEach { (id, palette) ->
            listOf("light" to false, "dark" to true).forEach { (mode, dark) ->
                val scheme = if (dark) {
                    colorSchemeFor(palette.dark, true, palette.light)
                } else {
                    colorSchemeFor(palette.light, false, palette.dark)
                }
                val f = floorsFor(palette.tier)
                val surfaces = listOf(
                    "surface" to scheme.surface,
                    "surfaceContainerLow" to scheme.surfaceContainerLow,
                    "surfaceContainer" to scheme.surfaceContainer,
                    "surfaceContainerHigh" to scheme.surfaceContainerHigh,
                    "surfaceContainerHighest" to scheme.surfaceContainerHighest,
                    "surfaceContainerLowest" to scheme.surfaceContainerLowest
                )
                for ((surfaceName, surface) in surfaces) {
                    assertContrast(
                        scheme.onSurface,
                        surface,
                        f.textPrimary,
                        "$id/$mode onSurface on $surfaceName"
                    )
                    assertContrast(
                        scheme.onSurfaceVariant,
                        surface,
                        f.text,
                        "$id/$mode onSurfaceVariant on $surfaceName"
                    )
                }
                // The accent containers are `tint(accent)` over background.default,
                // always labelled with text.primary (Theme.kt).
                val containers = listOf(
                    "primaryContainer" to
                        (scheme.primaryContainer to scheme.onPrimaryContainer),
                    "secondaryContainer" to
                        (scheme.secondaryContainer to scheme.onSecondaryContainer),
                    "tertiaryContainer" to
                        (scheme.tertiaryContainer to scheme.onTertiaryContainer),
                    "errorContainer" to
                        (scheme.errorContainer to scheme.onErrorContainer)
                )
                for ((name, pair) in containers) {
                    val (background, foreground) = pair
                    assertContrast(
                        foreground,
                        background,
                        f.text,
                        "$id/$mode $name label on its fill"
                    )
                }
            }
        }
    }

    // --- #3114: the brand bar is the light pair in both modes -------------------------------

    // The issue says 4.5 for every theme; the floor here is the tier's text floor instead
    // (4.5 standard, 7 high-contrast, 3 low-contrast), as scripts/themes/standard.mjs applies it.
    // The low-contrast theme's light brand pair is 4.39:1 by design. The AAA claim lifts it to 7.
    @Test
    fun `every theme's brand bar text clears its tier floor, or AAA when it claims aaaBrandSurface`() {
        GeneratedThemes.forEach { (id, palette) ->
            val tierFloor = floorsFor(palette.tier).text
            val minimum = if (palette.aaaBrandSurface) maxOf(tierFloor, 7.0) else tierFloor
            assertContrast(
                palette.light.primaryContrastText,
                palette.light.primaryMain,
                minimum,
                "$id brand bar (light primary.contrastText on light primary.main" +
                    ", aaaBrandSurface=${palette.aaaBrandSurface})"
            )
        }
    }

    @Test
    fun `the aaaBrandSurface claim reaches Android for the themes that make it`() {
        // assets/themes/*.json set it on these four when #3114 was filed; a theme may add the
        // claim, but these must not silently lose it in generation.
        listOf("mycorrhizal", "high-contrast", "protanopia", "tritanopia").forEach { id ->
            assertTrue("$id aaaBrandSurface", GeneratedThemes.getValue(id).aaaBrandSurface)
        }
        assertTrue(
            "cornflower makes no AAA claim",
            !GeneratedThemes.getValue("cornflower").aaaBrandSurface
        )
    }
}
