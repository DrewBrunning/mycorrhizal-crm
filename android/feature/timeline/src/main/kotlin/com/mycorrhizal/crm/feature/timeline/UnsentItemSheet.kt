package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.markdown.MarkdownText

private enum class UnsentAction(val label: Int) {
    EDIT(R.string.action_edit),
    TRY_AGAIN(R.string.unsent_try_again),
    SEND_AGAIN(R.string.unsent_send_again),
    DISCARD(R.string.unsent_discard)
}

/** What can be done with [item], in the order offered. */
private fun actions(item: UnsentItem, match: MatchResult?): List<UnsentAction> = when (item.state) {
    UnsentState.PENDING -> if (item.neverSent) {
        listOf(UnsentAction.EDIT, UnsentAction.DISCARD)
    } else {
        listOf(UnsentAction.TRY_AGAIN, UnsentAction.DISCARD)
    }

    UnsentState.FAILED -> listOfNotNull(
        UnsentAction.TRY_AGAIN.takeIf { item.canRetryFailure },
        UnsentAction.EDIT,
        UnsentAction.DISCARD
    )

    UnsentState.NEEDS_REVIEW -> if (match == MatchResult.MATCH) {
        listOf(UnsentAction.DISCARD, UnsentAction.SEND_AGAIN)
    } else {
        listOf(UnsentAction.SEND_AGAIN, UnsentAction.DISCARD)
    }
}

/**
 * ADR 0052: one unsent note or activity in full, with what can be done about it. Send again and
 * Discard ask first. [match] is the server check of a needs-review item, null while it runs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnsentItemSheet(
    item: UnsentItem,
    match: MatchResult?,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onTryAgain: () -> Unit,
    onSendAgain: () -> Unit,
    onDiscard: () -> Unit
) {
    var confirming by remember { mutableStateOf<UnsentAction?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            UnsentDetails(item)
            if (item.state == UnsentState.NEEDS_REVIEW) MatchLine(match)
            actions(item, match).forEach { action ->
                OutlinedButton(
                    onClick = {
                        when (action) {
                            UnsentAction.EDIT -> onEdit()
                            UnsentAction.TRY_AGAIN -> onTryAgain()
                            UnsentAction.SEND_AGAIN, UnsentAction.DISCARD -> confirming = action
                        }
                    },
                    modifier = Modifier.fillMaxWidth().buttonFocusRing()
                ) {
                    Text(stringResource(action.label))
                }
            }
        }
    }

    when (confirming) {
        UnsentAction.SEND_AGAIN -> Confirmation(
            title = null,
            message = stringResource(R.string.unsent_send_again_message),
            confirm = stringResource(R.string.unsent_send_again),
            onConfirm = {
                confirming = null
                onSendAgain()
            },
            onCancel = { confirming = null }
        )

        UnsentAction.DISCARD -> {
            val kept = stringResource(R.string.unsent_discard_message)
            val maybeSaved = stringResource(R.string.unsent_discard_maybe_saved)
            Confirmation(
                title = stringResource(
                    if (item.kind == UnsentKind.NOTE) {
                        R.string.unsent_discard_note_title
                    } else {
                        R.string.unsent_discard_activity_title
                    }
                ),
                message = if (item.neverSent) kept else "$kept $maybeSaved",
                confirm = stringResource(R.string.unsent_discard),
                onConfirm = {
                    confirming = null
                    onDiscard()
                },
                onCancel = { confirming = null }
            )
        }

        else -> Unit
    }
}

@Composable
private fun UnsentDetails(item: UnsentItem) {
    val isNote = item.kind == UnsentKind.NOTE
    Text(
        text = stringResource(if (isNote) R.string.cd_note else R.string.cd_activity),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() }
    )
    if (isNote) {
        MarkdownText(source = item.note?.content.orEmpty())
    } else {
        listOf(item.activity?.title, item.activity?.location, item.activity?.description)
            .filterNot { it.isNullOrBlank() }
            .forEach { Text(text = it.orEmpty(), style = MaterialTheme.typography.bodyLarge) }
    }
    val unknown = stringResource(R.string.dashboard_unknown_contact)
    val names = item.contacts.joinToString { it.name ?: unknown }
    listOf(unsentDate(item), names, unsentStatus(item).text)
        .filter { it.isNotBlank() }
        .forEach {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
}

@Composable
private fun MatchLine(match: MatchResult?) {
    Text(
        text = stringResource(
            when (match) {
                null -> R.string.unsent_checking
                MatchResult.MATCH -> R.string.unsent_match_found
                MatchResult.NONE -> R.string.unsent_match_none
                MatchResult.UNKNOWN -> R.string.unsent_match_unknown
            }
        ),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun Confirmation(
    title: String?,
    message: String,
    confirm: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = title?.let { { Text(it) } },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.buttonFocusRing()) {
                Text(confirm)
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
