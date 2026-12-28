package com.mycorrhizal.crm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.RecoveryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** ADR 0052: the count badged on the Data destination. */
@HiltViewModel
class UnsentBadgeViewModel @Inject constructor(recoveryRepository: RecoveryRepository) :
    ViewModel() {
    val count: StateFlow<Int> = recoveryRepository.observeSummary()
        .map { it?.badge ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), 0)
}
