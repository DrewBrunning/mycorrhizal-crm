package com.mycorrhizal.crm.ui.address

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #3205: country list, search and favourites; mirrors the web `countries.test.ts`. */
class CountriesTest {
    private val en = Locale.ENGLISH

    @Test
    fun `labels are localized`() {
        assertEquals("Germany", Countries.label("DE", en))
        assertEquals("Deutschland", Countries.label("DE", Locale.GERMAN))
        assertEquals("Japon", Countries.label("JP", Locale.FRENCH))
    }

    @Test
    fun `favourites first in order, unknown and duplicates ignored, rest sorted`() {
        val opts = Countries.options(en, listOf("JP", "GB", "ZZ", "JP"))
        assertEquals(listOf("JP", "GB"), opts.take(2).map { it.code })
        assertTrue(opts[0].favourite)
        assertEquals(1, opts.count { it.code == "JP" })
        val rest = opts.drop(2).map { it.label }
        assertEquals(rest.sortedWith(java.text.Collator.getInstance(en)), rest)
        assertFalse(Countries.options(en, emptyList()).any { it.favourite })
    }

    @Test
    fun `the list is the 249 ISO codes`() {
        assertEquals(249, Countries.options(en, emptyList()).size)
    }

    @Test
    fun `search matches localized name, English name and code`() {
        val opts = Countries.options(Locale.GERMAN, emptyList())
        for ((code, english) in listOf(
            "US" to "united states",
            "GB" to "united kingdom",
            "FR" to "france",
            "DE" to "germany",
            "JP" to "japan",
            "BR" to "brazil",
            "IN" to "india",
            "AE" to "united arab emirates"
        )) {
            val hit = { q: String -> Countries.filter(opts, q).any { it.code == code } }
            assertTrue("$code by English name", hit(english))
            assertTrue("$code by code", hit(code.lowercase()))
            assertTrue(
                "$code by localized name",
                hit(Countries.label(code, Locale.GERMAN).uppercase())
            )
        }
        assertTrue(
            Countries.filter(
                Countries.options(Locale.FRENCH, emptyList()),
                "cote d"
            ).any { it.code == "CI" }
        )
        assertEquals(opts, Countries.filter(opts, ""))
    }

    @Test
    fun `free text resolves to a code by name`() {
        assertEquals("DE", Countries.codeForName("Deutschland", Locale.GERMAN))
        assertEquals("DE", Countries.codeForName("germany", Locale.GERMAN))
        assertNull(Countries.codeForName("Atlantis", en))
        assertNull(Countries.codeForName("", en))
    }
}
