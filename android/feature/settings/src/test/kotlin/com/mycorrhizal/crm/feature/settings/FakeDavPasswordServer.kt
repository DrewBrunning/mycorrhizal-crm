package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.UserProfile
import com.mycorrhizal.crm.model.network.WebAuthnCredential
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Issue #3895: one account's CardDAV/CalDAV password policy, answering like the server
 * (`UpdateDAVPasswordPolicy` in backend/controllers/user_controller.go): turning the policy on is a
 * 409 while a second factor is enrolled, turning it off always works.
 */
internal class FakeDavPasswordServer(
    var allowed: Boolean = false,
    var authenticatorApp: Boolean = false,
    var passkeys: Int = 0
) {
    /** Every requested policy, recorded before it is answered. */
    val updates = mutableListOf<Boolean>()

    var profileError: ApiError? = null
    var twoFactorError: ApiError? = null
    var passkeyError: ApiError? = null
    var updateError: ApiError? = null

    /** What the server says it stored, when that is not what was asked for. */
    var storedInstead: Boolean? = null

    /** While set, an update is stored but its response is lost: the caller sees this error. */
    var lostResponse: ApiError? = null

    /** While set, two-factor status reads wait for it; the policy has been read by then. */
    var twoFactorGate: CompletableDeferred<Unit>? = null

    /** While set, reads of the current policy wait for it. */
    var loadGate: CompletableDeferred<Unit>? = null

    /** While set, updates wait for it after they are recorded. */
    var updateGate: CompletableDeferred<Unit>? = null

    /** Which server profile the app is on; the values above are that server's. */
    val activeProfile = MutableStateFlow<ServerProfile?>(profile("a"))

    private val sessionManager = mockk<SessionManager> {
        every { observeActiveProfile() } returns activeProfile
    }

    private val authRepository = mockk<AuthRepository> {
        coEvery { fetchCurrentUser() } coAnswers {
            // Decided when the request arrives, so a held answer stays that server's.
            val error = profileError
            val stored = allowed
            loadGate?.await()
            answer(error) { UserProfile(id = 7, allowDavPassword = stored) }
        }
        coEvery { getTwoFactorStatus() } coAnswers {
            twoFactorGate?.await()
            answer(twoFactorError) { TwoFactorStatusResponse(enabled = authenticatorApp) }
        }
        coEvery { updateDavPasswordPolicy(any()) } coAnswers { update(firstArg()) }
    }

    private val passkeyRepository = mockk<PasskeyRepository> {
        coEvery { listPasskeys() } coAnswers {
            answer(passkeyError) {
                List(passkeys) {
                    WebAuthnCredential("pk-$it", "Phone $it", "2026-09-01T10:00:00Z", null)
                }
            }
        }
    }

    fun viewModel() = DavPasswordViewModel(authRepository, passkeyRepository, sessionManager)

    fun switchTo(id: String) {
        activeProfile.value = profile(id)
    }

    private fun profile(id: String, label: String = id) =
        ServerProfile(id, ServerProfileKind.Remote("https://$id.example"), label)

    fun renameActiveProfile(label: String) {
        activeProfile.value = profile(activeProfile.value!!.id, label)
    }

    /** Everything about the policy fails to load. */
    fun failLoads(error: ApiError) {
        profileError = error
        twoFactorError = error
        passkeyError = error
    }

    private suspend fun update(allow: Boolean): Result<Boolean> {
        updates += allow
        updateGate?.await()
        lostResponse?.let {
            allowed = allow
            return Result.failure(it)
        }
        return answer(updateError ?: refusal(allow)) {
            allowed = storedInstead ?: allow
            allowed
        }
    }

    private fun refusal(allow: Boolean): ApiError? =
        if (allow && (authenticatorApp || passkeys > 0)) secondFactorEnrolled() else null

    private fun <T> answer(error: ApiError?, value: () -> T): Result<T> =
        if (error != null) Result.failure(error) else Result.success(value())

    companion object {
        /** English developer text that must be replaced by the translated reason. */
        const val RAW_SERVER_TEXT = "raw server text"

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun serverError(): ApiError = ApiError.Server(500, "boom")

        fun secondFactorEnrolled(): ApiError = ApiError.Client(
            code = 409,
            body = RAW_SERVER_TEXT,
            reason = ErrorReason(
                ErrorReasonCode.ACCOUNT_DAV_PASSWORD_REQUIRES_NO_TWO_FACTOR,
                emptyMap()
            )
        )

        /** What the server answers to an API-token session on the credential routes. */
        fun interactiveSessionRequired(): ApiError = ApiError.Client(
            code = 403,
            body = "This endpoint requires an interactive session; API tokens cannot manage credentials",
            reason = ErrorReason(ErrorReasonCode.AUTH_INTERACTIVE_SESSION_REQUIRED, emptyMap())
        )
    }
}
