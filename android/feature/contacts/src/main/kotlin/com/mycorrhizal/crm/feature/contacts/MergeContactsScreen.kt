package com.mycorrhizal.crm.feature.contacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.feature.timeline.ContactSearchField
import com.mycorrhizal.crm.model.network.ContactMergeAssociationCounts
import com.mycorrhizal.crm.model.network.ContactMergeFieldConflict
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.contactFieldLabel
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.selectionIndicator
import com.mycorrhizal.crm.ui.components.showErrorSnackbar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MergeContactsScreen(
    onBack: () -> Unit,
    keepId: Long,
    onOpenContact: (Long) -> Unit = {},
    mergeId: Long = 0,
    otherName: String? = null,
    queue: List<Long> = emptyList(),
    viewModel: MergeContactsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // T93: a duplicate-review merge arrives with BOTH contacts preselected
    // (mergeId != 0); the detail-page entry point only supplies the keeper and
    // leaves the target to the search picker. loadPreview() reads the state
    // setPair() just wrote, so the two calls are order-dependent — keep them
    // in one LaunchedEffect body.
    LaunchedEffect(keepId, mergeId, queue) {
        viewModel.setPair(keepId, mergeId, queue)
        if (mergeId != 0L) viewModel.loadPreview()
    }

    MergeContactsScreenContent(
        uiState = state,
        otherName = otherName,
        onBack = onBack,
        onSearchQueryChange = viewModel::onSearchQueryChange,
        onPick = viewModel::selectOther,
        onResolve = viewModel::resolve,
        onCommit = viewModel::commit,
        onErrorShown = viewModel::onErrorShown,
        onOpenKept = { onOpenContact(keepId) }
    )
}

/**
 * Stateless merge content, split from [MergeContactsScreen] so the search picker and the
 * association breakdown are directly testable (mirrors `ContactListScreenContent`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MergeContactsScreenContent(
    uiState: MergeUiState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    otherName: String? = null,
    onSearchQueryChange: (String) -> Unit = {},
    onPick: (ContactSummary) -> Unit = {},
    onResolve: (String, String) -> Unit = { _, _ -> },
    onCommit: () -> Unit = {},
    onErrorShown: () -> Unit = {},
    onOpenKept: () -> Unit = {}
) {
    val state = uiState
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnErrorShown = rememberUpdatedState(onErrorShown)
    val conflicts = state.preview?.resolution?.allConflicts.orEmpty()

    Scaffold(
        modifier = modifier,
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
                        stringResource(R.string.merge_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            if (state.totalSteps > 1) {
                Text(
                    text = stringResource(R.string.merge_step, state.step, state.totalSteps),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
            Text(
                text = stringResource(R.string.merge_keep_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // M23: search-based target picker — the reported gap was typing the target's
            // raw numeric ID. The keeper (keepId, the viewed contact) is excluded server-query-side.
            ContactSearchField(
                query = state.searchQuery,
                results = state.searchResults,
                loading = state.isSearching,
                onQueryChange = onSearchQueryChange,
                onPick = onPick,
                labelRes = R.string.merge_pick_other,
                hiddenMatchCount = state.hiddenMatchCount,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
            )

            state.pickedOther?.let { other ->
                Text(
                    text = stringResource(R.string.merge_picked_other, other.displayName),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            } ?: otherName?.takeIf { state.step == 1 }?.let { name ->
                // T93: the merge arrived from duplicate review with both sides
                // preselected, so the search picker has nothing picked yet —
                // echo the other party's name so the preview has context.
                Text(
                    text = stringResource(R.string.merge_picked_other, name),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            // A picked target gives immediate feedback while the preview request is in flight
            // (a spinner), instead of dead air until the server responds.
            if (state.isLoading && state.preview == null) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(vertical = 12.dp)
                        .testTag("merge-preview-loading")
                )
            }

            // #2945: after a successful merge only the result remains; a second Merge would
            // post for the already-deleted contact.
            state.preview?.takeIf { !state.merged }?.let { preview ->
                if (conflicts.isEmpty()) {
                    Text(
                        stringResource(R.string.merge_no_conflicts),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    conflicts.forEach { conflict ->
                        ConflictRow(
                            conflict = conflict,
                            chosen = state.resolutions[conflict.field],
                            onChoose = { value -> onResolve(conflict.field, value) }
                        )
                    }
                }
                NotCarriedSection(preview.notCarried)
                AssociationCountsSection(counts = preview.associationCounts)
                Button(
                    onClick = onCommit,
                    enabled = !state.isCommitting && !state.isLoading && conflicts.all {
                        state.resolutions.containsKey(
                            it.field
                        )
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).buttonFocusRing()
                ) {
                    Text(stringResource(R.string.merge_commit))
                }
            }
            if (state.merged) {
                Text(stringResource(R.string.merge_done), color = MaterialTheme.colorScheme.primary)
                OutlinedButton(
                    onClick = onOpenKept,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).buttonFocusRing()
                ) {
                    Text(stringResource(R.string.cd_open_contact))
                }
            }
        }
    }

    state.error?.let { error ->
        val message = error.localizedMessage()
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            currentOnErrorShown.value()
        }
    }
}

/**
 * M23: the full association-count breakdown web's MergeContactsDialog shows — not just
 * notes/activities/edges, but household, circle, tag, life-event, field-value, sync-link
 * and the T107 re-pointed categories. Renders one line per non-zero category; the whole
 * section is absent when there is nothing to move.
 */
@Composable
private fun AssociationCountsSection(counts: ContactMergeAssociationCounts) {
    val lines = listOfNotNull(
        counts.notes.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_notes,
                it.toInt(),
                it
            )
        },
        counts.activities.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_activities,
                it.toInt(),
                it
            )
        },
        counts.reminders.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_reminders,
                it.toInt(),
                it
            )
        },
        counts.reminderCompletions.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_reminder_completions,
                it.toInt(),
                it
            )
        },
        counts.relationshipEdges.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_edges,
                it.toInt(),
                it
            )
        },
        counts.householdMemberships.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_household,
                it.toInt(),
                it
            )
        },
        counts.circleMemberships.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_circles,
                it.toInt(),
                it
            )
        },
        counts.tags.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_tags,
                it.toInt(),
                it
            )
        },
        counts.lifeEvents.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_life_events,
                it.toInt(),
                it
            )
        },
        counts.lifeEventReferences.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_life_event_references,
                it.toInt(),
                it
            )
        },
        counts.conversationAgendaItems.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_agenda,
                it.toInt(),
                it
            )
        },
        counts.giftItems.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_gifts,
                it.toInt(),
                it
            )
        },
        counts.fieldValues.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_field_values,
                it.toInt(),
                it
            )
        },
        counts.contactSyncLinks.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_sync_links,
                it.toInt(),
                it
            )
        },
        counts.attachments.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_attachments,
                it.toInt(),
                it
            )
        },
        counts.preferences.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_preferences,
                it.toInt(),
                it
            )
        },
        counts.externalIdentities.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_external_identities,
                it.toInt(),
                it
            )
        },
        counts.externalActivities.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_external_activities,
                it.toInt(),
                it
            )
        },
        counts.cadencePolicies.takeIf { it > 0 }?.let {
            pluralStringResource(
                R.plurals.merge_count_cadence,
                it.toInt(),
                it
            )
        }
    )
    if (lines.isEmpty()) {
        Text(
            stringResource(R.string.merge_nothing_to_move),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp)
        )
        return
    }
    Column(modifier = Modifier.padding(top = 8.dp)) {
        Text(
            text = stringResource(R.string.merge_move_header),
            style = MaterialTheme.typography.titleSmall
        )
        lines.forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun ConflictRow(
    conflict: ContactMergeFieldConflict,
    chosen: String?,
    onChoose: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).selectableGroup()
    ) {
        Text(
            text = contactFieldLabel(conflict.field, fallback = conflict.label),
            style = MaterialTheme.typography.titleSmall
        )
        val options = listOfNotNull(conflict.keeperValue, conflict.loserValue).distinct()
        options.forEach { option ->
            // #199/#2944: the option text is the control's accessible name; the choice is
            // one-of-two, so it is a RadioButton in a selectable group, with a 48 dp row.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .focusRing(placement = FocusRingPlacement.Row)
                    .selectionIndicator(chosen == option)
                    .selectable(
                        selected = chosen == option,
                        onClick = { onChoose(option) },
                        role = Role.RadioButton
                    )
            ) {
                RadioButton(
                    selected = chosen == option,
                    onClick = null,
                    modifier = Modifier.focusRing(shape = CircleShape)
                )
                Text(option, modifier = Modifier.weight(1f))
            }
        }
    }
}
