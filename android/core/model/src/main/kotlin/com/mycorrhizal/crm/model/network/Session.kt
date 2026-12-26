package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

// --- Issue #866 active-session inventory (server half); issue #957 is the
// first Android consumer, revoking this device's own session on logout.

/**
 * One active interactive login, as returned by `GET /api/v1/sessions`. [id]
 * is the opaque value also carried in the JWT's `sid` claim and is the
 * target for `DELETE /api/v1/sessions/{id}`. [current] marks the session
 * making the request — the client never decodes its own JWT locally to find
 * that out, it just looks for the row with this flag set.
 */
@JsonClass(generateAdapter = true)
data class SessionInfo(
    val id: String = "",
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "last_seen_at") val lastSeenAt: String? = null,
    @Json(name = "expires_at") val expiresAt: String? = null,
    @Json(name = "user_agent") val userAgent: String = "",
    val ip: String = "",
    val current: Boolean = false,
    /**
     * Issue #4049: revoking this session also turns off biometric sign-in on that device. False
     * on a server older than v1.10.0, which does not send it.
     */
    @Json(name = "device_grant_linked") val deviceGrantLinked: Boolean = false
)

/** GET /api/v1/sessions — `{ sessions: [...] }`. */
@JsonClass(generateAdapter = true)
data class SessionsResponse(val sessions: List<SessionInfo> = emptyList())

/**
 * DELETE /api/v1/sessions — revokes every session except the caller's current one.
 * `{ message, revoked }`; [revoked] is the number of sessions actually revoked.
 */
@JsonClass(generateAdapter = true)
data class RevokeOtherSessionsResponse(val revoked: Int = 0)
