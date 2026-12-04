package com.mycorrhizal.crm.ui.address

import com.mycorrhizal.crm.model.network.Address
import java.util.Locale

private val LAID_OUT_KINDS = setOf(
    "name", "number", "locality", "region", "postcode", "country",
    "postOfficeBox", "apartment", "floor"
)

/**
 * One-line address text for list rows (#3205): the stored `full` string when present, else the
 * country's layout from [formats]. Component kinds the layout has no slot for are appended so
 * display never hides data. Never mutates or rewrites the stored address.
 */
fun Address.displayText(formats: AddressFormats, locale: Locale): String {
    full?.let { return it }
    val comps = components.orEmpty()
    fun find(kind: String) = comps.firstOrNull { it.kind == kind }?.value.orEmpty()
    val fields = AddressFields(
        street = find("name").ifBlank { find("number") },
        pobox = find("postOfficeBox"),
        apartment = find("apartment"),
        floor = find("floor"),
        city = find("locality"),
        region = find("region"),
        postal = find("postcode"),
        country = find("country").ifBlank {
            countryCode?.takeIf { it.isNotBlank() }?.let {
                Countries.label(
                    it.uppercase(),
                    locale
                )
            }.orEmpty()
        },
        countryCode = countryCode
    )
    val extra = comps.filter { it.kind !in LAID_OUT_KINDS }.mapNotNull {
        it.value?.takeIf(
            String::isNotBlank
        )
    }
    return (formats.lines(fields, locale) + extra).joinToString(", ")
}
