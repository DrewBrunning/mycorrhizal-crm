package com.mycorrhizal.crm.ui.theme

import android.annotation.SuppressLint
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource

/**
 * What the Settings theme picker lists (#3041): every generated theme, grouped
 * Everyday / Seasonal / Accessibility in that order, each group ordered by
 * `sortOrder` (then id). Built from [GeneratedThemes] alone, so a new
 * `assets/themes/<id>.json` shows up with no code change.
 */
fun themesByGroup(): List<Pair<ThemeGroup, List<String>>> = ThemeGroup.entries.mapNotNull { group ->
    val ids = GeneratedThemes.entries
        .filter { it.value.group == group }
        .sortedWith(compareBy({ it.value.sortOrder }, { it.key }))
        .map { it.key }
    if (ids.isEmpty()) null else group to ids
}

/** The four-swatch preview: background, surface, primary, text. */
fun themeSwatches(colors: ThemeColors): List<Color> =
    listOf(colors.backgroundDefault, colors.surfaceDefault, colors.primaryMain, colors.textPrimary)

/** The first high-contrast-tier theme in catalog order, or null if the catalog has none. */
fun highContrastThemeId(): String? = themesByGroup().asSequence()
    .flatMap { it.second.asSequence() }
    .firstOrNull { GeneratedThemes.getValue(it).tier == ThemeTier.HIGH_CONTRAST }

/**
 * The theme the app applied on the user's behalf because the system contrast is high and no
 * theme was chosen (#3111); null when the stored theme is in force. Settings shows this id so
 * the picker matches what is on screen.
 */
val LocalAutoThemeId = androidx.compose.runtime.compositionLocalOf<String?> { null }

/**
 * #3111: with no stored choice, Android 14+ at a high system contrast level (>= 1.0) uses the
 * first high-contrast theme; an explicit choice (even the default) always wins.
 */
fun resolveEffectiveThemeId(stored: String, chosen: Boolean, sdk: Int, contrast: Float): String =
    if (!chosen && sdk >= 34 && contrast >= 1.0f) highContrastThemeId() ?: stored else stored

/**
 * The picker label for a theme, from the `theme_<id>` string resource (hyphens
 * become underscores, e.g. `theme_high_contrast`). Falls back to the id so a
 * theme file added without a translation still renders.
 */
@Composable
fun themeDisplayName(themeId: String): String = themeString(themeKey(themeId)) ?: themeId

/**
 * The one-line description shown under the name in the picker, from the
 * `theme_<id>_description` string resource; null when a theme file was added
 * without one.
 */
@Composable
fun themeDescription(themeId: String): String? = themeString(themeKey(themeId) + "_description")

private fun themeKey(themeId: String) = "theme_" + themeId.replace('-', '_')

@SuppressLint("DiscouragedApi") // theme ids are data; the string key is derived from the id
@Composable
private fun themeString(key: String): String? {
    val resources = LocalResources.current
    val resId = resources.getIdentifier(key, "string", LocalContext.current.packageName)
    return if (resId != 0) stringResource(resId) else null
}
