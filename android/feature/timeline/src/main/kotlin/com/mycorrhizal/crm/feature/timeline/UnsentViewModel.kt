package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.Losses
import com.mycorrhizal.crm.domain.repository.RecoveryRepository
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class UnsentUiState(
    val items: List<UnsentItem> = emptyList(),
    val losses: Losses = Losses(),
    /** False when the unsent items cannot be opened. */
    val available: Boolean = true
)

/** ADR 0052: everything not sent and everything that may have been lost. */
@HiltViewModel
class UnsentViewModel @Inject constructor(
    unsentRepository: UnsentRepository,
    private val recoveryRepository: RecoveryRepository
) : ViewModel() {

    /** Null until first read. */
    val state: StateFlow<UnsentUiState?> = combine(
        unsentRepository.observeItems(),
        recoveryRepository.observeLosses(),
        recoveryRepository.observeSummary()
    ) { items, losses, summary ->
        UnsentUiState(items, losses, summary?.available != false)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    fun markSeen() = change { markSeen() }

    fun remove(id: String) = change { remove(id) }

    fun removeAll() = change { removeAll() }

    fun retryOpen() = change { retryOpen() }

    fun deleteUnreadable() = change {
        try {
            deleteUnreadable()
        } catch (_: IOException) {
            // The file is still there, and the screen still says it cannot be opened.
        }
    }

    private fun change(block: suspend RecoveryRepository.() -> Unit) {
        viewModelScope.launch { recoveryRepository.block() }
    }
}
