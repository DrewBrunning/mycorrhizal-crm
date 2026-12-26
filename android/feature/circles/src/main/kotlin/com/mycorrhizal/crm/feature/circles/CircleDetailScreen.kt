package com.mycorrhizal.crm.feature.circles

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.feature.contacts.ContactAvatar
import com.mycorrhizal.crm.feature.contacts.FieldActions
import com.mycorrhizal.crm.feature.contacts.memberDisplayName
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.isServerFeatureSupported

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CircleDetailScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToContact: (Int) -> Unit = {},
    // Issue #2518: opens the standing-share screen for this circle (given its id); null hides it.
    onShareCircle: ((String) -> Unit)? = null,
    viewModel: CircleDetailViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showAddDialog by remember { mutableStateOf(false) }
    var showEditDialog by rememberSaveable { mutableStateOf(false) }
    var showTextHint by remember { mutableStateOf(false) }
    // With nothing loaded a failed load is the screen's ErrorState (and its Retry); a toast that
    // clears the error on dismissal would take that state away again.
    val onScreenLoadError =
        state.loadError?.takeIf { state.members.isEmpty() && state.circle == null }
    val errorMessage = state.errorRes?.let { stringResource(it) }
        ?: state.error?.takeUnless { it === onScreenLoadError }?.localizedMessage()
    val context = LocalContext.current

    // Issue #218: numbers for the "text everyone" group SMS. Members with no
    // phone number are silently skipped. Deduplicated in case two members
    // share a number.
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
                    Text(
                        text = state.circle?.name ?: stringResource(R.string.circles_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                actions = {
                    // Issue #2527: standing shares need a v1.7.0 server.
                    if (onShareCircle != null && isServerFeatureSupported(
                            ServerFeature.SHARE_GRANTS
                        )
                    ) {
                        AccessibleIconButton(onClick = { onShareCircle(state.circleId) }) {
                            Icon(
                                Icons.Outlined.Share,
                                contentDescription = stringResource(
                                    R.string.shares_standing_title_circle
                                )
                            )
                        }
                    }
                    AccessibleIconButton(
                        onClick = { showEditDialog = true },
                        enabled = state.circle != null
                    ) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.circles_edit)
                        )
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
                            contentDescription = stringResource(R.string.circles_text_everyone)
                        )
                    }
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = { showAddDialog = true }) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.circles_add_member)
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

                    onScreenLoadError != null ->
                        ErrorState(error = onScreenLoadError, onRetry = viewModel::load)

                    state.members.isEmpty() && state.circle == null && errorMessage != null -> {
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
                            item(key = "header") {
                                CircleHeader(circle = state.circle)
                            }
                            if (state.members.isEmpty()) {
                                item(key = "members-empty") {
                                    Text(
                                        text = stringResource(R.string.circles_members_empty),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            }
                            items(state.members, key = { "member-${it.id}" }) { member ->
                                val resolved = state.contactsByUid[member.memberVCardUid]
                                MemberRow(
                                    displayName = memberDisplayName(resolved)
                                        ?: stringResource(R.string.contact_unknown),
                                    photoUri = resolved?.photoThumbnail ?: resolved?.photo,
                                    resolvedContactId = resolved?.takeIf { it.id != 0 }?.id,
                                    onNavigateToContact = onNavigateToContact,
                                    removing = state.removingUid == member.memberVCardUid,
                                    onRemove = { viewModel.removeMember(member.memberVCardUid) }
                                )
                            }
                            circleTimelineSection(
                                state = state,
                                onNavigateToContact = onNavigateToContact,
                                onLoadMore = viewModel::loadMoreTimeline,
                                onRetry = viewModel::retryTimeline
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddMemberDialog(
            onConfirm = { uid ->
                viewModel.addMember(uid)
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false }
        )
    }

    val circle = state.circle
    if (showEditDialog && circle != null) {
        CircleEditDialog(
            initialName = circle.name,
            initialDescription = circle.description,
            initialColor = circle.color,
            isSaving = state.isSaving,
            nameError = if (state.nameTaken) {
                stringResource(R.string.error_reason_circle_already_exists)
            } else {
                null
            },
            onNameChange = viewModel::clearNameError,
            onConfirm = { name, description, color ->
                viewModel.update(name, description, color) { showEditDialog = false }
            },
            onDismiss = {
                viewModel.clearNameError()
                showEditDialog = false
            }
        )
    }

    if (showTextHint) {
        val hint = stringResource(R.string.group_text_everyone_unavailable)
        androidx.compose.runtime.LaunchedEffect(Unit) {
            snackbarHostState.showSnackbar(hint)
            showTextHint = false
        }
    }

    errorMessage?.let { message ->
        androidx.compose.runtime.LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }
}

@Composable
private fun MemberRow(
    displayName: String,
    photoUri: String?,
    resolvedContactId: Int?,
    onNavigateToContact: (Int) -> Unit,
    removing: Boolean,
    onRemove: () -> Unit
) {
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
        ContactAvatar(
            photoUri = photoUri,
            contentDescription = null,
            size = 40.dp,
            seed = resolvedContactId?.toString(),
            name = displayName
        )
        Text(
            text = displayName,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
        )
        AccessibleIconButton(onClick = onRemove, enabled = !removing) {
            Icon(
                imageVector = Icons.Outlined.Remove,
                // #205/#1768: the remove action carries the member's name (never the
                // raw UID) so TalkBack doesn't read a bare "Remove member" on every row.
                contentDescription = stringResource(
                    R.string.circles_remove_member_named,
                    displayName
                )
            )
        }
    }
}

@Composable
fun AddMemberDialog(onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var uid by remember { mutableStateOf("") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.circles_add_member)) },
        text = {
            ThemedOutlinedTextField(
                value = uid,
                onValueChange = { uid = it },
                label = { Text(stringResource(R.string.circles_member_vcard_uid)) },
                singleLine = true
            )
        },
        confirmButton = {
            androidx.compose.material3.TextButton(
                onClick = { onConfirm(uid) },
                enabled = uid.isNotBlank(),
                modifier = Modifier.buttonFocusRing()
            ) {
                Text(stringResource(R.string.action_add))
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(
                onClick = onDismiss,
                modifier = Modifier.buttonFocusRing()
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
