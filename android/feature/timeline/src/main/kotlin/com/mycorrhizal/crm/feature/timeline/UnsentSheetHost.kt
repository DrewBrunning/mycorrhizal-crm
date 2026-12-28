package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.ui.R
import kotlinx.coroutines.launch

/**
 * ADR 0052: gives a screen the sheet for its unsent rows. [content] gets the callback a row's
 * tap calls; [onEdit] opens the form for an item that is already held for editing.
 */
// A provider is forwarded, not a model: it is only called once a row is tapped.
@Suppress("ViewModelForwarding")
@Composable
fun UnsentSheetHost(
    onEdit: (UnsentItem) -> Unit,
    modifier: Modifier = Modifier,
    model: @Composable () -> UnsentSheetViewModel = { hiltViewModel() },
    content: @Composable (onUnsentClick: (UnsentItem) -> Unit) -> Unit
) {
    var selected by remember { mutableStateOf<UnsentItem?>(null) }
    val snackbar = remember { SnackbarHostState() }
    Box(modifier = modifier) {
        content { selected = it }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
        )
    }
    UnsentSheet(
        item = selected,
        showMessage = { snackbar.showSnackbar(it) },
        onClose = { selected = null },
        onEdit = onEdit,
        model = model
    )
}

/**
 * The sheet for [item], nothing when it is null, for a screen with its own snackbar, which
 * [showMessage] writes to. The view model is only asked for once there is an item.
 */
@Composable
fun UnsentSheet(
    item: UnsentItem?,
    showMessage: suspend (String) -> Unit,
    onClose: () -> Unit,
    onEdit: (UnsentItem) -> Unit,
    model: @Composable () -> UnsentSheetViewModel = { hiltViewModel() }
) {
    val scope = rememberCoroutineScope()
    val justUpdated = stringResource(R.string.unsent_just_updated)
    if (item == null) return
    UnsentSheetRoute(
        item = item,
        viewModel = model(),
        onDismiss = onClose,
        onResult = { result ->
            onClose()
            when (result) {
                UnsentSheetResult.EDIT -> onEdit(item)
                UnsentSheetResult.CHANGED -> scope.launch { showMessage(justUpdated) }
                UnsentSheetResult.DONE -> Unit
            }
        }
    )
}

@Composable
private fun UnsentSheetRoute(
    item: UnsentItem,
    viewModel: UnsentSheetViewModel,
    onDismiss: () -> Unit,
    onResult: (UnsentSheetResult) -> Unit
) {
    // The model outlives one sheet, so each one starts it afresh.
    LaunchedEffect(item.localId) {
        viewModel.open(item.localId, item.state == UnsentState.NEEDS_REVIEW)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val currentOnResult by rememberUpdatedState(onResult)
    LaunchedEffect(state.result) {
        // The model's own value: the collected one can still be an earlier sheet's.
        viewModel.state.value.result?.let {
            viewModel.onResultShown()
            currentOnResult(it)
        }
    }
    UnsentItemSheet(
        item = item,
        match = state.match,
        onDismiss = onDismiss,
        onEdit = { viewModel.edit(item.localId) },
        onTryAgain = { viewModel.tryAgain(item.localId) },
        onSendAgain = { viewModel.sendAgain(item.localId) },
        onDiscard = { viewModel.discard(item.localId) }
    )
}
