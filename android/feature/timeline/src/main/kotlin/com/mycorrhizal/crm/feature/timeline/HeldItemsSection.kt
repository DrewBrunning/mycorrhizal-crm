package com.mycorrhizal.crm.feature.timeline

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AppCard
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.heldItemsBody
import com.mycorrhizal.crm.ui.components.rememberAnswerGuard
import com.mycorrhizal.crm.ui.markdown.MarkdownText

/**
 * Issue #4327: the question about items held for another server address, and under it those
 * items, which can only be copied or discarded. Discarding asks first.
 */
@Composable
internal fun HeldItemsSection(
    held: HeldGroup,
    onSameServer: (HeldGroup) -> Unit,
    onDiscardAll: (HeldGroup) -> Unit,
    onCopy: (String) -> Unit,
    onDiscard: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var confirmingAll by rememberSaveable { mutableStateOf(false) }
    var discarding by rememberSaveable { mutableStateOf<String?>(null) }

    Column(modifier = modifier.fillMaxWidth()) {
        HeldCard(held, onSameServer, onDiscardAll = { confirmingAll = true })
        held.items.forEach { item ->
            HeldRow(
                item,
                onCopy = { onCopy(item.text()) },
                onDiscard = { discarding = item.localId }
            )
        }
    }

    if (confirmingAll) {
        val notes = stringResource(R.string.held_items_discard_all_notes)
        val calls = stringResource(R.string.held_items_discard_all_calls)
        ConfirmDialog(
            title = stringResource(R.string.held_items_discard_all_title),
            message = listOfNotNull(
                notes.takeIf { held.items.isNotEmpty() },
                calls.takeIf { held.interactions > 0 }
            ).joinToString(" "),
            confirm = stringResource(R.string.held_items_discard_all),
            onConfirm = {
                confirmingAll = false
                onDiscardAll(held)
            },
            onCancel = { confirmingAll = false }
        )
    }

    held.items.firstOrNull { it.localId == discarding }?.let { item ->
        val kept = stringResource(R.string.unsent_discard_message)
        val maybeSaved = stringResource(R.string.unsent_discard_maybe_saved)
        ConfirmDialog(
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
                discarding = null
                onDiscard(item.localId)
            },
            onCancel = { discarding = null }
        )
    }
}

@Composable
private fun HeldCard(held: HeldGroup, onSameServer: (HeldGroup) -> Unit, onDiscardAll: () -> Unit) {
    val guard = rememberAnswerGuard(held)
    AppCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.held_items_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            Text(text = heldItemsBody(held), style = MaterialTheme.typography.bodyMedium)
            if (held.interactions > 0) {
                Text(
                    text = pluralStringResource(
                        R.plurals.held_items_calls,
                        held.interactions,
                        held.interactions
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            Button(
                onClick = { guard.answer { onSameServer(held) } },
                modifier = Modifier.fillMaxWidth().buttonFocusRing()
            ) { Text(stringResource(R.string.held_items_same_server)) }
            OutlinedButton(
                onClick = onDiscardAll,
                modifier = Modifier.fillMaxWidth().buttonFocusRing()
            ) { Text(stringResource(R.string.held_items_discard_all)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeldRow(item: UnsentItem, onCopy: () -> Unit, onDiscard: () -> Unit) {
    val unknown = stringResource(R.string.dashboard_unknown_contact)
    val names = item.contacts.joinToString { it.name ?: unknown }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (item.kind == UnsentKind.NOTE) {
            MarkdownText(source = item.note?.content.orEmpty())
        } else {
            Text(text = item.text(), style = MaterialTheme.typography.bodyLarge)
        }
        listOf(unsentDate(item), names).filter { it.isNotBlank() }.forEach {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onCopy, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.loss_copy))
            }
            TextButton(onClick = onDiscard, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.unsent_discard))
            }
        }
    }
}

/** What "Copy text" puts on the clipboard: everything the user typed. */
private fun UnsentItem.text(): String = if (kind == UnsentKind.NOTE) {
    note?.content.orEmpty()
} else {
    listOfNotNull(activity?.title, activity?.location, activity?.description)
        .filter { it.isNotBlank() }
        .joinToString("\n")
}
