package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.ui.R

/**
 * ADR 0052 (issue #4326): the one confirmation every action that wipes the phone uses. With
 * something at risk it lists the counts and keeps [confirmLabel] disabled until the box is
 * ticked; with nothing at risk it is the plain confirmation [plainTitle] / [plainBody].
 */
@Composable
fun DataLossDialog(
    prompt: DataLossPrompt,
    confirmLabel: String,
    plainTitle: String,
    onChoice: (DataLossChoice) -> Unit,
    plainBody: String? = null
) {
    val risk = prompt.risk
    var ticked by remember(prompt.round) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { onChoice(DataLossChoice.Cancel) },
        title = { Text(if (risk.any) stringResource(R.string.data_loss_title) else plainTitle) },
        text = {
            if (risk.any) {
                DataLossDetails(prompt, ticked, onTick = { ticked = it }, onChoice)
            } else if (plainBody != null) {
                Text(plainBody)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onChoice(DataLossChoice.Confirm) },
                enabled = !prompt.sending && (ticked || !risk.any),
                modifier = Modifier.buttonFocusRing()
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(
                onClick = { onChoice(DataLossChoice.Cancel) },
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@Composable
private fun DataLossDetails(
    prompt: DataLossPrompt,
    ticked: Boolean,
    onTick: (Boolean) -> Unit,
    onChoice: (DataLossChoice) -> Unit
) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(stringResource(R.string.data_loss_body))
        riskLines(prompt.risk).forEach { Text(it, style = MaterialTheme.typography.titleSmall) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .focusRing(placement = FocusRingPlacement.Row)
                .toggleable(value = ticked, role = Role.Checkbox, onValueChange = onTick),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = ticked,
                onCheckedChange = null,
                modifier = Modifier.focusRing()
            )
            Text(
                stringResource(R.string.data_loss_understand),
                modifier = Modifier.padding(start = 12.dp)
            )
        }
        if (prompt.sending) {
            val sending = stringResource(R.string.data_loss_sending)
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp).semantics { contentDescription = sending }
            )
        } else if (prompt.canSend) {
            TextButton(
                onClick = { onChoice(DataLossChoice.SendNow) },
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.data_loss_send_now)) }
        }
    }
}

/** The non-zero counts, and the line for content that cannot be counted. */
@Composable
private fun riskLines(risk: DataAtRisk): List<String> = buildList {
    if (risk.unsentItems > 0) {
        add(
            pluralStringResource(
                R.plurals.data_loss_unsent_items,
                risk.unsentItems,
                risk.unsentItems
            )
        )
    }
    if (risk.interactions > 0) {
        add(
            pluralStringResource(
                R.plurals.data_loss_interactions,
                risk.interactions,
                risk.interactions
            )
        )
    }
    if (risk.possibleLosses > 0) {
        add(
            pluralStringResource(
                R.plurals.data_loss_possible_losses,
                risk.possibleLosses,
                risk.possibleLosses
            )
        )
    }
    if (risk.unreadable) add(stringResource(R.string.data_loss_unreadable))
}
