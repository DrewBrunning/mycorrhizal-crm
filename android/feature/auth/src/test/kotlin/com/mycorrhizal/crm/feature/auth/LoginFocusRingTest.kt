package com.mycorrhizal.crm.feature.auth

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import com.mycorrhizal.crm.testing.RingSide
import com.mycorrhizal.crm.testing.focusRingSides
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The login screen's hand-built rows show the whole keyboard focus ring (#3108): it draws, and
 * the rows' own rounded clip does not cut it off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoginFocusRingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    private fun setLogin() {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = THEME) {
                LoginScreenContent(
                    uiState = LoginUiState(
                        serverUrl = "https://crm.example.com",
                        servers = listOf(
                            RememberedServer(
                                "a",
                                "Home",
                                "crm.example.com",
                                "https://crm.example.com",
                                active = true
                            )
                        ),
                        mode = LoginMode.PASSWORD
                    ),
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    localModeEnabled = true
                )
            }
        }
    }

    @Test
    fun `the server row shows the whole ring`() {
        setLogin()
        assertRingOnAllSides(hasTestTag("login_server_row"))
    }

    @Test
    fun `the server picker's rows show the whole ring`() {
        setLogin()
        composeTestRule.onNodeWithTag("login_server_row").performClick()
        listOf("remembered_server_a", "local_server_row", "add_server").forEach {
            assertRingOnAllSides(hasTestTag(it))
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun assertRingOnAllSides(control: SemanticsMatcher) {
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        val node = composeTestRule.onNode(control and hasClickAction())
        node.requestFocus()
        composeTestRule.waitForIdle()
        node.assertIsFocused()
        assertEquals(
            "ring sides of ${control.description}",
            RingSide.entries.toSet(),
            focusRingSides(
                image = composeTestRule.onRoot().captureToImage(),
                bounds = node.fetchSemanticsNode().boundsInRoot,
                density = composeTestRule.density,
                color = GeneratedThemes.getValue(THEME).light.focusRing
            )
        )
    }

    private companion object {
        const val THEME = "mycorrhizal"
    }
}
