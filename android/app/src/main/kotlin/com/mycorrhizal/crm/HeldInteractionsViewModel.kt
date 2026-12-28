package com.mycorrhizal.crm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.HeldInteractions
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Issue #4316: asks whether a changed server address is still the same server. */
@HiltViewModel
class HeldInteractionsViewModel @Inject constructor(private val sessionManager: SessionManager) :
    ViewModel() {
    val held: StateFlow<HeldInteractions?> = sessionManager.observeHeldInteractions()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun onSameServer() {
        viewModelScope.launch { sessionManager.resolveHeldInteractions(true) }
    }

    fun onDiscard() {
        viewModelScope.launch { sessionManager.resolveHeldInteractions(false) }
    }

    fun onLater() {
        viewModelScope.launch { sessionManager.dismissHeldInteractions() }
    }
}
