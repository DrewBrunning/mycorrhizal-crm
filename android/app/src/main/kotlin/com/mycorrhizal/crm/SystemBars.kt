package com.mycorrhizal.crm

import android.os.Build
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import com.mycorrhizal.crm.ui.util.systemBarNeedsDarkIcons

/**
 * Issue #1771: the system-bar icon appearance must follow the *resolved* theme
 * (the in-app preference first, then the system value), and must be re-applied
 * whenever it flips live. `MainActivity.enableEdgeToEdge` only runs in
 * `onCreate`, so after a Settings -> Theme switch (which does not recreate the
 * Activity) nothing but this code updates the bars.
 *
 * The brand bar paints the light palette's primary in both modes (#3114), so its
 * icon tone follows that colour's luminance, not the mode; every other role
 * (surface, surfaceContainerLow, bone) needs `!darkTheme`.
 */
internal fun statusBarLightAppearance(
    darkTheme: Boolean,
    onPrimaryBar: Boolean,
    statusBarColor: Int
): Boolean = if (onPrimaryBar) {
    systemBarNeedsDarkIcons(
        androidx.compose.ui.graphics.Color(statusBarColor)
    )
} else {
    !darkTheme
}

/**
 * The navigation bar sits on bone / boneDark from API 27+ (dark icons only in
 * light theme). On API 26 `android:windowLightNavigationBar` does not exist and
 * the bone bar rendered with the platform's light (white) icons; the API-26
 * theme instead paints the bar brand green, so it needs light icons in both
 * themes ([navigationBarBackground] supplies the matching color).
 */
internal fun navigationBarLightAppearance(darkTheme: Boolean, sdkInt: Int): Boolean =
    sdkInt >= Build.VERSION_CODES.O_MR1 && !darkTheme

/**
 * Issue #1920: below API 27 the bone navigation bar cannot get dark icons, so a
 * light theme uses the dark brand-green bar instead (light icons on both sides
 * of the contrast pair). From API 27+ the bar is the surface color as before.
 */
internal fun navigationBarBackground(
    darkTheme: Boolean,
    sdkInt: Int,
    surface: Int,
    primary: Int
): Int = if (!darkTheme && sdkInt < Build.VERSION_CODES.O_MR1) primary else surface

internal fun applySystemBarAppearance(
    window: Window,
    darkTheme: Boolean,
    onPrimaryBar: Boolean,
    statusBarColor: Int,
    navigationBarColor: Int
) {
    @Suppress("DEPRECATION") // ignored under edge-to-edge on API 35+, still honored below that
    run {
        window.statusBarColor = statusBarColor
        window.navigationBarColor = navigationBarColor
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        // Issue #3270: under API 35+ edge-to-edge the system may paint a
        // launch-time contrast scrim over a transparent bar (the 3-button
        // navigation bar stayed white in dark mode). The app draws its own
        // theme-aware backdrop instead, before and after a live theme switch.
        @Suppress("DEPRECATION")
        window.isStatusBarContrastEnforced = false
        @Suppress("DEPRECATION")
        window.isNavigationBarContrastEnforced = false
    }
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    controller.isAppearanceLightStatusBars = statusBarLightAppearance(
        darkTheme,
        onPrimaryBar,
        statusBarColor
    )
    controller.isAppearanceLightNavigationBars =
        navigationBarLightAppearance(darkTheme, Build.VERSION.SDK_INT)
}

/**
 * Applies the bar appearance synchronously with the composition that changed it
 * (a [DisposableEffect], not a coroutine), so on a live theme flip it lands
 * before any screen-level bar owner's own effect (the contact detail) runs and
 * that owner still gets the last word while it is composed.
 */
@Composable
internal fun SystemBarsEffect(
    window: Window,
    darkTheme: Boolean,
    onPrimaryBar: Boolean,
    statusBarColor: Int,
    navigationBarColor: Int
) {
    DisposableEffect(window, darkTheme, onPrimaryBar, statusBarColor, navigationBarColor) {
        applySystemBarAppearance(
            window,
            darkTheme,
            onPrimaryBar,
            statusBarColor,
            navigationBarColor
        )
        onDispose { }
    }
}

/**
 * Issue #3270: API 35+ is edge-to-edge, so `Window.statusBarColor` and
 * `Window.navigationBarColor` are no-ops and the bars show whatever is behind
 * them. Every screen's own surface covers the middle of the window, but a
 * screen that does not draw into an inset could otherwise expose the launch
 * window background — which never changes on a live theme switch. Paint the
 * resolved bar colours behind the whole app so both bars follow the active
 * theme/mode immediately.
 */
@Composable
internal fun SystemBarBackdrop(
    statusBarColor: Int,
    navigationBarColor: Int,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier.fillMaxSize()) {
        val statusColor = Color(statusBarColor)
        val navigationColor = Color(navigationBarColor)
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .background(statusColor)
                .align(Alignment.TopCenter)
        )
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsBottomHeight(WindowInsets.navigationBars)
                .background(navigationColor)
                .align(Alignment.BottomCenter)
        )
        content()
    }
}
