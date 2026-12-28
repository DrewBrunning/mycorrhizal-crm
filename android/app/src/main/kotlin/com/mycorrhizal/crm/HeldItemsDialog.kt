package com.mycorrhizal.crm

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.heldItemsBody
import com.mycorrhizal.crm.ui.components.rememberAnswerGuard

/** Issues #4316 and #4327: shows the question while the session has an unanswered one. */
@Composable
internal fun HeldItemsPrompt(viewModel: HeldItemsViewModel = hiltViewModel()) {
    val question by viewModel.question.collectAsStateWithLifecycle()
    question?.let {
        HeldItemsQuestion(
            held = it,
            onSameServer = viewModel::onSameServer,
            onNotTheSame = viewModel::onNotTheSame
        )
    }
}

/** [HeldItemsDialog] that takes one answer per group. */
@Composable
internal fun HeldItemsQuestion(
    held: HeldGroup,
    onSameServer: () -> Unit,
    onNotTheSame: () -> Unit
) {
    val guard = rememberAnswerGuard(held)
    HeldItemsDialog(
        held = held,
        onSameServer = { guard.answer(onSameServer) },
        onNotTheSame = { guard.answer(onNotTheSame) }
    )
}

/** "Is this the same server?" for everything held for one old address. */
@Composable
internal fun HeldItemsDialog(held: HeldGroup, onSameServer: () -> Unit, onNotTheSame: () -> Unit) {
    AlertDialog(
        // Closing it is "Not the same": nothing is sent or deleted.
        onDismissRequest = onNotTheSame,
        title = { Text(stringResource(R.string.held_items_title)) },
        text = {
            Text(heldItemsBody(held), modifier = Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = {
            // Stacked, so long translations and large fonts are never truncated.
            Column(horizontalAlignment = Alignment.End) {
                TextButton(
                    onClick = onSameServer,
                    modifier = Modifier.testTag("held-same-server").buttonFocusRing()
                ) { Text(stringResource(R.string.held_items_same_server)) }
                TextButton(
                    onClick = onNotTheSame,
                    modifier = Modifier.testTag("held-not-same").buttonFocusRing()
                ) { Text(stringResource(R.string.held_items_not_same)) }
            }
        }
    )
}
