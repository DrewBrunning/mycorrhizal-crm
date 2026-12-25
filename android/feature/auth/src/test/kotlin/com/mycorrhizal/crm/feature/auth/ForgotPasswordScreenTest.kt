package com.mycorrhizal.crm.feature.auth

import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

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
    fun `the token field is filled from the view model when the screen is rebuilt`() {
        var confirmed: String? = null
        setContent(
            ForgotPasswordUiState(step = PasswordResetStep.CONFIRM, token = "kept-token"),
            onConfirmReset = { t, _, _ -> confirmed = t }
        )

        composeTestRule.onNode(hasText("Reset password") and hasClickAction()).performClick()

        assertEquals("kept-token", confirmed)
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

    @Test
    fun `the reset token and passwords are not in the saved instance state`() {
        setContent(ForgotPasswordUiState(step = PasswordResetStep.CONFIRM))
        composeTestRule.onNodeWithText("Reset token").performTextInput("reset-token-7f3a9c")
        composeTestRule.onNodeWithText("New password").performTextInput("correct-horse-battery")

        val saved = Bundle()
        composeTestRule.runOnUiThread {
            InstrumentationRegistry.getInstrumentation()
                .callActivityOnSaveInstanceState(composeTestRule.activity, saved)
        }
        val parcel = Parcel.obtain()
        val bytes = try {
            parcel.writeBundle(saved)
            String(parcel.marshall(), Charsets.ISO_8859_1)
        } finally {
            parcel.recycle()
        }

        listOf("reset-token-7f3a9c", "correct-horse-battery").forEach { secret ->
            listOf(Charsets.UTF_8, Charsets.UTF_16LE).forEach { charset ->
                val encoded = String(secret.toByteArray(charset), Charsets.ISO_8859_1)
                assertFalse("$secret saved", encoded in bytes)
            }
        }
    }
}
