package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.model.network.ContactFlat
import com.mycorrhizal.crm.model.util.ActivityDateRange
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.R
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
import com.mycorrhizal.crm.ui.machineReadableDate

/**
 * M19: per-contact activities list. Gained a search field + from/to-date
 * filters (debounced server-side filters), T17 cursor "load more", delete
 * with confirmation (M17's rule), and participant chips on each card that
 * navigate to the participant contact.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivitiesScreen(
    onBack: () -> Unit,
    onCreateActivity: () -> Unit,
    onEditActivity: (Int) -> Unit,
    onContactClick: (Int) -> Unit,
    viewModel: ActivitiesViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResumed() }
    ActivitiesScreenContent(
        uiState = state,
        onBack = onBack,
        onCreateActivity = onCreateActivity,
        onEditActivity = onEditActivity,
        onContactClick = onContactClick,
        onSearchChange = viewModel::onSearchChange,
        onFromDateChange = viewModel::onFromDateChange,
        onToDateChange = viewModel::onToDateChange,
        onLoadMore = viewModel::loadMore,
        onDelete = viewModel::delete,
        onRefresh = viewModel::load,
        onErrorShown = viewModel::onErrorShown,
        onConflictDismiss = viewModel::onConflictDismissed,
        onConflictLoadLatest = viewModel::onConflictLoadLatest
    )
}

/**
 * Stateless screen content, split out from [ActivitiesScreen] so it's directly
 * testable without a Hilt-backed ViewModel (mirrors `ContactListScreenContent`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivitiesScreenContent(
    uiState: ActivitiesUiState,
    onBack: () -> Unit = {},
    onCreateActivity: () -> Unit = {},
    onEditActivity: (Int) -> Unit = {},
    onContactClick: (Int) -> Unit = {},
    onSearchChange: (String) -> Unit = {},
    onFromDateChange: (String) -> Unit = {},
    onToDateChange: (String) -> Unit = {},
    onLoadMore: () -> Unit = {},
    onDelete: (Int) -> Unit = {},
    onRefresh: () -> Unit = {},
    onErrorShown: () -> Unit = {},
    onConflictDismiss: () -> Unit = {},
    onConflictLoadLatest: () -> Unit = {}
) {
    val state = uiState
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnErrorShown = rememberUpdatedState(onErrorShown)
    var pendingDelete by remember { mutableStateOf<Activity?>(null) }

    val hasFilters =
        state.searchQuery.isNotBlank() || state.fromDate.isNotBlank() || state.toDate.isNotBlank()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.focusRing(shape = CircleShape)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.nav_activities),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = onCreateActivity) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.cd_new_activity)
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            TimelineFilterRow(
                searchQuery = state.searchQuery,
                onSearchChange = onSearchChange,
                fromDate = state.fromDate,
                onFromDateChange = onFromDateChange,
                toDate = state.toDate,
                onToDateChange = onToDateChange,
                searchLabelRes = R.string.activities_search
            )
            Box(modifier = Modifier.fillMaxSize()) {
                RefreshableContent(
                    isRefreshing = state.isLoading && state.activities.isNotEmpty(),
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize()
                ) {
                    val unsent = state.visibleUnsent
                    when {
                        state.activities.isEmpty() && unsent.isNotEmpty() -> UnsentOnlyList(
                            unsent,
                            onItemClick = {},
                            contentPadding = FabListContentPadding,
                            below = when {
                                state.isLoading -> ({ LoadingSkeleton() })

                                state.errorRes != null -> (
                                    {
                                        EmptyState(stringResource(state.errorRes))
                                    }
                                    )

                                state.error != null -> (
                                    {
                                        ErrorState(error = state.error, onRetry = onRefresh)
                                    }
                                    )

                                else -> null
                            }
                        )

                        state.isLoading && state.activities.isEmpty() -> LoadingSkeleton()

                        // The error/errorRes branch must precede the generic empty
                        // branch: the missing-contact-id state sets errorRes with
                        // error == null, so the empty branch used to swallow it and
                        // show "No activities yet" instead of the real cause.
                        state.activities.isEmpty() &&
                            (state.errorRes != null || state.error != null) ->
                            EmptyState(
                                state.errorRes?.let {
                                    stringResource(
                                        it
                                    )
                                } ?: state.error?.localizedMessage().orEmpty()
                            )

                        state.activities.isEmpty() && state.error == null ->
                            EmptyState(
                                title = stringResource(
                                    if (hasFilters) R.string.activities_no_results else R.string.activities_empty
                                ),
                                body = if (hasFilters) {
                                    null
                                } else {
                                    stringResource(
                                        R.string.activities_empty_body
                                    )
                                },
                                actionLabel = if (hasFilters) {
                                    null
                                } else {
                                    stringResource(
                                        R.string.cd_new_activity
                                    )
                                },
                                onAction = if (hasFilters) null else onCreateActivity
                            )

                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = FabListContentPadding
                            ) {
                                unsentGroup(unsent, onItemClick = {})
                                items(state.activities, key = { it.id }) { activity ->
                                    ActivityListItem(
                                        activity = activity,
                                        onClick = { onEditActivity(activity.id) },
                                        onContactClick = onContactClick,
                                        onDelete = { pendingDelete = activity },
                                        isDeleting = state.deletingId == activity.id,
                                        images = state.imagesByActivity[activity.id].orEmpty(),
                                        // Issue #1763: this list is already scoped to one
                                        // contact, so repeating its chip on every row is noise.
                                        showContactChips = false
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

    // When the list is empty the error text is the persistent body content
    // (EmptyState above), so don't toast-and-clear it into a misleading
    // "No activities yet". Only surface a snackbar for errors over a populated list.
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
fun ActivityListItem(
    activity: Activity,
    onClick: () -> Unit,
    onContactClick: (Int) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    isDeleting: Boolean = false,
    images: List<ActivityImage> = emptyList(),
    // Issue #1763: hide the participant chips when the list is already scoped to
    // this contact (the per-contact Activities screen) instead of repeating it.
    showContactChips: Boolean = true
) {
    val dateFormat = LocalDateFormat.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = activity.title.orEmpty(),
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
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.machineReadableDate(activity.date, subtitle)
                )
            }
            val contacts = if (showContactChips) activity.contacts.orEmpty() else emptyList()
            if (contacts.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 6.dp)
                ) {
                    contacts.forEach { contact: ContactFlat ->
                        AssistChip(
                            onClick = { onContactClick(contact.id) },
                            label = { Text(contact.displayName) },
                            modifier = Modifier.focusRing()
                        )
                    }
                }
            }
            if (images.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 6.dp)
                ) {
                    items(images, key = { it.id }) { image ->
                        ImageThumbnail(
                            model = image.thumbnailUrl,
                            contentDescription = stringResource(R.string.activity_images_alt),
                            size = 64.dp,
                            sensitivity = image.sensitivity
                        )
                    }
                }
            }
        }
        // Issue #1763: an explicit pencil, matching preferences/relationships —
        // tapping the row still opens the same edit form.
        IconButton(onClick = onClick, modifier = Modifier.focusRing(shape = CircleShape)) {
            Icon(
                Icons.Outlined.Edit,
                contentDescription = stringResource(R.string.activity_edit)
            )
        }
        IconButton(
            onClick = onDelete,
            enabled = !isDeleting,
            modifier = Modifier.focusRing(shape = CircleShape)
        ) {
            // #205: the row-action label carries the activity's title so TalkBack
            // doesn't read a bare "Delete" on every row.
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
