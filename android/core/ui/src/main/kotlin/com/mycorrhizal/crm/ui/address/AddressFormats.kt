package com.mycorrhizal.crm.ui.address

import android.content.Context
import com.squareup.moshi.Moshi
import java.util.Locale

/** The address parts a layout template can place. */
data class AddressFields(
    val street: String,
    val pobox: String,
    val apartment: String,
    val floor: String,
    val city: String,
    val region: String,
    val postal: String,
    val country: String,
    val countryCode: String? = null
) {
    internal fun field(name: String): String = when (name) {
        "street" -> street
        "pobox" -> pobox
        "apartment" -> apartment
        "floor" -> floor
        "city" -> city
        "region" -> region
        "postal" -> postal
        else -> country
    }.trim()
}

/**
 * Per-country address layout from the shared `address-formats.json` (#3203), bundled as an asset
 * and pinned to the repo copy by a drift test. Template semantics are in
 * `shared/address-formats.schema.json`; the web renderer implements the same rules.
 */
class AddressFormats private constructor(
    private val default: List<String>,
    private val countries: Map<String, List<String>>
) {
    /** Lines top to bottom; an unknown or absent country uses today's order. */
    fun lines(fields: AddressFields, locale: Locale): List<String> {
        val byCode = countries[fields.countryCode.orEmpty().trim().uppercase()]
        val byName = byCode ?: Countries.codeForName(fields.country, locale)?.let { countries[it] }
        val template = (byName ?: default).toMutableList()
        if (byName != null && template.none { it.contains("{pobox}") }) {
            val at = template.indexOfFirst { it.contains("{street}") }
            if (at >= 0) template.addAll(at + 1, listOf("{pobox}", "{apartment}", "{floor}"))
        }
        return template.map { render(it, fields) }.filter { it.isNotEmpty() }
    }

    private sealed interface Part {
        data class Ph(val name: String) : Part
        data class Lit(val text: String) : Part
    }

    /**
     * Empty placeholders vanish; of the literals between two kept placeholders only the first
     * run after the earlier one survives; a leading/trailing literal is kept only beside a
     * non-empty placeholder.
     */
    private fun render(template: String, fields: AddressFields): String {
        val parts = ArrayList<Part>()
        var last = 0
        for (m in FIELD_RE.findAll(template)) {
            if (m.range.first > last) parts += Part.Lit(template.substring(last, m.range.first))
            parts += Part.Ph(m.groupValues[1])
            last = m.range.last + 1
        }
        if (last < template.length) parts += Part.Lit(template.substring(last))

        val kept = parts.indices.filter {
            (parts[it] as? Part.Ph)?.let { p ->
                fields.field(
                    p.name
                ).isNotEmpty()
            } == true
        }
        if (kept.isEmpty()) return ""
        fun litAt(i: Int) = (parts.getOrNull(i) as? Part.Lit)?.text.orEmpty()
        val firstPh = parts.indexOfFirst { it is Part.Ph }
        val lastPh = parts.indexOfLast { it is Part.Ph }
        val out = StringBuilder()
        if (kept.first() == firstPh) out.append(litAt(firstPh - 1))
        kept.forEachIndexed { n, idx ->
            out.append(fields.field((parts[idx] as Part.Ph).name))
            if (n < kept.size - 1) {
                var j = idx + 1
                while (j < kept[n + 1] && parts[j] is Part.Ph) j++
                if (j < kept[n + 1]) out.append(litAt(j))
            } else if (idx == lastPh) {
                out.append(litAt(idx + 1))
            }
        }
        return out.toString()
    }

    companion object {
        private val FIELD_RE = Regex(
            // Both braces escaped: Android's ICU regex rejects a bare `}` that the JVM accepts.
            "\\{(street|pobox|apartment|floor|city|region|postal|country)\\}"
        )
        const val ASSET_NAME = "address-formats.json"

        @Volatile private var cached: AddressFormats? = null

        fun parse(json: String): AddressFormats {
            val root = Moshi.Builder().build().adapter(Map::class.java).fromJson(json) as Map<*, *>
            fun linesOf(entry: Any?): List<String> =
                ((entry as Map<*, *>)["lines"] as List<*>).map { it as String }
            val countries = (root["countries"] as Map<*, *>).entries
                .associate { (k, v) -> (k as String) to linesOf(v) }
            return AddressFormats(linesOf(root["default"]), countries)
        }

        /** Loads (once) from the bundled asset. */
        fun load(context: Context): AddressFormats = cached ?: synchronized(this) {
            cached ?: parse(context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() })
                .also { cached = it }
        }
    }
}
