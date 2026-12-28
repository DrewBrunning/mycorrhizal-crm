package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** How one action ended; the sheet closes on either. */
enum class UnsentSheetResult {
    DONE,

    /** The item changed meanwhile, so nothing was done. */
    CHANGED,

    /** It is held for editing: open the form. */
    EDIT
}

data class UnsentSheetState(
    /** Null while the server is being checked. */
    val match: MatchResult? = null,
    val result: UnsentSheetResult? = null
)

/** ADR 0052: the actions of the sheet for one unsent item. */
@HiltViewModel
class UnsentSheetViewModel @Inject constructor(private val repository: UnsentRepository) :
    ViewModel() {

    private val _state = MutableStateFlow(UnsentSheetState())
    val state: StateFlow<UnsentSheetState> = _state.asStateFlow()

    private var matchJob: Job? = null
    private var acting = false

    /** Which sheet is open, so a late answer for an earlier one is dropped. */
    private var sheet = 0

    /** A fresh sheet for [localId]; [needsReview] items are looked up on the server. */
    fun open(localId: String, needsReview: Boolean) {
        sheet++
        matchJob?.cancel()
        acting = false
        _state.value = UnsentSheetState()
        if (needsReview) {
            matchJob = viewModelScope.launch {
                val match = repository.findMatch(localId)
                _state.update { it.copy(match = match) }
            }
        }
    }

    fun edit(localId: String) = act(UnsentSheetResult.EDIT) {
        repository.beginEdit(localId) != null
    }

    fun tryAgain(localId: String) = act { repository.tryAgain(localId) }

    fun sendAgain(localId: String) = act { repository.sendAgain(localId) }

    fun discard(localId: String) = act { repository.discard(localId) }

    fun onResultShown() = _state.update { it.copy(result = null) }

    private fun act(
        success: UnsentSheetResult = UnsentSheetResult.DONE,
        run: suspend () -> Boolean
    ) {
        // A second tap while the first is running does nothing.
        if (acting) return
        acting = true
        val opened = sheet
        viewModelScope.launch {
            val result = if (run()) success else UnsentSheetResult.CHANGED
            if (opened == sheet) _state.update { it.copy(result = result) }
        }
    }
}
