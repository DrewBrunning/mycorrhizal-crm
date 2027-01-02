package com.mycorrhizal.crm.feature.households

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.feature.contacts.FieldActions
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.HouseholdApplyModes
import com.mycorrhizal.crm.model.network.HouseholdApplyOutcomes
import com.mycorrhizal.crm.model.network.HouseholdMember
import com.mycorrhizal.crm.model.network.HouseholdRoles
import com.mycorrhizal.crm.model.network.formatHouseholdAddress
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.isServerFeatureSupported
import com.mycorrhizal.crm.ui.theme.LocalBrandBarColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HouseholdDetailScreen(
    onBack: () -> Unit,
    onNavigateToContact: (Int) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: HouseholdDetailViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showTextHint by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    val errorMessage = state.errorRes?.let { stringResource(it) } ?: state.error?.localizedMessage()
    val context = LocalContext.current
    val addressApplySupported = isServerFeatureSupported(ServerFeature.HOUSEHOLD_ADDRESS_APPLY)

    // Issue #218: numbers for the "text everyone" group SMS, resolved from
    // the same contactsByUid map the member rows use for display names.
    // Members with no phone number are silently skipped. Deduplicated in
    // case two members share a number (e.g. a shared landline).
    val textablePhones = remember(state.members, state.contactsByUid) {
        state.members
            .mapNotNull { member -> state.contactsByUid[member.memberVCardUid]?.primaryPhone }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    AccessibleIconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = state.household?.name
                                ?: stringResource(R.string.households_title),
                            style = MaterialTheme.typography.titleLarge
                        )
                        // #3172: one address line, omitted when the household has none.
                        val addressLine = formatHouseholdAddress(state.household?.address)
                        if (addressLine.isNotEmpty()) {
                            Text(
                                text = addressLine,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    // Issue #3853: only offered when there is a stored address to copy and the
                    // server has the v1.10.0 apply-address route.
                    if (state.household?.address != null && addressApplySupported) {
                        AccessibleIconButton(onClick = { viewModel.openAddressApply() }) {
                            Icon(
                                Icons.Outlined.ContentCopy,
                                contentDescription = stringResource(
                                    R.string.households_apply_address
                                )
                            )
                        }
                    }
                    // Issue #2630: never a silently disabled action; tapping it with too few
                    // phone numbers says why.
                    AccessibleIconButton(
                        onClick = {
                            if (textablePhones.size >= 2) {
                                context.startActivity(
                                    FieldActions.groupSmsIntent(textablePhones, context)
                                )
                            } else {
                                showTextHint = true
                            }
                        }
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.Message,
                            contentDescription = stringResource(R.string.households_text_everyone)
                        )
                    }
                    AccessibleIconButton(
                        onClick = { viewModel.suggestRelationships() },
                        enabled = state.members.size >= 2 && !state.isSuggestingRelationships
                    ) {
                        if (state.isSuggestingRelationships) {
                            CircularProgressIndicator(
                                modifier = Modifier.padding(6.dp),
                                strokeWidth = 2.dp,
                                color = LocalBrandBarColors.current.content
                            )
                        } else {
                            Icon(
                                Icons.Outlined.AutoAwesome,
                                contentDescription = stringResource(
                                    R.string.households_suggest_relationships
                                )
                            )
                        }
                    }
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = { showAddDialog = true }) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.households_add_member)
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            RefreshableContent(
                isRefreshing = state.isLoading && state.members.isNotEmpty(),
                onRefresh = viewModel::load,
                modifier = Modifier.fillMaxSize()
            ) {
                when {
                    state.isLoading && state.members.isEmpty() -> LoadingSkeleton()

                    state.members.isEmpty() && errorMessage == null ->
                        EmptyState(
                            title = stringResource(R.string.households_members_empty),
                            actionLabel = stringResource(R.string.households_add_member),
                            onAction = { showAddDialog = true }
                        )

                    state.members.isEmpty() && errorMessage != null -> {
                        Text(
                            text = errorMessage,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = FabListContentPadding
                        ) {
                            items(state.members, key = { it.id }) { member ->
                                val resolved = state.contactsByUid[member.memberVCardUid]
                                HouseholdMemberRow(
                                    member = member,
                                    displayName = displayNameFor(resolved)
                                        ?: stringResource(R.string.contact_unknown),
                                    resolvedContactId = resolved?.takeIf { it.id != 0 }?.id,
                                    removing = state.removingUid == member.memberVCardUid,
                                    updatingRole = state.updatingRoleUid == member.memberVCardUid,
                                    onRoleChange = { role ->
                                        viewModel.updateMemberRole(
                                            member.memberVCardUid,
                                            role
                                        )
                                    },
                                    onNavigateToContact = onNavigateToContact,
                                    onRemove = { viewModel.removeMember(member.memberVCardUid) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddHouseholdMemberDialog(
            existingMemberUids = state.members.map { it.memberVCardUid }.toSet(),
            query = state.memberSearchQuery,
            results = state.memberSearchResults,
            searchLoading = state.memberSearchLoading,
            onQueryChange = { viewModel.searchContacts(it) },
            onClearSearch = { viewModel.clearContactSearch() },
            onConfirm = { uid, role ->
                viewModel.addMember(uid, role)
                showAddDialog = false
                viewModel.clearContactSearch()
            },
            onDismiss = {
                showAddDialog = false
                viewModel.clearContactSearch()
            }
        )
    }

    state.addressApply?.let { applyState ->
        HouseholdAddressApplyDialog(
            state = applyState,
            contactsByUid = state.contactsByUid,
            onModeChange = viewModel::setAddressApplyMode,
            onAcknowledgeChange = viewModel::setAddressApplyAcknowledged,
            onApply = viewModel::confirmAddressApply,
            onDismiss = viewModel::dismissAddressApply
        )
    }

    if (showTextHint) {
        val hint = stringResource(R.string.group_text_everyone_unavailable)
        LaunchedEffect(Unit) {
            snackbarHostState.showSnackbar(hint)
            showTextHint = false
        }
    }

    errorMessage?.let { message ->
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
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

fun displayNameFor(contact: ContactSummary?): String? {
    // Shared with circle/tag detail (issue #1768).
    return com.mycorrhizal.crm.feature.contacts.memberDisplayName(contact)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HouseholdMemberRow(
    member: HouseholdMember,
    displayName: String,
    resolvedContactId: Int?,
    removing: Boolean,
    updatingRole: Boolean,
    onRoleChange: (String?) -> Unit,
    onNavigateToContact: (Int) -> Unit,
    onRemove: () -> Unit
) {
    var roleExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (resolvedContactId != null) {
                    Modifier.focusRing(placement = FocusRingPlacement.Inside).clickable {
                        onNavigateToContact(
                            resolvedContactId
                        )
                    }
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.Person,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            HouseholdRolePicker(
                role = member.role,
                expanded = roleExpanded,
                onExpandedChange = { roleExpanded = it },
                updating = updatingRole,
                onSelect = { role ->
                    roleExpanded = false
                    onRoleChange(role)
                }
            )
        }
        AccessibleIconButton(onClick = onRemove, enabled = !removing) {
            Icon(
                imageVector = Icons.Outlined.Remove,
                // #205/#1768: the remove action carries the member's name (never the
                // raw UID) so TalkBack doesn't read a bare "Remove member" on every row.
                contentDescription = stringResource(
                    R.string.households_remove_member_named,
                    displayName
                )
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HouseholdRolePicker(
    role: String?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    updating: Boolean,
    onSelect: (String?) -> Unit
) {
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = onExpandedChange
    ) {
        ThemedOutlinedTextField(
            value = HouseholdRoleLabels.label(role),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(stringResource(R.string.households_role)) },
            trailingIcon = {
                if (updating) {
                    CircularProgressIndicator(modifier = Modifier.padding(4.dp), strokeWidth = 2.dp)
                } else {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                }
            },
            textStyle = MaterialTheme.typography.labelMedium,
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.households_no_role)) },
                onClick = { onSelect(null) },
                modifier = Modifier.menuItemFocusRing()
            )
            HouseholdRoles.ALL.forEach { token ->
                DropdownMenuItem(
                    text = { Text(HouseholdRoleLabels.label(token)) },
                    onClick = { onSelect(token) },
                    modifier = Modifier.menuItemFocusRing()
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddHouseholdMemberDialog(
    existingMemberUids: Set<String>,
    query: String,
    results: List<ContactSummary>,
    searchLoading: Boolean,
    onQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onConfirm: (String, String?) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedContact by remember { mutableStateOf<ContactSummary?>(null) }
    var role by remember { mutableStateOf(HouseholdRoles.ADULT) }
    var roleExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.households_add_member)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (selectedContact != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = displayNameFor(selectedContact).orEmpty(),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                selectedContact = null
                                onClearSearch()
                            },
                            modifier = Modifier.buttonFocusRing()
                        ) {
                            Text(stringResource(R.string.households_change_selection))
                        }
                    }
                } else {
                    ThemedOutlinedTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        label = { Text(stringResource(R.string.households_member_search)) },
                        singleLine = true,
                        trailingIcon = {
                            if (searchLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.padding(4.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    when {
                        query.isBlank() -> Text(
                            text = stringResource(R.string.households_type_to_search),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        results.isEmpty() && !searchLoading -> Text(
                            text = stringResource(R.string.households_no_contacts_found),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        else -> LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                            items(results, key = { it.id }) { contact ->
                                Text(
                                    text = displayNameFor(contact).orEmpty(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRing(placement = FocusRingPlacement.Row)
                                        .clickable { selectedContact = contact }
                                        .padding(vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
                ExposedDropdownMenuBox(
                    expanded = roleExpanded,
                    onExpandedChange = { roleExpanded = it }
                ) {
                    ThemedOutlinedTextField(
                        value = HouseholdRoleLabels.label(role),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.households_role)) },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(
                                expanded = roleExpanded
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(
                        expanded = roleExpanded,
                        onDismissRequest = { roleExpanded = false }
                    ) {
                        HouseholdRoles.ALL.forEach { token ->
                            DropdownMenuItem(
                                text = { Text(HouseholdRoleLabels.label(token)) },
                                onClick = {
                                    role = token
                                    roleExpanded = false
                                },
                                modifier = Modifier.menuItemFocusRing()
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val selectedUid = selectedContact?.uid
            TextButton(
                onClick = {
                    if (selectedUid != null) onConfirm(selectedUid, role)
                },
                enabled = selectedUid != null && selectedUid !in existingMemberUids,
                modifier = Modifier.buttonFocusRing()
            ) {
                Text(stringResource(R.string.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

object HouseholdRoleLabels {
    @Composable
    fun label(role: String?): String = when (role) {
        HouseholdRoles.ADULT -> stringResource(R.string.households_role_adult)
        HouseholdRoles.CHILD -> stringResource(R.string.households_role_child)
        HouseholdRoles.PET -> stringResource(R.string.households_role_pet)
        HouseholdRoles.ROOMMATE -> stringResource(R.string.households_role_roommate)
        else -> stringResource(R.string.households_no_role)
    }
}

/** Label resource for one apply-address outcome; preview uses future tense for writes. */
@StringRes
internal fun householdApplyOutcomeRes(outcome: String, completed: Boolean): Int = when (outcome) {
    HouseholdApplyOutcomes.ADDED -> if (completed) {
        R.string.households_apply_outcome_added
    } else {
        R.string.households_apply_outcome_added_preview
    }

    HouseholdApplyOutcomes.REPLACED -> if (completed) {
        R.string.households_apply_outcome_replaced
    } else {
        R.string.households_apply_outcome_replaced_preview
    }

    HouseholdApplyOutcomes.UNCHANGED -> R.string.households_apply_outcome_unchanged

    HouseholdApplyOutcomes.SKIPPED_HAS_HOME -> R.string.households_apply_outcome_skipped_has_home

    HouseholdApplyOutcomes.SKIPPED_STALE -> R.string.households_apply_outcome_skipped_stale

    HouseholdApplyOutcomes.SKIPPED_NOT_CURRENT ->
        R.string.households_apply_outcome_skipped_not_current

    HouseholdApplyOutcomes.SKIPPED_PET -> R.string.households_apply_outcome_skipped_pet

    HouseholdApplyOutcomes.FAILED -> R.string.households_apply_outcome_failed

    else -> R.string.households_apply_outcome_unknown
}

/**
 * Issue #3853 / ADR 0051: preview-then-apply dialog for copying a household's
 * address onto its members. Previews list every member's outcome; Apply is
 * gated on a change being possible and on acknowledging a sensitive source.
 */
@Composable
internal fun HouseholdAddressApplyDialog(
    state: HouseholdAddressApplyState,
    contactsByUid: Map<String, ContactSummary>,
    onModeChange: (String) -> Unit,
    onAcknowledgeChange: (Boolean) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit
) {
    val unknownName = stringResource(R.string.contact_unknown)
    val result = state.result
    val completed = state.completed
    fun nameFor(uid: String): String = displayNameFor(contactsByUid[uid]) ?: unknownName

    AlertDialog(
        onDismissRequest = { if (!state.applying) onDismiss() },
        title = { Text(stringResource(R.string.households_apply_address)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!completed) {
                    Column(
                        modifier = Modifier.fillMaxWidth().selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        HouseholdApplyModeRow(
                            mode = HouseholdApplyModes.FILL_EMPTY,
                            selected = state.mode == HouseholdApplyModes.FILL_EMPTY,
                            enabled = !state.applying,
                            onSelect = { onModeChange(HouseholdApplyModes.FILL_EMPTY) }
                        )
                        HouseholdApplyModeRow(
                            mode = HouseholdApplyModes.REPLACE_HOME,
                            selected = state.mode == HouseholdApplyModes.REPLACE_HOME,
                            enabled = !state.applying,
                            onSelect = { onModeChange(HouseholdApplyModes.REPLACE_HOME) }
                        )
                    }
                }
                if (state.loading || state.applying) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(4.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = stringResource(
                                if (state.applying) {
                                    R.string.households_apply_applying
                                } else {
                                    R.string.households_apply_loading
                                }
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                val sensitive = result?.sensitiveSource
                if (sensitive?.triggered == true) {
                    val names = sensitive.memberVCardUids.joinToString(", ") { nameFor(it) }
                    Text(
                        text = stringResource(R.string.households_apply_sensitive_members, names),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    if (!completed) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .focusRing()
                                .toggleable(
                                    value = state.acknowledgeSensitive,
                                    enabled = !state.applying,
                                    role = Role.Checkbox,
                                    onValueChange = onAcknowledgeChange
                                )
                                .testTag("household-apply-sensitive-ack"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = state.acknowledgeSensitive,
                                onCheckedChange = null,
                                enabled = !state.applying,
                                modifier = Modifier.focusRing()
                            )
                            Text(
                                text = stringResource(R.string.households_apply_sensitive_ack),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
                val outcomes = result?.members.orEmpty()
                if (outcomes.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        outcomes.forEach { member ->
                            val previous = member.previousAddress
                                ?.let { formatHouseholdAddress(it) }
                                ?.takeIf { it.isNotEmpty() }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {}
                                    .testTag("household-apply-member-${member.memberVCardUid}")
                                    .padding(vertical = 4.dp)
                            ) {
                                Text(
                                    text = nameFor(member.memberVCardUid),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = stringResource(
                                        householdApplyOutcomeRes(member.outcome, completed)
                                    ),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                if (previous != null) {
                                    Text(
                                        text = stringResource(
                                            R.string.households_apply_previous_address,
                                            previous
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
                state.error?.let { error ->
                    Text(
                        text = error.localizedMessage(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                    )
                }
            }
        },
        confirmButton = {
            if (completed) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("household-apply-done")
                        .buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_done))
                }
            } else {
                TextButton(
                    onClick = onApply,
                    enabled = state.canApply,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("household-apply-confirm")
                        .buttonFocusRing()
                ) {
                    Text(stringResource(R.string.data_apply_address))
                }
            }
        },
        dismissButton = {
            if (!completed) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !state.applying,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("household-apply-cancel")
                        .buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
    )
}

@Composable
private fun HouseholdApplyModeRow(
    mode: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .focusRing()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect
            )
            .testTag("household-apply-mode-$mode"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            modifier = Modifier.focusRing(shape = CircleShape)
        )
        Text(
            text = stringResource(
                if (mode == HouseholdApplyModes.REPLACE_HOME) {
                    R.string.households_apply_mode_replace_home
                } else {
                    R.string.households_apply_mode_fill_empty
                }
            ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}
