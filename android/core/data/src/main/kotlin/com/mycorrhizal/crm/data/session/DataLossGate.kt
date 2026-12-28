package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * ADR 0052 (issue #4326): the check every action that wipes the phone goes through. It counts
 * what is at risk when the user taps, holds the action while the dialog is open, and counts
 * again just before running it.
 *
 * Unscoped: each screen gets its own instance. Call it from the main dispatcher.
 */
class DataLossGate @Inject constructor(
    private val sessionManager: SessionManager,
    private val network: NetworkStatus
) {
    private val state = MutableStateFlow<DataLossPrompt?>(null)

    /** The dialog to show, or null. */
    val prompt: StateFlow<DataLossPrompt?> = state.asStateFlow()

    private var held: (suspend (Boolean) -> Unit)? = null
    private var working = false
    private var round = 0

    /**
     * Runs [action] straight away when nothing is at risk, unless [confirmWhenClean] asks for a
     * plain confirmation. Otherwise shows the dialog and keeps [action] until the user confirms.
     * [action] is told whether the user agreed to lose something.
     */
    suspend fun request(confirmWhenClean: Boolean = false, action: suspend (Boolean) -> Unit) {
        if (working || state.value != null) return
        working = true
        try {
            val risk = sessionManager.dataAtRisk()
            if (!risk.any && !confirmWhenClean) action(false) else show(risk, action)
        } finally {
            working = false
        }
    }

    /** Shows the dialog for a risk the caller has already been told about. */
    suspend fun show(risk: DataAtRisk, action: suspend (Boolean) -> Unit) {
        held = action
        state.value = promptFor(risk)
    }

    suspend fun answer(choice: DataLossChoice) {
        when (choice) {
            DataLossChoice.Confirm -> confirm()
            DataLossChoice.SendNow -> sendNow()
            DataLossChoice.Cancel -> cancel()
        }
    }

    fun cancel() {
        held = null
        state.value = null
    }

    private suspend fun confirm() {
        val shown = state.value
        val action = held
        if (shown == null || action == null || shown.sending || working) return
        working = true
        try {
            val now = sessionManager.dataAtRisk()
            // Cancelled or replaced while counting.
            if (state.value?.round != shown.round) return
            if (now.grewFrom(shown.risk)) {
                state.value = promptFor(now)
                return
            }
            cancel()
            action(now.any)
        } finally {
            working = false
        }
    }

    private suspend fun sendNow() {
        val shown = state.value
        if (shown == null || !shown.canSend || shown.sending) return
        state.value = shown.copy(sending = true)
        sessionManager.drainOutbox()
        val now = sessionManager.dataAtRisk()
        if (state.value?.round != shown.round) return
        state.value = promptFor(now)
    }

    private suspend fun promptFor(risk: DataAtRisk) = DataLossPrompt(
        risk = risk,
        // Possible losses are not sent.
        canSend = risk.unsentItems + risk.interactions > 0 &&
            sessionManager.token() != null &&
            network.hasNetwork(),
        round = ++round
    )
}
