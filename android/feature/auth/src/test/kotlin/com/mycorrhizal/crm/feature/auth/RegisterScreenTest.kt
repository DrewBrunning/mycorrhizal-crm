package com.mycorrhizal.crm.feature.auth

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.model.network.PasswordStrength
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RegisterScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        uiState: RegisterUiState = RegisterUiState(),
        onSubmit: (username: String, email: String, password: String) -> Unit =
            { _, _, _ -> },
        onBack: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                RegisterScreenContent(
                    uiState = uiState,
                    onServerUrlChange = {},
                    onPasswordChange = {},
                    onSubmit = onSubmit,
                    onBack = onBack,
                    onErrorShown = {}
                )
            }
        }
    }

    @Test
    fun `renders the create-account form labels`() {
        setContent()

        composeTestRule.onNodeWithText("Set up a new account on your server").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server URL").assertIsDisplayed()
        composeTestRule.onNodeWithText("Username").assertIsDisplayed()
        composeTestRule.onNodeWithText("Email").assertIsDisplayed()
        composeTestRule.onNodeWithText("Password").assertIsDisplayed()
        composeTestRule.onNode(hasText("Create account") and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun `a disabled registration explains why and offers only back`() {
        var backed = 0
        setContent(RegisterUiState(registrationDisabled = true), onBack = { backed++ })

        composeTestRule.onNodeWithText(
            "Registration is currently disabled on this server. " +
                "Contact your administrator if you need an account."
        ).assertIsDisplayed()
        // The username/password form is not rendered at all.
        composeTestRule.onNodeWithText("Username").assertDoesNotExist()
        composeTestRule.onNodeWithText("Back to sign in").performClick()
        assertEquals(1, backed)
    }

    @Test
    fun `submit hands the typed credentials to the callback`() {
        var submitted: Triple<String, String, String>? = null
        setContent(onSubmit = { u, e, p -> submitted = Triple(u, e, p) })

        composeTestRule.onNodeWithText("Username").performTextInput("bob")
        composeTestRule.onNodeWithText("Email").performTextInput("bob@example.com")
        composeTestRule.onNode(hasText("Password") and hasSetTextAction())
            .performTextInput("secret")
        composeTestRule.onNode(hasText("Create account") and hasClickAction()).performClick()

        assertEquals(Triple("bob", "bob@example.com", "secret"), submitted)
    }

    @Test
    fun `the server's weak-password verdict is shown before submit`() {
        setContent(
            RegisterUiState(
                passwordChecked = true,
                passwordStrength = PasswordStrength(isValid = false, feedback = "Too predictable")
            )
        )

        composeTestRule.onNodeWithText("Too predictable").assertIsDisplayed()
    }

    @Test
    fun `a valid password without feedback shows the strong label`() {
        setContent(
            RegisterUiState(
                passwordChecked = true,
                passwordStrength = PasswordStrength(isValid = true)
            )
        )

        composeTestRule.onNodeWithText("Password looks good").assertIsDisplayed()
    }
}
