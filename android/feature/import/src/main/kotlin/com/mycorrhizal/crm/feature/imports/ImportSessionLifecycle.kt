package com.mycorrhizal.crm.feature.imports

import com.mycorrhizal.crm.network.mayHaveBeenApplied
import com.mycorrhizal.crm.network.toApiError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The server-session lifecycle every source import shares (issues #4211, #4212): a session the
 * user abandons is cancelled however the screen is left, and a confirmed import never is.
 *
 * The CSV / VCF / records imports, which have no connect or polling phase, use
 * [ImportSessionCanceller].
 *
 * [scope] is the ViewModel's `viewModelScope`; [cancelRequest] is the source's cancel call.
 */
internal class ImportSessionLifecycle(
    private val scope: CoroutineScope,
    private val cancelRequest: suspend (sessionId: String) -> Unit
) {
    /**
     * True once a confirm was accepted, or failed in a way that may still have reached the
     * server. From then on leaving must not cancel: while `importing` a cancel rolls the
     * confirmed import back, and during `importing_photos` it drops the session mid download.
     */
    private var importConfirmed = false

    /** True while the confirm request is on the wire; the server may already be importing. */
    private var confirmInFlight = false

    private val discarded = mutableSetOf<String>()

    /**
     * Runs the request that creates a session. Leaving the screen does not abort it, so the
     * session cannot be left behind unknown. Returns null when the screen was left meanwhile,
     * after cancelling the new session; the caller then stops.
     */
    suspend fun <T> open(sessionId: (T) -> String, request: suspend () -> Result<T>): Result<T>? {
        val result = withContext(NonCancellable) { request() }
        if (currentCoroutineContext().isActive) return result
        result.getOrNull()?.let { discard(sessionId(it)) }
        return null
    }

    /**
     * Runs the confirm request to completion even if the screen is left. Returns null when it
     * was left meanwhile; a session whose confirm was refused is then cancelled.
     */
    suspend fun <T> confirm(sessionId: String, request: suspend () -> Result<T>): Result<T>? {
        confirmInFlight = true
        val result = try {
            withContext(NonCancellable) { request() }
        } finally {
            confirmInFlight = false
        }
        val failure = result.exceptionOrNull()?.toApiError()
        if (failure == null || failure.mayHaveBeenApplied()) importConfirmed = true
        if (currentCoroutineContext().isActive) return result
        if (!importConfirmed) discard(sessionId)
        return null
    }

    /** The server reported that the confirmed import failed, so it is no longer running. */
    fun importFailed() {
        importConfirmed = false
    }

    /** The user left: drop [sessionId] unless its import is, or may be, running or done. */
    fun cancel(sessionId: String?) {
        if (sessionId == null || importConfirmed || confirmInFlight) return
        discard(sessionId)
    }

    /**
     * Cancels a session nobody will use, once. Fire-and-forget, and it outlives the ViewModel:
     * by the time `onCleared` runs `viewModelScope` is already cancelled, which would abort the
     * HTTP call.
     */
    // ATOMIC (a delicate API) so the cancel still starts when the scope is already
    // cancelled, e.g. from onCleared(); the call itself then runs NonCancellable.
    @OptIn(DelicateCoroutinesApi::class)
    fun discard(sessionId: String) {
        if (!discarded.add(sessionId)) return
        scope.launch(start = CoroutineStart.ATOMIC) {
            withContext(NonCancellable) { cancelRequest(sessionId) }
        }
    }
}
