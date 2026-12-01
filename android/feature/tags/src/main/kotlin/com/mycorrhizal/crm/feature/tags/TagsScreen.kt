package com.mycorrhizal.crm.feature.tags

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
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.DiscardChangesDialog
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.RowAction
import com.mycorrhizal.crm.ui.components.RowOverflowMenu
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagsScreen(
    onOpenTag: (String) -> Unit,
    // Issue #150: null hides the hamburger — there is no drawer at Expanded.
    onMenuClick: (() -> Unit)? = {},
    viewModel: TagsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showCreateDialog by remember { mutableStateOf(false) }

    Scaffold(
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
                        stringResource(R.string.tags_title),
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
                Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.tags_new))
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            RefreshableContent(
                isRefreshing = state.isLoading && state.tags.isNotEmpty(),
                onRefresh = viewModel::load,
                modifier = Modifier.fillMaxSize()
            ) {
                Column(Modifier.fillMaxSize()) {
                    Text(
                        text = stringResource(R.string.tags_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        when {
                            state.isLoading && state.tags.isEmpty() -> LoadingSkeleton()

                            state.tags.isEmpty() && state.error == null ->
                                EmptyState(
                                    title = stringResource(R.string.tags_empty),
                                    body = stringResource(R.string.tags_empty_body),
                                    actionLabel = stringResource(R.string.tags_new),
                                    onAction = { showCreateDialog = true }
                                )

                            state.tags.isEmpty() && state.error != null ->
                                state.error?.let { error ->
                                    ErrorState(error = error, onRetry = viewModel::load)
                                }

                            else -> {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = FabListContentPadding
                                ) {
                                    items(state.tags, key = { it.id }) { tag ->
                                        TagListItem(
                                            tag = tag,
                                            onClick = { onOpenTag(tag.id) },
                                            onRename = { name ->
                                                viewModel.rename(tag.id, name)
                                            },
                                            onDelete = { viewModel.delete(tag.id) }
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
        TagNameDialog(
            title = stringResource(R.string.tags_new),
            initial = "",
            confirmLabel = stringResource(R.string.action_create),
            onConfirm = { name ->
                viewModel.create(name)
                showCreateDialog = false
            },
            onDismiss = { showCreateDialog = false }
        )
    }

    // With nothing listed the error is the screen's ErrorState (and its Retry); a toast that
    // clears the error on dismissal would take that state away again.
    state.error?.takeIf { state.tags.isNotEmpty() }?.let { error ->
        val message = error.localizedMessage()
        LaunchedEffect(message) {
            snackbarHostState.showSnackbar(message)
            viewModel.onErrorShown()
        }
    }
}

@Composable
private fun TagListItem(
    tag: Tag,
    onClick: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit
) {
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    if (renaming) {
        TagNameDialog(
            title = stringResource(R.string.tags_rename),
            initial = tag.name,
            confirmLabel = stringResource(R.string.action_save),
            onConfirm = { name ->
                onRename(name)
                renaming = false
            },
            onDismiss = { renaming = false }
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = {
                Text(
                    stringResource(R.string.tags_delete_title),
                    modifier = Modifier.semantics { heading() }
                )
            },
            text = { Text(stringResource(R.string.tags_delete_confirm, tag.name)) },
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
            imageVector = Icons.AutoMirrored.Outlined.Label,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = tag.name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        // #1760: secondary actions behind one overflow button; its label carries
        // the tag name so TalkBack doesn't read a bare "More actions" per row (#205).
        RowOverflowMenu(
            rowName = tag.name,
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
fun TagNameDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initial) }
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    val isDirty = name != initial
    val requestDismiss = { if (isDirty) showDiscardDialog = true else onDismiss() }
    AlertDialog(
        onDismissRequest = requestDismiss,
        title = { Text(title, modifier = Modifier.semantics { heading() }) },
        text = {
            ThemedOutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.tags_name)) },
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
            entityLabel = stringResource(R.string.entity_tag),
            onKeepEditing = { showDiscardDialog = false },
            onDiscard = {
                showDiscardDialog = false
                onDismiss()
            }
        )
    }
}
