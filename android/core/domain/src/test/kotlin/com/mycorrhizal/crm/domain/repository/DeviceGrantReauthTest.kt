package com.mycorrhizal.crm.domain.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DeviceGrantReauthTest {

    @Test
    fun `toString never prints the password or the code`() {
        val text = DeviceGrantReauth("hunter22", "123456").toString()
        assertFalse(text, text.contains("hunter22"))
        assertFalse(text, text.contains("123456"))
        val noCode = DeviceGrantReauth("pw").toString()
        assertEquals("DeviceGrantReauth(password=***, code=null)", noCode)
    }

    @Test
    fun `equality is by value, so callers can match the exact re-authentication`() {
        assertEquals(DeviceGrantReauth("pw", "1"), DeviceGrantReauth("pw", "1"))
        val a = DeviceGrantReauth("pw", "1")
        val b = DeviceGrantReauth("pw", "1")
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(DeviceGrantReauth("pw", "1"), DeviceGrantReauth("pw"))
        assertEquals(DeviceGrantReauth("pw", "2"), DeviceGrantReauth("pw", "1").copy(code = "2"))
    }
}
