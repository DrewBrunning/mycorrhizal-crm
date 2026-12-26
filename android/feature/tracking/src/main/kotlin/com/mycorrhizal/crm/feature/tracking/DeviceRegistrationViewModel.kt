package com.mycorrhizal.crm.feature.tracking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.session.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * M5 §5a (issue #152): registers the FCM device on login and deletes it on
 * logout. Lives for as long as the app tree is composed (wired in
 * MycorrhizalApp's MainScaffold), so a session change from ANY login path
 * (password, API token, OIDC) triggers it.
 *
 * Issue #4032: a switch between two signed-in profiles is a login to the new one.
 * The previous server's registration is removed by the session teardown before
 * the switch, while its token is still in use.
 *
 * Registration is a no-op when Firebase is unavailable (FcmAvailability), which
 * is the polling-fallback guarantee: a Firebase-less build or de-Googled device
 * simply never enrolls a device.
 */
@HiltViewModel
class DeviceRegistrationViewModel @Inject constructor(
    sessionManager: SessionManager,
    private val deviceRegistration: DeviceRegistrationManager
) : ViewModel() {

    private var registeredProfileId: String? = null

    init {
        viewModelScope.launch {
            // Both flows: two profiles can have equal session states.
            merge(
                sessionManager.observeSession().map { },
                sessionManager.observeActiveProfile().map { }
            ).collect {
                val profileId = sessionManager.activeProfileId()
                val signedIn = profileId.takeIf { sessionManager.bearerToken() != null }
                when {
                    signedIn != null && signedIn != registeredProfileId -> {
                        registeredProfileId = signedIn
                        // Re-register on every login: the token may have
                        // rotated since the last session, and the server's
                        // (client, token) key makes this idempotent.
                        deviceRegistration.register()
                    }

                    signedIn == null && registeredProfileId != null -> {
                        val loggedOut = profileId == registeredProfileId
                        registeredProfileId = null
                        if (loggedOut) deviceRegistration.delete()
                    }
                }
            }
        }
    }
}
