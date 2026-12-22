package com.mycorrhizal.crm.model.link

import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.OnlineService
import com.mycorrhizal.crm.model.util.Validators
import java.net.URI
import java.net.URISyntaxException

/**
 * Issue #3870: matches an [OnlineService] against the user's link field type
 * registry and resolves a safe tappable URL. Mirrors the backend's
 * `models.MatchLinkFieldType` / `ResolveOnlineServiceURL` and the shared
 * `/testdata/link-type-matching.json` vectors exactly.
 */
object OnlineServiceLinks {

    private val ALIASES = mapOf(
        "bsky" to "bluesky",
        "ig" to "instagram",
        "x.com" to "x",
        "twitter.com" to "twitter"
    )

    private val ABSOLUTE_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    // Issue #3941: dotted host, a slash and a non-empty path. The slash is
    // required so a dotted handle such as `alice.bsky.social` stays a handle.
    private val SCHEMELESS_URL = Regex(
        """^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?""" +
            """(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*""" +
            """\.[A-Za-z]{2,}/\S+$"""
    )

    // Issue #3961: a '%' not followed by two hex digits is a literal percent.
    private val STRAY_PERCENT = Regex("%(?![0-9A-Fa-f]{2})")

    private const val VALUE_PLACEHOLDER = "{value}"
    private const val AT_VALUE_PLACEHOLDER = "@{value}"
    private const val HEX = "0123456789ABCDEF"
    private const val BYTE_MASK = 0xFF
    private const val LOW_NIBBLE_MASK = 0x0F
    private const val HIGH_NIBBLE_SHIFT = 4

    /**
     * Find the type matching [service]: normalize both sides (trim, lowercase,
     * strip one leading `@`), apply the alias table, then compare the full name
     * first and slash-separated segments second. An exact full-name match beats
     * a segment match; ties within a tier go to the lowest position.
     */
    fun findType(types: List<LinkFieldType>, service: String?): LinkFieldType? {
        val target = canonicalToken(service.orEmpty())
        if (target.isEmpty()) return null

        var bestExact: LinkFieldType? = null
        var bestSegment: LinkFieldType? = null
        for (candidate in types) {
            val rawFull = normalizeName(candidate.name)
            if (rawFull.isEmpty()) continue
            if (canonicalToken(candidate.name) == target) {
                val exact = bestExact
                if (exact == null || candidate.position < exact.position) bestExact = candidate
                continue
            }
            if (rawFull.split('/').any { canonicalToken(it) == target }) {
                val segment = bestSegment
                if (segment == null) {
                    bestSegment = candidate
                } else if (candidate.position < segment.position) {
                    bestSegment = candidate
                }
            }
        }
        return bestExact ?: bestSegment
    }

    /**
     * Resolve [service] to a safe absolute URL, or null. A safe absolute `uri`
     * wins unchanged; a disallowed scheme in `uri` rejects the row; a
     * scheme-less URL `uri` becomes https://<trimmed uri> and wins even when
     * `user` is set. Otherwise the handle comes from the non-blank `user`,
     * falling back to a bare (non-absolute) `uri` only when `user` is blank,
     * and is substituted into the matched type's `{value}` template
     * (URL-encoded like JS `encodeURIComponent`). A non-blank `uri` that is not
     * a scheme-less URL does not fall back to `user`. A handle typed with a
     * leading `@` loses it when the template supplies `@{value}` or when the
     * handle has no `:` (Element/Matrix IDs keep their leading `@`).
     */
    fun resolve(service: OnlineService, types: List<LinkFieldType>): String? {
        val uri = service.uri
        if (isAbsoluteSafeUri(uri)) return uri
        if (hasDisallowedScheme(uri)) return null

        val trimmedUri = uri?.trim().orEmpty()
        if (isSchemelessUrl(trimmedUri)) {
            val candidate = "https://" + trimmedUri.replace(STRAY_PERCENT, "%25")
            return if (isAbsoluteSafeUri(candidate)) candidate else null
        }
        if (trimmedUri.isNotEmpty() && !service.user.isNullOrBlank()) return null

        var handle = service.user?.trim().orEmpty()
        if (handle.isEmpty()) handle = trimmedUri
        if (handle.isEmpty()) return null

        val matched = findType(types, service.service) ?: return null
        val template = matched.protocol
        if (!template.contains(VALUE_PLACEHOLDER)) return null

        if (handle.startsWith("@") &&
            (template.contains(AT_VALUE_PLACEHOLDER) || !handle.contains(":"))
        ) {
            handle = handle.substring(1)
        }

        val resolved = template.replace(VALUE_PLACEHOLDER, encodeUriComponent(handle))
        return if (isAbsoluteSafeUri(resolved)) resolved else null
    }

    /** Safe-URL scheme blocklist shared with the backend `safeurl` validator. */
    fun isSafeUrl(url: String): Boolean = Validators.isValidSafeUrl(url)

    /** True when the trimmed value starts with a URI scheme prefix (`https:`, `mailto:`, …). */
    fun isAbsoluteUri(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        return trimmed.isNotEmpty() && ABSOLUTE_SCHEME.containsMatchIn(trimmed)
    }

    /** Issue #3941: true when the trimmed value is a dotted host with a slash and path. */
    fun isSchemelessUrl(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        return trimmed.isNotEmpty() && SCHEMELESS_URL.matches(trimmed)
    }

    private fun normalizeName(value: String): String = value.trim().lowercase().removePrefix("@")

    private fun canonicalToken(value: String): String {
        val normalized = normalizeName(value)
        return ALIASES[normalized] ?: normalized
    }

    private fun hasDisallowedScheme(raw: String?): Boolean = !isSafeUrl(raw.orEmpty())

    private fun isAbsoluteSafeUri(raw: String?): Boolean {
        if (raw.isNullOrEmpty() || raw != raw.trim()) return false
        if (!ABSOLUTE_SCHEME.containsMatchIn(raw) || !isSafeUrl(raw)) return false
        return try {
            val parsed = URI(raw)
            parsed.isAbsolute && !parsed.scheme.isNullOrEmpty()
        } catch (_: URISyntaxException) {
            false
        }
    }

    /** Percent-encodes like JavaScript's encodeURIComponent (UTF-8 input bytes). */
    private fun encodeUriComponent(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and BYTE_MASK
            if (isUnreserved(code)) {
                append(code.toChar())
            } else {
                append('%')
                append(HEX[code shr HIGH_NIBBLE_SHIFT])
                append(HEX[code and LOW_NIBBLE_MASK])
            }
        }
    }

    private fun isUnreserved(code: Int): Boolean {
        val ch = code.toChar()
        return ch in 'A'..'Z' ||
            ch in 'a'..'z' ||
            ch in '0'..'9' ||
            ch == '-' || ch == '_' || ch == '.' || ch == '!' || ch == '~' ||
            ch == '*' || ch == '\'' || ch == '(' || ch == ')'
    }
}
