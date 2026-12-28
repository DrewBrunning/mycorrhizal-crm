package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import kotlin.math.roundToInt

/**
 * Issue #830: Settings → Data → Custom fields — the field-definition list, mirroring web's
 * `CustomFieldsSettings.tsx`. Shaped like `TagsScreen` (list + FAB create), but reached via
 * back-navigation from Settings rather than the hamburger drawer, so the app bar uses a back
 * arrow like [ImmichSettingsScreen].
 *
 * Issue #1775: a row is now tap-to-edit with one visible action (a drag handle). Reordering is
 * by drag, with move up/down as visible buttons (WCAG 2.5.7, #3213) and TalkBack custom
 * actions; retire (formerly delete) moved into the edit screen; retired definitions (ADR 0046, issue #3375) sit in a
 * separate section with Restore and Delete permanently. The metadata is plain readable text, not disabled chips, and the raw vCard property
 * name is no longer shown here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FieldDefinitionsScreen(
    onBack: () -> Unit,
    onCreate: () -> Unit,
    onEdit: (String) -> Unit,
    viewModel: FieldDefinitionsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var purging by remember { mutableStateOf<FieldDefinition?>(null) }

    // Reload when the screen re-enters composition, so a delete performed on the edit screen
    // (issue #1775) is reflected when we come back.
    LaunchedEffect(Unit) { viewModel.load() }

    Scaffold(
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
                        stringResource(R.string.settings_custom_fields_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = onCreate) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.settings_custom_fields_new_action)
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            RefreshableContent(
                isRefreshing = state.isLoading && state.definitions.isNotEmpty(),
                onRefresh = viewModel::load,
                modifier = Modifier.fillMaxSize()
            ) {
                when {
                    state.isLoading && state.definitions.isEmpty() -> LoadingSkeleton()

                    state.definitions.isEmpty() && state.retired.isEmpty() && state.error == null ->
                        EmptyState(
                            title = stringResource(R.string.settings_custom_fields_empty),
                            body = stringResource(R.string.settings_custom_fields_empty_body),
                            actionLabel = stringResource(R.string.settings_custom_fields_new_action),
                            onAction = onCreate
                        )

                    state.definitions.isEmpty() && state.retired.isEmpty() && state.error != null ->
                        state.error?.let { error ->
                            ErrorState(error = error, onRetry = viewModel::load)
                        }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = FabListContentPadding
                        ) {
                            itemsIndexed(
                                state.definitions,
                                key = { _, definition -> definition.id }
                            ) { index, definition ->
                                FieldDefinitionListItem(
                                    definition = definition,
                                    canMoveUp = index > 0,
                                    canMoveDown = index < state.definitions.lastIndex,
                                    reordering = state.isReordering,
                                    onMoveUp = { viewModel.move(definition.id, -1) },
                                    onMoveDown = { viewModel.move(definition.id, 1) },
                                    onMoveBy = { steps -> viewModel.moveBy(definition.id, steps) },
                                    onEdit = { onEdit(definition.id) }
                                )
                            }
                            if (state.retired.isNotEmpty()) {
                                item(key = "retired-header") { RetiredSectionHeader() }
                                items(state.retired, key = { "retired-${it.id}" }) { definition ->
                                    RetiredFieldRow(
                                        definition = definition,
                                        busy = state.busyId != null,
                                        onRestore = { viewModel.restore(definition.id) },
                                        onPurge = { purging = definition }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    purging?.let { definition ->
        // Re-resolve from state so the dialog closes if the row is gone (purged or restored).
        if (state.retired.none { it.id == definition.id }) {
            purging = null
        } else {
            PurgeFieldDialog(
                definition = definition,
                busy = state.busyId != null,
                onConfirm = { typed ->
                    viewModel.purge(definition.id, typed)
                    purging = null
                },
                onDismiss = { purging = null }
            )
        }
    }

    val noticeMessage = when (val notice = state.notice) {
        is FieldLifecycleNotice.Restored ->
            stringResource(R.string.settings_custom_fields_restored_notice, notice.label)

        is FieldLifecycleNotice.Purged ->
            stringResource(R.string.settings_custom_fields_purged_notice, notice.label)

        null -> null
    }
    noticeMessage?.let { message ->
        LaunchedEffect(message) {
            snackbarHostState.showSnackbar(message)
            viewModel.onNoticeShown()
        }
    }

    // With nothing listed the error is the screen's ErrorState (and its Retry); a toast that
    // clears the error on dismissal would take that state away again.
    state.error?.takeIf { state.definitions.isNotEmpty() }?.let { error ->
        val message = error.localizedMessage()
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }
}

/** ADR 0046: the "Retired fields" section heading, announced as a heading to TalkBack. */
@Composable
private fun RetiredSectionHeader() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)
            .testTag("retired-fields-header")
    ) {
        Text(
            text = stringResource(R.string.settings_custom_fields_retired_section),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = stringResource(R.string.settings_custom_fields_retired_section_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * A retired definition (ADR 0046): no edit, no reordering — only Restore and Delete permanently,
 * each a 48dp target with the field's name in its TalkBack label. The row announces its state.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RetiredFieldRow(
    definition: FieldDefinition,
    busy: Boolean,
    onRestore: () -> Unit,
    onPurge: () -> Unit
) {
    val label = definition.label.orEmpty()
    val retiredState = stringResource(R.string.settings_custom_fields_retired_state)
    val restoreLabel = stringResource(R.string.settings_custom_fields_restore_named, label)
    val purgeLabel = stringResource(R.string.settings_custom_fields_purge_named, label)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("retired-field-${definition.id}")
    ) {
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) {
                stateDescription = retiredState
            }
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = metadataSummary(definition),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = onRestore,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = restoreLabel }
                    .buttonFocusRing()
            ) {
                Text(stringResource(R.string.settings_custom_fields_restore))
            }
            TextButton(
                onClick = onPurge,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = purgeLabel }
                    .buttonFocusRing()
            ) {
                Text(
                    stringResource(R.string.settings_custom_fields_purge),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

/**
 * ADR 0046 decision 3: permanent deletion needs a deliberate second step. The irreversible
 * warning is always visible and the destructive button stays disabled until the user has typed
 * the field's key exactly (trimmed), so a stray tap can never purge.
 */
@Composable
private fun PurgeFieldDialog(
    definition: FieldDefinition,
    busy: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val key = definition.key.orEmpty()
    var typed by remember(definition.id) { mutableStateOf("") }
    val matches = key.isNotEmpty() && typed.trim() == key
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_custom_fields_purge_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(
                        R.string.settings_custom_fields_purge_warning,
                        definition.label.orEmpty()
                    )
                )
                ThemedOutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    singleLine = true,
                    label = {
                        Text(stringResource(R.string.settings_custom_fields_purge_confirm_field))
                    },
                    supportingText = {
                        Text(
                            stringResource(
                                R.string.settings_custom_fields_purge_confirm_prompt,
                                key
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth().testTag("purge-confirm-input")
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = matches && !busy,
                onClick = { onConfirm(typed) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("purge-confirm").buttonFocusRing()
            ) {
                Text(
                    stringResource(R.string.settings_custom_fields_purge),
                    color = if (matches) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp).buttonFocusRing()
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun FieldDefinitionListItem(
    definition: FieldDefinition,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    reordering: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onMoveBy: (Int) -> Unit,
    onEdit: () -> Unit
) {
    val label = definition.label.orEmpty()
    val moveUpLabel = stringResource(R.string.settings_custom_fields_move_up_named, label)
    val moveDownLabel = stringResource(R.string.settings_custom_fields_move_down_named, label)
    val reorderLabel = stringResource(R.string.settings_custom_fields_reorder_named, label)

    val threshold = with(LocalDensity.current) { 56.dp.toPx() }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationY = dragOffset
                if (dragging) shadowElevation = 8.dp.toPx()
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .focusRing(placement = FocusRingPlacement.Inside)
                .clickable(role = Role.Button, onClick = onEdit)
                .padding(start = 16.dp, top = 8.dp, bottom = 8.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = metadataSummary(definition),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        // WCAG 2.5.7: visible single-tap alternatives to the drag below (issue #3213).
        AccessibleIconButton(
            onClick = onMoveUp,
            enabled = canMoveUp && !reordering
        ) {
            Icon(Icons.Outlined.ArrowUpward, contentDescription = moveUpLabel)
        }
        AccessibleIconButton(
            onClick = onMoveDown,
            enabled = canMoveDown && !reordering
        ) {
            Icon(Icons.Outlined.ArrowDownward, contentDescription = moveDownLabel)
        }
        Box(
            modifier = Modifier
                .size(48.dp)
                .pointerInput(definition.id, canMoveUp, canMoveDown, reordering) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = {
                            if (!reordering) {
                                dragging = true
                                dragOffset = 0f
                            }
                        },
                        onDragCancel = {
                            dragging = false
                            dragOffset = 0f
                        },
                        onDragEnd = {
                            if (dragging) {
                                val steps = (dragOffset / threshold).roundToInt()
                                dragging = false
                                dragOffset = 0f
                                if (steps != 0) onMoveBy(steps)
                            }
                        },
                        onDrag = { change, amount ->
                            if (dragging) {
                                change.consume()
                                dragOffset += amount.y
                            }
                        }
                    )
                }
                .semantics(mergeDescendants = true) {
                    contentDescription = reorderLabel
                    customActions = buildList {
                        if (canMoveUp && !reordering) {
                            add(
                                CustomAccessibilityAction(moveUpLabel) {
                                    onMoveUp()
                                    true
                                }
                            )
                        }
                        if (canMoveDown && !reordering) {
                            add(
                                CustomAccessibilityAction(moveDownLabel) {
                                    onMoveDown()
                                    true
                                }
                            )
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Outlined.DragHandle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** One readable metadata line instead of three low-contrast disabled chips (issue #1775). */
@Composable
private fun metadataSummary(definition: FieldDefinition): String {
    val parts = buildList {
        // Contact definitions are the default and unlabelled; an entity one says what it is for.
        if (definition.target in FIELD_TARGETS && definition.target != FIELD_TARGET_CONTACT) {
            add(stringResource(fieldTargetLabelRes(definition.target)))
        }
        add(stringResource(fieldTypeLabelRes(definition.type)))
        if (definition.constraints?.multi == true) {
            add(stringResource(R.string.settings_custom_fields_multi))
        }
        if (definition.group.isNotBlank()) {
            add("${stringResource(R.string.settings_custom_fields_group)}: ${definition.group}")
        }
        add(stringResource(sensitivityLabelRes(definition.sensitivity)))
    }
    return parts.joinToString(" · ")
}

/** "Applies to" label: contact, or the singular entity kind (shared with the entities screens). */
fun fieldTargetLabelRes(target: String?): Int = when (target) {
    "organisation" -> R.string.shared_entities_kind_one_organisation
    "place" -> R.string.shared_entities_kind_one_place
    "pet" -> R.string.shared_entities_kind_one_pet
    else -> R.string.settings_custom_fields_target_contact
}

/** Localized field-type label, mirroring web's `customFields.types.*` i18n keys. */
fun fieldTypeLabelRes(type: String?): Int = when (type) {
    "string" -> R.string.custom_field_type_string
    "text" -> R.string.custom_field_type_text
    "number" -> R.string.custom_field_type_number
    "boolean" -> R.string.custom_field_type_boolean
    "date" -> R.string.custom_field_type_date
    "datetime" -> R.string.custom_field_type_datetime
    "uri" -> R.string.custom_field_type_uri
    "email" -> R.string.custom_field_type_email
    "phone" -> R.string.custom_field_type_phone
    "enum" -> R.string.custom_field_type_enum
    else -> R.string.custom_field_type_string
}

/** Reuses `RelationshipEdge.Sensitivity`'s existing three-word label set. */
fun sensitivityLabelRes(sensitivity: String?): Int = when (sensitivity) {
    "private" -> R.string.relationships_sensitivity_private
    "secret" -> R.string.relationships_sensitivity_secret
    else -> R.string.relationships_sensitivity_normal
}
