package com.mycorrhizal.crm

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3223 (WCAG 2.2 SC 2.4.11): a closed modal drawer sits off-screen, but its entries stayed in the
 * keyboard focus order, so Tab/Shift+Tab landed on ~18 invisible controls on every screen.
 * `DrawerContent(focusable = false)` takes every entry and the header out of the focus order.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClosedDrawerFocusTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    private fun setDrawer(focusable: Boolean) {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme {
                Column {
                    DrawerContent(
                        currentRoute = "home",
                        onDestinationClick = {},
                        username = "ada",
                        serverHost = "example.test",
                        focusable = focusable
                    )
                    Button(onClick = {}, modifier = Modifier.testTag("outside")) { Text("outside") }
                }
            }
        }
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
    }

    @Test
    fun closedDrawerEntriesCannotTakeKeyboardFocus() {
        setDrawer(focusable = false)
        composeTestRule.onNodeWithTag("drawer-home").requestFocus()
        composeTestRule.onNodeWithTag("drawer-header").requestFocus()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("drawer-home").assertIsNotFocused()
        composeTestRule.onNodeWithTag("drawer-header").assertIsNotFocused()
    }

    @Test
    fun openDrawerEntriesCanTakeKeyboardFocus() {
        setDrawer(focusable = true)
        composeTestRule.onNodeWithTag("drawer-home").requestFocus()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("drawer-home").assertIsFocused()
    }
}
