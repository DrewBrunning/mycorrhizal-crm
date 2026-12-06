package com.mycorrhizal.crm

import android.app.UiModeManager
import android.content.Context
import android.os.Looper
import android.util.ArrayMap
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * #3111: MainActivity reads the Android 14+ system contrast level (`UiModeManager.getContrast()`)
 * and follows it live, so a user who never picked a theme gets the high-contrast theme while the
 * device asks for high contrast. The decision itself is the pure `resolveEffectiveThemeId` in
 * `core/ui` (EffectiveThemeIdTest); this pins the platform read and the listener lifecycle.
 *
 * Every Robolectric test here runs at sdk 35 (the only android-all jar the build caches); the
 * below-14 branch is exercised through the `sdk` parameter rather than a second SDK download.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SystemContrastTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val uiModeManager = context.getSystemService(UiModeManager::class.java)

    private fun setContrast(value: Float) {
        shadowOf(uiModeManager).setContrast(value)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Registered ContrastChangeListeners (API 35 keeps them on `UiModeManager.sGlobals`). */
    private fun listenerCount(): Int {
        val globals = ReflectionHelpers.getStaticField<Any>(UiModeManager::class.java, "sGlobals")
        return ReflectionHelpers.getField<ArrayMap<*, *>>(globals, "mContrastChangeListeners").size
    }

    @After
    fun resetContrast() {
        shadowOf(uiModeManager).setContrast(0f)
    }

    @Test
    fun `system contrast reads UiModeManager on Android 14 and later`() {
        setContrast(1.0f)
        assertEquals(1.0f, systemContrast(context), 0f)

        setContrast(0.5f)
        assertEquals(0.5f, systemContrast(context, sdk = 34), 0f)
    }

    @Test
    fun `system contrast is standard below Android 14`() {
        setContrast(1.0f)
        assertEquals(0f, systemContrast(context, sdk = 33), 0f)
    }

    @Test
    fun `the contrast flow emits the current level and every change, then unregisters`() = runTest {
        setContrast(0.5f)
        val before = listenerCount()
        val seen = mutableListOf<Float>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            systemContrastFlow(context).collect { seen += it }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(0.5f), seen)
        assertEquals("a listener is registered while collecting", before + 1, listenerCount())

        setContrast(1.0f)
        assertEquals(1.0f, seen.last(), 0f)

        job.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the listener is removed when collection stops", before, listenerCount())
    }

    @Test
    fun `below Android 14 the contrast flow is standard and registers nothing`() = runTest {
        setContrast(1.0f)
        val before = listenerCount()
        val seen = mutableListOf<Float>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            systemContrastFlow(context, sdk = 33).collect { seen += it }
        }
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(0f), seen)
        assertEquals(before, listenerCount())
        job.cancel()
    }

    // Source pin: MainActivity must route the theme it applies (Compose and the launch bars)
    // through the tested pieces rather than re-deriving the rule inline.
    @Test
    fun `MainActivity applies the effective theme id`() {
        val source = File("src/main/kotlin/com/mycorrhizal/crm/MainActivity.kt").readText()
        listOf(
            "resolveEffectiveThemeId(",
            "systemContrastFlow(",
            "systemContrast(",
            "themeIdChosen()",
            "currentThemeIdChosen()"
        ).forEach { call ->
            assertTrue("MainActivity.kt must call $call", call in source)
        }
    }
}
