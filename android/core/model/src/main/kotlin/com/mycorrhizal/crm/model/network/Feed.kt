package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/*
 * Private Atom feeds (issue #3902; ADR 0030). The plaintext subscription URL is
 * a credential: it is returned exactly once by create and rotate ([FeedCreateResponse])
 * and must never be logged or persisted. Mirrors `backend/models/feed.go` and
 * web's `frontend/src/api/feeds.ts`.
 */

/**
 * One of the caller's private Atom feeds. [kind] and [detail] stay plain strings so a
 * newer server's values are preserved rather than rejected; [entityId] is the contact's
 * VCardUID for a `contact` feed and empty for an `aggregate` feed. [lastAccessedAt] is
 * null until a reader fetches the feed.
 */
@JsonClass(generateAdapter = true)
data class Feed(
    val id: String = "",
    val name: String = "",
    val kind: String = "",
    @Json(name = "entity_id") val entityId: String = "",
    val detail: String = "",
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "last_accessed_at") val lastAccessedAt: String? = null
)

/** POST /api/v1/feeds request body. Null [entityId] and [detail] are omitted. */
@JsonClass(generateAdapter = true)
data class FeedInput(
    val name: String,
    val kind: String,
    @Json(name = "entity_id") val entityId: String? = null,
    val detail: String? = null
)

/**
 * POST /api/v1/feeds and POST /api/v1/feeds/{id}/rotate response. [url] is the
 * one-time subscription address, a credential shown once in the app.
 */
@JsonClass(generateAdapter = true)
data class FeedCreateResponse(val feed: Feed, val url: String = "") {
    override fun toString(): String = "FeedCreateResponse(feed=$feed, url=<redacted>)"
}

/** GET /api/v1/feeds — `{ feeds: [...] }`. */
@JsonClass(generateAdapter = true)
data class FeedsResponse(val feeds: List<Feed> = emptyList())

/** POST /api/v1/feeds/revoke-all — `{ revoked: N }`. */
@JsonClass(generateAdapter = true)
data class RevokeAllFeedsResponse(val revoked: Int = 0)
