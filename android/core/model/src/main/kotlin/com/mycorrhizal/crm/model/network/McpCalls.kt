package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

// The caller's MCP call history ("assistant activity", issues #3351/#3354, ADR 0047 section 5).
// Hardcoded mirror of backend/openapi.yaml's McpCall* schemas (frontend trap #4); keep in sync by
// hand. Every field has a default so an older or newer server never breaks decoding, and unknown
// fields are ignored by Moshi.

/** `McpCallResult` enum values, in filter-chip order. */
val MCP_CALL_RESULTS: List<String> =
    listOf("succeeded", "refused", "invalid", "error", "interrupted")

const val MCP_CREDENTIAL_SESSION = "session"

/** `GET /mcp-calls` row. [result]/[reasonCode] are plain strings: the UI falls back for unknowns. */
@JsonClass(generateAdapter = true)
data class McpCallItem(
    val id: Int = 0,
    @Json(name = "api_token_id") val apiTokenId: Int? = null,
    @Json(name = "token_name") val tokenName: String = "",
    @Json(name = "credential_kind") val credentialKind: String = "",
    val tool: String = "",
    val operation: String = "",
    val result: String = "",
    @Json(name = "reason_code") val reasonCode: String = "",
    @Json(name = "duration_ms") val durationMs: Long = 0,
    @Json(name = "request_id") val requestId: String? = null,
    @Json(name = "params_truncated") val paramsTruncated: Boolean = false,
    @Json(name = "response_truncated") val responseTruncated: Boolean = false,
    @Json(name = "created_at") val createdAt: String = ""
)

/** `GET /mcp-calls` page, newest first. An empty [nextCursor] is the last page. */
@JsonClass(generateAdapter = true)
data class McpCallList(
    val items: List<McpCallItem> = emptyList(),
    @Json(name = "next_cursor") val nextCursor: String = "",
    val limit: Int = 0
)

/** `GET /mcp-calls/{id}`: the row plus the server's masked, allow-listed summaries. */
@JsonClass(generateAdapter = true)
data class McpCallDetail(
    val id: Int = 0,
    @Json(name = "api_token_id") val apiTokenId: Int? = null,
    @Json(name = "token_name") val tokenName: String = "",
    @Json(name = "credential_kind") val credentialKind: String = "",
    val tool: String = "",
    val operation: String = "",
    val result: String = "",
    @Json(name = "reason_code") val reasonCode: String = "",
    @Json(name = "duration_ms") val durationMs: Long = 0,
    @Json(name = "request_id") val requestId: String? = null,
    @Json(name = "params_truncated") val paramsTruncated: Boolean = false,
    @Json(name = "response_truncated") val responseTruncated: Boolean = false,
    @Json(name = "created_at") val createdAt: String = "",
    val params: Map<String, Any?>? = null,
    val response: Map<String, Any?>? = null
)

/** Query for `GET /mcp-calls`; blank values are omitted from the request. */
data class McpCallFilters(
    val tool: String = "",
    val result: String = "",
    val since: String = "",
    val until: String = "",
    val limit: Int? = null,
    val cursor: String = ""
)
