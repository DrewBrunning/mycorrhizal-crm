package com.mycorrhizal.crm.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContentDispositionTest {
    @Test
    fun `plain quoted filename`() {
        assertEquals("a.md", parseContentDispositionFilename("attachment; filename=\"a.md\""))
    }

    @Test
    fun `extended filename wins and is percent decoded`() {
        val header = "attachment; filename=\"Jose.md\"; filename*=UTF-8''Jos%C3%A9%20Ruiz.md"
        assertEquals("José Ruiz.md", parseContentDispositionFilename(header))
    }

    @Test
    fun `a literal plus sign stays a plus sign`() {
        assertEquals(
            "a+b.md",
            parseContentDispositionFilename("attachment; filename*=UTF-8''a+b.md")
        )
    }

    @Test
    fun `undecodable extended value falls back to the plain filename`() {
        val header = "attachment; filename=\"ok.md\"; filename*=UTF-8''%zz.md"
        assertEquals("ok.md", parseContentDispositionFilename(header))
    }

    @Test
    fun `path segments are stripped so the name cannot steer the destination`() {
        assertEquals(
            "evil.md",
            parseContentDispositionFilename("attachment; filename=\"../../evil.md\"")
        )
        assertEquals(
            "evil.md",
            parseContentDispositionFilename("attachment; filename=\"C:\\x\\evil.md\"")
        )
    }

    @Test
    fun `missing blank or empty names are null`() {
        assertNull(parseContentDispositionFilename(null))
        assertNull(parseContentDispositionFilename(" "))
        assertNull(parseContentDispositionFilename("attachment"))
        assertNull(parseContentDispositionFilename("attachment; filename=\"\""))
        assertNull(parseContentDispositionFilename("attachment; filename=\"..\""))
        assertNull(parseContentDispositionFilename("attachment; filename=\"a/\""))
    }
}
