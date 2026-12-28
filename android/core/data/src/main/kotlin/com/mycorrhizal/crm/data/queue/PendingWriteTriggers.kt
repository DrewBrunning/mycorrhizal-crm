package com.mycorrhizal.crm.data.queue

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.mycorrhizal.crm.data.session.SessionManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Sends the queue on a completed sign-in and when the app comes to the foreground. */
@Singleton
class PendingWriteTriggers @VisibleForTesting constructor(
    private val sessionManager: SessionManager,
    private val sender: PendingWriteSender,
    private val scope: CoroutineScope
) {
    @Inject
    constructor(sessionManager: SessionManager, sender: PendingWriteSender) :
        this(sessionManager, sender, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    /** Call once per process. */
    fun start() {
        scope.launch {
            sessionManager.observeSession()
                .map { Triple(it.isLoggedIn, it.userId, it.serverUrl) }
                .distinctUntilChanged()
                .filter { (loggedIn, _, _) -> loggedIn }
                .collect { send() }
        }
    }

    fun onForeground() = send()

    private fun send() {
        scope.launch {
            runCatching { sender.drainQueue() }.onFailure {
                if (it is CancellationException) throw it
                Log.w("PendingWriteTriggers", "The pass failed: ${it.javaClass.name}")
            }
        }
    }
}
