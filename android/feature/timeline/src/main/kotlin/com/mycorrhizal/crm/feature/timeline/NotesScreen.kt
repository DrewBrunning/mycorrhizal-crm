package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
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
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteImage
import com.mycorrhizal.crm.model.util.DateFieldMode
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.DateField
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.SavedDataBanner
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.WriteConflictDialog
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.machineReadableDate
import com.mycorrhizal.crm.ui.markdown.MarkdownText

/**
 * M19: per-contact notes list. Gained a search field + from/to-date filters
 * (debounced server-side filters), T17 cursor "load more", and delete with
 * confirmation (M17's rule) — the note edit form stays for content/date and
 * the new contact reassignment picker.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(
    onBack: () -> Unit,
    onCreateNote: () -> Unit,
    onEditNote: (Int) -> Unit,
    viewModel: NotesViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResumed() }
    NotesScreenContent(
        uiState = state,
        onBack = onBack,
        onCreateNote = onCreateNote,
        onEditNote = onEditNote,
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
 * Stateless screen content, split out from [NotesScreen] so it's directly
 * testable without a Hilt-backed ViewModel (mirrors `ContactListScreenContent`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreenContent(
    uiState: NotesUiState,
    onBack: () -> Unit = {},
    onCreateNote: () -> Unit = {},
    onEditNote: (Int) -> Unit = {},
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
    var pendingDelete by remember { mutableStateOf<Note?>(null) }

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
                        stringResource(R.string.nav_notes),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = onCreateNote) {
                Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.cd_new_note))
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.showingSavedData) {
                SavedDataBanner(onRetry = onRefresh, lastSyncedAt = state.lastSyncedAt)
            }
            TimelineFilterRow(
                searchQuery = state.searchQuery,
                onSearchChange = onSearchChange,
                fromDate = state.fromDate,
                onFromDateChange = onFromDateChange,
                toDate = state.toDate,
                onToDateChange = onToDateChange,
                searchLabelRes = R.string.notes_search
            )
            Box(modifier = Modifier.fillMaxSize()) {
                RefreshableContent(
                    isRefreshing = state.isLoading && state.notes.isNotEmpty(),
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize()
                ) {
                    val unsent = state.visibleUnsent
                    when {
                        state.notes.isEmpty() && unsent.isNotEmpty() -> UnsentOnlyList(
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

                        state.isLoading && state.notes.isEmpty() -> LoadingSkeleton()

                        // The error/errorRes branch must precede the generic empty
                        // branch: the missing-contact-id state sets errorRes with
                        // error == null, so the empty branch used to swallow it and
                        // show "No notes yet" instead of the real cause.
                        // A load error is retryable; the missing-id state is not (retrying
                        // cannot supply an id), so it stays a plain message.
                        state.notes.isEmpty() && state.errorRes != null ->
                            EmptyState(stringResource(state.errorRes))

                        state.notes.isEmpty() && state.error != null ->
                            ErrorState(error = state.error, onRetry = onRefresh)

                        state.notes.isEmpty() && state.error == null ->
                            EmptyState(
                                title = stringResource(
                                    if (hasFilters) R.string.notes_no_results else R.string.notes_empty
                                ),
                                body = if (hasFilters) {
                                    null
                                } else {
                                    stringResource(
                                        R.string.notes_empty_body
                                    )
                                },
                                actionLabel = if (hasFilters) {
                                    null
                                } else {
                                    stringResource(
                                        R.string.cd_new_note
                                    )
                                },
                                onAction = if (hasFilters) null else onCreateNote
                            )

                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = FabListContentPadding
                            ) {
                                unsentGroup(unsent, onItemClick = {})
                                items(state.notes, key = { it.id }) { note ->
                                    NoteListItem(
                                        note = note,
                                        onClick = { onEditNote(note.id) },
                                        onDelete = { pendingDelete = note },
                                        isDeleting = state.deletingId == note.id,
                                        images = state.imagesByNote[note.id].orEmpty()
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

    pendingDelete?.let { note ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.notes_delete_title)) },
            text = {
                Text(
                    stringResource(R.string.notes_delete_confirm, note.content.orEmpty().take(80))
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(note.id)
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
    // "No notes yet". Only surface a snackbar for errors over a populated list.
    if (state.conflict) {
        WriteConflictDialog(
            onLoadLatest = onConflictLoadLatest,
            onKeep = onConflictDismiss,
            messageRes = R.string.conflict_message_delete,
            keepLabelRes = R.string.conflict_dismiss
        )
    }

    val listError = state.error?.localizedMessage()
    if (listError != null && state.notes.isNotEmpty()) {
        LaunchedEffect(listError) {
            snackbarHostState.showErrorSnackbar(listError)
            currentOnErrorShown.value()
        }
    }
}

/** Search + from/to-date filter row shared by the notes and activities lists. */
@Composable
fun TimelineFilterRow(
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    fromDate: String,
    onFromDateChange: (String) -> Unit,
    toDate: String,
    onToDateChange: (String) -> Unit,
    searchLabelRes: Int,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        ThemedOutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            label = { Text(stringResource(searchLabelRes)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            DateField(
                value = fromDate,
                onValueChange = onFromDateChange,
                label = stringResource(R.string.timeline_from_date),
                mode = DateFieldMode.DATE_ONLY,
                allowClear = true,
                testTag = "timeline-from-date",
                modifier = Modifier.weight(1f)
            )
            DateField(
                value = toDate,
                onValueChange = onToDateChange,
                label = stringResource(R.string.timeline_to_date),
                mode = DateFieldMode.DATE_ONLY,
                allowClear = true,
                testTag = "timeline-to-date",
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp)
            )
        }
    }
}

@Composable
fun NoteListItem(
    note: Note,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    isDeleting: Boolean = false,
    images: List<NoteImage> = emptyList()
) {
    val dateFormat = LocalDateFormat.current
    androidx.compose.material3.ListItem(
        headlineContent = {
            MarkdownText(
                source = note.content.orEmpty(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        supportingContent = {
            Column {
                note.date?.let {
                    DateFormat.formatTimestamp(
                        it,
                        dateFormat
                    )
                }?.takeIf { it.isNotBlank() }?.let { date ->
                    Text(
                        text = date,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.machineReadableDate(note.date, date)
                    )
                }
                NoteImageRow(images, modifier = Modifier.padding(top = 6.dp))
            }
        },
        trailingContent = {
            IconButton(
                onClick = onDelete,
                enabled = !isDeleting,
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                // #205: the row-action label carries the note's content so
                // TalkBack doesn't read a bare "Delete" on every row.
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = stringResource(
                        R.string.notes_delete_named,
                        note.content.orEmpty()
                    )
                )
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClick = onClick)
    )
}
