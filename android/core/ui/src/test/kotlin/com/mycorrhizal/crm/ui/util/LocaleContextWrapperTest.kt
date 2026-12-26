package com.mycorrhizal.crm.ui.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.model.util.DateFormat
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #4042: formatters that read the default locale (file sizes, durations, month names, java.time)
 * must follow the language chosen in the app, not only the device language.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS")
class LocaleContextWrapperTest {

    private val original = Locale.getDefault()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun englishDevice() {
        Locale.setDefault(Locale.US)
    }

    @After
    fun restore() {
        Locale.setDefault(original)
    }

    @Test
    fun `a chosen app language also drives default-locale formatting`() {
        val wrapped = LocaleContextWrapper.wrap(context, "de")

        assertEquals("de", wrapped.resources.configuration.locales[0].language)
        assertEquals("1,5 GB", formatFileSize(1_610_612_736L))
        assertEquals("März", DateFormat.monthName(3))
    }

    @Test
    fun `clearing the app language goes back to the device language`() {
        LocaleContextWrapper.wrap(context, "de")

        LocaleContextWrapper.wrap(context, null)

        assertEquals(Locale.US, Locale.getDefault())
        assertEquals("1.5 GB", formatFileSize(1_610_612_736L))
    }

    @Test
    fun `with no app language the context is left as it is`() {
        assertEquals(context, LocaleContextWrapper.wrap(context, ""))
        assertEquals(Locale.US, Locale.getDefault())
    }
}
