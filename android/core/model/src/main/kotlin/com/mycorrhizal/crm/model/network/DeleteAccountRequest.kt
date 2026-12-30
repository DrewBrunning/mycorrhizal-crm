package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * DELETE /api/v1/account request body (ADR 0020, issues #3898/#4028/#4051).
 * Null optional fields are omitted by Moshi, so a password account sends
 * [currentPassword] and a password-less (OIDC) account sends the fresh
 * re-authentication [oidcReauthProof] plus the PKCE [oidcReauthCodeVerifier].
 * An account with a second factor adds [totpCode] or a passkey [assertion].
 */
@JsonClass(generateAdapter = true)
data class DeleteAccountRequest(
    @Json(name = "current_password") val currentPassword: String?,
    @Json(name = "oidc_reauth_proof") val oidcReauthProof: String?,
    @Json(name = "oidc_reauth_code_verifier") val oidcReauthCodeVerifier: String?,
    @Json(name = "totp_code") val totpCode: String?,
    @Json(name = "promote_user_id") val promoteUserId: Long?,
    @Json(name = "assertion") @RawJson val assertion: String? = null
)
