package com.mycorrhizal.crm

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import java.time.Instant
import java.time.ZoneId

/** ADR 0052, issue #4321: "Unsent items were removed", shown to their owner once. */
@Composable
internal fun QueueRemovedNoticePrompt(
    dateFormat: String,
    viewModel: QueueRemovedNoticeViewModel = hiltViewModel()
) {
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val shown = notice ?: return
    val date = Instant.ofEpochMilli(shown.removedAt).atZone(ZoneId.systemDefault()).let {
        DateFormat.formatFull(it.year, it.monthValue, it.dayOfMonth, dateFormat)
    }
    val dismiss = { viewModel.onShown(shown.ownerKey) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.queue_removed_title)) },
        text = {
            Text(
                pluralStringResource(R.plurals.queue_removed_body, shown.count, date, shown.count),
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        },
        confirmButton = {
            TextButton(
                onClick = dismiss,
                modifier = Modifier.testTag("queue-removed-ok").buttonFocusRing()
            ) { Text(stringResource(R.string.queue_removed_ok)) }
        }
    )
}
