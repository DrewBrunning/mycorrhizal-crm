package com.mycorrhizal.crm

import com.mycorrhizal.crm.domain.repository.OidcReauthCallback
import com.mycorrhizal.crm.domain.repository.OidcReauthRepository

/**
 * Routes a parsed `mycorrhizal://oidc/callback` return to the right flow.
 * Issues #4028/#4051: the password-less account-deletion re-authentication
 * (`reauth_code`/`reauth_error`) goes ONLY to the re-auth coordinator and can
 * never reach the sign-in coordinator; sign-in failures still report through
 * [onLoginFailure] exactly as before.
 */
internal suspend fun routeOidcReturn(
    parsed: OidcReturn?,
    login: OidcLoginCoordinator,
    reauth: OidcReauthRepository,
    onLoginFailure: (OidcReturn?) -> Unit
) {
    when (parsed) {
        is OidcReturn.ReauthSuccess ->
            reauth.onCallback(OidcReauthCallback.Success(parsed.state, parsed.code))

        is OidcReturn.ReauthFailure ->
            reauth.onCallback(OidcReauthCallback.Failure(parsed.state, parsed.error))

        else -> {
            if (login.onCallback(parsed) == OidcCallbackOutcome.Failed) {
                onLoginFailure(parsed)
            }
        }
    }
}
