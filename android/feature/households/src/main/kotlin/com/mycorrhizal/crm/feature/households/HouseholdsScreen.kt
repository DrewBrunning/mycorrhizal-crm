package com.mycorrhizal.crm.feature.households

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.AddressHouseholdSuggestion
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.HouseholdTypes
import com.mycorrhizal.crm.model.network.formatSuggestionAddress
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
fun HouseholdsScreen(
    onOpenHousehold: (String) -> Unit,
    modifier: Modifier = Modifier,
    // Issue #150: null hides the hamburger — there is no drawer at Expanded.
    onMenuClick: (() -> Unit)? = {},
    viewModel: HouseholdsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // With nothing listed a failed load is the screen's ErrorState (and its Retry); a toast that
    // clears the error on dismissal would take that state away again.
    val onScreenLoadError =
        state.loadError?.takeIf { state.households.isEmpty() && !state.suggestionsLoaded }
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
                        stringResource(R.string.households_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                actions = {
                    AccessibleIconButton(
                        onClick = { viewModel.scanAddressSuggestions() },
                        enabled = !state.suggestionsLoading
                    ) {
                        if (state.suggestionsLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.padding(6.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(
                                Icons.Outlined.LocationOn,
                                contentDescription = stringResource(
                                    R.string.households_suggest_addresses
                                )
                            )
                        }
                    }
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
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.households_new)
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            RefreshableContent(
                isRefreshing = state.isLoading && state.households.isNotEmpty(),
                onRefresh = viewModel::load,
                modifier = Modifier.fillMaxSize()
            ) {
                Column(Modifier.fillMaxSize()) {
                    Text(
                        text = stringResource(R.string.households_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        when {
                            state.isLoading && state.households.isEmpty() -> LoadingSkeleton()

                            onScreenLoadError != null ->
                                ErrorState(error = onScreenLoadError, onRetry = viewModel::load)

                            state.households.isEmpty() && !state.suggestionsLoaded ->
                                EmptyState(
                                    title = stringResource(R.string.households_empty),
                                    body = stringResource(R.string.households_empty_body),
                                    actionLabel = stringResource(R.string.households_new),
                                    onAction = { showCreateDialog = true }
                                )

                            else -> {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = FabListContentPadding
                                ) {
                                    if (state.suggestionsLoaded) {
                                        item(key = "suggestion-header") {
                                            Text(
                                                text = stringResource(
                                                    R.string.households_address_suggestions
                                                ),
                                                style = MaterialTheme.typography.titleMedium,
                                                modifier = Modifier.padding(
                                                    horizontal = 16.dp,
                                                    vertical = 8.dp
                                                )
                                            )
                                        }
                                        if (state.addressSuggestions.isEmpty()) {
                                            item(key = "suggestion-empty") {
                                                Text(
                                                    text = stringResource(
                                                        R.string.households_no_address_suggestions
                                                    ),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(
                                                        horizontal = 16.dp,
                                                        vertical = 8.dp
                                                    )
                                                )
                                            }
                                        } else {
                                            items(
                                                state.addressSuggestions,
                                                key = { suggestionKey(it) }
                                            ) { suggestion ->
                                                val key = suggestionKey(suggestion)
                                                val isPending =
                                                    state.pendingSuggestionKey == "accept:$key" ||
                                                        state.pendingSuggestionKey == "dismiss:$key"
                                                AddressSuggestionCard(
                                                    suggestion = suggestion,
                                                    contactsByUid = state.contactsByUid,
                                                    pending = isPending,
                                                    onAccept = {
                                                        viewModel.acceptSuggestion(suggestion)
                                                    },
                                                    onDismiss = {
                                                        viewModel.dismissSuggestion(suggestion)
                                                    }
                                                )
                                            }
                                        }
                                        item(key = "suggestion-divider") {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(vertical = 8.dp)
                                            )
                                        }
                                    }
                                    items(state.households, key = { it.id }) { household ->
                                        HouseholdListItem(
                                            household = household,
                                            onClick = { onOpenHousehold(household.id) },
                                            onUpdate = { name, type ->
                                                viewModel.rename(
                                                    household.id,
                                                    name,
                                                    type
                                                )
                                            },
                                            onDelete = { viewModel.delete(household.id) }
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
        HouseholdFormDialog(
            title = stringResource(R.string.households_new),
            initialName = "",
            initialType = HouseholdTypes.FAMILY_UNIT,
            confirmLabel = stringResource(R.string.action_create),
            onConfirm = { name, type ->
                viewModel.create(name, type)
                showCreateDialog = false
            },
            onDismiss = { showCreateDialog = false }
        )
    }

    state.error?.takeUnless { it === onScreenLoadError }?.let { error ->
        val message = error.localizedMessage()
        LaunchedEffect(message) {
            snackbarHostState.showSnackbar(message)
            viewModel.onErrorShown()
        }
    }

    val infoMessage = state.infoRes?.let { res ->
        val count = state.infoCount
        if (count != null) pluralStringResource(res, count, count) else stringResource(res)
    }

    infoMessage?.let { message ->
        LaunchedEffect(message) {
            snackbarHostState.showSnackbar(message)
            viewModel.onInfoShown()
        }
    }
}

@Composable
private fun AddressSuggestionCard(
    suggestion: AddressHouseholdSuggestion,
    contactsByUid: Map<String, ContactSummary>,
    pending: Boolean,
    onAccept: () -> Unit,
    onDismiss: () -> Unit
) {
    val unknownMember = stringResource(R.string.contact_unknown)
    val membersText = suggestion.memberVCardUids.joinToString(" · ") { uid ->
        displayNameFor(contactsByUid[uid]) ?: unknownMember
    }
    OutlinedCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = membersText,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = formatSuggestionAddress(suggestion.address),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp)
            ) {
                TextButton(
                    onClick = onAccept,
                    enabled = !pending,
                    modifier = Modifier.focusRing()
                ) {
                    Icon(
                        Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                    Text(stringResource(R.string.households_accept_suggestion))
                }
                TextButton(
                    onClick = onDismiss,
                    enabled = !pending,
                    modifier = Modifier.focusRing()
                ) {
                    Text(stringResource(R.string.households_dismiss_suggestion))
                }
            }
        }
    }
}

private fun suggestionKey(suggestion: AddressHouseholdSuggestion): String =
    "${suggestion.addressHash}:${suggestion.memberHash}"

@Composable
private fun HouseholdListItem(
    household: Household,
    onClick: () -> Unit,
    onUpdate: (String, String) -> Unit,
    onDelete: () -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    if (editing) {
        HouseholdFormDialog(
            title = stringResource(R.string.households_edit),
            initialName = household.name,
            initialType = household.type,
            confirmLabel = stringResource(R.string.action_save),
            onConfirm = { name, type ->
                onUpdate(name, type)
                editing = false
            },
            onDismiss = { editing = false }
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.households_delete_title)) },
            text = { Text(stringResource(R.string.households_delete_confirm, household.name)) },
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
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = Icons.Outlined.Home,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = household.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = HouseholdTypeLabels.label(household.type),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // #1760: secondary actions behind one overflow button; its label carries
        // the household name so TalkBack doesn't read a bare "More actions" per row (#205).
        RowOverflowMenu(
            rowName = household.name,
            actions = listOf(
                RowAction(stringResource(R.string.action_rename), onClick = { editing = true }),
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HouseholdFormDialog(
    title: String,
    initialName: String,
    initialType: String,
    confirmLabel: String,
    onConfirm: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var type by remember { mutableStateOf(initialType) }
    var expanded by remember { mutableStateOf(false) }
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    val isDirty = name != initialName || type != initialType
    val requestDismiss = { if (isDirty) showDiscardDialog = true else onDismiss() }

    AlertDialog(
        onDismissRequest = requestDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemedOutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.households_name)) },
                    singleLine = true
                )
                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = it }
                ) {
                    ThemedOutlinedTextField(
                        value = HouseholdTypeLabels.label(type),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.households_type)) },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(
                                expanded = expanded
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        HouseholdTypes.ALL.forEach { t ->
                            DropdownMenuItem(
                                text = { Text(HouseholdTypeLabels.label(t)) },
                                onClick = {
                                    type = t
                                    expanded = false
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name, type) },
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
            entityLabel = stringResource(R.string.entity_household),
            onKeepEditing = { showDiscardDialog = false },
            onDiscard = {
                showDiscardDialog = false
                onDismiss()
            }
        )
    }
}
