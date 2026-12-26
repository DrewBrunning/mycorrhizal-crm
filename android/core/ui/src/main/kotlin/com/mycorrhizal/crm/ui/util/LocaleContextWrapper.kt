package com.mycorrhizal.crm.ui.util

import android.content.Context
import android.content.res.Configuration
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
 * preferences stay (a phone number or a week still belongs to where the user is). With no tag, the default goes back to [base]'s locale: the
 * device language, or the OS per-app language on API 33+.
 */
object LocaleContextWrapper {

    /** Wraps [base] with a configuration localized to [languageTag], or returns [base] unchanged when null/blank. */
    fun wrap(base: Context, languageTag: String?): Context {
        if (languageTag.isNullOrBlank()) {
            Locale.setDefault(base.resources.configuration.locales[0])
            return base
        }
        val locale = Locale.forLanguageTag(languageTag)
        Locale.setDefault(withRegionOf(locale, base.resources.configuration.locales[0]))
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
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
