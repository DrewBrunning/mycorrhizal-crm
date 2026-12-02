package com.mycorrhizal.crm.ui.avatar

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cross-platform vectors for the photo-less avatar helpers (#3183). The expected values were
 * computed from the web implementation (`frontend/src/utils/avatarPalette.ts`), so a drift in
 * either port shows up here and in `avatarPalette.test.ts`.
 */
class AvatarTest {

    @Test
    fun `palette index matches the web FNV-1a vectors`() {
        val expected = mapOf(
            "1" to 4,
            "2" to 5,
            "7" to 6,
            "42" to 3,
            "1000" to 4,
            "Ada Lovelace" to 6
        )
        expected.forEach { (seed, index) ->
            assertEquals("seed \"$seed\"", index, avatarPaletteIndex(seed))
        }
    }

    @Test
    fun `palette index is always within the palette`() {
        (0..2000).forEach { id ->
            val index = avatarPaletteIndex(id.toString())
            assertEquals(true, index in 0 until AVATAR_PALETTE_SIZE)
        }
    }

    @Test
    fun `initials match the web vectors`() {
        assertEquals("AL", contactInitials("Ada", "Lovelace"))
        assertEquals("MB", contactInitials("Mary Ann", "van der Berg"))
        assertEquals("C", contactInitials("Cher", ""))
        assertEquals("", contactInitials("", ""))
    }

    @Test
    fun `initials are uppercased and trim whitespace`() {
        assertEquals("AL", contactInitials("  ada ", " lovelace  "))
        assertEquals("L", contactInitials("", "Lovelace"))
    }

    @Test
    fun `initials from a single display name use the first and last word`() {
        assertEquals("AL", contactInitialsFromName("Ada Lovelace"))
        assertEquals("AB", contactInitialsFromName("Ada Mary Berg"))
        assertEquals("C", contactInitialsFromName("Cher"))
        assertEquals("", contactInitialsFromName(""))
    }

    @Test
    fun `an id placeholder name yields no initials`() {
        assertEquals("", contactInitialsFromName("#42"))
    }
}
