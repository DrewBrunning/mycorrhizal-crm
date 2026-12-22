package com.mycorrhizal.crm.model.link

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.OnlineService
import com.squareup.moshi.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #3870: OnlineServiceLinks mirrors the shared matcher/resolver rules in
 * backend/models/link_field_type_match.go. The main vector table is
 * /testdata/link-type-matching.json — the same file the backend test reads —
 * plus Android-specific edge cases.
 */
class OnlineServiceLinksTest {

    private data class MatchingVector(
        val name: String,
        val types: List<MatchingVectorType>,
        val row: MatchingVectorRow,
        val expectUrl: String?
    )

    private data class MatchingVectorType(val name: String, val protocol: String, val position: Int)

    private data class MatchingVectorRow(val service: String, val user: String?, val uri: String?)

    private val vectors: List<MatchingVector> = run {
        val stream = javaClass.classLoader?.getResourceAsStream("link-type-matching.json")
        val raw = checkNotNull(stream) {
            "missing shared link-type-matching.json -- check core/model build.gradle.kts resources"
        }.bufferedReader().readText()
        val type = Types.newParameterizedType(List::class.java, MatchingVector::class.java)
        MoshiProvider.get().adapter<List<MatchingVector>>(type).fromJson(raw)!!
    }

    private fun type(
        name: String,
        protocol: String = "https://example.com/{value}",
        position: Int = 0
    ) = LinkFieldType(name = name, protocol = protocol, position = position)

    @Test
    fun `shared link-type matching vectors resolve identically`() {
        assertTrue("shared vector table must not be empty", vectors.isNotEmpty())
        for (vector in vectors) {
            val types = vector.types.map {
                LinkFieldType(name = it.name, protocol = it.protocol, position = it.position)
            }
            val service = OnlineService(
                service = vector.row.service,
                user = vector.row.user,
                uri = vector.row.uri
            )

            assertEquals(
                vector.name,
                vector.expectUrl,
                OnlineServiceLinks.resolve(service, types)
            )
        }
    }

    @Test
    fun `findType normalizes service names and prefers a full-name match`() {
        val types = listOf(
            type("X/Twitter", "https://x.com/{value}", position = 0),
            type("Twitter", "https://twitter.example/{value}", position = 5)
        )

        assertEquals("Twitter", OnlineServiceLinks.findType(types, "  @TWITTER ")?.name)
    }

    @Test
    fun `findType applies the alias table and skips blank type names`() {
        val types = listOf(
            type("", position = 0),
            type("BlueSky", "https://bsky.app/profile/{value}", position = 3),
            type("Instagram", "https://instagram.com/{value}", position = 4)
        )

        assertEquals("BlueSky", OnlineServiceLinks.findType(types, "bsky")?.name)
        assertEquals("Instagram", OnlineServiceLinks.findType(types, "ig")?.name)
    }

    @Test
    fun `findType returns null for a blank or unknown service`() {
        val types = listOf(type("Instagram"))

        assertNull(OnlineServiceLinks.findType(types, "   "))
        assertNull(OnlineServiceLinks.findType(types, "Unknown"))
        assertNull(OnlineServiceLinks.findType(emptyList(), "Instagram"))
    }

    @Test
    fun `resolve uses a non-blank user handle when uri is blank`() {
        val types = listOf(type("Instagram", "https://instagram.com/{value}"))
        val row = OnlineService(service = "Instagram", user = "bob", uri = "")

        assertEquals("https://instagram.com/bob", OnlineServiceLinks.resolve(row, types))
    }

    @Test
    fun `resolve returns null when user is set and uri is not a scheme-less URL`() {
        val types = listOf(type("Instagram", "https://instagram.com/{value}"))
        val row = OnlineService(service = "Instagram", user = "bob", uri = "alice")

        assertNull(OnlineServiceLinks.resolve(row, types))
    }

    @Test
    fun `resolve returns null when neither user nor uri supplies a handle`() {
        val types = listOf(type("WhatsApp", "https://wa.me/{value}"))

        assertNull(
            OnlineServiceLinks.resolve(
                OnlineService(service = "WhatsApp", user = "  ", uri = ""),
                types
            )
        )
        assertNull(
            OnlineServiceLinks.resolve(
                OnlineService(service = "WhatsApp", user = null, uri = null),
                types
            )
        )
    }

    @Test
    fun `resolve returns null for an unmatched service or a missing template`() {
        val whatsapp = type("WhatsApp", "https://wa.me/{value}")
        val noTemplate = type("Discord", "")

        assertNull(
            OnlineServiceLinks.resolve(
                OnlineService(service = "Unknown", user = "alice"),
                listOf(whatsapp)
            )
        )
        assertNull(
            OnlineServiceLinks.resolve(
                OnlineService(service = "Discord", user = "alice#1234"),
                listOf(noTemplate)
            )
        )
    }

    @Test
    fun `resolve rejects a control-character obfuscated disallowed scheme in uri`() {
        val types = listOf(type("Instagram", "https://instagram.com/{value}"))

        assertNull(
            OnlineServiceLinks.resolve(
                OnlineService(
                    service = "Instagram",
                    user = "bob",
                    uri = "java\tscript:alert(1)"
                ),
                types
            )
        )
    }

    @Test
    fun `resolve strips only one leading at sign when the template has no at placeholder`() {
        val types = listOf(type("Instagram", "https://instagram.com/{value}"))

        assertEquals(
            "https://instagram.com/%40alice",
            OnlineServiceLinks.resolve(
                OnlineService(service = "Instagram", user = "@@alice"),
                types
            )
        )
    }

    @Test
    fun `isSafeUrl mirrors the safeurl scheme blocklist`() {
        assertTrue(OnlineServiceLinks.isSafeUrl(""))
        assertTrue(OnlineServiceLinks.isSafeUrl("https://example.com"))
        assertTrue(OnlineServiceLinks.isSafeUrl("http://example.com"))
        assertTrue(OnlineServiceLinks.isSafeUrl("mailto:alice@example.com"))
        assertTrue(OnlineServiceLinks.isSafeUrl("tel:+15551234567"))
        assertTrue(OnlineServiceLinks.isSafeUrl("geo:39.78,-89.65"))

        assertFalse(OnlineServiceLinks.isSafeUrl("javascript:alert(1)"))
        assertFalse(OnlineServiceLinks.isSafeUrl("JavaScript:alert(1)"))
        assertFalse(OnlineServiceLinks.isSafeUrl("java\tscript:alert(1)"))
        assertFalse(OnlineServiceLinks.isSafeUrl(" data:text/html,<script>alert(1)</script>"))
        assertFalse(OnlineServiceLinks.isSafeUrl("vbscript:msgbox(1)"))
        assertFalse(OnlineServiceLinks.isSafeUrl("file:///etc/passwd"))
    }

    @Test
    fun `absolute and scheme-less url checks share the storage classifier rules`() {
        assertTrue(OnlineServiceLinks.isAbsoluteUri("https://x.com/alice"))
        assertTrue(OnlineServiceLinks.isAbsoluteUri("mailto:alice@example.com"))
        assertFalse(OnlineServiceLinks.isAbsoluteUri("linkedin.com/in/alice"))
        assertFalse(OnlineServiceLinks.isAbsoluteUri("   "))

        assertTrue(OnlineServiceLinks.isSchemelessUrl("linkedin.com/in/alice"))
        assertTrue(OnlineServiceLinks.isSchemelessUrl("  example.com/a  "))
        assertFalse(OnlineServiceLinks.isSchemelessUrl("alice.bsky.social"))
        assertFalse(OnlineServiceLinks.isSchemelessUrl("example.com"))
        assertFalse(OnlineServiceLinks.isSchemelessUrl("example.com/"))
        assertFalse(OnlineServiceLinks.isSchemelessUrl("@example.com/a"))
        assertFalse(OnlineServiceLinks.isSchemelessUrl("example.com/a b"))
    }

    @Test
    fun `resolve normalizes a scheme-less uri even when a user is set`() {
        val types = emptyList<LinkFieldType>()
        val row = OnlineService(
            service = "Facebook",
            user = "alice",
            uri = "  facebook.com/alice  "
        )

        assertEquals("https://facebook.com/alice", OnlineServiceLinks.resolve(row, types))
    }

    @Test
    fun `resolve rejects a scheme-less uri that fails URI parsing`() {
        val types = emptyList<LinkFieldType>()
        val row = OnlineService(service = "Facebook", user = "", uri = "example.com/a%zz")

        assertNull(OnlineServiceLinks.resolve(row, types))
    }
}
