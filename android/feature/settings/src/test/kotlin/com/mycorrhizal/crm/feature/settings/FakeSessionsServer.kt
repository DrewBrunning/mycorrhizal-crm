package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.SessionsRepository
import com.mycorrhizal.crm.model.network.SessionInfo
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred

/**
 * Issue #3896: one account's sessions, answering like the server (session_controller.go in
 * backend/controllers): a revoked session leaves the list, an unknown id is a 404, and once this
 * device's own session is revoked every further request is a 401.
 */
internal class FakeSessionsServer(vararg sessions: SessionInfo) : SessionsRepository {

    var sessions: List<SessionInfo> = sessions.toList()

    /** Every call in order: "list", "revoke <id>", "revokeOthers" and the app's own "logout". */
    val calls = mutableListOf<String>()

    var listError: ApiError? = null
    var revokeError: ApiError? = null
    var revokeOthersError: ApiError? = null

    /** The count the server answers, when it is not the number of rows on screen. */
    var revokedCount: Int? = null

    /** The revoke takes effect, but its answer is lost on the way back. */
    var loseRevokeResponse = false

    /** While set, the call waits for it after it is recorded. */
    var listGate: CompletableDeferred<Unit>? = null
    var revokeGate: CompletableDeferred<Unit>? = null
    var revokeOthersGate: CompletableDeferred<Unit>? = null
    var logoutGate: CompletableDeferred<Unit>? = null

    private var signedOut = false

    /** `logout()` is what Settings > Log out calls; anything else on it fails the test. */
    val authRepository = mockk<AuthRepository> {
        coEvery { logout() } coAnswers {
            calls += "logout"
            logoutGate?.await()
        }
    }

    /** What signing out would delete from this phone. */
    var risk = DataAtRisk(0, 0, 0)

    val sessionManager = mockk<SessionManager> {
        coEvery { dataAtRisk() } answers { risk }
        coEvery { token() } returns null
    }

    fun viewModel() = SessionsViewModel(
        this,
        authRepository,
        DataLossGate(sessionManager, NetworkStatus { false })
    )

    fun count(call: String) = calls.count { it == call }

    override suspend fun list(): Result<List<SessionInfo>> {
        calls += "list"
        // What the server read when the request reached it, however late the answer arrives.
        val snapshot = sessions
        val gate = listGate
        gate?.await()
        return answer(listError) { snapshot }
    }

    override suspend fun revoke(id: String): Result<Unit> {
        calls += "revoke $id"
        revokeGate?.await()
        val target = sessions.firstOrNull { it.id == id }
        val result = answer(revokeError ?: if (target == null) notFound() else null) {
            sessions = sessions - target!!
            if (target.current) signedOut = true
        }
        return lost(result)
    }

    override suspend fun revokeOthers(): Result<Int> {
        calls += "revokeOthers"
        revokeOthersGate?.await()
        val result = answer(revokeOthersError) {
            val others = sessions.count { !it.current }
            sessions = sessions.filter { it.current }
            revokedCount ?: others
        }
        return lost(result)
    }

    private fun <T> lost(result: Result<T>): Result<T> =
        if (loseRevokeResponse && result.isSuccess) Result.failure(noConnection()) else result

    private fun <T> answer(error: ApiError?, value: () -> T): Result<T> {
        val failure = if (signedOut) ApiError.Client(401, "session revoked") else error
        return if (failure != null) Result.failure(failure) else Result.success(value())
    }

    companion object {
        /** English developer text that must never reach the screen. */
        const val RAW_SERVER_TEXT = "raw server text"

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun serverError(): ApiError = ApiError.Server(500, RAW_SERVER_TEXT)

        fun notFound(): ApiError = ApiError.Client(404, RAW_SERVER_TEXT)

        /*
         * Whether a row shows the raw user agent or web's short description of it is open, so these
         * user agents are the same in both: web describes "Linux" as "Linux".
         */
        val thisDevice = SessionInfo(
            id = "sid-this",
            createdAt = "2026-11-02T08:15:00Z",
            lastSeenAt = "2026-12-22T19:05:42Z",
            expiresAt = "2027-01-05T03:30:00Z",
            userAgent = "Android",
            ip = "203.0.113.4",
            current = true
        )
        val laptop = SessionInfo(
            id = "sid-laptop",
            createdAt = "2026-11-03T08:15:00Z",
            lastSeenAt = "2026-12-20T10:07:00Z",
            expiresAt = "2027-01-09T16:45:00Z",
            userAgent = "Linux",
            ip = "198.51.100.9"
        )
        val desktop = SessionInfo(
            id = "sid-desktop",
            createdAt = "2026-11-04T08:15:00Z",
            lastSeenAt = "2026-12-19T12:00:00Z",
            expiresAt = "2027-01-10T12:00:00Z",
            userAgent = "Windows",
            ip = "192.0.2.77"
        )
    }
}
