package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.model.network.ApiToken
import com.mycorrhizal.crm.model.network.ApiTokenCreateResponse

/**
 * What a token can do over MCP (ADR 0047 section 2, #3354). Every MCP request needs the `mcp`
 * scope; a write tool also needs `api:write`. There is no `mcp:write` scope, so an `mcp`-only
 * token is read-only and the UI must never suggest otherwise.
 */
enum class McpAccess { NONE, READ_ONLY, READ_WRITE }

private const val SCOPE_MCP = "mcp"
private const val SCOPE_API_WRITE = "api:write"

/**
 * Mirrors the backend's effective-scope rule: explicit `scopes` win; an older server that sends only
 * the legacy `scope` means `full` = every scope and anything else (`carddav`, `custom`) = no MCP.
 */
fun mcpAccessFor(scopes: List<String>?, legacyScope: String): McpAccess {
    val effective = scopes ?: if (legacyScope == "full") {
        listOf(
            SCOPE_MCP,
            SCOPE_API_WRITE
        )
    } else {
        emptyList()
    }
    return when {
        SCOPE_MCP !in effective -> McpAccess.NONE
        SCOPE_API_WRITE in effective -> McpAccess.READ_WRITE
        else -> McpAccess.READ_ONLY
    }
}

fun ApiToken.mcpAccess(): McpAccess = mcpAccessFor(scopes, scope)

fun ApiTokenCreateResponse.mcpAccess(): McpAccess = mcpAccessFor(scopes, scope)
