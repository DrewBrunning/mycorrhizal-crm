package com.mycorrhizal.crm.feature.timeline

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.LostContent
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.buttonFocusRing

/** ADR 0052: one lost entry in full, with what can be done about it. Remove asks first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LostItemSheet(
    item: LostItem,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onOpenContact: (Int) -> Unit,
    onSaveAgain: () -> Unit,
    onRemove: () -> Unit
) {
    var confirming by remember { mutableStateOf(false) }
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
            LostItemDetails(item = item, maxLines = Int.MAX_VALUE)
            val unreadable = item.content is LostContent.Raw
            SheetButton(stringResource(R.string.loss_copy), onCopy)
            if (!unreadable) {
                val unknown = stringResource(R.string.dashboard_unknown_contact)
                item.contacts.forEach { contact ->
                    SheetButton(
                        stringResource(R.string.loss_open_contact, contact.name ?: unknown),
                        onClick = { onOpenContact(contact.id) }
                    )
                }
                SheetButton(stringResource(R.string.loss_save_again), onSaveAgain)
            }
            SheetButton(stringResource(R.string.action_remove), onClick = { confirming = true })
        }
    }
    if (confirming) {
        ConfirmDialog(
            title = stringResource(R.string.loss_remove_title),
            message = stringResource(R.string.loss_remove_message),
            confirm = stringResource(R.string.action_remove),
            onConfirm = {
                confirming = false
                onRemove()
            },
            onCancel = { confirming = false }
        )
    }
}

@Composable
private fun SheetButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().buttonFocusRing()) {
        Text(label)
    }
}

@Composable
internal fun ConfirmDialog(
    title: String,
    message: String,
    confirm: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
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

/** Copies [text] marked sensitive, so Android hides it in the clipboard preview. */
internal fun copySensitive(context: Context, label: String, text: String) {
    val clip = ClipData.newPlainText(label, text)
    clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
