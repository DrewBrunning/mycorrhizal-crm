package com.mycorrhizal.crm.feature.contacts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.model.network.ImmichAssetSummary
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
 * The photo picker's cells show the whole keyboard focus ring (#3108): the scrolling
 * column clips neither the first photo's top nor the last one's bottom.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImmichPickerFocusRingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    @Test
    fun `the first and last photos show the whole ring`() {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = THEME) {
                // Without its dialog, whose own window has a separate input mode.
                Box(Modifier.padding(24.dp)) {
                    ImmichAssetGrid(
                        contactUid = "u1",
                        assets = listOf(ImmichAssetSummary(id = "a1")),
                        loading = false,
                        onPick = {}
                    )
                }
            }
        }
        listOf("Primary photo", "Photo").forEach { assertRingOnAllSides(hasContentDescription(it)) }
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
