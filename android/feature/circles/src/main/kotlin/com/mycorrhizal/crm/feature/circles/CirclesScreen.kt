package com.mycorrhizal.crm.feature.circles

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.DiscardChangesDialog
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.RowAction
import com.mycorrhizal.crm.ui.components.RowOverflowMenu
import com.mycorrhizal.crm.ui.components.SavedDataBanner
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CirclesScreen(
    onOpenCircle: (String) -> Unit,
    modifier: Modifier = Modifier,
    // Issue #150: null hides the hamburger — there is no drawer at Expanded.
    onMenuClick: (() -> Unit)? = {},
    viewModel: CirclesViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showCreateDialog by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    onMenuClick?.let { onMenu ->
                        AccessibleIconButton(onClick = onMenu) {
                            Icon(
                                Icons.Outlined.Menu,
                                contentDescription = stringResource(R.string.cd_menu)
                            )
                        }
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.circles_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                    navigationIconContentColor = MaterialTheme.colorScheme.onPrimary,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimary
                )
            )
        },
        floatingActionButton = {
            BrandFab(onClick = { showCreateDialog = true }) {
                Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.circles_new))
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            RefreshableContent(
                isRefreshing = state.isLoading && state.circles.isNotEmpty(),
                onRefresh = viewModel::load,
                modifier = Modifier.fillMaxSize()
            ) {
                Column(Modifier.fillMaxSize()) {
                    if (state.showingSavedData) SavedDataBanner(onRetry = viewModel::load)
                    Text(
                        text = stringResource(R.string.circles_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        when {
                            state.isLoading && state.circles.isEmpty() -> LoadingSkeleton()

                            state.circles.isEmpty() && state.error == null ->
                                EmptyState(
                                    title = stringResource(R.string.circles_empty),
                                    body = stringResource(R.string.circles_empty_body),
                                    actionLabel = stringResource(R.string.circles_new),
                                    onAction = { showCreateDialog = true }
                                )

                            state.circles.isEmpty() && state.error != null -> {
                                EmptyState(
                                    title = state.error?.localizedMessage().orEmpty(),
                                    actionLabel = stringResource(R.string.action_retry),
                                    onAction = viewModel::load
                                )
                            }

                            else -> {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = FabListContentPadding
                                ) {
                                    items(state.circles, key = { it.id }) { circle ->
                                        CircleListItem(
                                            circle = circle,
                                            onClick = { onOpenCircle(circle.id) },
                                            nameTaken = state.nameTaken,
                                            onRename = { name, onDone ->
                                                viewModel.rename(circle.id, name, onDone)
                                            },
                                            onClearNameError = viewModel::clearNameError,
                                            onDelete = { viewModel.delete(circle.id) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CircleNameDialog(
            title = stringResource(R.string.circles_new),
            initial = "",
            confirmLabel = stringResource(R.string.action_create),
            onConfirm = { name -> viewModel.create(name) { showCreateDialog = false } },
            onDismiss = {
                viewModel.clearNameError()
                showCreateDialog = false
            },
            nameError = if (state.nameTaken) {
                stringResource(R.string.error_reason_circle_already_exists)
            } else {
                null
            },
            onNameChange = viewModel::clearNameError
        )
    }

    state.error?.let { error ->
        val message = error.localizedMessage()
        androidx.compose.runtime.LaunchedEffect(message) {
            snackbarHostState.showSnackbar(message)
            viewModel.onErrorShown()
        }
    }
}

@Composable
private fun CircleListItem(
    circle: Circle,
    onClick: () -> Unit,
    nameTaken: Boolean,
    onRename: (String, () -> Unit) -> Unit,
    onClearNameError: () -> Unit,
    onDelete: () -> Unit
) {
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    if (renaming) {
        CircleNameDialog(
            title = stringResource(R.string.circles_rename),
            initial = circle.name,
            confirmLabel = stringResource(R.string.action_save),
            onConfirm = { name -> onRename(name) { renaming = false } },
            onDismiss = {
                onClearNameError()
                renaming = false
            },
            nameError = if (nameTaken) {
                stringResource(R.string.error_reason_circle_already_exists)
            } else {
                null
            },
            onNameChange = onClearNameError
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.circles_delete_title)) },
            text = { Text(stringResource(R.string.circles_delete_confirm, circle.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete()
                        deleting = false
                    },
                    modifier = Modifier.focusRing()
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }, modifier = Modifier.focusRing()) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = Icons.Outlined.Person,
            contentDescription = null,
            tint = circleColorOrNull(circle.color) ?: MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = circle.name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        // #1760: secondary actions behind one overflow button; its label carries
        // the circle name so TalkBack doesn't read a bare "More actions" per row (#205).
        RowOverflowMenu(
            rowName = circle.name,
            actions = listOf(
                RowAction(stringResource(R.string.action_rename), onClick = { renaming = true }),
                RowAction(
                    stringResource(R.string.action_delete),
                    onClick = { deleting = true },
                    destructive = true
                )
            )
        )
        Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null)
    }
}

@Composable
fun CircleNameDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    nameError: String? = null,
    onNameChange: () -> Unit = {}
) {
    var name by remember { mutableStateOf(initial) }
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    val isDirty = name != initial
    val requestDismiss = { if (isDirty) showDiscardDialog = true else onDismiss() }
    AlertDialog(
        onDismissRequest = requestDismiss,
        title = { Text(title) },
        text = {
            ThemedOutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    onNameChange()
                },
                label = { Text(stringResource(R.string.circles_name)) },
                isError = nameError != null,
                supportingText = nameError?.let { message -> { Text(message) } },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
                modifier = Modifier.focusRing()
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = requestDismiss, modifier = Modifier.focusRing()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )

    if (showDiscardDialog) {
        DiscardChangesDialog(
            entityLabel = stringResource(R.string.entity_circle),
            onKeepEditing = { showDiscardDialog = false },
            onDiscard = {
                showDiscardDialog = false
                onDismiss()
            }
        )
    }
}

@Composable
fun CircleLoadingIndicator(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}
