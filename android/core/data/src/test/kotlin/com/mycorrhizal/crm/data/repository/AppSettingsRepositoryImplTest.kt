package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppSettingsRepositoryImplTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun repo(): AppSettingsRepositoryImpl = AppSettingsRepositoryImpl(context)

    @Before
    fun resetStaticLocale() {
        AppLocale.languageTag = null
    }

    @After
    fun clearStaticLocale() {
        AppLocale.languageTag = null
    }

    @Test
    fun `theme defaults to system and persists a change`() = runTest {
        val r = repo()
        assertEquals(AppSettingsRepository.THEME_SYSTEM, r.themePreference().first())

        r.setThemePreference(AppSettingsRepository.THEME_DARK)

        assertEquals(AppSettingsRepository.THEME_DARK, r.themePreference().first())
        assertEquals(AppSettingsRepository.THEME_DARK, r.currentThemePreference())
    }

    @Test
    fun `theme id defaults to the default theme and round-trips`() = runTest {
        val r = repo()
        // The DataStore instance outlives a test, so start from the unset state explicitly.
        r.setThemeId("")
        r.setThemePreference(AppSettingsRepository.THEME_SYSTEM)
        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, r.themeId().first())
        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, r.currentThemeId())

        r.setThemeId("high-contrast")

        assertEquals("high-contrast", r.themeId().first())
        assertEquals("high-contrast", r.currentThemeId())
        // The light/dark choice is a separate setting.
        assertEquals(AppSettingsRepository.THEME_SYSTEM, r.themePreference().first())
    }

    @Test
    fun `a blank theme id falls back to the default`() = runTest {
        val r = repo()
        r.setThemeId("sprout")

        r.setThemeId("  ")

        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, r.themeId().first())
        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, r.currentThemeId())
    }

    @Test
    fun `hydrate restores the persisted theme id into the sync cache`() = runTest {
        repo().setThemeId("sprout")

        val fresh = repo()
        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, fresh.currentThemeId())
        fresh.hydrate()

        assertEquals("sprout", fresh.currentThemeId())
    }

    // #3111: "never chose a theme" must be distinguishable from "chose Mycorrhizal", so a
    // device asking for high contrast gets the high-contrast theme only until the user picks.
    // `clearThemeId()` is the @VisibleForTesting reset: the warm DataStore outlives a test and
    // the existing write API can only set the key, never remove it.

    @Test
    fun `theme id is not chosen on a fresh store`() = runTest {
        val r = repo()
        r.clearThemeId()

        assertFalse(r.themeIdChosen().first())
        assertFalse(r.currentThemeIdChosen())
        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, r.themeId().first())
        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, r.currentThemeId())
    }

    @Test
    fun `picking the default theme marks the theme as chosen`() = runTest {
        val r = repo()
        r.clearThemeId()

        r.setThemeId(AppSettingsRepository.THEME_ID_DEFAULT)

        assertTrue(r.themeIdChosen().first())
        assertTrue(r.currentThemeIdChosen())
        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, r.themeId().first())
    }

    @Test
    fun `picking another theme marks the theme as chosen`() = runTest {
        val r = repo()
        r.clearThemeId()

        r.setThemeId("sprout")

        assertTrue(r.themeIdChosen().first())
        assertTrue(r.currentThemeIdChosen())
    }

    @Test
    fun `hydrate restores the chosen flag into the sync cache`() = runTest {
        repo().run {
            clearThemeId()
            setThemeId(AppSettingsRepository.THEME_ID_DEFAULT)
        }

        val fresh = repo()
        assertFalse(fresh.currentThemeIdChosen())
        fresh.hydrate()

        assertTrue(fresh.currentThemeIdChosen())
    }

    @Test
    fun `hydrate of a store with no theme id leaves it not chosen`() = runTest {
        val writer = repo()
        writer.setThemeId("sprout")
        writer.clearThemeId()

        val fresh = repo()
        fresh.hydrate()

        assertFalse(fresh.currentThemeIdChosen())
        assertEquals(AppSettingsRepository.THEME_ID_DEFAULT, fresh.currentThemeId())
    }

    @Test
    fun `language override defaults to null and persists a change`() = runTest {
        val r = repo()
        assertNull(r.languageOverride().first())
        assertNull(AppLocale.languageTag)

        r.setLanguageOverride("de")

        assertEquals("de", r.languageOverride().first())
        // The sync cache the Activity's attachBaseContext reads is updated too.
        assertEquals("de", AppLocale.languageTag)
    }

    @Test
    fun `contact sort defaults to name and persists a change`() = runTest {
        val r = repo()
        assertEquals(AppSettingsRepository.CONTACT_SORT_NAME, r.contactSortPreference().first())

        r.setContactSortPreference(AppSettingsRepository.CONTACT_SORT_RECENTLY_ADDED)

        assertEquals(
            AppSettingsRepository.CONTACT_SORT_RECENTLY_ADDED,
            r.contactSortPreference().first()
        )
    }

    @Test
    fun `hydrate populates the sync caches from persisted values`() = runTest {
        val writer = repo()
        writer.setThemePreference(AppSettingsRepository.THEME_LIGHT)
        writer.setLanguageOverride("it")
        // Simulate a fresh process: a new instance starts with default caches and
        // the static locale cache is cleared.
        AppLocale.languageTag = null
        val freshProcess = repo()
        assertEquals(AppSettingsRepository.THEME_SYSTEM, freshProcess.currentThemePreference())

        freshProcess.hydrate()

        assertEquals(AppSettingsRepository.THEME_LIGHT, freshProcess.currentThemePreference())
        assertEquals("it", AppLocale.languageTag)
    }

    @Test
    fun `clearing the language override removes it`() = runTest {
        val r = repo()
        r.setLanguageOverride("fr")
        assertEquals("fr", AppLocale.languageTag)

        r.setLanguageOverride(null)

        assertNull(r.languageOverride().first())
        assertNull(AppLocale.languageTag)
    }
}
