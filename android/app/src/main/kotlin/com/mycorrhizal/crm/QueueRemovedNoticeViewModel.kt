package com.mycorrhizal.crm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.queue.QueueRemovedNotice
import com.mycorrhizal.crm.data.queue.QueueRemovedNoticeStore
import com.mycorrhizal.crm.data.session.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** ADR 0052: the notice kept for whoever is signed in now, or null. */
@HiltViewModel
class QueueRemovedNoticeViewModel @Inject constructor(
    sessionManager: SessionManager,
    private val notices: QueueRemovedNoticeStore
) : ViewModel() {
    val notice: StateFlow<QueueRemovedNotice?> = combine(
        sessionManager.observeSession(),
        sessionManager.observeActiveProfile(),
        notices.notices
    ) { _, _, all ->
        val ownerKey = sessionManager.queueOwner()?.ownerKey
        all.firstOrNull { it.ownerKey == ownerKey }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun onShown(ownerKey: String) {
        viewModelScope.launch { notices.delete(ownerKey) }
    }
}
