package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.UserDirectoryEntry
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Issue #3898: one account and its deletion, answering in the order `DeleteOwnAccount` in
 * backend/controllers/user_controller.go checks things: demo mode, password, code, then whether
 * somebody else has to become admin. As on the server, a code works once, also when the answer is
 * the 409 that asks for a new admin. Nothing here talks to a real server.
 *
 * [soleAdminOver] are the other users of a server whose only admin is this account.
 */
internal class FakeAccountServer(
    private val authenticatorApp: Boolean = false,
    var soleAdminOver: List<UserDirectoryEntry> = emptyList()
) {
    data class Request(val password: String, val code: String?, val promoteUserId: Long?)

    /** Every deletion request, recorded before it is answered. */
    val requests = mutableListOf<Request>()

    /** Every call in order: "status", "delete" and the app's own "logout". */
    val calls = mutableListOf<String>()

    var deleted = false
        private set

    /** The user this server made an admin. */
    var promoted: Long? = null
        private set

    var demoMode = false
    var statusError: ApiError? = null

    /** The request fails without reaching the account. */
    var deleteError: ApiError? = null

    /** The account is deleted, but the answer never arrives. */
    var loseAnswer = false

    /** While set, the call waits for it after it is recorded. */
    var statusGate: CompletableDeferred<Unit>? = null
    var deleteGate: CompletableDeferred<Unit>? = null
    var logoutGate: CompletableDeferred<Unit>? = null

    private val unusedCodes = mutableSetOf(CODE, NEXT_CODE)

    /** Anything not stubbed here fails the test. "logout" is the session manager's clearing. */
    val authRepository = mockk<AuthRepository> {
        coEvery { getTwoFactorStatus() } coAnswers {
            calls += "status"
            statusGate?.await()
            statusError?.let { Result.failure(it) }
                ?: Result.success(TwoFactorStatusResponse(enabled = authenticatorApp))
        }
        coEvery { deleteAccount(any(), any(), any()) } coAnswers {
            calls += "delete"
            requests += Request(firstArg(), secondArg(), thirdArg())
            deleteGate?.await()
            val error = deleteError ?: delete(requests.last())
            if (error == null) Result.success(Unit) else Result.failure(error)
        }
    }

    /** The server profile the app is using; [switchServer] is Account > Servers. */
    val activeProfile = MutableStateFlow(profile("profile-a"))

    private val sessionManager = mockk<SessionManager> {
        every { observeActiveProfile() } returns activeProfile
        coEvery { activeProfileId() } answers { activeProfile.value.id }
        coEvery { clearDeletedAccountSession(any()) } coAnswers {
            val stillActive = activeProfile.value.id == firstArg<String?>()
            if (stillActive) {
                calls += "logout"
                logoutGate?.await()
            }
            stillActive
        }
    }

    fun switchServer() {
        activeProfile.value = profile("profile-b")
    }

    fun profile(id: String, label: String = id) =
        ServerProfile(id, ServerProfileKind.Remote("https://$id.example.com"), label)

    fun viewModel() = DeleteAccountViewModel(authRepository, sessionManager)

    fun count(call: String) = calls.count { it == call }

    private fun delete(request: Request): ApiError? {
        refusal(request)?.let { return it }
        promoted = request.promoteUserId.takeIf { soleAdminOver.isNotEmpty() }
        deleted = true
        return if (loseAnswer) timeout() else null
    }

    private fun refusal(request: Request): ApiError? = when {
        deleted -> expired()

        demoMode -> demo()

        request.password != PASSWORD -> wrongPassword()

        authenticatorApp && request.code.isNullOrEmpty() -> missingCode()

        // The repository trims the code; see DeleteAccountRepositoryTest.
        authenticatorApp && !unusedCodes.remove(request.code?.trim()) -> wrongCode()

        soleAdminOver.isNotEmpty() && soleAdminOver.none { it.id == request.promoteUserId } ->
            ApiError.AccountDeletionRequiresPromotion(soleAdminOver)

        else -> null
    }

    companion object {
        const val PASSWORD = "fake-password"
        const val WRONG_PASSWORD = "fake-wrong-password"

        /** The code on the authenticator app now, and the one after it. */
        const val CODE = "123456"
        const val NEXT_CODE = "654321"

        /** English developer text that must be replaced by a translated text. */
        const val RAW_SERVER_TEXT = "raw server text"

        val alex = UserDirectoryEntry(3, "alex")
        val robin = UserDirectoryEntry(12, "robin")

        private fun refused(code: Int, reason: String, params: Map<String, Any?> = emptyMap()) =
            ApiError.Client(code, RAW_SERVER_TEXT, reason = ErrorReason(reason, params))

        fun wrongPassword(): ApiError =
            refused(400, ErrorReasonCode.ACCOUNT_CURRENT_PASSWORD_INCORRECT)

        fun wrongCode(): ApiError = refused(400, ErrorReasonCode.AUTH_TWO_FACTOR_CODE_INVALID)

        fun missingCode(): ApiError = refused(
            400,
            ErrorReasonCode.VALIDATION_MISSING_FIELD,
            mapOf("field" to "totp_code")
        )

        fun demo(): ApiError = refused(403, ErrorReasonCode.ACCOUNT_DELETION_DISABLED_DEMO)

        fun locked(): ApiError =
            refused(429, ErrorReasonCode.AUTH_ACCOUNT_LOCKED, mapOf("retry_after" to 900.0))

        /** A 409 without candidates. */
        fun conflict(): ApiError = ApiError.Client(409, RAW_SERVER_TEXT)

        fun expired(): ApiError = ApiError.Client(401, RAW_SERVER_TEXT)

        fun serverError(): ApiError = ApiError.Server(500, RAW_SERVER_TEXT)

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun timeout(): ApiError = ApiError.Timeout(SocketTimeoutException("timeout"))
    }
}
