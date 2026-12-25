package com.mycorrhizal.crm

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
