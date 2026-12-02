package com.mycorrhizal.crm.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mycorrhizal.crm.ui.R

/**
 * The shared theme files (`assets/themes/<id>.json`, generated into
 * [GeneratedThemes]) mapped to Material 3 colour roles (#3041). M3's tonal
 * palette generation is bypassed — every role comes from the shared palette, so
 * a new theme is a data-only file. Mapping:
 *
 * | Shared role | Material 3 role |
 * |---|---|
 * | `primary.main` / `.contrastText` | `primary` / `onPrimary` |
 * | `secondary.main` / `.contrastText` | `secondary` / `onSecondary` |
 * | `success.main` / `.contrastText` | `tertiary` / `onTertiary` |
 * | `error.main` / `.contrastText` | `error` / `onError` |
 * | `info.main` | tinted into `secondaryContainer` |
 * | `warning.*` | [WarningColors] (M3 has no warning slot) |
 * | `background.default` | `background`, `surface` |
 * | `surface.default` | `surfaceVariant`, `surfaceContainerLow/Highest` (cards) |
 * | `surface.raised` | `surfaceContainer`, `surfaceContainerHigh` (dialogs) |
 * | `surface.sunken` | `surfaceContainerLowest` |
 * | `text.primary` / `text.secondary` | `onSurface`, `onBackground` / `onSurfaceVariant` |
 * | `border.strong` / `border.subtle` | `outline` / `outlineVariant` |
 * | `text.primary` / `background.default` | `inverseSurface` / `inverseOnSurface` (Snackbar) |
 * | the other mode's `primary.main` | `inversePrimary` (Snackbar action) |
 *
 * `secondary/tertiary/errorContainer` are the accent tinted over
 * `background.default` ([CONTAINER_TINT]) with `text.primary` on top.
 */
private const val CONTAINER_TINT = 0.3f

/** The default theme's palettes, for call sites and tests that need "the brand colours". */
object DefaultTheme {
    private val default: ThemePalette get() = GeneratedThemes.getValue(DEFAULT_THEME_ID)
    val light: ThemeColors get() = GeneratedThemes.getValue(DEFAULT_THEME_ID).light
    val dark: ThemeColors get() = GeneratedThemes.getValue(DEFAULT_THEME_ID).dark
    val lightAvatar: List<AvatarColor> get() = default.lightAvatar
}

/** An unknown or missing theme id resolves to [DEFAULT_THEME_ID]. */
fun resolveThemeId(themeId: String?): String =
    if (themeId != null && GeneratedThemes.containsKey(themeId)) themeId else DEFAULT_THEME_ID

fun themeColors(themeId: String?, darkTheme: Boolean): ThemeColors {
    val palette = GeneratedThemes.getValue(resolveThemeId(themeId))
    return if (darkTheme) palette.dark else palette.light
}

private fun Color.wcagContrastOn(other: Color): Double {
    val a = luminance() + 0.05
    val b = other.luminance() + 0.05
    return maxOf(a, b) / minOf(a, b)
}

/** The most the Snackbar action asks for on its container: AAA for normal text. */
internal const val SNACKBAR_ACTION_MAX_CONTRAST = 7.0

/** Share of the best reachable contrast the action takes, so it can keep a hue (see [accentTarget]). */
internal const val ACCENT_REACH = 0.8

/**
 * The contrast the Snackbar action aims for on [on]: 80% of the best that pair can reach
 * ([toward] on [on], the message colour), capped at 7:1. Every tier's text pair reaches well past
 * its own floor, so a theme with a strong pair (standard, high contrast) gets a full 7:1 or close
 * to it, and the low-contrast tier, whose pair only reaches about 5.5:1, gets about 4.4:1, still
 * above its 3:1 floor. Aiming for the whole 7:1 there would push the action all the way onto the
 * message colour and lose its accent, which is the failure this rule exists to avoid.
 */
internal fun accentTarget(on: Color, toward: Color): Double =
    minOf(SNACKBAR_ACTION_MAX_CONTRAST, ACCENT_REACH * toward.wcagContrastOn(on))

/**
 * [accent] itself when it already reaches [accentTarget] on [on]; otherwise the smallest step of
 * it toward [toward] (the colour that is readable on [on]) that does. That moves it lighter on a
 * dark container and darker on a light one. The hue is kept as far as the contrast allows, and a
 * greyscale accent stays grey. The other mode's primary is tuned for the opposite ground and
 * falls short on some themes, which is why it cannot be used as is.
 */
internal fun readableAccent(accent: Color, on: Color, toward: Color): Color {
    val target = accentTarget(on, toward)
    var step = 0
    while (step <= ACCENT_STEPS) {
        val candidate = lerp(accent, toward, step / ACCENT_STEPS.toFloat())
        if (candidate.wcagContrastOn(on) >= target) return candidate
        step++
    }
    return toward
}

internal const val ACCENT_STEPS = 20

internal fun colorSchemeFor(
    c: ThemeColors,
    darkTheme: Boolean,
    otherMode: ThemeColors
): ColorScheme {
    fun tint(accent: Color) = lerp(c.backgroundDefault, accent, CONTAINER_TINT)
    return if (darkTheme) {
        darkColorScheme(
            primary = c.primaryMain,
            onPrimary = c.primaryContrastText,
            primaryContainer = c.surfaceDefault,
            onPrimaryContainer = c.textPrimary,
            secondary = c.secondaryMain,
            onSecondary = c.secondaryContrastText,
            secondaryContainer = tint(c.infoMain),
            onSecondaryContainer = c.textPrimary,
            tertiary = c.successMain,
            onTertiary = c.successContrastText,
            tertiaryContainer = tint(c.successMain),
            onTertiaryContainer = c.textPrimary,
            background = c.backgroundDefault,
            onBackground = c.textPrimary,
            surface = c.backgroundDefault,
            onSurface = c.textPrimary,
            surfaceVariant = c.surfaceDefault,
            onSurfaceVariant = c.textSecondary,
            surfaceContainerLowest = c.surfaceSunken,
            surfaceContainerLow = c.surfaceDefault,
            surfaceContainer = c.surfaceRaised,
            surfaceContainerHigh = c.surfaceRaised,
            surfaceContainerHighest = c.surfaceDefault,
            error = c.errorMain,
            onError = c.errorContrastText,
            errorContainer = tint(c.errorMain),
            onErrorContainer = c.textPrimary,
            outline = c.borderStrong,
            outlineVariant = c.borderSubtle,
            inverseSurface = c.textPrimary,
            inverseOnSurface = c.backgroundDefault,
            inversePrimary = readableAccent(
                accent = otherMode.primaryMain,
                on = c.textPrimary,
                toward = c.backgroundDefault
            )
        )
    } else {
        lightColorScheme(
            primary = c.primaryMain,
            onPrimary = c.primaryContrastText,
            primaryContainer = c.surfaceDefault,
            onPrimaryContainer = c.textPrimary,
            secondary = c.secondaryMain,
            onSecondary = c.secondaryContrastText,
            secondaryContainer = tint(c.infoMain),
            onSecondaryContainer = c.textPrimary,
            tertiary = c.successMain,
            onTertiary = c.successContrastText,
            tertiaryContainer = tint(c.successMain),
            onTertiaryContainer = c.textPrimary,
            background = c.backgroundDefault,
            onBackground = c.textPrimary,
            surface = c.backgroundDefault,
            onSurface = c.textPrimary,
            surfaceVariant = c.surfaceDefault,
            onSurfaceVariant = c.textSecondary,
            surfaceContainerLowest = c.surfaceSunken,
            surfaceContainerLow = c.surfaceDefault,
            surfaceContainer = c.surfaceRaised,
            surfaceContainerHigh = c.surfaceRaised,
            surfaceContainerHighest = c.surfaceDefault,
            error = c.errorMain,
            onError = c.errorContrastText,
            errorContainer = tint(c.errorMain),
            onErrorContainer = c.textPrimary,
            outline = c.borderStrong,
            outlineVariant = c.borderSubtle,
            inverseSurface = c.textPrimary,
            inverseOnSurface = c.backgroundDefault,
            inversePrimary = readableAccent(
                accent = otherMode.primaryMain,
                on = c.textPrimary,
                toward = c.backgroundDefault
            )
        )
    }
}

/**
 * Issue #200: Material 3 has no `warning` slot, so the app's warning/overdue
 * amber is resolved per theme through this local instead of call sites reading
 * palette values directly. `container`/`onContainer` are the filled overdue chip;
 * `foreground` is the non-text pair (borders, icon tints) that must clear 3:1 on
 * the card surfaces. All three come from the shared `warning` role: the standard
 * requires `warning.main` to clear 4.5:1 as text and `warning.contrastText` to
 * clear 4.5:1 on it, so one fill serves the chip and the border.
 */
data class WarningColors(val container: Color, val onContainer: Color, val foreground: Color)

internal fun warningColorsFor(c: ThemeColors) = WarningColors(
    container = c.warningMain,
    onContainer = c.warningContrastText,
    foreground = c.warningMain
)

/** The active mode's eight photo-less avatar fills (#3183); Material 3 has no slot for them. */
val LocalAvatarColors = staticCompositionLocalOf { DefaultTheme.lightAvatar }

/** Defaults to the default theme's light pair so previews that skip [MycorrhizalTheme] still resolve. */
val LocalWarningColors = staticCompositionLocalOf { warningColorsFor(DefaultTheme.light) }

/**
 * Per-theme stroke widths (#3107): the high-contrast tier draws thicker borders
 * (2dp) and focus rings (3dp); every other theme is 1dp / 2dp, as on web.
 */
data class ThemeMetrics(val borderWidth: Dp, val focusRingWidth: Dp)

val LocalThemeMetrics = staticCompositionLocalOf { ThemeMetrics(1.dp, 2.dp) }

/** Keyboard / D-pad focus ring colour (#3108), from the active mode's `focus.ring`. */
val LocalFocusRingColor = staticCompositionLocalOf { DefaultTheme.light.focusRing }

data class BrandBarColors(val container: Color, val content: Color, val contentMuted: Color)

fun brandBarColorsFor(themeId: String?): BrandBarColors {
    val l = GeneratedThemes.getValue(resolveThemeId(themeId)).light
    return BrandBarColors(l.primaryMain, l.primaryContrastText, l.textOnBrandMuted)
}

val LocalBrandBarColors = staticCompositionLocalOf { brandBarColorsFor(DEFAULT_THEME_ID) }

data class ThemeExtras(val selected: Color, val hover: Color)

val LocalThemeExtras = staticCompositionLocalOf {
    ThemeExtras(DefaultTheme.light.actionSelected, DefaultTheme.light.actionHover)
}

internal val LightColors = colorSchemeFor(DefaultTheme.light, darkTheme = false, DefaultTheme.dark)

internal val DarkColors = colorSchemeFor(DefaultTheme.dark, darkTheme = true, DefaultTheme.light)

/**
 * The bundled brand fonts:
 *  - IBM Plex Sans for UI and content.
 *  - IBM Plex Mono for data fields (phone numbers, emails, IDs).
 *
 * **No serif.** T99 dropped EB Garamond from Android entirely: a display serif
 * that reads well in a 1440px page header carries very differently at 22sp
 * over Material 3's metrics on a phone. This is a deliberate divergence from
 * web, which keeps Garamond on `typography.h5` and the persistent nav per T63
 * — not a parity gap to be re-filed.
 *
 * IBM Plex Sans is a variable font (weight axis); each `Font` entry pins a
 * weight so Compose picks the right instance. See THIRD_PARTY_SOURCES.md for
 * the SIL OFL notices.
 */
object MycorrhizalFonts {
    val sans = FontFamily(
        Font(R.font.ibm_plex_sans, weight = FontWeight.Normal),
        Font(R.font.ibm_plex_sans, weight = FontWeight.Medium),
        Font(R.font.ibm_plex_sans, weight = FontWeight.SemiBold)
    )
    val mono = FontFamily(
        Font(R.font.ibm_plex_mono_regular, weight = FontWeight.Normal),
        Font(R.font.ibm_plex_mono_medium, weight = FontWeight.Medium)
    )
}

/**
 * Full Material 3 type scale over the brand fonts. Overriding the whole scale
 * (not just titleLarge/bodyLarge) keeps every M3 role — labels, body, buttons,
 * chips — on IBM Plex Sans instead of the default Roboto.
 *
 * Every role is IBM Plex Sans as of T99, which dropped EB Garamond from
 * Android — see MycorrhizalFonts above for why, and why that divergence from
 * web's T63 is deliberate.
 *
 * Kept for the next person who reaches for a display face here: T63's Android
 * port put the serif on `titleLarge` only, because that role is used
 * exclusively for TopAppBar titles and the contact-name heading, and M3's
 * `AlertDialog` title defaults to `headlineSmall` rather than `titleLarge`. An
 * earlier revision had the serif on `display*` and `headlineLarge/Medium/Small`
 * too, which put it on every AlertDialog title in the app. If a brand face ever
 * comes back, `titleLarge` is the one role it can safely occupy.
 */
val MycorrhizalTypography = Typography(
    // See titleLarge below for the brand-serif role -- display*/headline*
    // stay sans so AlertDialog titles (which default to headlineSmall)
    // don't inherit Garamond.
    displayLarge = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 57.sp,
        fontWeight = FontWeight.Normal
    ),
    displayMedium = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 45.sp,
        fontWeight = FontWeight.Normal
    ),
    displaySmall = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 36.sp,
        fontWeight = FontWeight.Normal
    ),
    headlineLarge = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 32.sp,
        fontWeight = FontWeight.Normal
    ),
    headlineMedium = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 28.sp,
        fontWeight = FontWeight.Normal
    ),
    headlineSmall = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 24.sp,
        fontWeight = FontWeight.Normal
    ),
    // App bars and page titles. Carried EB Garamond as T63's one safe
    // brand-serif role until T99 dropped the serif from Android; every role in
    // this scale is now sans.
    titleLarge = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 22.sp,
        fontWeight = FontWeight.Medium
    ),
    titleMedium = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    titleSmall = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium
    ),
    // Body — IBM Plex Sans.
    bodyLarge = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 16.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 12.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 16.sp
    ),
    // Labels / buttons — IBM Plex Sans medium.
    labelLarge = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = MycorrhizalFonts.sans,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 16.sp
    )
)

/**
 * Named convenience styles for call sites that want to read their intent
 * rather than guess an M3 slot. `appBarTitle` was removed (T63 Android port)
 * once its one remaining consumer (`SettingsScreen`) migrated to
 * `MaterialTheme.typography.titleLarge`, the standard pattern every other
 * screen already used — prefer the M3 roles for new code.
 */
object AppTypography {
    /** Data fields (phones, emails, IDs) — IBM Plex Mono. */
    val mono = TextStyle(
        fontFamily = MycorrhizalFonts.mono,
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal
    )
}

private val MycorrhizalShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(20.dp),
    // NOT CircleShape: M3's AlertDialog also defaults its container to
    // shapes.extraLarge, so overriding it here made every AlertDialog in the
    // app render clipped to a circle/oval (title and buttons cut off) --
    // found during T97/T106 on-device verification. The brand FAB doesn't
    // need this token: BrandFab.kt already sets shape = CircleShape on
    // itself explicitly, so this can just be the same rounded shape as the
    // rest of the scale.
    extraLarge = RoundedCornerShape(20.dp)
)

@Composable
fun MycorrhizalTheme(
    themeId: String = DEFAULT_THEME_ID,
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val colors = remember(themeId, darkTheme) { themeColors(themeId, darkTheme) }
    val otherMode = remember(themeId, darkTheme) { themeColors(themeId, !darkTheme) }
    val scheme = remember(
        colors,
        darkTheme,
        otherMode
    ) { colorSchemeFor(colors, darkTheme, otherMode) }
    // #200: the warning role has no M3 slot, so it is resolved here per theme.
    val warningColors = remember(colors) { warningColorsFor(colors) }
    val palette = GeneratedThemes.getValue(resolveThemeId(themeId))
    val metrics = remember(
        palette
    ) { ThemeMetrics(palette.borderWidth.dp, palette.focusRingWidth.dp) }
    CompositionLocalProvider(
        LocalWarningColors provides warningColors,
        LocalThemeMetrics provides metrics,
        LocalAvatarColors provides if (darkTheme) palette.darkAvatar else palette.lightAvatar,
        LocalFocusRingColor provides colors.focusRing,
        LocalBrandBarColors provides brandBarColorsFor(themeId),
        LocalThemeExtras provides ThemeExtras(colors.actionSelected, colors.actionHover)
    ) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = MycorrhizalShapes,
            typography = MycorrhizalTypography,
            content = content
        )
    }
}
