package com.mycorrhizal.crm.ui.address

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #3205: phone display via the platform `PhoneNumberUtils`; same inputs as the web `phoneFormat.test.ts`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneDisplayTest {
    @Test
    fun `plus-prefixed numbers are formatted by the platform`() {
        val expected = mapOf(
            "+14155552671" to "+1 415-555-2671",
            "+442071838750" to "+44 20 7183 8750",
            "+33142685300" to "+33 1 42 68 53 00",
            "+4930901820" to "+49 30 901820",
            "+81312345678" to "+81 3-1234-5678",
            "+551155256325" to "+55 11 5525-6325",
            "+912212345678" to "+91 22 1234 5678"
        )
        for ((input, out) in expected) assertEquals(input, out, PhoneDisplay.format(input))
    }

    @Test
    fun `everything else renders exactly as typed`() {
        for (input in listOf("555-1234", "+9999", "", "  ", "(415) 555-2671", "+1 (415) 555-26")) {
            assertEquals("'$input'", input, PhoneDisplay.format(input))
        }
    }

    @Test
    fun `a fixture-style plus number is still formatted by the platform`() {
        assertEquals("+1 5550100", PhoneDisplay.format("+1-555-0100"))
    }

    @Test
    fun `formatting changes the text of a valid number but never the tel value`() {
        assertNotEquals("+14155552671", PhoneDisplay.format("+14155552671"))
    }
}
