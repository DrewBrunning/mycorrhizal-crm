package com.mycorrhizal.crm.ui

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #4442: what [formatInstantWithSeconds] shows when there is no instant to format. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FormatInstantWithSecondsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `an unreadable stamp is shown as it came, and an absent one as nothing`() {
        composeTestRule.setContent {
            Text("unreadable [${formatInstantWithSeconds("yesterday")}]")
            Text("absent [${formatInstantWithSeconds(null)}]")
        }

        composeTestRule.onNodeWithText("unreadable [yesterday]").assertExists()
        composeTestRule.onNodeWithText("absent []").assertExists()
    }
}
