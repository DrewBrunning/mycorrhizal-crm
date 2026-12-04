package com.mycorrhizal.crm

import android.app.Activity
import android.app.Application
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.view.WindowCompat
import com.mycorrhizal.crm.ui.theme.DEFAULT_THEME_ID
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Issue #1771: a live Settings theme switch does not recreate the Activity, so the
// system-bar icon appearance must be re-applied from the resolved theme alone.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SystemBarsEffectTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    // #3114: the status bar over the brand bar is the light palette's primary in both modes.
    private val brandBar = GeneratedThemes.getValue(DEFAULT_THEME_ID).light.primaryMain.toArgb()

    private var darkTheme by mutableStateOf(false)
    private var onPrimaryBar by mutableStateOf(true)
    private var barColor = brandBar
    private var navigationBarColor = 0xFFFAF5EA.toInt()
    private lateinit var activity: Activity

    private fun setContent() {
        composeTestRule.setContent {
            activity = checkNotNull(LocalActivity.current)
            SystemBarsEffect(
                window = activity.window,
                darkTheme = darkTheme,
                onPrimaryBar = onPrimaryBar,
                statusBarColor = if (onPrimaryBar) barColor else 0,
                navigationBarColor = navigationBarColor
            )
        }
        composeTestRule.waitForIdle()
    }

    private val controller
        get() = WindowCompat.getInsetsController(activity.window, activity.window.decorView)

    @Test
    fun `status and navigation icons follow a live light to dark switch`() {
        setContent()
        // Light theme over the dark-toned brand bar: light icons; bone nav bar: dark icons.
        assertEquals(false, controller.isAppearanceLightStatusBars)
        assertEquals(true, controller.isAppearanceLightNavigationBars)

        darkTheme = true
        composeTestRule.waitForIdle()
        // #3114: the brand bar stays the light palette's dark-toned primary in dark mode, so the
        // status icons stay light; the boneDark nav bar flips to light icons.
        assertEquals(false, controller.isAppearanceLightStatusBars)
        assertEquals(false, controller.isAppearanceLightNavigationBars)

        darkTheme = false
        composeTestRule.waitForIdle()
        assertEquals(false, controller.isAppearanceLightStatusBars)
        assertEquals(true, controller.isAppearanceLightNavigationBars)
    }

    // Issue #3270: API 35+ is edge-to-edge, so the window colour setters are
    // no-ops. The system's launch-time contrast scrim over the transparent
    // bars is what kept the 3-button navigation bar white in dark mode; the
    // effect must keep it off so the app's own live backdrop shows through.
    @Suppress("DEPRECATION") // the pre-35 setter Robolectric still models
    @Test
    fun `a live theme switch keeps the system contrast scrims off`() {
        setContent()
        assertEquals(false, activity.window.isStatusBarContrastEnforced)
        assertEquals(false, activity.window.isNavigationBarContrastEnforced)
    }

    @Test
    fun `non-primary bar uses the intuitive direction in both themes`() {
        onPrimaryBar = false
        setContent()
        assertEquals(true, controller.isAppearanceLightStatusBars)

        darkTheme = true
        composeTestRule.waitForIdle()
        assertEquals(false, controller.isAppearanceLightStatusBars)
    }

    @Test
    fun `opening the drawer over a primary bar re-derives the status icons`() {
        // #3114: light theme, so the flip is visible (the brand bar has light icons in both
        // modes; the drawer's light surface needs dark ones).
        setContent()
        assertEquals(false, controller.isAppearanceLightStatusBars)

        onPrimaryBar = false
        composeTestRule.waitForIdle()
        assertEquals(true, controller.isAppearanceLightStatusBars)
    }
}
