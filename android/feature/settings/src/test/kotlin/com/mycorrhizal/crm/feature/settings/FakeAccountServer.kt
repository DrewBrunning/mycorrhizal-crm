package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.data.passkey.PasskeyResult
import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.model.network.AuthConfig
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.UserDirectoryEntry
import com.mycorrhizal.crm.model.network.UserProfile
import com.mycorrhizal.crm.model.network.WebAuthnCredential
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.FakePasskeyClient
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Issue #3898: one account and its deletion, answering in the order `DeleteOwnAccount` in
 * backend/controllers/user_controller.go checks things: demo mode, (for a password-less
 * OIDC account) the fresh re-authentication proof, password, code, then whether somebody
 * else has to become admin. As on the server, a code works once, also when the answer is
 * the 409 that asks for a new admin, and the OIDC proof is only spent by a successful
 * deletion (a 400/409 or wrong TOTP code leaves it usable for the retry). Nothing here
 * talks to a real server.
 *
 * [soleAdminOver] are the other users of a server whose only admin is this account.
 */
internal class FakeAccountServer(
    private val authenticatorApp: Boolean = false,
    var soleAdminOver: List<UserDirectoryEntry> = emptyList(),
    val passwordless: Boolean = false,
    var providerName: String = "SSO",
    var passkeys: List<WebAuthnCredential> = emptyList()
) {
    data class Request(
        val password: String?,
        val code: String?,
        val promoteUserId: Long?,
        val proof: String? = null,
        val verifier: String? = null,
        val assertion: String? = null
    )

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

    /** GET /webauthn/credentials and POST /webauthn/assert/begin. */
    var passkeyListError: ApiError? = null
    var beginProofError: ApiError? = null

    val passkeyClient = FakePasskeyClient().apply {
        getResult = PasskeyResult.Success(ASSERTION)
    }
    var passkeysAvailable = true

    val passkeyRepository = mockk<PasskeyRepository> {
        coEvery { listPasskeys() } coAnswers {
            passkeyListError?.let { Result.failure(it) } ?: Result.success(passkeys)
        }
        coEvery { beginProof(null) } coAnswers {
            beginProofError?.let { Result.failure(it) } ?: Result.success(OPTIONS)
        }
    }

    /** What GET /users/me returns; older-server absence is `hasPassword = null`. */
    var currentUser = UserProfile(id = 7, hasPassword = !passwordless)
    var currentUserError: ApiError? = null
    var authConfigError: ApiError? = null

    /** The server's bound re-authentication proof and PKCE verifier. */
    var reauthCode = FakeOidcReauthRepository.PROOF
    var reauthVerifier = FakeOidcReauthRepository.VERIFIER
    private var proofConsumed = false

    /** Issue #4028/#4051: confirm/fail this fake to simulate the browser round trip's deep link. */
    val reauth = FakeOidcReauthRepository()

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
        coEvery { deleteAccount(any(), any(), any(), any(), any()) } coAnswers {
            calls += "delete"
            requests += Request(
                args[0] as? String,
                (args[1] as? SecondFactorProof.Code)?.code,
                args[2] as? Long,
                args[3] as? String,
                args[4] as? String,
                (args[1] as? SecondFactorProof.Assertion)?.json
            )
            deleteGate?.await()
            val error = deleteError ?: delete(requests.last())
            if (error == null) Result.success(Unit) else Result.failure(error)
        }
        coEvery { fetchCurrentUser() } coAnswers {
            currentUserError?.let { Result.failure(it) } ?: Result.success(currentUser)
        }
        coEvery { getAuthConfig() } coAnswers {
            authConfigError?.let { Result.failure(it) }
                ?: Result.success(AuthConfig(enabled = true, providerName = providerName))
        }
    }

    /** The server profile the app is using; [switchServer] is Account > Servers. */
    val activeProfile = MutableStateFlow(profile("profile-a"))

    /** What deleting the account would take with it from this phone. */
    var risk = DataAtRisk(0, 0, 0)

    private val sessionManager = mockk<SessionManager> {
        coEvery { dataAtRisk() } answers { risk }
        coEvery { token() } returns null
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

    fun viewModel() = DeleteAccountViewModel(
        authRepository,
        sessionManager,
        reauth,
        DataLossGate(sessionManager, NetworkStatus { false }),
        passkeyRepository,
        passkeyClient
    ) { passkeysAvailable }

    fun count(call: String) = calls.count { it == call }

    private fun delete(request: Request): ApiError? {
        refusal(request)?.let { return it }
        promoted = request.promoteUserId.takeIf { soleAdminOver.isNotEmpty() }
        deleted = true
        if (passwordless) proofConsumed = true
        return if (loseAnswer) timeout() else null
    }

    private fun refusal(request: Request): ApiError? = when {
        deleted -> expired()

        demoMode -> demo()

        passwordless -> if (
            proofConsumed ||
            request.password != null ||
            request.proof != reauthCode ||
            request.verifier != reauthVerifier
        ) {
            missingReauthProof()
        } else {
            otherRefusal(request)
        }

        request.password != PASSWORD -> wrongPassword()

        else -> otherRefusal(request)
    }

    private val secondFactor get() = authenticatorApp || passkeys.isNotEmpty()

    private fun otherRefusal(request: Request): ApiError? = when {
        secondFactor && request.code.isNullOrEmpty() && request.assertion == null -> missingCode()

        secondFactor && request.assertion != null ->
            if (request.assertion == ASSERTION) promotionRefusal(request) else wrongCode()

        // The repository trims the code; see DeleteAccountRepositoryTest.
        secondFactor && !unusedCodes.remove(request.code?.trim()) -> wrongCode()

        else -> promotionRefusal(request)
    }

    private fun promotionRefusal(request: Request): ApiError? = when {
        soleAdminOver.isNotEmpty() && soleAdminOver.none { it.id == request.promoteUserId } ->
            ApiError.AccountDeletionRequiresPromotion(soleAdminOver)

        else -> null
    }

    companion object {
        const val OPTIONS = """{"publicKey":{}}"""
        const val ASSERTION = """{"id":"asserted"}"""
        val passkey = WebAuthnCredential("id-phone", "Phone", "2026-09-01T10:00:00Z", null)

        const val PASSWORD = "fake-password"
        const val WRONG_PASSWORD = "fake-wrong-password"

        /** The code on the authenticator app now, and the one after it. */
        const val CODE = "123456"
        const val NEXT_CODE = "654321"

        /** English developer text that must be replaced by a translated text. */
        const val RAW_SERVER_TEXT = "raw server text"

        val alex = UserDirectoryEntry(3, "alex")
        val robin = UserDirectoryEntry(12, "robin")

        private fun refused(
            code: Int,
            reason: String,
            params: Map<String, Any?> = emptyMap(),
            details: Map<String, Any?>? = null
        ) = ApiError.Client(
            code,
            RAW_SERVER_TEXT,
            reason = ErrorReason(reason, params),
            details = details
        )

        fun wrongPassword(): ApiError =
            refused(400, ErrorReasonCode.ACCOUNT_CURRENT_PASSWORD_INCORRECT)

        /** DELETE /account's 400 when the fresh OIDC proof is missing, expired or wrong. */
        fun missingReauthProof(): ApiError = refused(
            400,
            ErrorReasonCode.VALIDATION_MISSING_FIELD,
            mapOf("field" to "oidc_reauth_proof"),
            mapOf("field" to "oidc_reauth_proof")
        )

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
