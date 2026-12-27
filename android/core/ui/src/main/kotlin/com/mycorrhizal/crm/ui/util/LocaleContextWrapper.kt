package com.mycorrhizal.crm.ui.util

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import java.util.Locale

/**
 * M25: applies the user's chosen UI language to a base context so Android
 * resource resolution (`values-XX`) follows the app setting rather than the
 * device locale. The Activity overrides `attachBaseContext` with this wrapper;
 * the value comes from [com.mycorrhizal.crm.data.repository.AppLocale]'s
 * synchronous cache (hydrated at startup, kept fresh on change).
 *
 * Issue #4042: the same locale becomes the process default, because formatters that do not
 * take one (`String.format`, `java.time`, month names) would otherwise follow the device.
 * One place covers all of them. Only the language changes: the device's region and regional
 * preferences stay (a phone number or a week still belongs to where the user is). With no tag,
 * the language is [base]'s: the device's, or the OS per-app language on API 33+.
 */
object LocaleContextWrapper {

    /**
     * Returns a context localized to [languageTag] (or, when null/blank, to [base]'s own locale)
     * and makes that locale the process default, both with the device's region. Returns [base]
     * unchanged when there is nothing to change.
     */
    fun wrap(base: Context, languageTag: String?): Context {
        val appLocale = base.resources.configuration.locales[0]
        val language = if (languageTag.isNullOrBlank()) {
            appLocale
        } else {
            Locale.forLanguageTag(languageTag)
        }
        val locale = withRegionOf(language, deviceLocale(base, appLocale))
        Locale.setDefault(locale)
        if (languageTag.isNullOrBlank() && locale == appLocale) return base
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }

    /**
     * Where the device's region and regional preferences come from. Issue #4238: from API 33 a
     * per-app language replaces [base]'s locale, and the app's languages (`locales_config.xml`)
     * name no region, so a region-less [appLocale] defers to the system locale, which per-app
     * languages do not override.
     */
    private fun deviceLocale(base: Context, appLocale: Locale): Locale {
        if (appLocale.country.isNotEmpty() ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        ) {
            return appLocale
        }
        return base.getSystemService(LocaleManager::class.java).systemLocales[0]
    }

    /** [language] with [device]'s region (unless it names its own) and regional preferences. */
    private fun withRegionOf(language: Locale, device: Locale): Locale {
        val builder = Locale.Builder().setLocale(language)
        if (language.country.isEmpty()) builder.setRegion(device.country)
        // `nu` picks the digits, which belong to the language being replaced, not the region.
        device.unicodeLocaleKeys.filter { it != "nu" }.forEach {
            builder.setUnicodeLocaleKeyword(it, device.getUnicodeLocaleType(it))
        }
        return builder.build()
    }
}
