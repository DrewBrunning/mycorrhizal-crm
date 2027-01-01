package com.mycorrhizal.crm.feature.audit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.AuditEntityTypes
import com.mycorrhizal.crm.model.network.AuditEvent
import com.mycorrhizal.crm.model.network.AuditOperations
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.AppCard
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * M16: the read-only audit log (mirroring web's AuditPage over T18/T60's
 * backend). Reverse-chronological event list with an entity-type/entity-id
 * filter toolbar, a Contact-only Undo affordance on update events
 * (POST /audit/:id/undo; every other entity or a delete event is 400
 * server-side, so the button is gated to match — [AuditEvent.canUndo]), and
 * entity-id cells that link to the contact detail when the UID resolves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuditScreen(
    onOpenContact: (contactId: Int) -> Unit,
    modifier: Modifier = Modifier,
    // Issue #1758: a top-level drawer destination; null hides the hamburger (no drawer at Expanded).
    onMenuClick: (() -> Unit)? = {},
    viewModel: AuditViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    // Local copy so the delegated `state.error` can be smart-cast/sent to
    // suspend APIs (a delegated property's getter defeats Kotlin's smart cast).
    val stateError = state.error
    val loadError = stateError?.localizedMessage()

    // Mirrors web's debounced entity-id field: the input echoes keystrokes
    // immediately while the applied (server-side) filter follows 350ms later.
    var entityIdInput by rememberSaveable { mutableStateOf(state.entityId) }

    var pendingUndo by remember { mutableStateOf<AuditEvent?>(null) }

    // Mirrors web's `hasFilters` — computed from the *input* value, not the
    // applied (debounced) one, so the Clear button is enabled as soon as the
    // field has text, even before the 350ms debounce fires the request.
    val hasFilters = state.entityType != null || entityIdInput.isNotBlank()

    // One-shot undo outcomes surface as a snackbar (410 → its own message).
    val undoSuccessText = stringResource(R.string.audit_undo_success)
    val undoRetentionText = stringResource(R.string.audit_undo_retention_gone)
    var undoFailure by remember { mutableStateOf<AuditUiEvent.UndoFailed?>(null) }
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is AuditUiEvent.UndoSucceeded -> snackbarHostState.showSnackbar(undoSuccessText)
                is AuditUiEvent.UndoFailed -> undoFailure = event
            }
        }
    }
    undoFailure?.let { failure ->
        val message = if (failure.isRetentionGone) undoRetentionText else failure.error.localizedMessage()
        LaunchedEffect(failure) {
            snackbarHostState.showErrorSnackbar(message)
            undoFailure = null
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    // Issue #1758: a top-level drawer destination opens the drawer (no Back arrow);
                    // null at Expanded width where the rail replaces it.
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
                        stringResource(R.string.audit_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Text(
                text = stringResource(R.string.audit_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )

            AuditFilterToolbar(
                entityType = state.entityType,
                entityIdInput = entityIdInput,
                hasFilters = hasFilters,
                onEntityTypeChange = viewModel::applyEntityType,
                onEntityIdChange = {
                    entityIdInput = it
                    viewModel.onEntityIdChange(it)
                },
                onClearFilters = {
                    entityIdInput = ""
                    viewModel.clearFilters()
                }
            )

            Box(modifier = Modifier.fillMaxSize()) {
                RefreshableContent(
                    isRefreshing = state.isLoading && state.events.isNotEmpty(),
                    onRefresh = viewModel::load,
                    modifier = Modifier.fillMaxSize()
                ) {
                    when {
                        state.isLoading && state.events.isEmpty() ->
                            LoadingSkeleton(modifier = Modifier.testTag("audit-loading"))

                        state.events.isEmpty() && stateError != null ->
                            ErrorState(error = stateError, onRetry = viewModel::load)

                        state.events.isEmpty() ->
                            EmptyState(
                                title = stringResource(
                                    if (hasFilters) {
                                        R.string.audit_empty
                                    } else {
                                        R.string.audit_empty_no_filters
                                    }
                                ),
                                body = if (hasFilters) {
                                    null
                                } else {
                                    stringResource(
                                        R.string.audit_empty_no_filters_body
                                    )
                                },
                                icon = Icons.Outlined.History
                            )

                        else -> AuditEventList(
                            events = state.events,
                            contactsByUid = state.contactsByUid,
                            canUndo = !state.isUndoing,
                            onUndoClick = { pendingUndo = it },
                            onOpenContact = onOpenContact,
                            canLoadMore = state.canLoadMore,
                            isLoadingMore = state.isLoading,
                            onLoadMore = viewModel::loadMore
                        )
                    }
                }
            }
        }
    }

    // Transient list-load failures are toasted; the inline error above only
    // shows when there's nothing else to render (loading/empty).
    if (loadError != null && state.events.isNotEmpty()) {
        LaunchedEffect(loadError) {
            snackbarHostState.showErrorSnackbar(loadError)
            viewModel.onErrorShown()
        }
    }

    val undoEvent = pendingUndo
    if (undoEvent != null) {
        AuditUndoDialog(
            event = undoEvent,
            isUndoing = state.isUndoing,
            onConfirm = {
                viewModel.undo(undoEvent.id)
                pendingUndo = null
            },
            onDismiss = { pendingUndo = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AuditFilterToolbar(
    entityType: String?,
    entityIdInput: String,
    hasFilters: Boolean,
    onEntityTypeChange: (String?) -> Unit,
    onEntityIdChange: (String) -> Unit,
    onClearFilters: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        // #204: a plain Row cannot fit both controls at 200% font scale, so the
        // filter row is a FlowRow — the Clear button wraps to its own line when
        // it stops fitting, per WCAG 1.4.10, instead of being squeezed to one
        // glyph per line.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ExposedDropdownMenuBox(
                expanded = menuExpanded,
                onExpandedChange = { menuExpanded = it },
                // #204: the weight must live on the actual row child. It used to
                // sit on the OutlinedTextField *inside* this box, where RowScope
                // doesn't apply — so the row had no weighted child, the menu box
                // took its measured width, and the Clear button was left with the
                // leftover sliver (one character per line).
                modifier = Modifier.weight(1f)
            ) {
                ThemedOutlinedTextField(
                    value = entityType?.let {
                        entityTypeLabel(
                            it
                        )
                    } ?: stringResource(R.string.audit_filters_entity_type_all),
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.audit_filters_entity_type)) },
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(
                            expanded = menuExpanded
                        )
                    },
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                        .testTag("audit-entity-type")
                        .fillMaxWidth()
                )
                ExposedDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.audit_filters_entity_type_all)) },
                        onClick = {
                            onEntityTypeChange(null)
                            menuExpanded = false
                        },
                        modifier = Modifier.menuItemFocusRing()
                    )
                    AuditEntityTypes.ALL.forEach { token ->
                        DropdownMenuItem(
                            text = { Text(entityTypeLabel(token)) },
                            onClick = {
                                onEntityTypeChange(token)
                                menuExpanded = false
                            },
                            modifier = Modifier.menuItemFocusRing()
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = onClearFilters,
                enabled = hasFilters,
                modifier = Modifier
                    .testTag("audit-clear-filters")
                    .align(Alignment.CenterVertically).buttonFocusRing()
            ) {
                Icon(Icons.Outlined.Clear, contentDescription = null)
                Text(
                    stringResource(R.string.audit_filters_clear),
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
        ThemedOutlinedTextField(
            value = entityIdInput,
            onValueChange = onEntityIdChange,
            label = { Text(stringResource(R.string.audit_filters_entity_id)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .testTag("audit-entity-id")
        )
    }
}

@Composable
internal fun AuditEventList(
    events: List<AuditEvent>,
    contactsByUid: Map<String, ContactSummary>,
    canUndo: Boolean,
    onUndoClick: (AuditEvent) -> Unit,
    onOpenContact: (Int) -> Unit,
    canLoadMore: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("audit-list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(events, key = { it.id }) { event ->
            AuditEventRow(
                event = event,
                contact = contactsByUid[event.entityId],
                canUndo = canUndo,
                onUndoClick = { onUndoClick(event) },
                onOpenContact = onOpenContact
            )
        }
        if (canLoadMore) {
            item(key = "load-more") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    OutlinedButton(
                        onClick = onLoadMore,
                        enabled = !isLoadingMore,
                        modifier = Modifier.testTag("audit-load-more").buttonFocusRing()
                    ) {
                        Text(stringResource(R.string.action_load_more))
                    }
                }
            }
        }
    }
}

@Composable
internal fun AuditEventRow(
    event: AuditEvent,
    contact: ContactSummary?,
    canUndo: Boolean,
    onUndoClick: () -> Unit,
    onOpenContact: (Int) -> Unit
) {
    AppCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OperationBadge(event.operation)
                Text(
                    text = entityTypeLabel(event.entityType),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = formatAuditTime(event.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // The entity-id cell: contact events link to the detail page when
            // the UID resolves (archived contacts included — the resolution
            // endpoint returns them). A deleted contact falls back to its raw
            // uid as plain text, matching web.
            val resolved = contact
            if (resolved != null && event.entityType == AuditEntityTypes.CONTACT) {
                Text(
                    text = resolved.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .testTag("audit-contact-link-${event.id}")
                        .focusRing()
                        .clickable {
                            onOpenContact(resolved.id)
                        }
                        .padding(vertical = 2.dp)
                )
            } else {
                Text(
                    text = event.entityId.ifBlank { "#${event.id}" },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (event.canUndo) {
                TextButton(
                    onClick = onUndoClick,
                    enabled = canUndo,
                    modifier = Modifier
                        .testTag("audit-undo-${event.id}")
                        .align(Alignment.End).buttonFocusRing()
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = null)
                    Text(
                        stringResource(R.string.audit_undo_button),
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun OperationBadge(operation: String) {
    val (label, color) = when (operation) {
        AuditOperations.CREATE -> stringResource(
            R.string.audit_operations_create
        ) to MaterialTheme.colorScheme.tertiary

        AuditOperations.UPDATE -> stringResource(
            R.string.audit_operations_update
        ) to MaterialTheme.colorScheme.primary

        AuditOperations.DELETE -> stringResource(
            R.string.audit_operations_delete
        ) to MaterialTheme.colorScheme.error

        AuditOperations.RESTORE -> stringResource(
            R.string.audit_operations_restore
        ) to MaterialTheme.colorScheme.tertiary

        AuditOperations.PURGE -> stringResource(
            R.string.audit_operations_purge
        ) to MaterialTheme.colorScheme.error

        else -> operation to MaterialTheme.colorScheme.onSurfaceVariant
    }
    // #206: the 11sp label was drawn directly in the accent colour — moss at
    // 3.87:1 on parchment was the least legible text in the app, and every
    // accent fell below 4.5:1 on the card ground in one theme or the other.
    // The accent is now only the 18% container tint plus the 1dp non-text
    // border (3:1 bar); the label itself is onSurface (11.9:1 light, 9.6:1
    // dark), and the operation is already named in words so nothing is
    // colour-only.
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .background(color.copy(alpha = 0.18f), MaterialTheme.shapes.small)
            .border(1.dp, color, MaterialTheme.shapes.small)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
private fun AuditUndoDialog(
    event: AuditEvent,
    isUndoing: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isUndoing) onDismiss() },
        title = { Text(stringResource(R.string.audit_undo_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(
                        R.string.audit_undo_confirm_message,
                        entityTypeLabel(event.entityType),
                        formatAuditTime(event.createdAt)
                    )
                )
                Text(
                    text = stringResource(R.string.audit_undo_partial_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !isUndoing,
                modifier = Modifier.buttonFocusRing()
            ) {
                Text(stringResource(R.string.audit_undo_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isUndoing,
                modifier = Modifier.buttonFocusRing()
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

/** Human label for an entity-type token, falling back to the raw token for future ones. */
@Composable
fun entityTypeLabel(token: String): String = when (token) {
    AuditEntityTypes.CONTACT -> stringResource(R.string.audit_entity_types_contact)
    AuditEntityTypes.NOTE -> stringResource(R.string.audit_entity_types_note)
    AuditEntityTypes.ACTIVITY -> stringResource(R.string.audit_entity_types_activity)
    AuditEntityTypes.LIFE_EVENT -> stringResource(R.string.audit_entity_types_life_event)
    AuditEntityTypes.GIFT -> stringResource(R.string.audit_entity_types_gift)
    AuditEntityTypes.CIRCLE -> stringResource(R.string.audit_entity_types_circle)
    AuditEntityTypes.TAG -> stringResource(R.string.audit_entity_types_tag)
    AuditEntityTypes.HOUSEHOLD -> stringResource(R.string.audit_entity_types_household)
    AuditEntityTypes.REMINDER -> stringResource(R.string.audit_entity_types_reminder)
    else -> token
}

/**
 * Audit timestamps need date + time (multiple events can share a day), so this
 * uses the device locale rather than the date-only DateFormat preference
 * (mirroring web's formatDateTime → toLocaleString).
 */
private fun formatAuditTime(iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    return runCatching {
        val instant = Instant.parse(iso)
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
            .withZone(ZoneId.systemDefault())
            .format(instant)
    }.getOrDefault(iso)
}
