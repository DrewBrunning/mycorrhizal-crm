package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import com.mycorrhizal.crm.ui.components.selectionIndicator
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.ThemeGroup
import com.mycorrhizal.crm.ui.theme.ThemeTier
import com.mycorrhizal.crm.ui.theme.resolveThemeId
import com.mycorrhizal.crm.ui.theme.themeColors
import com.mycorrhizal.crm.ui.theme.themeDescription
import com.mycorrhizal.crm.ui.theme.themeDisplayName
import com.mycorrhizal.crm.ui.theme.themeSwatches
import com.mycorrhizal.crm.ui.theme.themesByGroup

internal const val THEME_PICKER_TAG = "theme_picker"

/** The trailing check on the active option, so selection is not conveyed by colour alone (#3113). */
internal const val THEME_OPTION_CHECK_TAG = "theme_option_check"

internal fun themeOptionTag(themeId: String) = "theme_option_$themeId"

@Composable
private fun groupTitle(group: ThemeGroup): String = when (group) {
    ThemeGroup.EVERYDAY -> stringResource(R.string.settings_theme_group_everyday)
    ThemeGroup.SEASONAL -> stringResource(R.string.settings_theme_group_seasonal)
    ThemeGroup.ACCESSIBILITY -> stringResource(R.string.settings_theme_group_accessibility)
}

/** Four overlapping dots: background, surface, primary, text — in the theme's own colours. */
@Composable
private fun ThemeSwatches(themeId: String, darkTheme: Boolean) {
    val colors = themeSwatches(themeColors(themeId, darkTheme))
    val outline = MaterialTheme.colorScheme.outlineVariant
    Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
        colors.forEach { color ->
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .background(color, CircleShape)
                    .border(BorderStroke(1.dp, outline), CircleShape)
            )
        }
    }
}

/**
 * The colour-theme picker (#3041): themes grouped Everyday / Seasonal /
 * Accessibility, ordered by `sortOrder`, each with a four-swatch preview. The
 * light/dark choice is a separate control; the previews follow the mode shown.
 */
@Composable
internal fun ThemePicker(themeId: String, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val activeId = resolveThemeId(themeId)
    // #3113: one spoken node ("Colour theme: Mycorrhizal, drop-down list") instead of swatches,
    // name and chevron read separately. The visible label leads, so voice control still matches.
    val pickerDescription = stringResource(
        R.string.settings_color_theme_current,
        themeDisplayName(activeId)
    )
    // Same tokens as the stock OutlinedButton the sibling Settings dropdowns use.
    val outline = ButtonDefaults.outlinedButtonBorder(enabled = true)
    val contentColor = ButtonDefaults.outlinedButtonColors().contentColor
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = stringResource(R.string.settings_color_theme),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box {
            // One semantics node carries the click, the drop-down role and the spoken name, with
            // no competing Button role, like LabelledDropdown's anchor (#3113). SettingsScreenTest
            // pins this on the clickable node.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = ButtonDefaults.MinHeight)
                    .testTag(THEME_PICKER_TAG)
                    .focusRing(ButtonDefaults.outlinedShape)
                    .clip(ButtonDefaults.outlinedShape)
                    .border(outline, ButtonDefaults.outlinedShape)
                    .clickable(role = Role.DropdownList) { expanded = true }
                    .semantics(mergeDescendants = true) { contentDescription = pickerDescription }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                ThemeSwatches(activeId, darkTheme)
                Text(
                    text = themeDisplayName(activeId),
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    modifier = Modifier.weight(1f).padding(start = 12.dp)
                )
                Icon(
                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = contentColor
                )
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                themesByGroup().forEach { (group, ids) ->
                    Text(
                        text = groupTitle(group),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .semantics { heading() }
                    )
                    ids.forEach { id ->
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ThemeSwatches(id, darkTheme)
                                    Column(modifier = Modifier.padding(start = 12.dp)) {
                                        Text(text = themeDisplayName(id))
                                        themeDescription(id)?.let {
                                            Text(
                                                text = it,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            },
                            trailingIcon = if (id == activeId) {
                                {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.testTag(THEME_OPTION_CHECK_TAG)
                                    )
                                }
                            } else {
                                null
                            },
                            modifier = Modifier.testTag(themeOptionTag(id))
                                .selectionIndicator(id == activeId)
                                .semantics { selected = id == activeId }.menuItemFocusRing(),
                            onClick = {
                                expanded = false
                                onSelect(id)
                            }
                        )
                    }
                }
            }
        }
        // Web parity (ThemeSelect, #3871): while Low contrast is active its trade-off stays
        // visible under the closed picker, not inside the menu row.
        if (GeneratedThemes.getValue(activeId).tier == ThemeTier.LOW_CONTRAST) {
            LowContrastNote(activeId, Modifier.padding(top = 4.dp))
        }
    }
}

/** Web parity (#3871): the trade-off note sits under the closed picker while this theme is active. */
@Composable
private fun LowContrastNote(themeId: String, modifier: Modifier = Modifier) {
    if (GeneratedThemes.getValue(themeId).tier != ThemeTier.LOW_CONTRAST) return
    Text(
        text = stringResource(R.string.settings_theme_low_contrast_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
