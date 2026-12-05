package com.mycorrhizal.crm

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3270: API 35+ `enableEdgeToEdge` installs a static `ProtectionLayout`
 * scrim for the launch bar colours. That overlay sits above the app and never
 * recomposes, so a live theme/mode switch left the old colour on screen. The
 * launch styles must therefore be transparent on API 35+ while keeping the
 * icon tone; below 35 the window colour setter still needs the real colour.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EdgeToEdgeSystemBarScrimTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun scrim(style: SystemBarStyle, darkMode: Boolean): Int {
        val method = SystemBarStyle::class.java.getDeclaredMethod(
            "getScrimWithEnforcedContrast\$activity",
            Boolean::class.javaPrimitiveType
        )
        method.isAccessible = true
        return method.invoke(style, darkMode) as Int
    }

    @Test
    fun `api 35 launch styles are transparent so a live theme switch shows through`() {
        val lightSurface = Color(0xFFFAF5EA)
        val darkSurface = Color(0xFF1E1A13)

        assertEquals(
            android.graphics.Color.TRANSPARENT,
            scrim(edgeToEdgeSystemBarStyle(lightSurface, sdk = 35), darkMode = false)
        )
        assertEquals(
            android.graphics.Color.TRANSPARENT,
            scrim(edgeToEdgeSystemBarStyle(darkSurface, sdk = 35), darkMode = true)
        )

        // Below 35 the window still paints the bar, so the launch colour is used.
        assertEquals(
            lightSurface.toArgb(),
            scrim(edgeToEdgeSystemBarStyle(lightSurface, sdk = 34), darkMode = false)
        )
    }

    @Test
    fun `api 35 edge to edge installs no static protection overlay`() {
        lateinit var activity: ComponentActivity
        composeTestRule.setContent {
            activity = checkNotNull(LocalActivity.current) as ComponentActivity
        }
        composeTestRule.runOnUiThread {
            activity.enableEdgeToEdge(
                statusBarStyle = edgeToEdgeSystemBarStyle(Color(0xFF3E543E), sdk = 35),
                navigationBarStyle = edgeToEdgeSystemBarStyle(Color(0xFFFAF5EA), sdk = 35)
            )
            val decor = activity.window.decorView as ViewGroup
            val protection = (0 until decor.childCount)
                .map { decor.getChildAt(it) }
                .firstOrNull { it.tag is List<*> }
            assertNull("an opaque protection scrim would freeze the launch bar colours", protection)
        }
    }
}
