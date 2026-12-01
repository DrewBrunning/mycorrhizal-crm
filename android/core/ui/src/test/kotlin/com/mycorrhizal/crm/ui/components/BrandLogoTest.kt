package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3110 (web #3094 parity): the brand mark is painted with the active theme's primary, so the
 * fixed green PNG no longer clashes with Professional, Graphite and the accessibility themes.
 * [BrandLogo] tints `R.drawable.ic_brand_logo` with `colorScheme.primary` via `SrcIn`, keeping
 * the PNG's alpha as the shape (web's CSS mask).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrandLogoTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** The most common fully opaque pixel colour of the logo, ignoring the page behind it. */
    private fun dominantColour(themeId: String): Color {
        composeTestRule.setContent {
            MycorrhizalTheme(themeId = themeId) {
                Box(Modifier.background(PAGE).padding(8.dp)) {
                    BrandLogo(Modifier.size(96.dp))
                }
            }
        }
        composeTestRule.waitForIdle()
        // contentDescription = app_name: the mark names the app for TalkBack.
        val map = composeTestRule.onNodeWithContentDescription("Mycorrhizal")
            .captureToImage().toPixelMap()
        val counts = HashMap<Int, Int>()
        val page = PAGE.toArgb()
        for (y in 0 until map.height) {
            for (x in 0 until map.width) {
                val c = map[x, y]
                val argb = c.toArgb()
                if (c.alpha >= 1f && argb != page) counts.merge(argb, 1, Int::plus)
            }
        }
        assertTrue("harness: the logo drew opaque pixels", counts.isNotEmpty())
        return Color(counts.maxBy { it.value }.key)
    }

    private fun assertTintedWithPrimary(themeId: String) {
        val expected = GeneratedThemes.getValue(themeId).light.primaryMain
        val got = dominantColour(themeId)
        val close = listOf(
            got.red to expected.red,
            got.green to expected.green,
            got.blue to expected.blue
        ).all { (a, b) -> abs(a - b) * 255f <= 2.5f }
        assertTrue("$themeId logo is $got, expected light primaryMain $expected (+/-2)", close)
    }

    @Test
    fun `the logo is painted in professional's primary`() = assertTintedWithPrimary("professional")

    @Test
    fun `the logo is painted in graphite's primary`() = assertTintedWithPrimary("graphite")

    // Tests run with the module directory (android/core/ui) as the working directory.
    private val androidRoot = File("../..").canonicalFile
    private val wrapper = "core/ui/src/main/kotlin/com/mycorrhizal/crm/ui/components/BrandLogo.kt"

    @Test
    fun `the brand PNG is drawn only through BrandLogo`() {
        val offenders = androidRoot.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && it.extension == "kt" }
            .filter { "/src/main/kotlin/" in it.path.replace('\\', '/') }
            .filter { it.relativeTo(androidRoot).path.replace('\\', '/') != wrapper }
            .filter { "R.drawable.ic_brand_logo" in it.readText() }
            .map { it.relativeTo(androidRoot).path }
            .toList()
        assertEquals(emptyList<String>(), offenders)
        assertTrue("$wrapper missing", File(androidRoot, wrapper).exists())
    }

    @Test
    fun `the four brand screens use BrandLogo`() {
        listOf(
            "feature/auth/src/main/kotlin/com/mycorrhizal/crm/feature/auth/LoginScreen.kt",
            "app/src/main/kotlin/com/mycorrhizal/crm/compat/ServerTooOldScreen.kt",
            "app/src/main/kotlin/com/mycorrhizal/crm/compat/ForceUpdateScreen.kt",
            "app/src/main/kotlin/com/mycorrhizal/crm/applock/AppLockScreen.kt"
        ).forEach { path ->
            assertTrue("$path calls BrandLogo(", "BrandLogo(" in File(androidRoot, path).readText())
        }
    }

    private companion object {
        val PAGE = Color(0xFFFF00FF)
    }
}
