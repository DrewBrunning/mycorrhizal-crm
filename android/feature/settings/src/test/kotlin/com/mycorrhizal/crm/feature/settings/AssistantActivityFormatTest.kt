package com.mycorrhizal.crm.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AssistantActivityFormatTest {

    @Test
    fun `null and empty summaries render as nothing`() {
        assertEquals("", renderMaskedSummary(null))
        assertEquals("", renderMaskedSummary(emptyMap()))
    }

    @Test
    fun `scalars lists and nested maps render as indented plain text`() {
        val text = renderMaskedSummary(
            linkedMapOf(
                "query" to "Alice",
                "limit" to 5.0,
                "ratio" to 0.5,
                "include_sensitive" to false,
                "keys" to listOf("contacts", "notes"),
                "counts" to linkedMapOf("contacts" to 2.0, "empty" to emptyMap<String, Any?>()),
                "missing" to null
            )
        )
        assertEquals(
            """
            query: Alice
            limit: 5
            ratio: 0.5
            include_sensitive: false
            keys: [contacts, notes]
            counts:
              contacts: 2
              empty: {}
            missing: null
            """.trimIndent(),
            text
        )
    }

    @Test
    fun `a list of objects renders one dash entry per item`() {
        val text = renderMaskedSummary(
            mapOf("items" to listOf(mapOf("id" to 1.0), mapOf("id" to 2.0)))
        )
        assertEquals("items:\n  -\n    id: 1\n  -\n    id: 2", text)
    }

    @Test
    fun `markup in a value stays literal text`() {
        assertEquals(
            "q: <b>hi</b> [x](http://e)",
            renderMaskedSummary(mapOf("q" to "<b>hi</b> [x](http://e)"))
        )
    }

    @Test
    fun `every known result and reason code has a string and unknown ones fall back`() {
        listOf("succeeded", "refused", "invalid", "error", "interrupted").forEach {
            assertNotNull(it, mcpResultLabelRes(it))
        }
        listOf(
            "invalid_arguments",
            "unknown_tool",
            "not_served",
            "not_found",
            "tool_error",
            "internal_error",
            "cancelled",
            "deadline_exceeded",
            "auth_token_scope_required",
            "validation_request_failed",
            "common_precondition_failed",
            "contact_uid_immutable",
            "note_requires_content_or_image",
            "activity_end_before_start",
            "account_resource_quota_reached",
            "common_idempotency_key_too_long",
            "common_idempotency_key_reused",
            "common_request_in_progress",
            "common_request_result_unavailable",
            "common_request_body_unreadable"
        ).forEach { assertNotNull(it, mcpReasonLabelRes(it)) }
        assertNull(mcpResultLabelRes("brand_new"))
        assertNull(mcpReasonLabelRes("brand_new"))
    }
}
