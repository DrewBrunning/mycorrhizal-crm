package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * Issue #1993 / Android #3900: which circles the single CardDAV address book serves (ADR 0041).
 * [mode] is `all`, `include` or `exclude`; an unknown value from a newer server is kept as-is
 * rather than refused. [circleIds] are the included or excluded circles, and [defaultCircleId] is
 * where contacts created on a phone land in `include` mode.
 */
@JsonClass(generateAdapter = true)
data class CardDavSyncScope(
    val mode: String = "all",
    @Json(name = "circle_ids") val circleIds: List<String> = emptyList(),
    @Json(name = "default_circle_id") val defaultCircleId: String? = null,
    @Json(name = "updated_at") val updatedAt: String? = null,
    @Json(name = "in_scope_count") val inScopeCount: Int = 0,
    @Json(name = "total_count") val totalCount: Int = 0,
    val warnings: List<CardDavSyncScopeWarning> = emptyList()
)

/**
 * The editable scope sent to the preview and save endpoints. [defaultCircleId] is nullable, so
 * the request body serializer keeps explicit nulls (`default_circle_id: null`).
 */
@JsonClass(generateAdapter = true)
data class CardDavSyncScopeInput(
    val mode: String,
    @Json(name = "circle_ids") val circleIds: List<String>,
    @Json(name = "default_circle_id") val defaultCircleId: String?
)

/**
 * The server's answer to previewing an unsaved scope: the counts and warnings it would have.
 * [removedCount] is how many contacts the stored scope serves and this one does not; null from a
 * server too old to send it.
 */
@JsonClass(generateAdapter = true)
data class CardDavSyncScopePreview(
    val mode: String,
    @Json(name = "circle_ids") val circleIds: List<String>,
    @Json(name = "in_scope_count") val inScopeCount: Int,
    @Json(name = "total_count") val totalCount: Int,
    val warnings: List<CardDavSyncScopeWarning> = emptyList(),
    @Json(name = "removed_count") val removedCount: Int? = null
)

/**
 * One derived warning. [code] is `scope_empty`, `default_circle_missing` or `exclusion_empty`;
 * an unknown code from a newer server is kept here and ignored by the UI.
 */
@JsonClass(generateAdapter = true)
data class CardDavSyncScopeWarning(val code: String, val message: String)
