package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.CalendarSubscriptionInput
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.formatInstant
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Calendar (CalDAV/iCal) subscription list/create/edit/delete/sync-now, plus
 * a read-only contact (CardDAV) subscription health list -- issue #390's
 * Android follow-up (#628). Mirrors web's `CalendarSyncSettings.tsx`: delete
 * is confirmed first, and creating a calendar triggers its first sync
 * immediately for feedback (handled in [CalendarSubscriptionActions]).
 */
@Composable
fun CalendarSyncScreen(onBack: () -> Unit, viewModel: CalendarSyncViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    CalendarSyncContent(
        state = state,
        onBack = onBack,
        onSync = viewModel::sync,
        onOpenCalendarEditor = viewModel::openCalendarEditor,
        onCloseCalendarEditor = viewModel::closeCalendarEditor,
        onSaveCalendar = viewModel::saveCalendar,
        onDelete = viewModel::delete,
        onRefresh = viewModel::load,
        onOpenContactEditor = viewModel::openContactEditor,
        onCloseContactEditor = viewModel::closeContactEditor,
        onSaveContact = viewModel::saveContact,
        onDeleteContact = viewModel::deleteContact,
        onSyncContact = viewModel::syncContact
    )
}

/**
 * Stateless content, split out from [CalendarSyncScreen] (mirroring
 * [TwoFactorScreen]'s `TwoFactorContent` split) so tests can exercise every
 * loading/empty/error/dialog branch directly with a plain [CalendarSyncUiState]
 * instead of a real [CalendarSyncViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarSyncContent(
    state: CalendarSyncUiState,
    onBack: () -> Unit = {},
    onSync: (CalendarSubscription) -> Unit = {},
    onDelete: (CalendarSubscription) -> Unit = {},
    onRefresh: () -> Unit = {},
    onOpenCalendarEditor: (CalendarSubscription?) -> Unit = {},
    onCloseCalendarEditor: () -> Unit = {},
    onSaveCalendar: (CalendarSubscriptionInput) -> Unit = {},
    onOpenContactEditor: (ContactSubscription?) -> Unit = {},
    onCloseContactEditor: () -> Unit = {},
    onSaveContact: (ContactSubscriptionForm) -> Unit = {},
    onDeleteContact: (ContactSubscription) -> Unit = {},
    onSyncContact: (ContactSubscription) -> Unit = {}
) {
    var deletingCalendar by remember { mutableStateOf<CalendarSubscription?>(null) }
    var deletingContact by remember { mutableStateOf<ContactSubscription?>(null) }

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
                        stringResource(R.string.settings_calendar_sync_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = { onOpenCalendarEditor(null) }) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.settings_calendar_sync_add)
                )
            }
        }
    ) { padding ->
        RefreshableContent(
            isRefreshing = state.isLoading && !state.isEmpty,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().padding(padding)
        ) {
            if (state.isLoading && state.isEmpty) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = FabListContentPadding
                ) {
                    item {
                        Text(
                            text = stringResource(R.string.settings_calendar_sync_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    if (state.error != null) {
                        item {
                            Text(
                                text = state.error.localizedMessage().orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .semantics { liveRegion = LiveRegionMode.Assertive }
                            )
                        }
                    }
                    state.unconfirmedCalendarSyncName?.let { name ->
                        item {
                            Text(
                                text = stringResource(
                                    R.string.settings_contact_sync_unconfirmed,
                                    name
                                ),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                            )
                        }
                    }
                    state.lastSyncResult?.let { result ->
                        item {
                            Text(
                                text = stringResource(
                                    R.string.settings_contact_sync_result_for,
                                    state.lastSyncName.orEmpty(),
                                    pluralStringResource(
                                        R.plurals.settings_calendar_sync_sync_success,
                                        result.created,
                                        result.created,
                                        result.updated,
                                        result.skipped
                                    )
                                ),
                                color = MaterialTheme.colorScheme.tertiary,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                            )
                        }
                    }
                    if (state.calendars.isEmpty() &&
                        !state.isLoading &&
                        !state.calendarListFailed
                    ) {
                        item {
                            EmptyState(
                                title = stringResource(R.string.settings_calendar_sync_empty),
                                actionLabel = stringResource(R.string.settings_calendar_sync_add),
                                onAction = { onOpenCalendarEditor(null) }
                            )
                        }
                    }
                    items(state.calendars, key = { "cal-${it.id}" }) { calendar ->
                        CalendarSubscriptionRow(
                            calendar = calendar,
                            syncing = state.syncingIds.contains(calendar.id),
                            deleting = state.deletingIds.contains(calendar.id),
                            onSync = { onSync(calendar) },
                            onEdit = { onOpenCalendarEditor(calendar) },
                            onDelete = { deletingCalendar = calendar }
                        )
                    }
                    item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
                    item {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_contact_sync_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f).semantics { heading() }
                                )
                                TextButton(
                                    onClick = { onOpenContactEditor(null) },
                                    modifier = Modifier.buttonFocusRing()
                                ) {
                                    Text(stringResource(R.string.settings_contact_sync_add))
                                }
                            }
                            Text(
                                text = stringResource(R.string.settings_contact_sync_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            state.unconfirmedSyncName?.let { name ->
                                Text(
                                    text = stringResource(
                                        R.string.settings_contact_sync_unconfirmed,
                                        name
                                    ),
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                            state.lastContactSyncResult?.let { result ->
                                Text(
                                    text = stringResource(
                                        R.string.settings_contact_sync_result_for,
                                        state.lastContactSyncName.orEmpty(),
                                        pluralStringResource(
                                            R.plurals.settings_contact_sync_sync_success,
                                            result.created,
                                            result.created,
                                            result.updated,
                                            result.archived,
                                            result.skipped
                                        )
                                    ),
                                    color = MaterialTheme.colorScheme.tertiary,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                        }
                    }
                    if (state.contactSubscriptions.isEmpty() &&
                        !state.isLoading &&
                        state.error == null &&
                        !state.contactListFailed
                    ) {
                        item {
                            Text(
                                text = stringResource(R.string.settings_contact_sync_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }
                    items(
                        state.contactSubscriptions,
                        key = { "contact-${it.id}" }
                    ) { subscription ->
                        ContactSubscriptionRow(
                            subscription = subscription,
                            syncing = state.syncingContactIds.contains(subscription.id),
                            deleting = state.deletingContactIds.contains(subscription.id),
                            onSync = { onSyncContact(subscription) },
                            onEdit = { onOpenContactEditor(subscription) },
                            onDelete = { deletingContact = subscription }
                        )
                    }
                }
            }
        }
    }

    state.calendarEditor?.let { editor ->
        CalendarEditorDialog(
            editor = editor,
            onConfirm = onSaveCalendar,
            onDismiss = onCloseCalendarEditor
        )
    }

    deletingCalendar?.let { calendar ->
        AlertDialog(
            onDismissRequest = { deletingCalendar = null },
            title = { Text(stringResource(R.string.settings_calendar_sync_delete_title)) },
            text = {
                Text(
                    stringResource(R.string.settings_calendar_sync_delete_body, calendar.name)
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(calendar)
                        deletingCalendar = null
                    },
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { deletingCalendar = null },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }

    state.contactEditor?.let { editor ->
        ContactSubscriptionEditorDialog(
            editor = editor,
            onConfirm = onSaveContact,
            onDismiss = onCloseContactEditor
        )
    }

    deletingContact?.let { contact ->
        ContactSubscriptionDeleteDialog(
            subscription = contact,
            onConfirm = {
                onDeleteContact(contact)
                deletingContact = null
            },
            onDismiss = { deletingContact = null }
        )
    }
}

@Composable
internal fun CalendarSubscriptionRow(
    calendar: CalendarSubscription,
    syncing: Boolean,
    onSync: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    deleting: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = calendar.name, style = MaterialTheme.typography.bodyLarge)
                if (!calendar.syncEnabled) {
                    Text(
                        text = stringResource(R.string.settings_calendar_sync_disabled),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (calendar.lastSyncStatus == "error") {
                    Text(
                        text = if (calendar.consecutiveFailures > 1) {
                            pluralStringResource(
                                R.plurals.settings_calendar_sync_sync_failed_count,
                                calendar.consecutiveFailures,
                                calendar.consecutiveFailures
                            )
                        } else {
                            stringResource(R.string.settings_calendar_sync_sync_failed)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            Text(
                text = "${calendar.url} — ${lastSyncedLine(calendar.lastSyncedAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            SyncHealthSection(
                consecutiveFailures = calendar.consecutiveFailures,
                incidentFirstFailureAt = calendar.incidentFirstFailureAt,
                lastSuccessAt = calendar.lastSuccessAt,
                lastSyncStatus = calendar.lastSyncStatus,
                lastRunStats = calendar.lastRunStats,
                terminalFailureAt = calendar.terminalFailureAt,
                terminalReason = calendar.terminalReason,
                terminalReasonParams = calendar.terminalReasonParams,
                includeArchived = false
            )
        }
        AccessibleIconButton(onClick = onSync, enabled = !syncing && !deleting) {
            if (syncing) {
                CircularProgressIndicator(modifier = Modifier.padding(4.dp), strokeWidth = 2.dp)
            } else {
                // #205-equivalent: the row-action label carries the calendar
                // name so TalkBack doesn't read a bare "Sync now" on every row.
                Icon(
                    Icons.Outlined.Sync,
                    contentDescription = stringResource(
                        R.string.settings_calendar_sync_sync_now_named,
                        calendar.name
                    )
                )
            }
        }
        AccessibleIconButton(onClick = onEdit, enabled = !deleting) {
            Icon(
                Icons.Outlined.Edit,
                contentDescription = stringResource(
                    R.string.settings_calendar_sync_edit_named,
                    calendar.name
                )
            )
        }
        AccessibleIconButton(onClick = onDelete, enabled = !deleting) {
            Icon(
                Icons.Outlined.Delete,
                contentDescription = stringResource(
                    R.string.settings_calendar_sync_delete_named,
                    calendar.name
                )
            )
        }
    }
}

/**
 * The sync-health line shared by calendar and contact subscription rows
 * (issue #390 / INT-04 #467): a terminal failure gets its own dedicated
 * notice; otherwise a standing failure shows how long it's been failing and
 * when it last worked, and a healthy sync shows the last run's tallies.
 * Mirrors web's `renderHealthLine` / `renderTerminalNotice`.
 */
@Composable
internal fun SyncHealthSection(
    consecutiveFailures: Int,
    incidentFirstFailureAt: String?,
    lastSuccessAt: String?,
    lastSyncStatus: String,
    lastRunStats: Map<String, Int>,
    terminalFailureAt: String?,
    terminalReason: String,
    terminalReasonParams: Map<String, String>,
    includeArchived: Boolean
) {
    Column {
        if (terminalFailureAt != null) {
            Text(
                text = stringResource(R.string.settings_sync_health_terminal_title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = terminalReasonText(terminalReason, terminalReasonParams),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
            Text(
                text = staleLine(lastSuccessAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
            return
        }
        if (consecutiveFailures > 0) {
            val since = incidentFirstFailureAt?.let { formatInstant(it) }
                ?: stringResource(R.string.settings_calendar_sync_never_synced)
            val lastGood = lastSuccessAt?.let {
                stringResource(
                    R.string.settings_sync_health_last_success,
                    formatInstant(it)
                )
            }
                ?: stringResource(R.string.settings_sync_health_never_succeeded)
            Text(
                text = pluralStringResource(
                    R.plurals.settings_sync_health_failing,
                    consecutiveFailures,
                    since,
                    consecutiveFailures
                ) + " · " + lastGood,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
            return
        }
        if (lastSyncStatus == "success" && lastRunStats.isNotEmpty()) {
            val text = if (includeArchived) {
                pluralStringResource(
                    R.plurals.settings_sync_health_last_run_contacts,
                    lastRunStats["created"] ?: 0,
                    lastRunStats["created"] ?: 0,
                    lastRunStats["updated"] ?: 0,
                    lastRunStats["archived"] ?: 0,
                    lastRunStats["skipped"] ?: 0
                )
            } else {
                pluralStringResource(
                    R.plurals.settings_sync_health_last_run,
                    lastRunStats["created"] ?: 0,
                    lastRunStats["created"] ?: 0,
                    lastRunStats["updated"] ?: 0,
                    lastRunStats["skipped"] ?: 0
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun lastSyncedLine(lastSyncedAt: String?): String = lastSyncedAt?.let {
    stringResource(
        R.string.settings_calendar_sync_last_synced,
        formatInstant(it)
    )
}
    ?: stringResource(R.string.settings_calendar_sync_never_synced)

/** i18n key text for the actionable message behind a terminal failure reason (INT-04, #467). */
@Composable
private fun terminalReasonText(reason: String, params: Map<String, String>): String =
    when (reason) {
        "auth-expiry" -> stringResource(R.string.settings_sync_health_terminal_auth_expiry)

        "authz-revoked" -> stringResource(R.string.settings_sync_health_terminal_authz_revoked)

        "remote-resource-deleted" -> stringResource(
            R.string.settings_sync_health_terminal_remote_deleted
        )

        // Issue #3451: the server moved the collection with a 301/302/303.
        "redirected" -> params["url"]?.let { url ->
            stringResource(R.string.settings_sync_health_terminal_redirected, url)
        } ?: stringResource(R.string.settings_sync_health_terminal_redirected_no_url)

        else -> stringResource(R.string.settings_sync_health_terminal_generic)
    }

/**
 * Staleness line (INT-04 #467 action 6): stays useful even when the failure
 * classification is wrong -- "last successful sync N days ago".
 */
@Composable
private fun staleLine(lastSuccessAt: String?): String {
    val days = daysSince(
        lastSuccessAt
    ) ?: return stringResource(R.string.settings_sync_health_stale_never)
    return if (days >= 2) {
        pluralStringResource(R.plurals.settings_sync_health_stale_days, days, days)
    } else {
        stringResource(R.string.settings_sync_health_stale_recent, formatSyncDate(lastSuccessAt!!))
    }
}

/** Whole days between [iso] and now, or null when [iso] is null/unparseable. */
private fun daysSince(iso: String?): Int? {
    if (iso.isNullOrBlank()) return null
    return runCatching {
        maxOf(0L, Duration.between(Instant.parse(iso), Instant.now()).toDays()).toInt()
    }.getOrNull()
}

/** Locale-aware date only, used by the staleness line (web's toLocaleDateString). */
private fun formatSyncDate(iso: String): String = runCatching {
    val instant = Instant.parse(iso)
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        .withZone(ZoneId.systemDefault())
        .format(instant)
}.getOrDefault(iso)

/**
 * Add/edit form for a calendar. The fields are [CalendarEditorState.draft]; the typed password
 * lives only in this composition, as in [ContactSubscriptionEditorDialog].
 */
@Suppress("LongMethod")
@Composable
internal fun CalendarEditorDialog(
    editor: CalendarEditorState,
    onConfirm: (CalendarSubscriptionInput) -> Unit,
    onDismiss: () -> Unit
) {
    val initial = editor.subscription
    val draft = editor.draft
    var password by remember(draft) { mutableStateOf("") }
    val passwordLost = draft.passwordTyped && password.isEmpty()

    val hasPassword = initial?.hasPassword ?: false
    val originalUsername = initial?.username ?: ""

    AlertDialog(
        onDismissRequest = { if (editor.canClose) onDismiss() },
        title = {
            Text(
                stringResource(
                    if (initial ==
                        null
                    ) {
                        R.string.settings_calendar_sync_add_title
                    } else {
                        R.string.settings_calendar_sync_edit_title
                    }
                )
            )
        },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_calendar_sync_dialog_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ThemedOutlinedTextField(
                    value = draft.name,
                    onValueChange = { draft.name = it },
                    label = { Text(stringResource(R.string.settings_calendar_sync_name)) },
                    singleLine = true
                )
                ThemedOutlinedTextField(
                    value = draft.url,
                    onValueChange = { draft.url = it },
                    label = { Text(stringResource(R.string.settings_calendar_sync_url)) },
                    singleLine = true,
                    supportingText = {
                        Text(
                            stringResource(R.string.settings_calendar_sync_url_help)
                        )
                    }
                )
                if (draft.url.trim().lowercase().startsWith("http://") &&
                    (draft.username.trim().isNotEmpty() || password.isNotEmpty() || hasPassword)
                ) {
                    Text(
                        text = stringResource(R.string.settings_calendar_sync_insecure_url_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                ThemedOutlinedTextField(
                    value = draft.username,
                    onValueChange = { draft.username = it },
                    label = { Text(stringResource(R.string.settings_calendar_sync_username)) },
                    singleLine = true,
                    supportingText = {
                        Text(
                            stringResource(R.string.settings_calendar_sync_credentials_optional)
                        )
                    }
                )
                ThemedOutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        draft.passwordTyped = it.isNotEmpty()
                    },
                    label = { Text(stringResource(R.string.settings_calendar_sync_password)) },
                    singleLine = true,
                    secure = true,
                    supportingText = if (hasPassword || passwordLost) {
                        {
                            Column {
                                if (hasPassword) {
                                    Text(
                                        stringResource(
                                            R.string.settings_calendar_sync_password_keep
                                        )
                                    )
                                }
                                if (passwordLost) {
                                    Text(
                                        text = stringResource(
                                            R.string.settings_contact_sync_password_lost
                                        ),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    } else {
                        null
                    }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ThemedOutlinedTextField(
                        value = draft.pastDays,
                        onValueChange = { draft.pastDays = it },
                        label = { Text(stringResource(R.string.settings_calendar_sync_past_days)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    ThemedOutlinedTextField(
                        value = draft.futureDays,
                        onValueChange = { draft.futureDays = it },
                        label = {
                            Text(
                                stringResource(R.string.settings_calendar_sync_future_days)
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .focusRing(placement = FocusRingPlacement.Row)
                        .toggleable(
                            value = draft.syncEnabled,
                            role = Role.Switch,
                            onValueChange = { draft.syncEnabled = it }
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Switch(
                        checked = draft.syncEnabled,
                        onCheckedChange = null,
                        modifier = Modifier.focusRing()
                    )
                    Text(stringResource(R.string.settings_calendar_sync_auto_sync))
                }
                editor.error?.let { error ->
                    Text(
                        text = error.localizedMessage(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Assertive
                        }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        CalendarSubscriptionInput(
                            name = draft.name.trim(),
                            url = draft.url.trim(),
                            username = draft.username.trim(),
                            password = password,
                            // Clear a stored password when the user removed the username of a
                            // previously protected calendar and left the password empty.
                            clearPassword = initial != null &&
                                hasPassword &&
                                originalUsername.isNotEmpty() &&
                                draft.username.trim().isEmpty() &&
                                password.isEmpty(),
                            syncEnabled = draft.syncEnabled,
                            pastDays = parseDays(draft.pastDays, DEFAULT_PAST_DAYS),
                            futureDays = parseDays(draft.futureDays, DEFAULT_FUTURE_DAYS)
                        )
                    )
                },
                enabled = !editor.isSaving &&
                    draft.name.isNotBlank() &&
                    draft.url.isNotBlank(),
                modifier = Modifier.buttonFocusRing()
            ) {
                if (editor.isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 4.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(stringResource(R.string.settings_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = editor.canClose,
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.settings_cancel)) }
        }
    )
}

private fun parseDays(value: String, fallback: Int): Int {
    val parsed = value.toIntOrNull()
    return if (parsed != null && parsed >= 0) parsed else fallback
}
