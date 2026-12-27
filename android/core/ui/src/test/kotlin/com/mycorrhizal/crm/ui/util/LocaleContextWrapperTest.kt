package com.mycorrhizal.crm.ui.util

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.model.util.DateFormat
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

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

    @Test
    @Config(qualifiers = "en-rDE")
    fun `only the language changes, the device region is kept`() {
        LocaleContextWrapper.wrap(context, "de")

        assertEquals("de-DE", Locale.getDefault().toLanguageTag())
        assertEquals("1,5 GB", formatFileSize(1_610_612_736L))
    }

    @Test
    fun `a region unlike the language's own still formats the chosen language's way`() {
        LocaleContextWrapper.wrap(context, "de")

        assertEquals("US", Locale.getDefault().country)
        assertEquals("1,5 GB", formatFileSize(1_610_612_736L))
    }

    @Test
    fun `regional preferences of the device are kept, its digits are not`() {
        val config = Configuration(context.resources.configuration)
        config.setLocale(Locale.forLanguageTag("en-GB-u-fw-sun-nu-arab"))

        LocaleContextWrapper.wrap(context.createConfigurationContext(config), "fr")

        assertEquals("fr-GB-u-fw-sun", Locale.getDefault().toLanguageTag())
    }

    @Test
    fun `a region in the chosen tag wins over the device's`() {
        LocaleContextWrapper.wrap(context, "de-AT")

        assertEquals("de-AT", Locale.getDefault().toLanguageTag())
    }

    /** A base context as API 33+ builds it under a per-app language: [tag] instead of the device's. */
    private fun perApp(tag: String): Context {
        val config = Configuration(context.resources.configuration)
        config.setLocale(Locale.forLanguageTag(tag))
        return context.createConfigurationContext(config)
    }

    private val Context.locale: Locale get() = resources.configuration.locales[0]

    @Test
    @Config(qualifiers = "ja-rJP")
    fun `a per-app language without a region keeps the device's system region`() {
        val wrapped = LocaleContextWrapper.wrap(perApp("de"), null)

        assertEquals("de-JP", Locale.getDefault().toLanguageTag())
        assertEquals("de-JP", wrapped.locale.toLanguageTag())
    }

    @Test
    @Config(qualifiers = "ja-rJP")
    fun `the in-app choice mirrored to the system keeps the device's system region`() {
        val wrapped = LocaleContextWrapper.wrap(perApp("de"), "de")

        assertEquals("de-JP", Locale.getDefault().toLanguageTag())
        assertEquals("de-JP", wrapped.locale.toLanguageTag())
    }

    @Test
    @Config(qualifiers = "ja-rJP")
    fun `a per-app language naming a region keeps that region`() {
        val base = perApp("de-AT")

        assertEquals(base, LocaleContextWrapper.wrap(base, null))
        assertEquals("de-AT", Locale.getDefault().toLanguageTag())
    }

    @Test
    @Config(qualifiers = "ja-rJP")
    fun `the chosen language's configuration has the device region`() {
        val wrapped = LocaleContextWrapper.wrap(context, "de")

        assertEquals("de-JP", Locale.getDefault().toLanguageTag())
        assertEquals("de-JP", wrapped.locale.toLanguageTag())
    }

    @Test
    @Config(qualifiers = "ja-rJP")
    fun `before API 33 the base context is the device's, no system locale is asked for`() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 32)
        val base = perApp("de")

        assertEquals(base, LocaleContextWrapper.wrap(base, null))
        assertEquals("de", Locale.getDefault().toLanguageTag())
    }

    @Test
    fun `with no region anywhere the context is left as it is`() {
        val base = perApp("de")
        RuntimeEnvironment.setQualifiers("fr")

        assertEquals(base, LocaleContextWrapper.wrap(base, null))
        assertEquals("de", Locale.getDefault().toLanguageTag())
    }
}
