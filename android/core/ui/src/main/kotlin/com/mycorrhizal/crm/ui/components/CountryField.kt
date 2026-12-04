package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import com.mycorrhizal.crm.ui.address.Countries
import com.mycorrhizal.crm.ui.address.CountryOption
import java.util.Locale

/** The most options shown at once; typing narrows the list. */
private const val MAX_VISIBLE_OPTIONS = 40

/**
 * Typing keeps the code in step with the text: a full country name resolves to its code; text
 * that no longer names the stored code's country drops it, so a stale code never rides along
 * with different text. Mirrors the web `codeForTyped`.
 */
internal fun codeForTyped(text: String, existingCode: String?, locale: Locale): String? {
    Countries.codeForName(text, locale)?.let { return it }
    val existing = existingCode?.takeIf { it.isNotBlank() } ?: return null
    val typed = Countries.fold(text)
    val names = listOf(Countries.label(existing, locale), Countries.label(existing, Locale.ENGLISH))
    return existing.takeIf { names.any { Countries.fold(it) == typed } }
}

/**
 * #3205: localized, searchable country picker. Free text stays valid (any typed text is kept as
 * is); picking an entry writes the localized name and its ISO code.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CountryField(
    country: String,
    countryCode: String?,
    favourites: List<String>,
    label: String,
    onChange: (country: String, countryCode: String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val locale = LocalConfiguration.current.locales[0]
    val options = remember(locale, favourites) { Countries.options(locale, favourites) }
    var expanded by remember { mutableStateOf(false) }
    val shown: List<CountryOption> =
        remember(options, country) { Countries.filter(options, country).take(MAX_VISIBLE_OPTIONS) }
    ExposedDropdownMenuBox(
        expanded = expanded && shown.isNotEmpty(),
        onExpandedChange = { expanded = it },
        modifier = modifier
    ) {
        ThemedOutlinedTextField(
            value = country,
            onValueChange = {
                expanded = true
                onChange(it, codeForTyped(it, countryCode, locale))
            },
            label = { Text(label) },
            singleLine = true,
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded && shown.isNotEmpty())
            },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable)
                .semantics { this.contentType = ContentType.AddressCountry }
        )
        ExposedDropdownMenu(
            expanded = expanded && shown.isNotEmpty(),
            onDismissRequest = { expanded = false }
        ) {
            shown.forEach { option ->
                DropdownMenuItem(
                    text = { Text("${option.label}  ${option.code}") },
                    onClick = {
                        expanded = false
                        onChange(option.label, option.code)
                    }
                )
            }
        }
    }
}
