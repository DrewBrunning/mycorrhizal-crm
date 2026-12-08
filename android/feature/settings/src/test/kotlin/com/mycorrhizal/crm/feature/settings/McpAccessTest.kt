package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.model.network.API_TOKEN_PRESET_SCOPES
import com.mycorrhizal.crm.model.network.ApiToken
import com.mycorrhizal.crm.model.network.ApiTokenCreateResponse
import org.junit.Assert.assertEquals
import org.junit.Test

/** #3354 / ADR 0047 section 2: `mcp` alone is read-only; a write tool also needs `api:write`. */
class McpAccessTest {

    @Test
    fun `an mcp-only token is read only and never read-write`() {
        assertEquals(McpAccess.READ_ONLY, mcpAccessFor(listOf("mcp"), "custom"))
        assertEquals(McpAccess.READ_ONLY, mcpAccessFor(listOf("mcp", "api:read"), "custom"))
    }

    @Test
    fun `mcp plus api write is read-write`() {
        assertEquals(McpAccess.READ_WRITE, mcpAccessFor(listOf("mcp", "api:write"), "custom"))
    }

    @Test
    fun `api write without mcp cannot reach MCP at all`() {
        assertEquals(McpAccess.NONE, mcpAccessFor(listOf("api:read", "api:write"), "custom"))
        assertEquals(McpAccess.NONE, mcpAccessFor(listOf("carddav", "caldav"), "custom"))
    }

    @Test
    fun `an older server's legacy scope maps full to read-write and the rest to none`() {
        assertEquals(McpAccess.READ_WRITE, mcpAccessFor(null, "full"))
        assertEquals(McpAccess.NONE, mcpAccessFor(null, "carddav"))
        assertEquals(McpAccess.NONE, mcpAccessFor(null, "custom"))
    }

    @Test
    fun `explicit scopes win over a legacy scope`() {
        assertEquals(McpAccess.READ_ONLY, mcpAccessFor(listOf("mcp"), "full"))
        assertEquals(McpAccess.NONE, mcpAccessFor(emptyList(), "full"))
    }

    @Test
    fun `every preset resolves to the access its copy promises`() {
        val expected = mapOf(
            "full" to McpAccess.READ_WRITE,
            "contacts" to McpAccess.NONE,
            "calendar" to McpAccess.NONE,
            "both" to McpAccess.NONE,
            "api" to McpAccess.NONE,
            "mcp" to McpAccess.READ_ONLY
        )
        expected.forEach { (preset, access) ->
            assertEquals(
                preset,
                access,
                mcpAccessFor(API_TOKEN_PRESET_SCOPES.getValue(preset), "custom")
            )
        }
    }

    @Test
    fun `token and create response expose the same rule`() {
        assertEquals(McpAccess.READ_ONLY, ApiToken(scopes = listOf("mcp")).mcpAccess())
        assertEquals(
            McpAccess.READ_WRITE,
            ApiTokenCreateResponse(scopes = listOf("mcp", "api:write")).mcpAccess()
        )
    }
}
