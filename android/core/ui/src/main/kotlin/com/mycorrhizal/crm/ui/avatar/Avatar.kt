package com.mycorrhizal.crm.ui.avatar

/** Number of fills every theme's avatar palette carries (mirrors web `AVATAR_PALETTE_SIZE`). */
const val AVATAR_PALETTE_SIZE = 8

private const val FNV_OFFSET = 0x811c9dc5.toInt()
private const val FNV_PRIME = 0x01000193

/**
 * Deterministic, stable palette slot for a person (#3183). A port of web's `avatarPaletteIndex`:
 * 32-bit FNV-1a over the seed's UTF-16 code units, unsigned, modulo the palette size. Seed with the
 * contact's numeric id so the colour survives a rename.
 */
fun avatarPaletteIndex(seed: String): Int {
    var hash = FNV_OFFSET
    for (ch in seed) {
        hash = (hash xor ch.code) * FNV_PRIME
    }
    return (hash.toUInt() % AVATAR_PALETTE_SIZE.toUInt()).toInt()
}

private val WHITESPACE = Regex("\\s+")

private fun words(value: String): List<String> = value.trim().split(
    WHITESPACE
).filter { it.isNotEmpty() }

/**
 * Two initials: the first letter of the first given-name word plus the first letter of the last
 * family-name word, uppercased; whichever side exists; empty when neither does. Port of web's
 * `contactInitials`.
 */
fun contactInitials(given: String, family: String): String {
    val first = words(given).firstOrNull()?.take(1).orEmpty()
    val last = words(family).lastOrNull()?.take(1).orEmpty()
    return (first + last).uppercase()
}

/**
 * Initials for a record that only has one display-name string (dashboard rows, tag and circle
 * members), splitting it the way web's `ContactAvatar` does: first word and last word. Words that
 * do not start with a letter or digit (the `#42` id placeholder, a quoted nickname) are ignored.
 */
fun contactInitialsFromName(name: String): String {
    val parts = words(name).filter { it.first().isLetterOrDigit() }
    return when (parts.size) {
        0 -> ""
        1 -> contactInitials(parts[0], "")
        else -> contactInitials(parts.first(), parts.last())
    }
}
