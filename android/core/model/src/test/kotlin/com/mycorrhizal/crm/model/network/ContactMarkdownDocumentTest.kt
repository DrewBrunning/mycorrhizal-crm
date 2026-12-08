package com.mycorrhizal.crm.model.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ContactMarkdownDocumentTest {
    @Test
    fun `equality compares the bytes by content and the filename`() {
        val a = ContactMarkdownDocument("a.md", byteArrayOf(1, 2))

        assertEquals(a, ContactMarkdownDocument("a.md", byteArrayOf(1, 2)))
        assertEquals(a.hashCode(), ContactMarkdownDocument("a.md", byteArrayOf(1, 2)).hashCode())
        assertNotEquals(a, ContactMarkdownDocument("a.md", byteArrayOf(1, 3)))
        assertNotEquals(a, ContactMarkdownDocument("b.md", byteArrayOf(1, 2)))
        assertNotEquals(a, "a.md")
    }

    @Test
    fun `fallback filename is a markdown file`() {
        assertEquals("contact.md", ContactMarkdownDocument.FALLBACK_FILENAME)
    }
}
