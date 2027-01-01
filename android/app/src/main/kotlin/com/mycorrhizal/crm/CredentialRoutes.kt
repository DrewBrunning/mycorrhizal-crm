package com.mycorrhizal.crm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.mycorrhizal.crm.domain.compat.ServerCapabilities
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.ui.LocalIsApiTokenSession

/**
 * Issue #4449: a destination whose server routes refuse an API-token session. In one, [content] is
 * never composed (so it makes no request) and [onBack] is called once.
 */
@Composable
internal fun CredentialDestination(onBack: () -> Unit, content: @Composable () -> Unit) {
    if (LocalIsApiTokenSession.current) {
        val currentOnBack by rememberUpdatedState(onBack)
        LaunchedEffect(Unit) { currentOnBack() }
    } else {
        content()
    }
}

/**
 * Whether the biometric sign-in prompt may follow this sign-in. Enrolment mints a server device
 * grant: an API-token session is refused one (#4449), and servers before v0.6.10 have none (#692).
 * A still-unknown server version fails open.
 */
internal fun offersBiometricEnrollment(isApiToken: Boolean, serverVersion: AppVersion?): Boolean =
    !isApiToken &&
        ServerCapabilities.isSupported(serverVersion, ServerFeature.DEVICE_GRANT_SIGNIN)
