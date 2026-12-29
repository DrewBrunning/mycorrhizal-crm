package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

// --- Issue #722 fully-biometric-login device grants (server half) ---

/**
 * POST /api/v1/auth/device/grants body — optional display label, plus the re-authentication a
 * grant needs outside the server's post-login window: the account password and, when a second
 * factor is enrolled, a live [code] or a passkey [assertion]. Null fields are omitted from the JSON.
 */
@JsonClass(generateAdapter = true)
data class DeviceGrantCreateRequest(
    val label: String? = null,
    @Json(name = "current_password") val currentPassword: String? = null,
    val code: String? = null,
    @Json(name = "assertion") @RawJson val assertion: String? = null
)

/**
 * POST /api/v1/auth/device/grants response. [token] is the one-time plaintext
 * grant, returned exactly once; [id] lets the client revoke this device later.
 */
@JsonClass(generateAdapter = true)
data class DeviceGrantCreateResponse(
    val id: Long = 0,
    val label: String? = null,
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "last_used_at") val lastUsedAt: String? = null,
    @Json(name = "revoked_at") val revokedAt: String? = null,
    val token: String? = null
)

/** POST /api/v1/auth/device/session body — possession of the stored grant. */
@JsonClass(generateAdapter = true)
data class DeviceGrantExchangeRequest(@Json(name = "device_token") val deviceToken: String)

/** POST /api/v1/auth/device/grants/revoke-all — `{ revoked: n }`. */
@JsonClass(generateAdapter = true)
data class RevokeAllDeviceGrantsResponse(val revoked: Int? = null)

/** One enrolled device from GET /api/v1/auth/device/grants (never the token). */
@JsonClass(generateAdapter = true)
data class DeviceGrant(
    val id: Long = 0,
    val label: String? = null,
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "last_used_at") val lastUsedAt: String? = null,
    @Json(name = "revoked_at") val revokedAt: String? = null
)

/** GET /api/v1/auth/device/grants — `{ device_grants: [...] }`. */
@JsonClass(generateAdapter = true)
data class DeviceGrantsListResponse(
    @Json(name = "device_grants") val deviceGrants: List<DeviceGrant> = emptyList()
)
