package com.mycorrhizal.crm.ui.components

import androidx.compose.ui.graphics.vector.ImageVector

/**
 * One choice of a [LabelledDropdown]. [sectionHeader], when set, draws a small
 * heading above this entry (the preference-category menu groups by section).
 * [leadingIcon], when set, draws a decorative glyph before the label in both
 * the closed field and the open menu (issue #3876).
 */
data class DropdownOption<T>(
    val value: T,
    val label: String,
    val sectionHeader: String? = null,
    val leadingIcon: ImageVector? = null
)
