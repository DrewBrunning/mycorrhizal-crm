package com.mycorrhizal.crm.feature.contacts.screenshot

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressComponent
import com.mycorrhizal.crm.ui.components.AddressEditor
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3205: the address editor with the country picker under an Arabic right-to-left locale, with a
 * UAE address (Arabic text passes through untouched). Regenerate with
 * `./gradlew :feature:contacts:recordRoborazziDebug`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ar-rAE-ldrtl-w411dp-h891dp-xxhdpi")
class AddressEditorRtlScreenshotTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun rtlLocaleWithCountryPicker() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AddressEditor(
                        addresses = listOf(ADDRESS),
                        onChange = {},
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        }
        composeTestRule.onRoot().captureRoboImage(
            File("src/test/screenshots", "AddressEditor_rtl.png")
        )
    }

    private companion object {
        val ADDRESS = Address(
            id = "addr-1",
            contexts = listOf("home"),
            components = listOf(
                AddressComponent(kind = "name", value = "شارع الشيخ زايد"),
                AddressComponent(kind = "locality", value = "دبي"),
                AddressComponent(kind = "country", value = "الإمارات العربية المتحدة")
            ),
            countryCode = "AE"
        )
    }
}
