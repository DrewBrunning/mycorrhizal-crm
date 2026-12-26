package com.mycorrhizal.crm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.session.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Issue #4031: the active server profile, for the main nav tree (which owns the NavController),
 * and (issue #4040) what must outlive that tree while the lock screen replaces it.
 */
@HiltViewModel
class ActiveProfileViewModel @Inject constructor(sessionManager: SessionManager) : ViewModel() {
    val profileIds: Flow<String?> = sessionManager.observeActiveProfile().map { it?.id }

    /**
     * Holds the ViewModels of panes outside the NavHost, which clearing saved back stacks does
     * not reach. Replaced, and the old one cleared, when the active profile changes. It lives
     * here, activity scoped, so a switch counts even while no pane is shown.
     */
    var paneStore by mutableStateOf(ViewModelStore())
        private set

    /** Holds the NavHost's ViewModels, so that discarding the main tree can clear them. */
    var navStore by mutableStateOf(ViewModelStore())
        private set

    /** Counts discards of the main tree; [RetainedMainTree] keys its saved state by it. */
    var generation by mutableIntStateOf(0)
        private set

    private var mainTreeShown = false

    init {
        viewModelScope.launch {
            profileIds.filterNotNull().distinctUntilChanged().drop(1).collect {
                // A shown tree keeps its current screen (issue #4031); a hidden one, behind
                // the lock screen, must not come back under another server.
                if (mainTreeShown) replacePaneStore() else discardMainTree()
            }
        }
    }

    fun onMainTreeShown(shown: Boolean) {
        mainTreeShown = shown
    }

    /** Forgets the screens, saved input and ViewModels of the main tree. */
    fun discardMainTree() {
        val previous = navStore
        navStore = ViewModelStore()
        previous.clear()
        replacePaneStore()
        generation++
    }

    private fun replacePaneStore() {
        val previous = paneStore
        paneStore = ViewModelStore()
        previous.clear()
    }

    override fun onCleared() {
        paneStore.clear()
        navStore.clear()
    }
}
