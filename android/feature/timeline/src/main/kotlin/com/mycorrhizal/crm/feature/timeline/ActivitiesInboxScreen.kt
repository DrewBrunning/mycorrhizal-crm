package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.model.network.ContactFlat
import com.mycorrhizal.crm.model.util.ActivityDateRange
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.WriteConflictDialog
import com.mycorrhizal.crm.ui.components.activityTypeLabel
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar

/**
 * M9 item 1: the "Activities" drawer entry — every activity across every contact (matching web's
 * `ActivitiesPage.tsx`), reachable from the drawer instead of the old `PlaceholderScreen` stub.
 * Read + tap-to-edit-existing only, same reasoning as [NotesInboxScreen] (no wired create-without-
 * a-contact endpoint yet): [onActivityClick] reuses the existing per-contact edit route with
 * contact id `0` (never a real id) — editing hydrates its participant list straight from the
 * loaded activity, so the route's own contact id is never read for that path.
 */
@Composable
fun ActivitiesInboxScreen(
    onActivityClick: (Int) -> Unit,
    onContactClick: (Int) -> Unit,
    // Issue #150: null hides the hamburger — there is no drawer at Expanded.
    onMenuClick: (() -> Unit)? = {},
    // Issue #160: "Log from location history" (GeoPulse). Null hides it — embedded/local profiles
    // omit the GeoPulse routes entirely.
    onLogFromLocation: (() -> Unit)? = null,
    onCreateActivity: () -> Unit = {},
    onEditUnsent: (UnsentItem) -> Unit = {},
    viewModel: ActivitiesInboxViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    UnsentSheetHost(onEdit = onEditUnsent) { onUnsentClick ->
        ActivitiesInboxScreenContent(
            uiState = state,
            onMenuClick = onMenuClick,
            onActivityClick = onActivityClick,
            onContactClick = onContactClick,
            onLogFromLocation = onLogFromLocation,
            onCreateActivity = onCreateActivity,
            onLoadMore = viewModel::loadMore,
            onDelete = viewModel::delete,
            onRefresh = viewModel::load,
            onErrorShown = viewModel::onErrorShown,
            onConflictDismiss = viewModel::onConflictDismissed,
            onConflictLoadLatest = viewModel::onConflictLoadLatest,
            onUnsentClick = onUnsentClick
        )
    }
}

/**
 * Stateless screen content, split out from [ActivitiesInboxScreen] so it's directly testable
 * without a Hilt-backed ViewModel (mirrors `ContactListScreenContent`'s split in
 * `ContactListScreen.kt`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivitiesInboxScreenContent(
    uiState: ActivitiesInboxUiState,
    // Issue #150: see ActivitiesInboxScreen — null hides the hamburger.
    onMenuClick: (() -> Unit)? = {},
    onActivityClick: (Int) -> Unit = {},
    onContactClick: (Int) -> Unit = {},
    onLogFromLocation: (() -> Unit)? = null,
    onCreateActivity: () -> Unit = {},
    onLoadMore: () -> Unit = {},
    onDelete: (Int) -> Unit = {},
    onRefresh: () -> Unit = {},
    onErrorShown: () -> Unit = {},
    onConflictDismiss: () -> Unit = {},
    onConflictLoadLatest: () -> Unit = {},
    onUnsentClick: (UnsentItem) -> Unit = {}
) {
    val state = uiState
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnErrorShown = rememberUpdatedState(onErrorShown)
    var pendingDelete by remember { mutableStateOf<Activity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    onMenuClick?.let { onMenu ->
                        AccessibleIconButton(onClick = onMenu) {
                            Icon(
                                Icons.Outlined.Menu,
                                contentDescription = stringResource(R.string.cd_menu)
                            )
                        }
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.nav_activities),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                actions = {
                    // Issue #2205: also requires a stored GeoPulse connection.
                    onLogFromLocation?.takeIf { state.geoPulseConfigured }?.let { onLog ->
                        AccessibleIconButton(onClick = onLog) {
                            Icon(
                                Icons.Outlined.LocationOn,
                                contentDescription = stringResource(R.string.geopulse_entry_point)
                            )
                        }
                    }
                },
                colors = brandTopAppBarColors()
            )
        },
        // Issue #3831: create an activity from the all-activities page.
        floatingActionButton = {
            BrandFab(
                onClick = onCreateActivity,
                modifier = Modifier.testTag("activities-inbox-add")
            ) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.cd_new_activity)
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Text(
                text = stringResource(R.string.activities_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            RefreshableContent(
                isRefreshing = state.isLoading && state.activities.isNotEmpty(),
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxWidth().weight(1f)
            ) {
                when {
                    state.activities.isEmpty() && state.unsent.isNotEmpty() -> UnsentOnlyList(
                        state.unsent,
                        onItemClick = onUnsentClick,
                        showContacts = true,
                        contentPadding = FabListContentPadding,
                        isLoading = state.isLoading,
                        error = state.error,
                        onRetry = onRefresh
                    )

                    state.isLoading && state.activities.isEmpty() ->
                        LoadingSkeleton(modifier = Modifier.testTag("activities-inbox-loading"))

                    state.activities.isEmpty() && state.error == null ->
                        EmptyState(
                            title = stringResource(R.string.activities_empty),
                            actionLabel = stringResource(R.string.cd_new_activity),
                            onAction = onCreateActivity
                        )

                    state.activities.isEmpty() && state.error != null ->
                        EmptyState(state.error.localizedMessage())

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().testTag("activities-inbox-list"),
                            contentPadding = FabListContentPadding
                        ) {
                            unsentGroup(
                                state.unsent,
                                onItemClick = onUnsentClick,
                                showContacts = true
                            )
                            items(state.activities, key = { it.id }) { activity ->
                                InboxActivityRow(
                                    activity = activity,
                                    images = state.imagesByActivity[activity.id].orEmpty(),
                                    onClick = { onActivityClick(activity.id) },
                                    onContactClick = onContactClick,
                                    onDelete = { pendingDelete = activity },
                                    isDeleting = state.deletingId == activity.id
                                )
                            }
                            if (!state.nextCursor.isNullOrEmpty()) {
                                item {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Button(
                                            onClick = onLoadMore,
                                            enabled = !state.isLoadingMore,
                                            modifier = Modifier.buttonFocusRing()
                                        ) {
                                            Text(stringResource(R.string.action_load_more))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { activity ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.activities_delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.activities_delete_confirm,
                        activity.title.orEmpty().take(80)
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(activity.id)
                        pendingDelete = null
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (state.conflict) {
        WriteConflictDialog(
            onLoadLatest = onConflictLoadLatest,
            onKeep = onConflictDismiss,
            messageRes = R.string.conflict_message_delete,
            keepLabelRes = R.string.conflict_dismiss
        )
    }

    val listError = state.error?.localizedMessage()
    if (listError != null && state.activities.isNotEmpty()) {
        LaunchedEffect(listError) {
            snackbarHostState.showErrorSnackbar(listError)
            currentOnErrorShown.value()
        }
    }
}

@Composable
private fun InboxActivityRow(
    activity: Activity,
    images: List<ActivityImage>,
    onClick: () -> Unit,
    onContactClick: (Int) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    isDeleting: Boolean = false
) {
    val dateFormat = LocalDateFormat.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                activity.title.orEmpty(),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = listOfNotNull(
                activity.type?.takeIf { it.isNotBlank() }?.let { activityTypeLabel(it) },
                activity.location?.takeIf { it.isNotBlank() },
                // Issue #2006: a multi-day activity shows its range, else the start day.
                activity.date?.let {
                    ActivityDateRange.format(it, activity.endDate, dateFormat)
                }?.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val contacts = activity.contacts.orEmpty()
            if (contacts.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 6.dp)
                ) {
                    contacts.forEach { contact: ContactFlat ->
                        AssistChip(
                            onClick = { onContactClick(contact.id) },
                            label = { Text(contact.displayName) },
                            // #214: AssistChip's default height (32dp) is below the 48dp touch
                            // target minimum (WCAG 2.5.8) — the semantics node's reported size
                            // is the chip's own measured bounds, so (unlike a real device's
                            // separate touch-dispatch expansion) only a real height constraint
                            // changes what accessibility services see; minimumInteractiveComponentSize
                            // reserves layout space only, it does not change reported bounds.
                            modifier = Modifier.heightIn(min = 48.dp).focusRing()
                        )
                    }
                }
            }
            // v1.6.0: the row's photos, as on web's /activities page.
            ActivityImageRow(images, modifier = Modifier.padding(top = 6.dp))
        }
        AccessibleIconButton(onClick = onDelete, enabled = !isDeleting) {
            Icon(
                Icons.Outlined.Delete,
                contentDescription = stringResource(
                    R.string.activities_delete_named,
                    activity.title.orEmpty()
                )
            )
        }
    }
}
