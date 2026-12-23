package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * Server-configurable messaging/social link type (issue #3870). Mirrors
 * `backend/models/link_field_type.go`: `protocol` is a URI template with a
 * literal `{value}` placeholder (empty when there is no stable public
 * profile-by-handle URL); `isDefault` marks a seeded row (provenance only).
 */
@JsonClass(generateAdapter = true)
data class LinkFieldType(
    val id: String = "",
    val name: String = "",
    val protocol: String = "",
    val category: String = "",
    val icon: String? = null,
    @Json(name = "is_default") val isDefault: Boolean = false,
    val position: Int = 0,
    /** Issue #3876: set client-side when served from the offline mirror; never on the wire. */
    @Transient override val servedFromCache: Boolean = false
) : ServedFromCache

/** GET /api/v1/link-field-types and PUT /reorder response — `{ link_field_types: [...] }`. */
@JsonClass(generateAdapter = true)
data class LinkFieldTypesResponse(
    @Json(name = "link_field_types") val linkFieldTypes: List<LinkFieldType> = emptyList()
)

/** POST /api/v1/link-field-types — wrapped `{ link_field_type }`, unlike update's raw type. */
@JsonClass(generateAdapter = true)
data class CreateLinkFieldTypeResponse(
    @Json(name = "link_field_type") val linkFieldType: LinkFieldType? = null
)

/** POST/PUT /api/v1/link-field-types request body (`PUT` is a full replace). */
@JsonClass(generateAdapter = true)
data class LinkFieldTypeInput(
    val name: String,
    val protocol: String,
    val category: String,
    val icon: String? = null,
    val position: Int? = null
)

/** PUT /api/v1/link-field-types/reorder request body — every type id exactly once. */
@JsonClass(generateAdapter = true)
data class LinkFieldTypeReorderInput(val order: List<String>)
