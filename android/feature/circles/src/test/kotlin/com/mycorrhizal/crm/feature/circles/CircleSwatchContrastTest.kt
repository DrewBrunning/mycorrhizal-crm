package com.mycorrhizal.crm.feature.circles

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mycorrhizal.crm.model.network.CircleColors
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #4604: every circle swatch meets 3:1 non-text contrast in every theme, light and dark. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CircleSwatchContrastTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun ratio(a: Color, b: Color): Float {
        val hi = maxOf(a.luminance(), b.luminance())
        val lo = minOf(a.luminance(), b.luminance())
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test
    fun `every token clears 3 to 1 on the surfaces of every theme`() {
        val schemes = mutableMapOf<String, ColorScheme>()
        composeTestRule.setContent {
            GeneratedThemes.keys.forEach { id ->
                listOf(false, true).forEach { dark ->
                    key(id, dark) {
                        MycorrhizalTheme(themeId = id, darkTheme = dark) {
                            schemes["$id ${if (dark) "dark" else "light"}"] =
                                MaterialTheme.colorScheme
                        }
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(GeneratedThemes.size * 2, schemes.size)

        val failures = schemes.flatMap { (theme, scheme) ->
            val grounds = listOf(
                scheme.surface,
                scheme.surfaceContainerLow,
                scheme.surfaceContainerHigh
            )
            CircleColors.ALL.flatMap { token ->
                val swatch = requireNotNull(circleSwatchColor(token, scheme))
                grounds.filter { ratio(swatch, it) < 3f }
                    .map { "$theme $token ${ratio(swatch, it)}" }
            }
        }
        assertEquals(emptyList<String>(), failures)
    }
}
