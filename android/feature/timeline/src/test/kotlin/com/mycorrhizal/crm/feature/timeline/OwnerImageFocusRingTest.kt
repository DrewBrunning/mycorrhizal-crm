package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.testing.assertFocusRingOnAllSides
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The photo strip's thumbnails show the whole keyboard focus ring (#3108): neither
 * the thumbnail's rounded clip nor the scrolling row cuts it off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OwnerImageFocusRingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    @Test
    fun `a thumbnail at both ends of the strip shows the whole ring`() {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = THEME) {
                Box(Modifier.padding(16.dp)) {
                    OwnerImageSection(
                        images = listOf(1),
                        imageId = { it },
                        thumbnailUrl = { null },
                        fileUrl = { null },
                        sensitivity = { null },
                        labels = OwnerImageLabels("Add", "None", "Photo", "Delete", "Pending"),
                        pendingCount = 0,
                        loading = false,
                        busy = false,
                        onAdd = {},
                        onDelete = {},
                        onSetSensitivity = { _, _ -> },
                        sensitivityFailedImageId = null
                    )
                }
            }
        }
        assertRingOnAllSides(hasContentDescription("Photo"))
    }

    private fun assertRingOnAllSides(control: SemanticsMatcher) =
        composeTestRule.assertFocusRingOnAllSides(
            control,
            inputModeManager,
            GeneratedThemes.getValue(THEME).light.focusRing
        )

    private companion object {
        const val THEME = "mycorrhizal"
    }
}
