package com.mycorrhizal.crm.feature.auth

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
class ForgotPasswordScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        uiState: ForgotPasswordUiState = ForgotPasswordUiState(),
        onRequestReset: () -> Unit = {},
        onConfirmReset: (String, String, String) -> Unit = { _, _, _ -> },
        onDone: () -> Unit = {},
        onBack: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ForgotPasswordScreenContent(
                    uiState = uiState,
                    onServerUrlChange = {},
                    onEmailChange = {},
                    onTokenChange = {},
                    onRequestReset = onRequestReset,
                    onConfirmReset = onConfirmReset,
                    onDone = onDone,
                    onBack = onBack,
                    onErrorShown = {}
                )
            }
        }
    }

    @Test
    fun `the request step renders its labels and invokes the request callback`() {
        var requested = 0
        setContent(onRequestReset = { requested++ })

        composeTestRule.onNodeWithText("Reset password").assertIsDisplayed()
        composeTestRule.onNodeWithText("Email").assertIsDisplayed()
        composeTestRule.onNodeWithText("Send reset email").performClick()
        assertEquals(1, requested)
    }

    @Test
    fun `the confirm step renders the token and password fields and submits them`() {
        var confirmed: Triple<String, String, String>? = null
        setContent(
            ForgotPasswordUiState(
                step = PasswordResetStep.CONFIRM,
                requestMessage = "If that email exists, a reset link was sent."
            ),
            onConfirmReset = { t, n, c -> confirmed = Triple(t, n, c) }
        )

        composeTestRule.onNodeWithText("If that email exists, a reset link was sent.")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Reset token").performTextInput("tok")
        composeTestRule.onNodeWithText("New password").performTextInput("newpass")
        composeTestRule.onNodeWithText("Confirm new password").performTextInput("newpass")
        composeTestRule.onNode(hasText("Reset password") and hasClickAction()).performClick()

        assertEquals(Triple("tok", "newpass", "newpass"), confirmed)
    }

    @Test
    fun `the done step confirms success and closes`() {
        var done = 0
        setContent(
            ForgotPasswordUiState(step = PasswordResetStep.DONE),
            onDone = { done++ }
        )

        composeTestRule.onNodeWithText("Password reset successful. You can now sign in.")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Close").performClick()
        assertEquals(1, done)
    }

    @Test
    fun `back to sign-in is offered on the request step`() {
        var backed = 0
        setContent(onBack = { backed++ })

        composeTestRule.onNodeWithText("Back to sign in").performClick()
        assertEquals(1, backed)
    }
}
