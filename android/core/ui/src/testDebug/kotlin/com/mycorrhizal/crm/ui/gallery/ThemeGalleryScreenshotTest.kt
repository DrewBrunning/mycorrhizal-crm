package com.mycorrhizal.crm.ui.gallery

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3112: one Roborazzi golden of the debug [ThemeGalleryScreen] per [GeneratedThemes] key
 * x light/dark, so a theme that renders badly fails a unit test instead of passing every numeric
 * contrast check. Parameters come from [GeneratedThemes]: a new theme JSON file in `assets/themes/` adds
 * two goldens here with no code edit, and fails until they are recorded.
 * [ThemeGalleryGoldensMatchThemesTest] fails on a missing or orphaned golden.
 *
 * The window is a Pixel 7 (411dp wide, 420dpi, the `RobolectricDeviceQualifiers.Pixel7` flags) at
 * font scale 1.0, made [GALLERY_HEIGHT_DP] tall instead of 914dp so the whole scrolling gallery
 * is in the golden rather than its first screen. The test asserts the gallery does not scroll at
 * that height, so a section added later fails here instead of being silently cropped out: raise
 * [GALLERY_HEIGHT_DP] and re-record.
 *
 * In `src/testDebug` for the same reason as [ThemeGalleryScreenTest]: the screen is debug-only.
 * Goldens live in `src/test/screenshots/` (the module's `roborazzi.outputDir`); record with
 * `./gradlew :core:ui:recordRoborazziDebug`, verify with `./gradlew :core:ui:verifyRoborazziDebug`.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = TALL_PIXEL_7)
class ThemeGalleryScreenshotTest(private val themeId: String, private val mode: String) {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `gallery matches its golden`() {
        // Before setContent: Compose reads the font scale when it composes.
        RuntimeEnvironment.setFontScale(1f)
        // The gallery's indeterminate progress indicator animates forever; a frozen clock pins
        // the frame it is captured on, so the golden cannot depend on how long the test ran.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            ThemeGalleryScreen(themeId = themeId, darkTheme = mode == DARK)
        }

        val scroll = composeTestRule.onNodeWithTag(GALLERY_TAG).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertEquals(
            "$themeId $mode: the gallery scrolls by ${scroll?.maxValue?.invoke()}px in a " +
                "${GALLERY_HEIGHT_DP}dp window, so the golden would crop it; raise GALLERY_HEIGHT_DP",
            0f,
            scroll?.maxValue?.invoke() ?: 0f
        )

        // onRoot() waits for idle, so the capture cannot race a pending layout.
        composeTestRule.onRoot().captureRoboImage(
            File(OUTPUT_DIR, "theme_gallery_${themeId}_$mode.png")
        )
    }

    companion object {
        /** Relative to the module directory, which is the test task's working directory. */
        private val OUTPUT_DIR = File("src/test/screenshots")

        private const val LIGHT = "light"
        private const val DARK = "dark"

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun parameters(): List<Array<Any>> = GeneratedThemes.keys.flatMap { id ->
            listOf(arrayOf<Any>(id, LIGHT), arrayOf<Any>(id, DARK))
        }
    }
}

/** The gallery is ~2012dp at font scale 1.0 (#3112); the test fails when it outgrows this. */
internal const val GALLERY_HEIGHT_DP = 2100

/**
 * `RobolectricDeviceQualifiers.Pixel7` (`w411dp-h914dp-normal-long-notround-any-420dpi-keyshidden-nonav`)
 * with only the height changed. A literal because an annotation argument cannot rewrite a constant.
 */
internal const val TALL_PIXEL_7 =
    "w411dp-h${GALLERY_HEIGHT_DP}dp-normal-long-notround-any-420dpi-keyshidden-nonav"
