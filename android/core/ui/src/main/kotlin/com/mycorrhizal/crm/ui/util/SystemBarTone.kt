package com.mycorrhizal.crm.ui.util

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

private const val SYSTEM_BAR_LIGHT_LUMINANCE = 0.5f

/**
 * True when [color] is light enough that the system bar drawn over it needs dark icons.
 * The one luminance rule for every status/navigation-bar icon decision (#3041, #3114).
 */
fun systemBarNeedsDarkIcons(color: Color): Boolean = color.luminance() >= SYSTEM_BAR_LIGHT_LUMINANCE

private const val EDGE_TO_EDGE_API = 35

/**
 * The colour actually behind the status bar of a screen whose top bar collapses over a header
 * (contact detail, #3114). From API 35 the app is edge-to-edge and `Window.statusBarColor` does
 * nothing, so the backdrop is the screen's own top bar: transparent over [pageSurface] while
 * [expanded], [brandContainer] once collapsed. Before API 35 the window paints the brand strip
 * behind the status bar in both states. Pick the icon tone with [systemBarNeedsDarkIcons].
 */
fun statusBarBackdrop(
    apiLevel: Int,
    expanded: Boolean,
    pageSurface: Color,
    brandContainer: Color
): Color = if (apiLevel >= EDGE_TO_EDGE_API && expanded) pageSurface else brandContainer
