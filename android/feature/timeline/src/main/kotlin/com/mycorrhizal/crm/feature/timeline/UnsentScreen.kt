package com.mycorrhizal.crm.feature.timeline

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import kotlinx.coroutines.launch

/**
 * ADR 0052: the one place listing everything not sent and everything that may have been lost.
 * Reached from the Data destination.
 */
// A provider is forwarded, not a model: it is only called once a row is tapped.
@Suppress("ViewModelForwarding")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnsentScreen(
    onBack: () -> Unit,
    onEditUnsent: (UnsentItem) -> Unit,
    onOpenContact: (Int) -> Unit,
    onSaveAgain: (LostItem) -> Unit,
    viewModel: UnsentViewModel = hiltViewModel(),
    sheetModel: @Composable () -> UnsentSheetViewModel = { hiltViewModel() }
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var unsentSelected by remember { mutableStateOf<UnsentItem?>(null) }
    var lostSelected by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmingRemoveAll by rememberSaveable { mutableStateOf(false) }

    val losses = state?.losses
    val unseen = losses?.entries?.count { !it.seen } ?: 0
    LaunchedEffect(unseen) { if (unseen > 0) viewModel.markSeen() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.unsent_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.focusRing(shape = CircleShape)) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    if (losses != null && (losses.entries.isNotEmpty() || losses.dropped > 0)) {
                        OverflowMenu(onRemoveAll = { confirmingRemoveAll = true })
                    }
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        val current = state
        val modifier = Modifier.fillMaxSize().padding(padding)
        when {
            current == null -> LoadingSkeleton(modifier = modifier)

            !current.available -> Unavailable(
                onTryAgain = viewModel::retryOpen,
                onDelete = viewModel::deleteUnreadable,
                modifier = modifier
            )

            else -> UnsentList(
                state = current,
                held = { group ->
                    val label = stringResource(R.string.unsent_heading)
                    val copied = stringResource(R.string.loss_copied)
                    HeldItemsSection(
                        held = group,
                        onSameServer = viewModel::sameServer,
                        onDiscardAll = viewModel::discardAllHeld,
                        onCopy = { text ->
                            copySensitive(context, label, text)
                            // From Android 13 the system shows what was copied itself.
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                scope.launch { snackbar.showSnackbar(copied) }
                            }
                        },
                        onDiscard = viewModel::discardHeld
                    )
                },
                onUnsentClick = { unsentSelected = it },
                onLostClick = { lostSelected = it.id },
                modifier = modifier
            )
        }
    }

    UnsentSheet(
        item = unsentSelected,
        showMessage = { snackbar.showSnackbar(it) },
        onClose = { unsentSelected = null },
        onEdit = onEditUnsent,
        model = sheetModel
    )

    losses?.entries?.firstOrNull { it.id == lostSelected }?.let { item ->
        val label = stringResource(R.string.unsent_losses_heading)
        val copied = stringResource(R.string.loss_copied)
        LostItemSheet(
            item = item,
            onDismiss = { lostSelected = null },
            onCopy = {
                lostSelected = null
                copySensitive(context, label, item.text())
                // From Android 13 the system shows what was copied itself.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    scope.launch { snackbar.showSnackbar(copied) }
                }
            },
            onOpenContact = {
                lostSelected = null
                onOpenContact(it)
            },
            onSaveAgain = {
                lostSelected = null
                onSaveAgain(item)
            },
            onRemove = {
                lostSelected = null
                viewModel.remove(item.id)
            }
        )
    }

    if (confirmingRemoveAll && losses != null) {
        // With only the dropped count left there are no entries to name.
        val count = losses.entries.size.takeIf { it > 0 } ?: losses.dropped
        ConfirmDialog(
            title = stringResource(R.string.loss_remove_all),
            message = pluralStringResource(R.plurals.loss_remove_all_message, count, count),
            confirm = stringResource(R.string.loss_remove_all),
            onConfirm = {
                confirmingRemoveAll = false
                viewModel.removeAll()
            },
            onCancel = { confirmingRemoveAll = false }
        )
    }
}

@Composable
private fun OverflowMenu(onRemoveAll: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.focusRing(shape = CircleShape)
        ) {
            Icon(
                Icons.Outlined.MoreVert,
                contentDescription = stringResource(R.string.cd_more_options)
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.loss_remove_all)) },
                onClick = {
                    expanded = false
                    onRemoveAll()
                },
                modifier = Modifier.menuItemFocusRing()
            )
        }
    }
}

@Composable
private fun UnsentList(
    state: UnsentUiState,
    onUnsentClick: (UnsentItem) -> Unit,
    onLostClick: (LostItem) -> Unit,
    modifier: Modifier = Modifier,
    held: @Composable (HeldGroup) -> Unit
) {
    LazyColumn(modifier = modifier) {
        state.held?.let { group -> item(key = "held") { held(group) } }
        item(key = "unsent") {
            if (state.items.isNotEmpty()) {
                UnsentItemsSection(state.items, onUnsentClick, showContacts = true)
            } else if (state.held == null) {
                // Held items are waiting too, so nothing may claim otherwise.
                SectionHeading(stringResource(R.string.unsent_heading))
                SectionText(stringResource(R.string.unsent_empty))
            }
        }
        item(key = "losses-heading") {
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            SectionHeading(stringResource(R.string.unsent_losses_heading))
            SectionText(stringResource(R.string.unsent_losses_intro))
        }
        items(state.losses.entries, key = { "lost-${it.id}" }) { item ->
            LostRow(item, onClick = { onLostClick(item) })
        }
        val dropped = state.losses.dropped
        if (dropped > 0) {
            item(key = "dropped") {
                SectionText(pluralStringResource(R.plurals.loss_dropped, dropped, dropped))
            }
        }
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { heading() }
    )
}

@Composable
private fun SectionText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun Unavailable(
    onTryAgain: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.unsent_db_unavailable),
            style = MaterialTheme.typography.bodyLarge
        )
        Button(onClick = onTryAgain, modifier = Modifier.fillMaxWidth().buttonFocusRing()) {
            Text(stringResource(R.string.unsent_try_again))
        }
        OutlinedButton(
            onClick = { confirming = true },
            modifier = Modifier.fillMaxWidth().buttonFocusRing()
        ) {
            Text(stringResource(R.string.unsent_delete_all))
        }
    }
    if (confirming) {
        ConfirmDialog(
            title = stringResource(R.string.unsent_delete_all),
            message = stringResource(R.string.unsent_delete_all_message),
            confirm = stringResource(R.string.unsent_delete_all),
            onConfirm = {
                confirming = false
                onDelete()
            },
            onCancel = { confirming = false }
        )
    }
}
