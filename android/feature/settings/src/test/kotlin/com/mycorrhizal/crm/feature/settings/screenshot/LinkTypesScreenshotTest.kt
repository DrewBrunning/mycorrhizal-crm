package com.mycorrhizal.crm.feature.settings.screenshot

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.mycorrhizal.crm.feature.settings.LinkTypesScreenContent
import com.mycorrhizal.crm.feature.settings.LinkTypesUiState
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3876: visual-regression goldens for the Link types list.
 *
 * The stateless [LinkTypesScreenContent] is rendered from a hand-built [LinkTypesUiState] — no
 * ViewModel, Hilt, network, clock or generated IDs — so a diff can only come from a layout, theme
 * or font-scale change. The fixtures cover all three category headings, a default row, an empty
 * template, and distinct shared icon glyphs, including their different ink coverage.
 *
 * Matrix: light/dark at font scale 1.0 and 2.0 on a Pixel 7. Goldens live in
 * `src/test/screenshots/`; regenerate them with `./gradlew :feature:settings:recordRoborazziDebug`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class LinkTypesScreenshotTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun lightThemeAtDefaultFontScale() = capture("LinkTypes_light_1.0.png", darkTheme = false)

    @Test
    fun darkThemeAtDefaultFontScale() = capture("LinkTypes_dark_1.0.png", darkTheme = true)

    @Test
    fun lightThemeAtLargeFontScale() =
        capture("LinkTypes_light_2.0.png", darkTheme = false, fontScale = 2f)

    @Test
    fun darkThemeAtLargeFontScale() =
        capture("LinkTypes_dark_2.0.png", darkTheme = true, fontScale = 2f)

    private fun capture(goldenName: String, darkTheme: Boolean, fontScale: Float = 1f) {
        // Before setContent: Compose reads the font scale when it composes.
        RuntimeEnvironment.setFontScale(fontScale)
        composeTestRule.setContent {
            MycorrhizalTheme(darkTheme = darkTheme) {
                LinkTypesScreenContent(uiState = STATE)
            }
        }
        // onRoot() waits for idle, so the capture cannot race a pending layout.
        composeTestRule.onRoot().captureRoboImage(File(OUTPUT_DIR, goldenName))
    }

    private companion object {
        /** Relative to the module directory, which is the test task's working directory. */
        val OUTPUT_DIR = File("src/test/screenshots")

        /** Fixed fixture: changing any value here is a deliberate golden update. */
        val STATE = LinkTypesUiState(
            hasLoaded = true,
            types = listOf(
                LinkFieldType(
                    id = "signal",
                    name = "Signal",
                    protocol = "https://signal.me/#p/{value}",
                    category = "messaging",
                    icon = "mdiMessageLock",
                    isDefault = true,
                    position = 0
                ),
                LinkFieldType(
                    id = "whatsapp",
                    name = "WhatsApp",
                    protocol = "https://wa.me/{value}",
                    category = "messaging",
                    icon = "mdiWhatsapp",
                    position = 2
                ),
                LinkFieldType(
                    id = "pager",
                    name = "Pager",
                    protocol = "",
                    category = "messaging",
                    icon = null,
                    position = 4
                ),
                LinkFieldType(
                    id = "threads",
                    name = "Threads",
                    protocol = "https://threads.net/@{value}",
                    category = "social",
                    icon = "mdiAt",
                    position = 1
                ),
                LinkFieldType(
                    id = "instagram",
                    name = "Instagram",
                    protocol = "https://instagram.com/{value}",
                    category = "social",
                    icon = "mdiInstagram",
                    position = 3
                ),
                LinkFieldType(
                    id = "forum",
                    name = "Forum",
                    protocol = "https://forum.example/{value}",
                    category = "other",
                    icon = "mdiForumOutline",
                    position = 5
                )
            )
        )
    }
}
