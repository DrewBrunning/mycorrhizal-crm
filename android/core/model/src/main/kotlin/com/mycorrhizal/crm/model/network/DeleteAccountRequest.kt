package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * DELETE /api/v1/account request body (ADR 0020, issue #3898). Null optional fields are omitted
 * by Moshi, so a plain deletion sends only [currentPassword].
 */
@JsonClass(generateAdapter = true)
data class DeleteAccountRequest(
    @Json(name = "current_password") val currentPassword: String,
    @Json(name = "totp_code") val totpCode: String? = null,
    @Json(name = "promote_user_id") val promoteUserId: Long? = null
)
