package com.mycorrhizal.crm.ui.util

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

private const val SYSTEM_BAR_LIGHT_LUMINANCE = 0.5f

/**
 * True when [color] is light enough that the system bar drawn over it needs dark icons.
 * The one luminance rule for every status/navigation-bar icon decision (#3041, #3114).
 */
fun systemBarNeedsDarkIcons(color: Color): Boolean = color.luminance() >= SYSTEM_BAR_LIGHT_LUMINANCE
