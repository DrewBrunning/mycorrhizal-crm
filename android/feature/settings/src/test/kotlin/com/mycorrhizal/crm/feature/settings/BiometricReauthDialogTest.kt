package com.mycorrhizal.crm.feature.settings

import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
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
    }
}
