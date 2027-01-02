package com.mycorrhizal.crm.feature.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.FormScaffold
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.formatInstant

private const val KIND_AGGREGATE = "aggregate"
private const val KIND_CONTACT = "contact"
private const val DETAIL_HEADLINES = "headlines"
private const val DETAIL_FULL = "full"
private const val MAX_FEED_NAME_CHARS = 100

/**
 * Issue #3902: Settings > Integrations > Feeds. Lists private Atom feeds and lets
 * the user create an aggregate feed, rotate one (revoke its URL and issue a new
 * one), revoke one or revoke all. The one-time URL is a credential: it is shown
 * only in [FeedUrlDialog] until **Done, I saved it** is chosen, never logged, and
 * never put in saved instance state. Back and a tap outside do not dismiss it.
 */
@Composable
fun FeedsScreen(onBack: () -> Unit, viewModel: FeedsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    FeedsContent(
        state = state,
        onBack = onBack,
        onRetry = viewModel::load,
        onOpenCreate = viewModel::openCreate,
        onEditDraft = viewModel::editDraft,
        onCloseCreate = viewModel::closeCreate,
        onCreate = viewModel::create,
        onRotate = viewModel::rotate,
        onRevoke = viewModel::revoke,
        onRevokeAll = viewModel::revokeAll,
        onClearError = viewModel::clearError,
        onDismissRevealedUrl = viewModel::dismissRevealedUrl
    )
}

@Suppress("LongMethod", "LongParameterList")
@Composable
fun FeedsContent(
    state: FeedsUiState,
    onBack: () -> Unit = {},
    onRetry: () -> Unit = {},
    onOpenCreate: (String) -> Unit = {},
    onEditDraft: (FeedDraft) -> Unit = {},
    onCloseCreate: () -> Unit = {},
    onCreate: (String, String) -> Unit = { _, _ -> },
    onRotate: (Feed) -> Unit = {},
    onRevoke: (Feed) -> Unit = {},
    onRevokeAll: () -> Unit = {},
    onClearError: () -> Unit = {},
    onDismissRevealedUrl: () -> Unit = {}
) {
    var rotatingFeed by remember { mutableStateOf<Feed?>(null) }
    var revokingFeed by remember { mutableStateOf<Feed?>(null) }
    var revokeAllOpen by remember { mutableStateOf(false) }
    // Above the form/list switch, so the list is where it was when the form closes.
    val listScroll = rememberScrollState()

    val editor = state.editor
    val defaultName = stringResource(R.string.settings_feeds_all_contacts)

    if (editor != null) {
        FeedCreateForm(
            draft = editor,
            isSaving = state.isSaving,
            error = state.error,
            unconfirmed = state.warnings.filterNot { it.rotated }.distinctBy { it.name },
            onEdit = onEditDraft,
            onBack = onCloseCreate,
            onCreate = { onCreate(editor.name, editor.detail) }
        )
    } else {
        // Leaving cancels the request, and with it the only copy of the new address.
        BackHandler(enabled = state.isIssuing) {}
        SettingsScaffold(
            title = stringResource(R.string.settings_feeds_title),
            onBack = onBack,
            backEnabled = !state.isIssuing
        ) { padding ->
            SettingsColumn(modifier = padding, scrollState = listScroll) {
                Text(
                    text = stringResource(R.string.settings_feeds_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onOpenCreate(defaultName) },
                        enabled = state.hasLoaded && !state.isSaving,
                        modifier = Modifier.weight(1f).buttonFocusRing()
                    ) {
                        Text(stringResource(R.string.settings_feeds_create_button))
                    }
                    OutlinedButton(
                        onClick = {
                            onClearError()
                            revokeAllOpen = true
                        },
                        enabled = state.feeds.isNotEmpty() && !state.isSaving,
                        modifier = Modifier.weight(1f).buttonFocusRing()
                    ) {
                        Text(stringResource(R.string.settings_feeds_revoke_all_button))
                    }
                }
                state.error?.let { ErrorLine(it) }
                state.warnings.distinctBy { it.name to it.rotated }
                    .forEach { UnconfirmedNotice(it) }
                if (state.isIssuing) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.revokedAllCount?.let { count ->
                    Text(
                        text = pluralStringResource(
                            R.plurals.settings_feeds_revoke_all_success,
                            count,
                            count
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                val loadError = state.loadError
                // Rows from an earlier read stay, but must not pass for the current list.
                if (loadError != null && state.feeds.isNotEmpty()) {
                    ErrorLine(loadError)
                    TextButton(onClick = onRetry, modifier = Modifier.buttonFocusRing()) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
                when {
                    state.isLoading && state.feeds.isEmpty() -> Box(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }

                    state.feeds.isEmpty() && loadError != null -> ErrorState(
                        error = loadError,
                        onRetry = onRetry
                    )

                    state.feeds.isEmpty() -> EmptyState(
                        title = stringResource(R.string.settings_feeds_no_feeds)
                    )

                    else -> state.feeds.forEach { feed ->
                        FeedRow(
                            feed = feed,
                            actionsEnabled = !state.isSaving,
                            onRotate = { rotatingFeed = feed },
                            onRevoke = { revokingFeed = feed }
                        )
                    }
                }
            }
        }
    }

    rotatingFeed?.let { feed ->
        FeedConfirmDialog(
            title = stringResource(R.string.settings_feeds_rotate_dialog_title),
            message = stringResource(R.string.settings_feeds_rotate_dialog_message, feed.name),
            confirmLabel = stringResource(R.string.settings_feeds_rotate_dialog_confirm),
            onConfirm = {
                rotatingFeed = null
                onRotate(feed)
            },
            onDismiss = { rotatingFeed = null }
        )
    }

    revokingFeed?.let { feed ->
        FeedConfirmDialog(
            title = stringResource(R.string.settings_feeds_revoke_dialog_title),
            message = stringResource(R.string.settings_feeds_revoke_dialog_message, feed.name),
            confirmLabel = stringResource(R.string.settings_feeds_revoke_dialog_confirm),
            onConfirm = {
                revokingFeed = null
                onRevoke(feed)
            },
            onDismiss = { revokingFeed = null }
        )
    }

    if (revokeAllOpen) {
        val count = state.feeds.size
        FeedConfirmDialog(
            title = stringResource(R.string.settings_feeds_revoke_all_dialog_title),
            message = pluralStringResource(
                R.plurals.settings_feeds_revoke_all_dialog_message,
                count,
                count
            ),
            confirmLabel = stringResource(R.string.settings_feeds_revoke_all_dialog_confirm),
            onConfirm = {
                revokeAllOpen = false
                onRevokeAll()
            },
            onDismiss = { revokeAllOpen = false }
        )
    }

    state.revealedUrl?.let { url ->
        FeedUrlDialog(
            url = url,
            rotated = state.revealedRotated,
            onDone = onDismissRevealedUrl
        )
    }
}

@Composable
private fun ErrorLine(error: ApiError) {
    Text(
        text = error.localizedMessage(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive }
    )
}

@Composable
private fun UnconfirmedNotice(feed: UnconfirmedFeed) {
    val text = if (feed.rotated) {
        R.string.settings_feeds_unconfirmed_rotate
    } else {
        R.string.settings_feeds_unconfirmed_create
    }
    Text(
        text = stringResource(text, feed.name),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive }
    )
}

@Composable
private fun FeedRow(
    feed: Feed,
    actionsEnabled: Boolean,
    onRotate: () -> Unit,
    onRevoke: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("feed-row-${feed.id}")
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = feed.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = kindLabel(feed.kind),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = detailLabel(feed.detail),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(
                    R.string.settings_label_value,
                    stringResource(R.string.settings_feeds_columns_last_accessed),
                    feed.lastAccessedAt?.takeIf { it.isNotBlank() }?.let { formatInstant(it) }
                        ?: stringResource(R.string.settings_feeds_never)
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        AccessibleIconButton(onClick = onRotate, enabled = actionsEnabled) {
            Icon(
                Icons.Outlined.Autorenew,
                contentDescription = stringResource(
                    R.string.settings_feeds_rotate_aria,
                    feed.name
                )
            )
        }
        AccessibleIconButton(onClick = onRevoke, enabled = actionsEnabled) {
            Icon(
                Icons.Outlined.Block,
                contentDescription = stringResource(
                    R.string.settings_feeds_revoke_aria,
                    feed.name
                )
            )
        }
    }
}

/** Known kinds and detail levels map to their labels; a newer server's token is not shown as one. */
@Composable
private fun kindLabel(kind: String): String = when (kind) {
    KIND_AGGREGATE -> stringResource(R.string.settings_feeds_kind_aggregate)
    KIND_CONTACT -> stringResource(R.string.settings_feeds_kind_contact)
    else -> kind
}

@Composable
private fun detailLabel(detail: String): String = when (detail) {
    DETAIL_HEADLINES -> stringResource(R.string.settings_feeds_detail_headlines)
    DETAIL_FULL -> stringResource(R.string.settings_feeds_detail_full)
    else -> detail
}

@Composable
private fun FeedCreateForm(
    draft: FeedDraft,
    isSaving: Boolean,
    error: ApiError?,
    unconfirmed: List<UnconfirmedFeed>,
    onEdit: (FeedDraft) -> Unit,
    onBack: () -> Unit,
    onCreate: () -> Unit
) {
    val detail = draft.detail
    val trimmedName = draft.name.trim()
    val canCreate = trimmedName.isNotEmpty() && trimmedName.length <= MAX_FEED_NAME_CHARS
    // The form opens with a name already in it, translated, so compare with what it opened with.
    val openedName = rememberSaveable { draft.name }
    val isDirty = draft.name != openedName || detail != DETAIL_HEADLINES
    // Declared before FormScaffold's unsaved-changes guard, which therefore wins while dirty.
    // It also holds Back while the create is unanswered: the ViewModel then ignores [onBack].
    BackHandler(onBack = onBack)

    FormScaffold(
        title = stringResource(R.string.settings_feeds_create_screen_title),
        onBack = onBack,
        saveLabel = stringResource(R.string.settings_feeds_create_dialog_create_button),
        isSaving = isSaving,
        onSave = onCreate,
        snackbarHostState = remember { SnackbarHostState() },
        saveEnabled = canCreate,
        saveDisabledHint = stringResource(R.string.settings_feeds_save_hint),
        isDirty = isDirty && !isSaving,
        entityLabel = stringResource(R.string.entity_feed)
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // Outside the scrolling part, so it is seen wherever the form is scrolled to.
            error?.let {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { ErrorLine(it) }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_feeds_create_dialog_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                unconfirmed.forEach { UnconfirmedNotice(it) }
                ThemedOutlinedTextField(
                    value = draft.name,
                    onValueChange = { onEdit(draft.copy(name = it)) },
                    label = {
                        Text(stringResource(R.string.settings_feeds_create_dialog_name_label))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(R.string.settings_feeds_create_dialog_detail_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                DetailOption(
                    detail = DETAIL_HEADLINES,
                    selected = detail == DETAIL_HEADLINES,
                    help = stringResource(R.string.settings_feeds_detail_help_headlines),
                    onSelect = { onEdit(draft.copy(detail = DETAIL_HEADLINES)) }
                )
                DetailOption(
                    detail = DETAIL_FULL,
                    selected = detail == DETAIL_FULL,
                    help = stringResource(R.string.settings_feeds_detail_help_full),
                    onSelect = { onEdit(draft.copy(detail = DETAIL_FULL)) }
                )
                if (detail == DETAIL_FULL) {
                    Text(
                        text = stringResource(R.string.settings_feeds_create_dialog_full_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text(
                    text = stringResource(R.string.settings_feeds_create_dialog_reader_copy_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DetailOption(detail: String, selected: Boolean, help: String, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Row)
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            modifier = Modifier.focusRing(shape = CircleShape).clearAndSetSemantics {}
        )
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(
                text = stringResource(
                    if (detail == DETAIL_FULL) {
                        R.string.settings_feeds_detail_full
                    } else {
                        R.string.settings_feeds_detail_headlines
                    }
                ),
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = help,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun FeedConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.buttonFocusRing()) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.settings_cancel))
            }
        }
    )
}

/**
 * The one-time subscription address dialog. It is the only place the address is
 * rendered; the warning cannot be dismissed accidentally (Back or a tap outside
 * do nothing) and [onDone] clears it from the view model.
 */
@Composable
private fun FeedUrlDialog(url: String, rotated: Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = {},
        title = {
            Text(
                stringResource(
                    if (rotated) {
                        R.string.settings_feeds_rotated_dialog_title
                    } else {
                        R.string.settings_feeds_created_dialog_title
                    }
                )
            )
        },
        text = {
            // Large text must not push Copy and Share out of reach.
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_feeds_url_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.settings_feeds_url_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace
                )
                val urlLabel = stringResource(R.string.settings_feeds_url_label)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { copySensitive(context, urlLabel, url) },
                        modifier = Modifier.buttonFocusRing()
                    ) {
                        Text(stringResource(R.string.settings_feeds_url_copy))
                    }
                    OutlinedButton(
                        onClick = { shareFeedUrl(context, url) },
                        modifier = Modifier.buttonFocusRing()
                    ) {
                        Text(stringResource(R.string.shares_share_button))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDone, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.settings_feeds_created_dialog_done))
            }
        }
    )
}

/**
 * Copies exactly [secret]. [label] must not contain it, and the clip is marked
 * sensitive so Android hides its contents from the clipboard preview.
 */
internal fun copySensitive(context: Context, label: String, secret: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, secret)
    clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    clipboard.setPrimaryClip(clip)
}

/** Shares exactly [url] as plain text; no chooser title or extra carries the address. */
private fun shareFeedUrl(context: Context, url: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
    }
    context.startActivity(Intent.createChooser(send, null))
}
