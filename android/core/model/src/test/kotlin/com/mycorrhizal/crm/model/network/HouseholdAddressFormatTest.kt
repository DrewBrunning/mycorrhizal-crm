package com.mycorrhizal.crm.model.network

import org.junit.Assert.assertEquals
import org.junit.Test

/** Issue #3172: the one-line household address mirrors web's formatHouseholdAddress. */
class HouseholdAddressFormatTest {

    private fun component(kind: String, value: String) = AddressComponent(
        kind = kind,
        value = value
    )

    @Test
    fun `joins the components in street to country order`() {
        val address = Address(
            components = listOf(
                component("country", "UK"),
                component("name", "1 High St"),
                component("locality", "Leeds"),
                component("postcode", "LS1"),
                component("region", "Yorkshire")
            )
        )
        assertEquals("1 High St, Leeds, Yorkshire, LS1, UK", formatHouseholdAddress(address))
    }

    @Test
    fun `components win over full and full is the fallback`() {
        val withBoth = Address(
            full = "Somewhere else",
            components = listOf(component("locality", "Leeds"))
        )
        assertEquals("Leeds", formatHouseholdAddress(withBoth))
        assertEquals("Somewhere else", formatHouseholdAddress(Address(full = " Somewhere else ")))
    }

    @Test
    fun `no address or an empty one is an empty line`() {
        assertEquals("", formatHouseholdAddress(null))
        assertEquals(
            "",
            formatHouseholdAddress(Address(components = listOf(component("name", "  "))))
        )
    }
}
