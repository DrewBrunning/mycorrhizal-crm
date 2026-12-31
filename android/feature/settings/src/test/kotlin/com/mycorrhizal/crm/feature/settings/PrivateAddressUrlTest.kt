package com.mycorrhizal.crm.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** Issue #4450: the same addresses as web's `isPrivateAddressURL`. */
class PrivateAddressUrlTest {

    private fun assertPrivate(expected: Boolean, vararg urls: String) = assertEquals(
        emptyList<String>(),
        urls.filter { isPrivateAddressUrl(it) != expected }
    )

    @Test
    fun `4450 loopback addresses are private`() = assertPrivate(
        true,
        "http://localhost",
        "http://localhost:8080/path",
        "https://ntfy.localhost",
        "http://127.0.0.1:2586",
        "http://127.1.2.3",
        "http://[::1]:8080",
        "http://0.0.0.0:80"
    )

    @Test
    fun `4450 private network ranges are private up to their edges`() = assertPrivate(
        true,
        "http://10.0.0.1",
        "https://10.255.255.255/ntfy",
        "http://192.168.0.10:8080",
        "http://172.16.0.1",
        "http://172.20.3.4",
        "http://172.31.255.255"
    )

    @Test
    fun `4450 case and surrounding space do not matter`() = assertPrivate(
        true,
        "  HTTP://LocalHost:8080  "
    )

    @Test
    fun `4450 public addresses and names are not private`() = assertPrivate(
        false,
        "https://ntfy.sh",
        "https://gotify.example.com",
        "http://gotify:8080",
        "http://11.0.0.1",
        "http://172.15.0.1",
        "http://172.32.0.1",
        "http://192.169.0.1",
        "http://110.0.0.1",
        "https://localhost.example.com",
        "https://example.com/?u=http://127.0.0.1",
        "http://127.0.0.1@example.com"
    )

    @Test
    fun `4450 text that is not a web address is not private`() = assertPrivate(
        false,
        "",
        "   ",
        "localhost:8080",
        "192.168.0.10",
        "ftp://192.168.0.10",
        "http://",
        "http://[::1",
        "http://a b"
    )
}
