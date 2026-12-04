package com.mycorrhizal.crm

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Issue #3270: on API 35+ the window colour setters are no-ops, so the app's
// own backdrop is what paints the status and navigation bars. It must repaint
// on a live theme/mode switch instead of keeping the launch colours.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SystemBarBackdropTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var statusColor by mutableStateOf(Color.Red)
    private var navigationColor by mutableStateOf(Color.Blue)

    private fun dispatchBarInsets(activity: Activity) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 32, 0, 0))
            .setVisible(WindowInsetsCompat.Type.statusBars(), true)
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
            .setVisible(WindowInsetsCompat.Type.navigationBars(), true)
            .build()
        ViewCompat.dispatchApplyWindowInsets(activity.window.decorView, insets)
    }

    @Test
    fun `the backdrop repaints both bars on a live colour change`() {
        lateinit var activity: Activity
        composeTestRule.setContent {
            activity = checkNotNull(LocalActivity.current)
            WindowCompat.setDecorFitsSystemWindows(activity.window, false)
            SystemBarBackdrop(
                statusBarColor = statusColor.toArgb(),
                navigationBarColor = navigationColor.toArgb(),
                modifier = Modifier.testTag("backdrop")
            ) {
                // No content: the two backdrop strips are the only painted pixels.
            }
        }
        composeTestRule.runOnUiThread { dispatchBarInsets(activity) }
        composeTestRule.waitForIdle()

        fun barColors(): Pair<Int, Int> {
            val image = composeTestRule.onNodeWithTag("backdrop").captureToImage()
            val pixels = image.toPixelMap()
            val x = image.width / 2
            return pixels[x, 4].toArgb() to pixels[x, image.height - 4].toArgb()
        }

        assertEquals(Color.Red.toArgb(), barColors().first)
        assertEquals(Color.Blue.toArgb(), barColors().second)

        statusColor = Color.Green
        navigationColor = Color.Yellow
        composeTestRule.waitForIdle()

        assertEquals(Color.Green.toArgb(), barColors().first)
        assertEquals(Color.Yellow.toArgb(), barColors().second)
    }
}
