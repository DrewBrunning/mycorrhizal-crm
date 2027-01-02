package com.mycorrhizal.crm.feature.contacts.entities

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.Entity
import com.mycorrhizal.crm.model.network.EntityCore
import com.mycorrhizal.crm.model.network.EntityKind
import com.mycorrhizal.crm.model.network.EntitySensitivity
import com.mycorrhizal.crm.model.network.EntitySuggestionEntity
import com.mycorrhizal.crm.model.network.EntitySuggestionPair
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.AppCard
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

/**
 * Issue #2302: the entity list (organisations, places, pets) - one kind tab at a time, name
 * search, add. Reached from Settings, so it has a back arrow, not the drawer menu.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntitiesScreen(
    onBack: () -> Unit,
    onOpenEntity: (String) -> Unit,
    onCreateFromContacts: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: EntitiesViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResumed() }
    val snackbar = remember { SnackbarHostState() }
    var showCreate by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    AccessibleIconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.shared_entities_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                actions = {
                    // #2513: the helper only knows organisation and place values; pets have none.
                    if (EntityKind.projects(state.kind)) {
                        AccessibleIconButton(
                            onClick = onCreateFromContacts,
                            modifier = Modifier.testTag("entities-from-contacts")
                        ) {
                            Icon(
                                Icons.Outlined.Contacts,
                                contentDescription =
                                    stringResource(R.string.shared_entities_from_contacts_open)
                            )
                        }
                    }
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = { showCreate = true }) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(entityNewRes(state.kind))
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            EntitiesContent(
                state = state,
                onSelectKind = viewModel::selectKind,
                onQueryChange = viewModel::onQueryChange,
                onOpenEntity = onOpenEntity,
                onLoadMore = viewModel::loadMore,
                onRetry = viewModel::refresh,
                onAdd = { showCreate = true },
                onFindDuplicates = viewModel::findDuplicates,
                onDismissSuggestion = viewModel::dismissSuggestion,
                onMergeSuggestion = viewModel::openMerge,
                onConfirmMerge = viewModel::confirmMerge,
                onDismissMerge = viewModel::dismissMerge
            )
        }
    }

    // The merge is announced once, with an Undo that restores the merged-away entity (the same
    // call as the Restore on its page).
    val merged = state.mergeDone
    if (merged != null) {
        val message = stringResource(
            R.string.shared_entities_merge_summary_line,
            merged.loser.name,
            merged.survivor.name
        )
        val undoLabel = stringResource(R.string.shared_entities_merge_undo_action)
        LaunchedEffect(merged) {
            val result = snackbar.showSnackbar(
                message = message,
                actionLabel = undoLabel,
                duration = SnackbarDuration.Long
            )
            viewModel.onMergeDoneShown()
            if (result == SnackbarResult.ActionPerformed) viewModel.undoMerge(merged)
        }
    }

    if (showCreate) {
        EntityFormDialog(
            kind = state.kind,
            entity = null,
            saving = state.isSaving,
            error = state.formError,
            onSave = { input ->
                viewModel.create(input) { created ->
                    showCreate = false
                    onOpenEntity(created.id)
                }
            },
            onDismiss = {
                showCreate = false
                viewModel.onFormDismissed()
            }
        )
    }
}

@Composable
internal fun EntitiesContent(
    state: EntitiesUiState,
    onSelectKind: (String) -> Unit,
    onQueryChange: (String) -> Unit,
    onOpenEntity: (String) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onAdd: () -> Unit,
    onFindDuplicates: () -> Unit = {},
    onDismissSuggestion: (EntitySuggestionPair) -> Unit = {},
    onMergeSuggestion: (EntitySuggestionPair) -> Unit = {},
    onConfirmMerge: (keepThis: Boolean, fill: Set<String>) -> Unit = { _, _ -> },
    onDismissMerge: () -> Unit = {}
) {
    Column(Modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.shared_entities_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        // #2948: scrollable, so a tab keeps its whole word at large font sizes.
        PrimaryScrollableTabRow(
            selectedTabIndex = EntityKind.ALL.indexOf(state.kind).coerceAtLeast(0),
            modifier = Modifier.testTag("entities-tabs")
        ) {
            EntityKind.ALL.forEach { kind ->
                Tab(
                    selected = kind == state.kind,
                    onClick = { onSelectKind(kind) },
                    text = { Text(stringResource(entityKindTabRes(kind))) },
                    modifier = Modifier.testTag("entities-tab-$kind").focusRing(
                        placement = FocusRingPlacement.Inside
                    )
                )
            }
        }
        ThemedOutlinedTextField(
            value = state.query,
            onValueChange = onQueryChange,
            label = { Text(stringResource(R.string.shared_entities_search)) },
            singleLine = true,
            trailingIcon = if (state.query.isNotEmpty()) {
                {
                    AccessibleIconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = stringResource(
                                R.string.shared_entities_search_clear
                            )
                        )
                    }
                }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("entities-search")
        )
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                state.isLoading && state.entities.isEmpty() -> LoadingSkeleton()

                state.error != null && state.entities.isEmpty() -> Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.shared_entities_loading_failed),
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = state.error.localizedMessage(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier.buttonFocusRing()
                    ) { Text(stringResource(R.string.action_retry)) }
                }

                state.entities.isEmpty() -> if (state.query.isNotBlank()) {
                    EmptyState(title = stringResource(R.string.shared_entities_no_results))
                } else {
                    EmptyState(
                        title = stringResource(entityEmptyRes(state.kind)),
                        actionLabel = stringResource(entityNewRes(state.kind)),
                        onAction = onAdd
                    )
                }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize().testTag("entities-list"),
                    contentPadding = FabListContentPadding
                ) {
                    item(key = "suggestions") {
                        SuggestionsCard(
                            state = state,
                            onFind = onFindDuplicates,
                            onOpen = onOpenEntity,
                            onDismiss = onDismissSuggestion,
                            onMerge = onMergeSuggestion
                        )
                    }
                    items(state.entities, key = { it.id }) { entity ->
                        EntityRow(entity, onClick = { onOpenEntity(entity.id) })
                        HorizontalDivider()
                    }
                    if (state.error != null) {
                        // A failed page or refresh with rows on screen: say so with a Retry. It
                        // replaces the skeleton row, whose effect would not re-fire anyway.
                        item(key = "list-error") {
                            ListErrorRow(
                                error = state.error,
                                onRetry = if (state.nextCursor != null) onLoadMore else onRetry
                            )
                        }
                    } else if (state.nextCursor != null) {
                        item(key = "load-more") {
                            val currentOnLoadMore by rememberUpdatedState(onLoadMore)
                            LaunchedEffect(state.nextCursor) { currentOnLoadMore() }
                            LoadingSkeleton(rows = 1)
                        }
                    }
                }
            }
        }
    }
    val mergeA = state.mergeA
    val mergeB = state.mergeB
    if (state.mergePair != null && mergeA != null && mergeB != null) {
        // Opened on the pair's second entity with the first as its partner: unswapped, `b` is
        // merged away into `a`, as on web. The dialog stays open until the call lands.
        EntityMergeDialog(
            entity = mergeB,
            pairedWith = mergeA,
            candidates = emptyList(),
            loading = false,
            merging = state.isMerging,
            error = state.mergeError,
            onSearch = {},
            onConfirm = { _, keepThis, fill -> onConfirmMerge(keepThis, fill) },
            onDismiss = onDismissMerge
        )
    }
}

@Composable
private fun ListErrorRow(error: ApiError, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(16.dp).testTag("entities-list-error"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.shared_entities_loading_failed),
            color = MaterialTheme.colorScheme.error
        )
        Text(
            text = error.localizedMessage(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(
            onClick = onRetry,
            modifier = Modifier.testTag("entities-list-retry").buttonFocusRing()
        ) {
            Text(stringResource(R.string.action_retry))
        }
    }
}

/**
 * #2499 (web #2301): "Possible duplicates", loaded on demand. Nothing merges or hides unless the
 * user presses a button. #2520 reverses #2499's choice to leave merging to the entity page: each
 * pair has a Merge button that opens the same [EntityMergeDialog] as the entity page's Merge
 * action, pre-filled with the pair (survivor `a`, loser `b`, swappable); either side's page still
 * offers its own Merge too.
 */
@Composable
private fun SuggestionsCard(
    state: EntitiesUiState,
    onFind: () -> Unit,
    onOpen: (String) -> Unit,
    onDismiss: (EntitySuggestionPair) -> Unit,
    onMerge: (EntitySuggestionPair) -> Unit
) {
    AppCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("entity-suggestions")
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // #2948: the button moves below the heading when it does not fit, instead of
            // squeezing the heading into mid-word breaks at large font sizes.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.shared_entities_suggestions_title),
                    style = MaterialTheme.typography.titleMedium
                )
                OutlinedButton(
                    onClick = onFind,
                    enabled = !state.suggestionsLoading,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.shared_entities_suggestions_load))
                }
            }
            Text(
                stringResource(R.string.shared_entities_suggestions_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            state.suggestionsError?.let { error ->
                Text(
                    stringResource(R.string.shared_entities_suggestions_failed),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                )
                Text(
                    error.localizedMessage(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // A pair that could not be loaded for the merge dialog; with the dialog open its
            // own error line shows a failed merge instead.
            if (state.mergePair == null) {
                state.mergeError?.let { error ->
                    Text(
                        error.localizedMessage(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("suggestion-merge-error")
                            .semantics { liveRegion = LiveRegionMode.Assertive }
                    )
                }
            }
            val pairs = state.suggestions
            if (pairs != null && pairs.isEmpty()) {
                Text(stringResource(R.string.shared_entities_suggestions_none))
            }
            pairs?.forEach { pair ->
                SuggestionRow(
                    pair = pair,
                    onOpen = onOpen,
                    onMerge = { onMerge(pair) },
                    onDismiss = { onDismiss(pair) }
                )
            }
        }
    }
}

@Composable
private fun SuggestionRow(
    pair: EntitySuggestionPair,
    onOpen: (String) -> Unit,
    onMerge: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider()
        Text(
            stringResource(R.string.shared_entities_suggestions_pair, pair.a.name, pair.b.name),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 8.dp)
        )
        Text(
            stringResource(entitySuggestionReasonRes(pair.reason)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // #2935: stacked, each full width, so side B is never squeezed out by side A's label.
        Column(Modifier.fillMaxWidth()) {
            TextButton(
                onClick = { onOpen(pair.a.id) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("suggestion-open-a-${pair.a.id}").buttonFocusRing()
            ) {
                SuggestionSideLabel(pair.a, Modifier.weight(1f))
            }
            TextButton(
                onClick = { onOpen(pair.b.id) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("suggestion-open-b-${pair.b.id}").buttonFocusRing()
            ) {
                SuggestionSideLabel(pair.b, Modifier.weight(1f))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(
                onClick = onMerge,
                modifier = Modifier.testTag("suggestion-merge-${pair.a.id}").buttonFocusRing()
            ) {
                Text(stringResource(R.string.shared_entities_merge_confirm))
            }
            TextButton(onClick = onDismiss, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.shared_entities_suggestions_dismiss))
            }
        }
    }
}

/**
 * The Open button's label for one side of a pair: the name plus the kind, linked-contact count
 * and last update, so two same-named records are told apart on screen and, since the button's
 * text is its accessibility label, by TalkBack too.
 */
@Composable
private fun SuggestionSideLabel(side: EntitySuggestionEntity, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.Start) {
        Text(
            stringResource(R.string.shared_entities_suggestions_open, side.name),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            entityDetailLine(side.kind, side.linkCount, side.updatedAt),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun EntityRow(entity: Entity, onClick: () -> Unit) {
    val summary = EntityCore.summary(entity.kind, entity.core)
    val openLabel = stringResource(R.string.shared_entities_open, entity.name)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClickLabel = openLabel, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("entity-row-${entity.id}"),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                entity.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (summary.isNotBlank()) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (entity.sensitivity != EntitySensitivity.NORMAL) {
            Text(
                stringResource(entitySensitivityRes(entity.sensitivity)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
