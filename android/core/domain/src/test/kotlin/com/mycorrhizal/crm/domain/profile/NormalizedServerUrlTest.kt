package com.mycorrhizal.crm.domain.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NormalizedServerUrlTest {

    @Test
    fun `spelling differences are the same address`() {
        listOf(
            "https://crm.example",
            "https://crm.example/",
            " https://CRM.Example ",
            "HTTPS://crm.example:443",
            "https://crm.example:443/"
        ).forEach { assertEquals(it, "https://crm.example", normalizedServerUrl(it)) }
        assertEquals("http://crm.example", normalizedServerUrl("http://crm.example:80/"))
        assertEquals("https://crm.example/Path", normalizedServerUrl("https://CRM.example/Path/"))
    }

    @Test
    fun `another scheme, port, host or path is a different address`() {
        val base = normalizedServerUrl("https://crm.example")
        listOf(
            "http://crm.example",
            "https://crm.example:8443",
            "https://crm2.example",
            "https://crm.example/crm"
        ).forEach { assertNotEquals(it, base, normalizedServerUrl(it)) }
        assertNotEquals(
            "paths are case-sensitive",
            normalizedServerUrl("https://crm.example/a"),
            normalizedServerUrl("https://crm.example/A")
        )
    }

    @Test
    fun `text that is not an address is only trimmed`() {
        assertEquals("not a url", normalizedServerUrl(" not a url "))
        assertEquals("", normalizedServerUrl(""))
    }

    @Test
    fun `user info and query are part of the address`() {
        assertEquals(
            "https://me@crm.example/a?x=1",
            normalizedServerUrl("https://me@CRM.example/a/?x=1")
        )
        assertEquals("mailto:me@crm.example", normalizedServerUrl("mailto:me@crm.example"))
    }
}
