package com.mycorrhizal.crm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavHostController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull

/**
 * Issue #4031: [navigateToRoot] saves the screens it leaves and later restores them with their
 * ViewModels, which still hold the data of the server profile they were opened on while their
 * actions go to the active one. Each time the active profile changes, this discards every saved
 * stack. A stack is saved under whichever destination is at its bottom, which need not be a
 * drawer destination, so every destination of the graph is cleared.
 *
 * The first non-null id of [profileIds] is the profile the screens already belong to.
 */
internal suspend fun NavHostController.discardSavedStacksOnProfileSwitch(
    profileIds: Flow<String?>
) {
    profileIds.filterNotNull().distinctUntilChanged().drop(1).collect {
        graph.forEach { destination -> clearBackStack(destination.id) }
    }
}

/**
 * An owner that keeps ViewModels in [store] but builds them like the surrounding owner does
 * (so Hilt ViewModels work), for `hiltViewModel(owner)` outside the NavHost.
 */
@Composable
internal fun rememberProfileScopedOwner(store: ViewModelStore): ViewModelStoreOwner {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "no ViewModelStoreOwner" }
    val factories = parent as HasDefaultViewModelProviderFactory
    return remember(parent, store) {
        object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory by factories {
            override val viewModelStore = store
        }
    }
}
