package com.mycorrhizal.crm.model.network

import com.mycorrhizal.crm.model.MoshiProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #3870: the link field type wire shapes and optional input fields. */
class LinkFieldTypeTest {

    private val moshi = MoshiProvider.get()

    @Test
    fun `list response parses every field and keeps an absent icon null`() {
        val parsed = moshi.adapter(LinkFieldTypesResponse::class.java).fromJson(
            """{"link_field_types":[{"id":"lft-1","name":"WhatsApp","protocol":"https://wa.me/{value}","category":"messaging","icon":"mdiWhatsapp","is_default":true,"position":2,"created_at":"2026-12-01T00:00:00Z","updated_at":"2026-12-01T00:00:00Z"},{"id":"lft-2","name":"Discord","protocol":"","category":"messaging","is_default":true,"position":4}]}"""
        )!!

        assertEquals(2, parsed.linkFieldTypes.size)
        val whatsapp = parsed.linkFieldTypes[0]
        assertEquals("lft-1", whatsapp.id)
        assertEquals("WhatsApp", whatsapp.name)
        assertEquals("https://wa.me/{value}", whatsapp.protocol)
        assertEquals("messaging", whatsapp.category)
        assertEquals("mdiWhatsapp", whatsapp.icon)
        assertTrue(whatsapp.isDefault)
        assertEquals(2, whatsapp.position)

        val discord = parsed.linkFieldTypes[1]
        assertEquals("Discord", discord.name)
        assertEquals("", discord.protocol)
        assertNull("an omitted icon must stay null", discord.icon)
        assertTrue(discord.isDefault)
    }

    @Test
    fun `list response parses an empty list and defaults an absent key to empty`() {
        val empty = moshi.adapter(LinkFieldTypesResponse::class.java)
            .fromJson("""{"link_field_types":[]}""")!!
        assertTrue(empty.linkFieldTypes.isEmpty())

        val absent = moshi.adapter(LinkFieldTypesResponse::class.java).fromJson("""{}""")!!
        assertTrue(absent.linkFieldTypes.isEmpty())
    }

    @Test
    fun `create wrapper and raw update response parse the shared type fields`() {
        val created = moshi.adapter(CreateLinkFieldTypeResponse::class.java).fromJson(
            """{"message":"Link field type created","link_field_type":{"id":"lft-9","name":"Custom","protocol":"https://example.com/{value}","category":"other","is_default":false,"position":5}}"""
        )!!
        assertEquals("lft-9", created.linkFieldType?.id)
        assertFalse(created.linkFieldType?.isDefault ?: true)
        assertEquals(5, created.linkFieldType?.position)

        val updated = moshi.adapter(LinkFieldType::class.java).fromJson(
            """{"id":"lft-1","name":"X/Twitter","protocol":"https://x.com/{value}","category":"social","is_default":true,"position":11}"""
        )!!
        assertEquals("X/Twitter", updated.name)
        assertTrue(updated.isDefault)
        assertEquals(11, updated.position)
    }

    @Test
    fun `input serialization omits absent optional icon and position`() {
        val body = moshi.adapter(LinkFieldTypeInput::class.java).toJson(
            LinkFieldTypeInput(
                name = "Custom",
                protocol = "https://example.com/{value}",
                category = "other"
            )
        )

        assertEquals(
            """{"name":"Custom","protocol":"https://example.com/{value}","category":"other"}""",
            body
        )
    }

    @Test
    fun `input serialization includes icon and position when present`() {
        val body = moshi.adapter(LinkFieldTypeInput::class.java).toJson(
            LinkFieldTypeInput(
                name = "WhatsApp",
                protocol = "https://wa.me/{value}",
                category = "messaging",
                icon = "mdiWhatsapp",
                position = 2
            )
        )

        assertEquals(
            """{"name":"WhatsApp","protocol":"https://wa.me/{value}","category":"messaging","icon":"mdiWhatsapp","position":2}""",
            body
        )
    }

    @Test
    fun `reorder input serializes the complete order array`() {
        val body = moshi.adapter(LinkFieldTypeReorderInput::class.java).toJson(
            LinkFieldTypeReorderInput(order = listOf("lft-2", "lft-1"))
        )

        assertEquals("""{"order":["lft-2","lft-1"]}""", body)
    }
}
