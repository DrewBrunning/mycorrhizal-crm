package com.mycorrhizal.crm

import androidx.compose.ui.graphics.Color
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
}
