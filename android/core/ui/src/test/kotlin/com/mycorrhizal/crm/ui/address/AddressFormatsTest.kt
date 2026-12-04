package com.mycorrhizal.crm.ui.address

import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #3205: layout selection and rendering; same country table as the web `addressLayout.test.ts`. */
class AddressFormatsTest {
    private val formats = AddressFormats.parse(
        File("src/main/assets/address-formats.json").readText()
    )
    private val en = Locale.ENGLISH

    private fun f(
        code: String? = null,
        street: String = "",
        pobox: String = "",
        apartment: String = "",
        floor: String = "",
        city: String = "",
        region: String = "",
        postal: String = "",
        country: String = ""
    ) = AddressFields(street, pobox, apartment, floor, city, region, postal, country, code)

    @Test
    fun `the bundled asset equals the shared repo copy`() {
        val bundled = File("src/main/assets/address-formats.json").readText()
        val shared = File("../../../shared/address-formats.json").readText()
        assertEquals(
            "refresh with: cp shared/address-formats.json android/core/ui/src/main/assets/",
            shared,
            bundled
        )
    }

    @Test
    fun `country table`() {
        val cases = listOf(
            f(
                "US",
                "1 Main St",
                city = "Springfield",
                region = "IL",
                postal = "62701",
                country = "United States"
            ) to
                listOf("1 Main St", "Springfield, IL 62701", "United States"),
            f(
                "GB",
                "10 Downing St",
                city = "London",
                postal = "SW1A 2AA",
                country = "United Kingdom"
            ) to
                listOf("10 Downing St", "London", "SW1A 2AA", "United Kingdom"),
            f("FR", "5 Rue de Rivoli", city = "Paris", postal = "75001", country = "France") to
                listOf("5 Rue de Rivoli", "75001 Paris", "France"),
            f("DE", "Hauptstr. 1", city = "Berlin", postal = "10115", country = "Germany") to
                listOf("Hauptstr. 1", "10115 Berlin", "Germany"),
            f(
                "JP",
                "1-2-3 Chiyoda",
                city = "Chiyoda",
                region = "Tokyo",
                postal = "100-0001",
                country = "Japan"
            ) to
                listOf("Japan", "〒100-0001", "TokyoChiyoda", "1-2-3 Chiyoda"),
            f(
                "BR",
                "Av. Paulista 1",
                city = "São Paulo",
                region = "SP",
                postal = "01310-100",
                country = "Brazil"
            ) to
                listOf("Av. Paulista 1", "São Paulo-SP", "01310-100", "Brazil"),
            f(
                "IN",
                "1 MG Road",
                city = "Mumbai",
                region = "Maharashtra",
                postal = "400001",
                country = "India"
            ) to
                listOf("1 MG Road", "Mumbai 400001", "Maharashtra", "India"),
            f("AE", "Sheikh Zayed Rd", city = "دبي", region = "دبي", country = "الإمارات") to
                listOf("Sheikh Zayed Rd", "دبي, دبي", "الإمارات")
        )
        for ((fields, expected) in cases) {
            assertEquals(
                fields.countryCode,
                expected,
                formats.lines(fields, en)
            )
        }
    }

    @Test
    fun `pobox apartment and floor follow the street line`() {
        val lines = formats.lines(
            f("FR", "1 Main", "PO 5", "2B", "3", city = "X", country = "France"),
            en
        )
        assertEquals(listOf("1 Main", "PO 5", "2B", "3"), lines.take(4))
    }

    @Test
    fun `without a code the free text country is matched by localized or English name`() {
        val a = f(
            street = "Hauptstr. 1",
            city = "Berlin",
            postal = "10115",
            country = "Deutschland"
        )
        assertEquals(
            listOf("Hauptstr. 1", "10115 Berlin", "Deutschland"),
            formats.lines(a, Locale.GERMAN)
        )
        val b = a.copy(country = "Germany")
        assertEquals(
            listOf("Hauptstr. 1", "10115 Berlin", "Germany"),
            formats.lines(b, Locale.FRENCH)
        )
    }

    @Test
    fun `unknown country keeps today's order`() {
        val a = f(street = "S", city = "C", region = "R", postal = "P", country = "Atlantis")
        val expected = listOf("S", "C", "R", "P", "Atlantis")
        assertEquals(expected, formats.lines(a, en))
        assertEquals(expected, formats.lines(a.copy(countryCode = "ZZ"), en))
    }

    @Test
    fun `the code wins over a contradicting country text and is case-insensitive`() {
        val a = f("fr", "S", city = "Paris", postal = "75001", country = "Germany")
        assertEquals(listOf("S", "75001 Paris", "Germany"), formats.lines(a, en))
    }

    @Test
    fun `a separator between empty placeholders is dropped with them`() {
        assertEquals(
            listOf("Mumbai", "India"),
            formats.lines(f("IN", city = "Mumbai", country = "India"), en)
        )
        assertTrue(formats.lines(f(), en).isEmpty())
    }
}
