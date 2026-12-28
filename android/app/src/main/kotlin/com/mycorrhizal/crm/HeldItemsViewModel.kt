package com.mycorrhizal.crm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.domain.repository.HeldRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Issues #4316 and #4327: asks whether a changed server address is still the same server. */
@HiltViewModel
class HeldItemsViewModel @Inject constructor(private val heldRepository: HeldRepository) :
    ViewModel() {
    val question: StateFlow<HeldGroup?> = heldRepository.observeQuestion()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun onSameServer() {
        val group = question.value ?: return
        viewModelScope.launch { heldRepository.sameServer(group) }
    }

    fun onNotTheSame() {
        viewModelScope.launch { heldRepository.notTheSame() }
    }
}
