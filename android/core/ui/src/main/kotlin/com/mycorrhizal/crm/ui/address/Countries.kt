package com.mycorrhizal.crm.ui.address

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** One entry of the country picker. */
data class CountryOption(val code: String, val label: String, val favourite: Boolean)

/**
 * Country picker data (#3205). Names come from the platform locale data, the code list from
 * [Locale.getISOCountries] (the same 249 officially assigned codes as the backend validator and
 * the web picker). Display and entry only: nothing here validates or rewrites stored text.
 */
object Countries {
    private val codes: List<String> by lazy { Locale.getISOCountries().toList() }

    fun label(code: String, locale: Locale): String {
        val name = Locale.Builder().setRegion(code).build().getDisplayCountry(locale)
        return name.ifBlank { code }
    }

    /** All codes sorted by localized name, valid favourites first in their stored order. */
    fun options(locale: Locale, favourites: List<String>): List<CountryOption> {
        val known = codes.toSet()
        val fav = favourites.map { it.uppercase() }.filter { it in known }.distinct()
        val collator = Collator.getInstance(locale)
        val rest = (codes - fav.toSet()).map { CountryOption(it, label(it, locale), false) }
            .sortedWith { a, b -> collator.compare(a.label, b.label) }
        return fav.map { CountryOption(it, label(it, locale), true) } + rest
    }

    /** Matches [query] against the localized name, the English name and the code, ignoring case and accents. */
    fun filter(options: List<CountryOption>, query: String): List<CountryOption> {
        val q = fold(query)
        if (q.isEmpty()) return options
        return options.filter {
            fold(it.label).contains(q) || fold(label(it.code, Locale.ENGLISH)).contains(q) ||
                it.code.lowercase() == q
        }
    }

    private val nameIndexes = HashMap<String, Map<String, String>>()

    /** Free text to ISO code by exact (folded) localized or English name; null when nothing matches. */
    fun codeForName(text: String, locale: Locale): String? {
        val key = fold(text)
        if (key.isEmpty()) return null
        val index = synchronized(nameIndexes) {
            nameIndexes.getOrPut(locale.toLanguageTag()) {
                buildMap {
                    for (code in codes) {
                        for (name in listOf(label(code, Locale.ENGLISH), label(code, locale))) {
                            putIfAbsent(fold(name), code)
                        }
                    }
                }
            }
        }
        return index[key]
    }

    internal fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase().trim()
}
