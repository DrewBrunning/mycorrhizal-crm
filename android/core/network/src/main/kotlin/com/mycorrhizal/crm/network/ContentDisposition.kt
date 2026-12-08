package com.mycorrhizal.crm.network

import java.net.URLDecoder

private const val UTF8_PREFIX = "UTF-8''"

/**
 * Issue #3358: the file name from a `Content-Disposition` header, or null when there is none
 * usable. Prefers the RFC 5987 `filename*=UTF-8''…` form (the server sends both, the second for
 * non-ASCII names) and falls back to the quoted ASCII `filename="…"`.
 *
 * The result is always a bare file name: any path segment (`/` or `\`) is cut off, so a hostile
 * or buggy header can never steer where Save or Share writes.
 */
internal fun parseContentDispositionFilename(header: String?): String? {
    if (header.isNullOrBlank()) return null
    val params = header.split(';').drop(1).map { it.trim() }
    val extended = params.firstNotNullOfOrNull { param ->
        param.takeIf { it.startsWith("filename*=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim()
            ?.takeIf { it.startsWith(UTF8_PREFIX, ignoreCase = true) }
            ?.substring(UTF8_PREFIX.length)
            ?.let { decodePercent(it) }
    }
    val plain = params.firstNotNullOfOrNull { param ->
        param.takeIf { it.startsWith("filename=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim()
            ?.removeSurrounding("\"")
    }
    return sequenceOf(extended, plain)
        .mapNotNull { it?.substringAfterLast('/')?.substringAfterLast('\\')?.trim() }
        .firstOrNull { it.isNotEmpty() && it != "." && it != ".." }
}

private fun decodePercent(value: String): String? = try {
    // URLDecoder maps '+' to space, which RFC 5987 does not; protect literal plus signs.
    URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
} catch (_: IllegalArgumentException) {
    null
}
