package com.mycorrhizal.crm.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.Webhook
import com.mycorrhizal.crm.model.network.WebhookInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FormScaffold
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

/**
 * Webhook events, hand-mirrored from the backend's `oneof` validator
 * (`backend/models/dtos.go` WebhookInput) — there is no dynamic type-list
 * endpoint anywhere in this codebase (`/CLAUDE.md` frontend trap #4). Keep in
 * sync with `frontend/src/components/WebhooksSettings.tsx`'s SUPPORTED_EVENTS.
 */
val WEBHOOK_EVENTS: List<String> = listOf(
    "contact.created",
    "contact.updated",
    "contact.deleted",
    // Issue #2002: fired when a contact is restored from the trash.
    "contact.restored",
    "note.created",
    "note.updated",
    "note.deleted",
    "activity.created",
    "activity.updated",
    "activity.deleted",
    "reminder.triggered",
    "birthday.occurred",
    // Issue #177: event-driven reach-out suggestions.
    "reach_out_suggested",
    // Issue #273/#275: scheduled DB integrity check / restore drill failures.
    "db.integrity_check_failed",
    "db.restore_drill_failed",
    // Issue #428: subsystem failure/recovery alerts.
    "alert.raised",
    "alert.cleared"
)

/** Localized label for a webhook event token; falls back to the raw token. */
@Composable
private fun eventLabel(event: String): String = when (event) {
    "contact.created" -> stringResource(R.string.settings_webhooks_event_contact_created)

    "contact.updated" -> stringResource(R.string.settings_webhooks_event_contact_updated)

    "contact.deleted" -> stringResource(R.string.settings_webhooks_event_contact_deleted)

    "contact.restored" -> stringResource(R.string.settings_webhooks_event_contact_restored)

    "note.created" -> stringResource(R.string.settings_webhooks_event_note_created)

    "note.updated" -> stringResource(R.string.settings_webhooks_event_note_updated)

    "note.deleted" -> stringResource(R.string.settings_webhooks_event_note_deleted)

    "activity.created" -> stringResource(R.string.settings_webhooks_event_activity_created)

    "activity.updated" -> stringResource(R.string.settings_webhooks_event_activity_updated)

    "activity.deleted" -> stringResource(R.string.settings_webhooks_event_activity_deleted)

    "reminder.triggered" -> stringResource(R.string.settings_webhooks_event_reminder_triggered)

    "birthday.occurred" -> stringResource(R.string.settings_webhooks_event_birthday_occurred)

    "reach_out_suggested" -> stringResource(R.string.settings_webhooks_event_reach_out_suggested)

    "db.integrity_check_failed" -> stringResource(
        R.string.settings_webhooks_event_db_integrity_check_failed
    )

    "db.restore_drill_failed" -> stringResource(
        R.string.settings_webhooks_event_db_restore_drill_failed
    )

    "alert.raised" -> stringResource(R.string.settings_webhooks_event_alert_raised)

    "alert.cleared" -> stringResource(R.string.settings_webhooks_event_alert_cleared)

    else -> event
}

/**
 * M25: webhook CRUD + test + delivery history, mirroring web's
 * WebhooksSettings.tsx. Deletion is confirmed first (the ticket's test case 4);
 * the one-shot secret reveal dialog after create matches web.
 */
@Composable
fun WebhooksScreen(onBack: () -> Unit, viewModel: WebhooksViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var deletingWebhook by remember { mutableStateOf<Webhook?>(null) }
    // Above the form/list switch, so the list is where it was when the form closes.
    val listState = rememberLazyListState()

    val editor = state.editor
    if (editor == null) {
        WebhookList(
            state = state,
            listState = listState,
            onBack = onBack,
            onReload = viewModel::load,
            onAdd = { viewModel.openEditor(null) },
            onEdit = viewModel::openEditor,
            onTest = viewModel::test,
            onToggleDeliveries = viewModel::toggleDeliveries,
            onDelete = { deletingWebhook = it }
        )
    } else {
        WebhookEditorForm(
            initial = editor.webhook,
            isSaving = state.isSaving,
            onConfirm = { input -> viewModel.save(input, editor.webhook?.id) },
            onBack = viewModel::closeEditor,
            saveError = editor.error
        )
    }

    WebhookDialogs(
        state = state,
        deletingWebhook = deletingWebhook,
        onDeleteConfirm = viewModel::delete,
        onDeleteClose = { deletingWebhook = null },
        onLostCreateDismiss = viewModel::dismissCreateUnconfirmed,
        onSecretDismiss = viewModel::dismissCreatedWebhook
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebhookList(
    state: WebhooksUiState,
    listState: LazyListState,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (Webhook) -> Unit,
    onTest: (Webhook) -> Unit,
    onToggleDeliveries: (Int) -> Unit,
    onDelete: (Webhook) -> Unit
) {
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
                        stringResource(R.string.settings_webhooks_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = onAdd) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.settings_webhooks_add)
                )
            }
        }
    ) { padding ->
        RefreshableContent(
            isRefreshing = state.isLoading && state.webhooks.isNotEmpty(),
            onRefresh = onReload,
            modifier = Modifier.fillMaxSize().padding(padding)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Above the empty state and the list alike; a failed first load already
                // shows its message in ErrorState.
                if (!(state.webhooks.isEmpty() && state.loadError != null)) {
                    val errorText = state.error?.localizedMessage()
                        ?: state.deliveryFailure?.message()
                    errorText?.let {
                        Text(
                            text = it,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .semantics { liveRegion = LiveRegionMode.Assertive }
                        )
                    }
                }
                if (state.isLoading && state.webhooks.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                    }
                } else if (state.webhooks.isEmpty() && state.loadError != null) {
                    ErrorState(error = state.loadError, onRetry = onReload)
                } else if (state.webhooks.isEmpty()) {
                    EmptyState(
                        title = stringResource(R.string.settings_webhooks_empty),
                        body = stringResource(R.string.settings_webhooks_description),
                        actionLabel = stringResource(R.string.settings_webhooks_add),
                        onAction = onAdd
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = FabListContentPadding
                    ) {
                        item {
                            Text(
                                text = stringResource(R.string.settings_webhooks_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                        if (state.webhooks.any { it.includeSensitive == null }) {
                            item {
                                Text(
                                    text = stringResource(R.string.settings_webhooks_default_notice),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                                )
                            }
                        }
                        if (state.message != null) {
                            item {
                                Text(
                                    text = stringResource(
                                        R.string.settings_webhooks_test_success,
                                        state.message.orEmpty()
                                    ),
                                    color = MaterialTheme.colorScheme.tertiary,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                                )
                            }
                        }
                        items(state.webhooks, key = { it.id }) { webhook ->
                            WebhookRow(
                                webhook = webhook,
                                testing = state.testingIds.contains(webhook.id),
                                expanded = state.expandedIds.contains(webhook.id),
                                deliveries = state.deliveries[webhook.id].orEmpty(),
                                onTest = { onTest(webhook) },
                                onEdit = { onEdit(webhook) },
                                onDelete = { onDelete(webhook) },
                                onToggleDeliveries = { onToggleDeliveries(webhook.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WebhookDialogs(
    state: WebhooksUiState,
    deletingWebhook: Webhook?,
    onDeleteConfirm: (Webhook) -> Unit,
    onDeleteClose: () -> Unit,
    onLostCreateDismiss: () -> Unit,
    onSecretDismiss: () -> Unit
) {
    deletingWebhook?.let { webhook ->
        AlertDialog(
            onDismissRequest = onDeleteClose,
            title = { Text(stringResource(R.string.settings_webhooks_delete_title)) },
            text = { Text(stringResource(R.string.settings_webhooks_delete_body, webhook.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteConfirm(webhook)
                        onDeleteClose()
                    },
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.settings_webhooks_delete)) }
            },
            dismissButton = {
                TextButton(
                    onClick = onDeleteClose,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }

    if (state.createUnconfirmed) {
        LostAnswerDialog(
            message = stringResource(R.string.settings_webhooks_lost_create),
            onDismiss = onLostCreateDismiss
        )
    }

    state.createdWebhook?.let { created ->
        SecretRevealDialog(
            secret = created.secret.orEmpty(),
            onDismiss = onSecretDismiss
        )
    }
}

@Composable
internal fun WebhookRow(
    webhook: Webhook,
    testing: Boolean,
    expanded: Boolean,
    deliveries: List<com.mycorrhizal.crm.model.network.WebhookDelivery>,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleDeliveries: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Text(text = webhook.name, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = stringResource(
                            if (webhook.isActive) R.string.settings_webhooks_active else R.string.settings_webhooks_inactive
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (webhook.isActive) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = webhook.url,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.settings_webhooks_events_count,
                        webhook.events.size,
                        webhook.events.size
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // There is no hover on a phone, so web's tooltip text is on the row.
                if (webhook.deliveryHealth?.failedPermanently == true) {
                    Text(
                        text = stringResource(R.string.settings_webhooks_will_not_retry),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = stringResource(
                            R.string.settings_webhooks_delivery_failing_permanently
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            IconButton(
                onClick = onTest,
                enabled = !testing,
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                if (testing) {
                    CircularProgressIndicator(modifier = Modifier.padding(4.dp), strokeWidth = 2.dp)
                } else {
                    // #205: the row-action label carries the webhook name so
                    // TalkBack doesn't read a bare "Test" on every row.
                    Icon(
                        Icons.Outlined.PlayArrow,
                        contentDescription = stringResource(
                            R.string.settings_webhooks_test_named,
                            webhook.name
                        )
                    )
                }
            }
            IconButton(onClick = onEdit, modifier = Modifier.focusRing(shape = CircleShape)) {
                // #205: the row-action label carries the webhook name so TalkBack
                // doesn't read a bare "Edit" on every row.
                Icon(
                    Icons.Outlined.Edit,
                    contentDescription = stringResource(
                        R.string.settings_webhooks_edit_named,
                        webhook.name
                    )
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.focusRing(shape = CircleShape)) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = stringResource(
                        R.string.settings_webhooks_delete_named,
                        webhook.name
                    )
                )
            }
        }
        TextButton(
            onClick = onToggleDeliveries,
            modifier = Modifier.padding(start = 4.dp).buttonFocusRing()
        ) {
            Text(
                stringResource(
                    if (expanded) R.string.settings_webhooks_hide_deliveries else R.string.settings_webhooks_show_deliveries
                ),
                style = MaterialTheme.typography.labelMedium
            )
        }
        if (expanded) {
            if (deliveries.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_webhooks_no_deliveries),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            } else {
                deliveries.take(5).forEach { delivery ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(
                            horizontal = 4.dp,
                            vertical = 2.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = delivery.statusCode?.toString()
                                ?: stringResource(R.string.settings_webhooks_delivery_error_short),
                            style = MaterialTheme.typography.labelSmall,
                            color =
                                delivery.statusCode?.let {
                                    if (it in
                                        200..299
                                    ) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    }
                                }
                                    ?: MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = delivery.eventType,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (delivery.failedPermanently == true) {
                            Text(
                                text = stringResource(R.string.settings_webhooks_will_not_retry),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        delivery.error?.let { error ->
                            Text(
                                text = error,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun WebhookEditorForm(
    initial: Webhook?,
    isSaving: Boolean,
    onConfirm: (WebhookInput) -> Unit,
    onBack: () -> Unit,
    saveError: ApiError? = null
) {
    // Saveable: the open editor outlives a rotation, and so must what was typed into it.
    var name by rememberSaveable { mutableStateOf(initial?.name ?: "") }
    var url by rememberSaveable { mutableStateOf(initial?.url ?: "") }
    var isActive by rememberSaveable { mutableStateOf(initial?.isActive ?: true) }
    var events by rememberSaveable { mutableStateOf(initial?.events?.toSet() ?: emptySet()) }
    // An event this app does not know (a newer server's) still gets a chip, to see and remove it.
    val offeredEvents = remember {
        (WEBHOOK_EVENTS + initial?.events.orEmpty()).distinct()
    }
    // null = follow the server default; true/false is an explicit choice.
    var includeSensitive by rememberSaveable { mutableStateOf(initial?.includeSensitive) }

    val isDirty = name != initial?.name.orEmpty() ||
        url != initial?.url.orEmpty() ||
        isActive != (initial?.isActive ?: true) ||
        events != initial?.events.orEmpty().toSet() ||
        includeSensitive != initial?.includeSensitive
    // Declared before FormScaffold's unsaved-changes guard, which therefore wins while dirty.
    BackHandler(onBack = onBack)

    FormScaffold(
        title = stringResource(
            if (initial == null) {
                R.string.settings_webhooks_add_screen_title
            } else {
                R.string.settings_webhooks_edit_screen_title
            }
        ),
        // The ViewModel ignores this while a save is unanswered.
        onBack = onBack,
        saveLabel = stringResource(R.string.settings_save),
        isSaving = isSaving,
        onSave = {
            onConfirm(
                WebhookInput(
                    name = name.trim(),
                    url = url.trim(),
                    events = events.toList(),
                    isActive = isActive,
                    includeSensitive = includeSensitive
                )
            )
        },
        snackbarHostState = remember { SnackbarHostState() },
        saveEnabled = name.isNotBlank() && url.isNotBlank() && events.isNotEmpty(),
        saveDisabledHint = stringResource(R.string.settings_webhooks_save_hint),
        isDirty = isDirty && !isSaving,
        entityLabel = stringResource(R.string.entity_webhook)
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // Outside the scrolling part, so it is seen wherever the form is scrolled to.
            saveError?.let {
                Text(
                    text = it.localizedMessage(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ThemedOutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.settings_webhooks_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ThemedOutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.settings_webhooks_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(R.string.settings_webhooks_events),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    offeredEvents.forEach { event ->
                        FilterChip(
                            selected = events.contains(event),
                            onClick = {
                                events = if (events.contains(
                                        event
                                    )
                                ) {
                                    events - event
                                } else {
                                    events + event
                                }
                            },
                            label = {
                                Text(
                                    eventLabel(event),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            modifier = Modifier.focusRing()
                        )
                    }
                }
                // #199: a bare Switch has no text/contentDescription of its own — the
                // adjacent "Active" Text was a separate, unassociated node, so
                // TalkBack announced the switch with no name at all. Modifier.toggleable
                // on the row merges the label into the switch's accessible name.
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRing()
                        .toggleable(
                            value = isActive,
                            onValueChange = { isActive = it },
                            role = Role.Switch
                        ),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.settings_webhooks_active),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Switch(
                        checked = isActive,
                        onCheckedChange = null,
                        modifier = Modifier.focusRing(shape = CircleShape)
                    )
                }
                // Issue #2888: the same switch and v2.0.0 notice as web.
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRing()
                        .toggleable(
                            value = includeSensitive ?: true,
                            onValueChange = { includeSensitive = it },
                            role = Role.Switch
                        ),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.settings_webhooks_include_sensitive),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Switch(
                        checked = includeSensitive ?: true,
                        onCheckedChange = null,
                        modifier = Modifier.focusRing(shape = CircleShape)
                    )
                }
                Text(
                    text = stringResource(
                        if (includeSensitive == null) {
                            R.string.settings_webhooks_include_sensitive_default
                        } else {
                            R.string.settings_webhooks_include_sensitive_help
                        }
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (includeSensitive == null) {
                    TextButton(
                        onClick = { includeSensitive = true },
                        modifier = Modifier.buttonFocusRing()
                    ) {
                        Text(stringResource(R.string.settings_webhooks_keep_full_data))
                    }
                }
            }
        }
    }
}

/** The secret is shown once, so only OK closes it: not Back or an outside tap. */
@Composable
private fun SecretRevealDialog(secret: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val title = stringResource(R.string.settings_webhooks_secret_title)
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_webhooks_secret_warning))
                ThemedOutlinedTextField(
                    value = secret,
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.settings_ok)) }
        },
        dismissButton = {
            TextButton(
                onClick = { copySensitive(context, title, secret) },
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.settings_api_tokens_copy)) }
        }
    )
}

/**
 * Issue #2920: the server's own error text when it sent one, else a line in
 * the UI language (never a hand-built English "status …").
 */
@Composable
private fun DeliveryFailure.message(): String = serverText
    ?: statusCode?.let { stringResource(R.string.settings_webhooks_delivery_failed_status, it) }
    ?: stringResource(R.string.settings_webhooks_delivery_failed)
