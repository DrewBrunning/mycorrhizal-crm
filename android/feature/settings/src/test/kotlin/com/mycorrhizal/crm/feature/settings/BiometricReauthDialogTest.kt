package com.mycorrhizal.crm.feature.settings

import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #4037. 320dp wide because a text field in a dialog hangs Robolectric in a wider one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BiometricReauthDialogTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `the code field is labelled for recovery codes`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                BiometricReauthDialog(
                    prompt = BiometricReauthPrompt(needsCode = true),
                    isBusy = false,
                    onSubmit = { _, _ -> },
                    onCancel = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Authenticator or recovery code").assertIsDisplayed()
    }

    @Test
    fun `the typed password and code are not in the saved instance state`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                BiometricReauthDialog(
                    prompt = BiometricReauthPrompt(needsCode = true),
                    isBusy = false,
                    onSubmit = { _, _ -> },
                    onCancel = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("biometric-reauth-password").performTextInput(PASSWORD)
        composeTestRule.onNodeWithTag("biometric-reauth-code").performTextInput(CODE)

        val saved = savedInstanceState()

        assertFalse("password saved", saved.holds(PASSWORD))
        assertFalse("code saved", saved.holds(CODE))
    }

    // Issue #4378.

    private fun show(
        prompt: BiometricReauthPrompt,
        onSubmit: (String, String) -> Unit = { _, _ -> },
        onSubmitWithPasskey: (String) -> Unit = {}
    ) = composeTestRule.setContent {
        MycorrhizalTheme {
            BiometricReauthDialog(
                prompt = prompt,
                isBusy = false,
                onSubmit = onSubmit,
                onCancel = {},
                onSubmitWithPasskey = onSubmitWithPasskey
            )
        }
    }

    @Test
    fun `a passkey-only account can use a passkey once the password is typed`() {
        var sent: String? = null
        show(PASSKEY_ONLY, onSubmitWithPasskey = { sent = it })
        composeTestRule.onNodeWithText(USE_PASSKEY).assertIsNotEnabled()

        composeTestRule.onNodeWithTag("biometric-reauth-password").performTextInput(PASSWORD)
        composeTestRule.onNodeWithText(USE_PASSKEY).assertIsEnabled().performClick()

        assertEquals(PASSWORD, sent)
    }

    @Test
    fun `a passkey-only account is asked for a recovery code`() {
        var sent: Pair<String, String>? = null
        show(PASSKEY_ONLY, onSubmit = { password, code -> sent = password to code })
        composeTestRule.onNodeWithText("Recovery code").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Enter your password and a recovery code to turn on biometric sign-in for this device."
        ).assertIsDisplayed()

        composeTestRule.onNodeWithTag("biometric-reauth-password").performTextInput(PASSWORD)
        composeTestRule.onNodeWithTag("biometric-reauth-code").performTextInput(CODE)
        composeTestRule.onNodeWithTag("biometric-reauth-confirm").performClick()

        assertEquals(PASSWORD to CODE, sent)
    }

    @Test
    fun `an account without a second factor is asked for the password only`() {
        show(BiometricReauthPrompt(needsCode = false, authenticatorApp = false))

        composeTestRule.onNodeWithTag("biometric-reauth-password").assertIsDisplayed()
        composeTestRule.onNodeWithTag("biometric-reauth-code").assertDoesNotExist()
        composeTestRule.onNodeWithText(USE_PASSKEY).assertDoesNotExist()
    }

    @Test
    fun `a failed passkey list shows the code field`() {
        show(BiometricReauthPrompt(needsCode = true))

        composeTestRule.onNodeWithTag("biometric-reauth-code").assertIsDisplayed()
        composeTestRule.onNodeWithText("Authenticator or recovery code").assertIsDisplayed()
        composeTestRule.onNodeWithText(USE_PASSKEY).assertDoesNotExist()
    }

    @Test
    fun `refused passkey options are shown in the app's words`() {
        show(PASSKEY_ONLY.copy(error = ApiError.Network(IOException("raw"))))

        composeTestRule.onNodeWithText("raw", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Couldn't reach the server", substring = true).assertExists()
    }

    private fun savedInstanceState(): ByteArray {
        val saved = Bundle()
        composeTestRule.runOnUiThread {
            InstrumentationRegistry.getInstrumentation()
                .callActivityOnSaveInstanceState(composeTestRule.activity, saved)
        }
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(saved)
            parcel.marshall()
        } finally {
            parcel.recycle()
        }
    }

    private fun ByteArray.holds(secret: String): Boolean =
        listOf(Charsets.UTF_8, Charsets.UTF_16LE).any { charset ->
            val encoded = String(secret.toByteArray(charset), Charsets.ISO_8859_1)
            encoded in String(this, Charsets.ISO_8859_1)
        }

    private companion object {
        const val PASSWORD = "correct-horse-battery"
        const val CODE = "recovery-7f3a9c"
        const val USE_PASSKEY = "Verify with a passkey instead"
        val PASSKEY_ONLY = BiometricReauthPrompt(
            needsCode = true,
            hasPasskey = true,
            authenticatorApp = false
        )
    }
}
