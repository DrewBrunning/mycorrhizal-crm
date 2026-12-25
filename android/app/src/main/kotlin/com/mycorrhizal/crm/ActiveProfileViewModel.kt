package com.mycorrhizal.crm

import androidx.lifecycle.ViewModel
import com.mycorrhizal.crm.data.session.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Issue #4031: the active server profile's id, for the main nav tree (which owns the NavController). */
@HiltViewModel
class ActiveProfileViewModel @Inject constructor(sessionManager: SessionManager) : ViewModel() {
    val profileIds: Flow<String?> = sessionManager.observeActiveProfile().map { it?.id }
}
