package com.mycorrhizal.crm

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.repository.HeldInteractions
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import kotlinx.coroutines.delay

internal const val HELD_ANSWER_DELAY_MS = 600L

/** Issue #4316: shows the question while the session has held items. */
@Composable
internal fun HeldInteractionsPrompt(viewModel: HeldInteractionsViewModel = hiltViewModel()) {
    val held by viewModel.held.collectAsStateWithLifecycle()
    held?.let {
        HeldInteractionsQuestion(
            held = it,
            onSameServer = viewModel::onSameServer,
            onDiscard = viewModel::onDiscard,
            onLater = viewModel::onLater
        )
    }
}

/**
 * One answer per group, and the next group takes answers only after a moment, so a
 * double tap cannot settle a group the user has not read.
 */
@Composable
internal fun HeldInteractionsQuestion(
    held: HeldInteractions,
    onSameServer: () -> Unit,
    onDiscard: () -> Unit,
    onLater: () -> Unit
) {
    var answerable by remember { mutableStateOf<HeldInteractions?>(held) }
    LaunchedEffect(held) {
        if (answerable != held) {
            delay(HELD_ANSWER_DELAY_MS)
            answerable = held
        }
    }
    fun answer(action: () -> Unit) {
        if (answerable != held) return
        answerable = null
        action()
    }
    HeldInteractionsDialog(
        held = held,
        onSameServer = { answer(onSameServer) },
        onDiscard = { answer(onDiscard) },
        onLater = onLater
    )
}

/** Issue #4316: "Is this the same server?" for calls and texts kept for another address. */
@Composable
internal fun HeldInteractionsDialog(
    held: HeldInteractions,
    onSameServer: () -> Unit,
    onDiscard: () -> Unit,
    onLater: () -> Unit
) {
    val oldServerUrl = held.oldServerUrl
    val body = if (oldServerUrl == null) {
        pluralStringResource(
            R.plurals.held_interactions_body_unknown,
            held.count,
            held.count,
            held.newServerUrl
        )
    } else {
        pluralStringResource(
            R.plurals.held_interactions_body,
            held.count,
            held.count,
            oldServerUrl,
            held.newServerUrl
        )
    }
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(R.string.held_interactions_title)) },
        text = { Text(body, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            // Stacked, so long translations and large fonts are never truncated.
            Column(horizontalAlignment = Alignment.End) {
                TextButton(
                    onClick = onSameServer,
                    modifier = Modifier.testTag("held-same-server").buttonFocusRing()
                ) { Text(stringResource(R.string.held_interactions_same)) }
                TextButton(
                    onClick = onDiscard,
                    modifier = Modifier.testTag("held-discard").buttonFocusRing()
                ) { Text(stringResource(R.string.held_interactions_discard)) }
                TextButton(
                    onClick = onLater,
                    modifier = Modifier.testTag("held-later").buttonFocusRing()
                ) { Text(stringResource(R.string.held_interactions_later)) }
            }
        }
    )
}
