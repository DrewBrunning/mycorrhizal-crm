package com.mycorrhizal.crm.model.network

import com.mycorrhizal.crm.model.MoshiProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #3889: Android's canonical social/online-service handle lives in
 * [OnlineService.user]. Pin the wire JSON so a user-only row serialises as
 * `"user"` with no `"uri"` key, matching what web and vCard/JSContact store.
 */
class OnlineServiceJsonTest {

    private val adapter = MoshiProvider.get().adapter(OnlineService::class.java)

    @Test
    fun `a user-only row serialises user and omits uri`() {
        val json = adapter.toJson(OnlineService(service = "Instagram", user = "alice"))
        assertTrue("expected user in $json", json.contains("\"user\":\"alice\""))
        assertFalse("uri must be absent in $json", json.contains("\"uri\""))
    }

    @Test
    fun `a user-only row round-trips with the username and no uri`() {
        val parsed = adapter.fromJson(
            adapter.toJson(OnlineService(service = "Instagram", user = "alice"))
        )
        assertEquals("Instagram", parsed?.service)
        assertEquals("alice", parsed?.user)
        assertNull(parsed?.uri)
    }
}
