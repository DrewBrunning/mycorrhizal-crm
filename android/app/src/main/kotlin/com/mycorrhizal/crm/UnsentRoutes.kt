package com.mycorrhizal.crm

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.domain.repository.LostKind
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.feature.timeline.UnsentScreen
import com.mycorrhizal.crm.feature.timeline.UnsentSheetViewModel
import com.mycorrhizal.crm.feature.timeline.UnsentViewModel

/** The note or activity form for an unsent item (ADR 0052). Contact 0 is no contact. */
internal fun unsentEditRoute(item: UnsentItem): String {
    val contactId = item.contacts.firstOrNull()?.id ?: 0
    val form = if (item.kind == UnsentKind.NOTE) "notes" else "activities"
    return "contacts/$contactId/$form/new?queuedId=${item.localId}"
}

/**
 * "Save again" (ADR 0052): the create form prefilled from a lost entry. A call or message is
 * saved as an activity.
 */
internal fun recoveryRoute(item: LostItem): String {
    val contactId = item.contacts.firstOrNull()?.id ?: 0
    val form = if (item.kind == LostKind.NOTE) "notes" else "activities"
    return "contacts/$contactId/$form/new?recoveryId=${item.id}"
}

internal const val UNSENT_ROUTE = "data/unsent"

/** Unsent items and Possible losses, opened from the Data destination. */
internal fun NavGraphBuilder.unsentDestination(
    navController: NavController,
    model: @Composable () -> UnsentViewModel = { hiltViewModel() },
    sheetModel: @Composable () -> UnsentSheetViewModel = { hiltViewModel() }
) {
    composable(UNSENT_ROUTE) {
        UnsentScreen(
            viewModel = model(),
            sheetModel = sheetModel,
            onBack = { navController.popBackStack() },
            onEditUnsent = { navController.navigate(unsentEditRoute(it)) },
            onOpenContact = { navController.navigate("contacts/$it") },
            onSaveAgain = { navController.navigate(recoveryRoute(it)) }
        )
    }
}

internal fun queuedIdArgument(): NamedNavArgument = optionalArgument("queuedId")

internal fun recoveryIdArgument(): NamedNavArgument = optionalArgument("recoveryId")

private fun optionalArgument(name: String): NamedNavArgument = navArgument(name) {
    type = NavType.StringType
    nullable = true
    defaultValue = null
}
