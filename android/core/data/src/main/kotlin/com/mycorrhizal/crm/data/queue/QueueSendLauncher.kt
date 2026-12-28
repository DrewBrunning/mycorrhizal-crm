package com.mycorrhizal.crm.data.queue

import android.util.Log
import androidx.annotation.VisibleForTesting
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** Sends one row for a screen. The send outlives the caller, so leaving never cancels it. */
@Singleton
class QueueSendLauncher @VisibleForTesting constructor(
    private val sender: PendingWriteSender,
    private val network: NetworkStatus,
    private val scheduler: PendingWriteScheduler,
    private val scope: CoroutineScope
) {
    @Inject
    constructor(
        sender: PendingWriteSender,
        network: NetworkStatus,
        scheduler: PendingWriteScheduler
    ) : this(sender, network, scheduler, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    /**
     * The answer, or null when there is none yet: with no network nothing is attempted, and
     * after five seconds the attempt goes on without the caller.
     */
    suspend fun sendAndWait(localId: String): SendResult? = await(send(localId))

    /** [sendAndWait] for an attempt already started by [send]. */
    suspend fun await(attempt: Deferred<SendResult>?): SendResult? {
        if (attempt == null) return null
        val result = withTimeoutOrNull(SEND_WAIT_MILLIS) { attempt.await() }
        // Still running: ask now, in case the process does not live to see it end.
        if (result == null) scheduler.scheduleSend()
        return result
    }

    /** Null, with a send scheduled, when there is no network. */
    fun send(localId: String): Deferred<SendResult>? {
        if (!network.hasNetwork()) {
            scheduler.scheduleSend()
            return null
        }
        return scope.async {
            val result = runCatching { sender.sendNow(localId) }
                .getOrElse { failed ->
                    if (failed is CancellationException) throw failed
                    Log.w(TAG, "$localId: ${failed.javaClass.name}")
                    SendResult.Kept()
                }
            if (result is SendResult.Kept) scheduler.scheduleSend()
            result
        }
    }

    private companion object {
        const val TAG = "QueueSendLauncher"
        const val SEND_WAIT_MILLIS = 5_000L
    }
}
