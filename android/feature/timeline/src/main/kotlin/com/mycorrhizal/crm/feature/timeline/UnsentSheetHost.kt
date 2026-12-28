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
@Composable
fun UnsentSheetHost(
    onEdit: (UnsentItem) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: @Composable () -> UnsentSheetViewModel = { hiltViewModel() },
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
    UnsentSheet(selected, snackbar, onClose = { selected = null }, onEdit, viewModel)
}

/**
 * The sheet for [item], nothing when it is null, for a screen with its own [snackbar]. The view
 * model is only asked for once there is an item.
 */
@Composable
fun UnsentSheet(
    item: UnsentItem?,
    snackbar: SnackbarHostState,
    onClose: () -> Unit,
    onEdit: (UnsentItem) -> Unit,
    viewModel: @Composable () -> UnsentSheetViewModel = { hiltViewModel() }
) {
    val scope = rememberCoroutineScope()
    val justUpdated = stringResource(R.string.unsent_just_updated)
    if (item == null) return
    UnsentSheetRoute(
        item = item,
        viewModel = viewModel(),
        onDismiss = onClose,
        onResult = { result ->
            onClose()
            when (result) {
                UnsentSheetResult.EDIT -> onEdit(item)
                UnsentSheetResult.CHANGED -> scope.launch { snackbar.showSnackbar(justUpdated) }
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
    // Cleared before the first frame reads it: the model outlives one sheet.
    remember(item.localId) {
        viewModel.open(item.localId, item.state == UnsentState.NEEDS_REVIEW)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val currentOnResult by rememberUpdatedState(onResult)
    LaunchedEffect(state.result) {
        state.result?.let {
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
