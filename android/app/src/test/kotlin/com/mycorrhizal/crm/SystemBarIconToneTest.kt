package com.mycorrhizal.crm

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.util.systemBarNeedsDarkIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #3041: the launch system-bar icon tone follows the themed bar colour's luminance. */
class SystemBarIconToneTest {
    @Test
    fun `light bar colours get dark icons`() {
        assertTrue(systemBarNeedsDarkIcons(Color(0xFFFAF5EA)))
        assertTrue(systemBarNeedsDarkIcons(Color.White))
    }

    @Test
    fun `dark bar colours get light icons`() {
        assertFalse(systemBarNeedsDarkIcons(Color(0xFF3E543E)))
        assertFalse(systemBarNeedsDarkIcons(Color.Black))
    }

    // #3114: the top bar is the light palette's primary in both modes (web brand-bar parity), so
    // the status-bar icons over it follow that colour's luminance, not the mode.

    @Test
    fun `the launch status bar is the light brand colour in both modes`() {
        GeneratedThemes.forEach { (id, palette) ->
            assertEquals(id, palette.light.primaryMain, launchStatusBarColor(id))
        }
    }

    @Test
    fun `status icons over the brand bar follow its luminance in both modes`() {
        GeneratedThemes.forEach { (id, palette) ->
            val bar = palette.light.primaryMain
            val darkIcons = systemBarNeedsDarkIcons(bar)
            listOf(false, true).forEach { dark ->
                assertEquals(
                    "$id dark=$dark",
                    darkIcons,
                    statusBarLightAppearance(
                        darkTheme = dark,
                        onPrimaryBar = true,
                        statusBarColor = bar.toArgb()
                    )
                )
            }
        }
    }

    @Test
    fun `status icons off the brand bar still follow the mode`() {
        val any = Color.White.toArgb()
        assertTrue(
            statusBarLightAppearance(darkTheme = false, onPrimaryBar = false, statusBarColor = any)
        )
        assertFalse(
            statusBarLightAppearance(darkTheme = true, onPrimaryBar = false, statusBarColor = any)
        )
    }
}
