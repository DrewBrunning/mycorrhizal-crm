package com.mycorrhizal.crm.ui.address

import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressComponent
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** #3205: list-row text; stored `full` wins, unknown kinds are kept, no code keeps today's order. */
class AddressDisplayTest {
    private val formats = AddressFormats.parse(
        File("src/main/assets/address-formats.json").readText()
    )

    private fun addr(code: String?, vararg c: Pair<String, String>, full: String? = null) = Address(
        components = c.map { AddressComponent(kind = it.first, value = it.second) },
        countryCode = code,
        full = full
    )

    @Test
    fun `laid out by the country code`() {
        val a = addr(
            "FR",
            "name" to "5 Rue de Rivoli",
            "locality" to "Paris",
            "postcode" to "75001",
            "country" to "France"
        )
        assertEquals("5 Rue de Rivoli, 75001 Paris, France", a.displayText(formats, Locale.ENGLISH))
    }

    @Test
    fun `no code and unknown country keeps today's order`() {
        val a = addr(null, "name" to "S", "locality" to "C", "postcode" to "P")
        assertEquals("S, C, P", a.displayText(formats, Locale.ENGLISH))
    }

    @Test
    fun `the stored full string wins`() {
        val a = addr("FR", "name" to "x", full = "As stored")
        assertEquals("As stored", a.displayText(formats, Locale.ENGLISH))
    }

    @Test
    fun `components without a layout slot are appended not hidden`() {
        val a = addr("FR", "name" to "S", "locality" to "Paris", "building" to "Tower B")
        assertEquals("S, Paris, France, Tower B", a.displayText(formats, Locale.ENGLISH))
    }

    @Test
    fun `display never mutates the stored address`() {
        val a = addr("GB", "name" to "S", "locality" to "L", "country" to "United Kingdom")
        val before = a.copy()
        a.displayText(formats, Locale.ENGLISH)
        assertEquals(before, a)
    }
}
