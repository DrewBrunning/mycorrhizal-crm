package com.mycorrhizal.crm.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #3235: the accessible name carries the machine-readable ISO value. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MachineReadableDateTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `a formatted date exposes its ISO value to assistive technology`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                Text(
                    text = "21 May 2026",
                    modifier = Modifier.machineReadableDate("2026-05-21", "21 May 2026")
                )
            }
        }

        composeTestRule
            .onNodeWithContentDescription("21 May 2026, ISO 8601 2026-05-21")
            .assertExists()
    }
}
