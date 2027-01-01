package com.mycorrhizal.crm

import android.app.Application
import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.mycorrhizal.crm.ui.LocalIs24Hour
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Issue #4442: the account's time format decides how the screens under the app root show times. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TimeFormatProviderTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var timeFormat by mutableStateOf<String?>(null)

    /** Shows "24-hour" or "12-hour", whichever a screen below the root would use. */
    private fun show(deviceIs24Hour: Boolean) {
        Settings.System.putString(
            RuntimeEnvironment.getApplication().contentResolver,
            Settings.System.TIME_12_24,
            if (deviceIs24Hour) "24" else "12"
        )
        composeTestRule.setContent {
            ProvideTimeFormat(timeFormat) {
                Text(if (LocalIs24Hour.current) "24-hour" else "12-hour")
            }
        }
    }

    private fun assertShows(expected: String, token: String?) {
        composeTestRule.runOnIdle { timeFormat = token }
        composeTestRule.onNodeWithText(expected).assertExists("time_format $token")
    }

    @Test
    fun `the 24-hour choice wins on a 12-hour device`() {
        show(deviceIs24Hour = false)
        assertShows("24-hour", "24h")
        assertShows("12-hour", "12h")
    }

    @Test
    fun `the 12-hour choice wins on a 24-hour device`() {
        show(deviceIs24Hour = true)
        assertShows("12-hour", "12h")
        assertShows("24-hour", "24h")
    }

    @Test
    fun `automatic, unknown and not loaded follow a 24-hour device`() {
        show(deviceIs24Hour = true)
        listOf("auto", null, "36h").forEach { assertShows("24-hour", it) }
    }

    @Test
    fun `automatic, unknown and not loaded follow a 12-hour device`() {
        show(deviceIs24Hour = false)
        listOf("auto", null, "36h").forEach { assertShows("12-hour", it) }
    }

    /** [MycorrhizalApp] needs Hilt and cannot be composed here, so its wiring is read. */
    @Test
    fun `the app root provides the session's time format`() {
        val root = File("src/main/kotlin/com/mycorrhizal/crm/MycorrhizalApp.kt").readText()
        assertTrue(
            "MycorrhizalApp does not call ProvideTimeFormat(session.timeFormat)",
            Regex("""ProvideTimeFormat\(\s*(timeFormat\s*=\s*)?session\.timeFormat\b""")
                .containsMatchIn(root)
        )
    }
}
