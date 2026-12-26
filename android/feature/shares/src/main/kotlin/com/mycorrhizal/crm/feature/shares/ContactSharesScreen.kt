package com.mycorrhizal.crm.feature.shares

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
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.network.ContactShare
import com.mycorrhizal.crm.model.network.ContactShareStatuses
import com.mycorrhizal.crm.ui.LocalPendingShareGrantCount
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.isServerFeatureSupported

/**
 * M15: the standalone contact-shares screen (mirrors web's ContactSharesPage)
 * — Incoming/Outgoing tabs, per-share status, and for pending incoming shares
 * an Accept (preview-then-confirm) and a confirm-gated Decline.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactSharesScreen(
    // Issue #150: null hides the hamburger — there is no drawer at Expanded.
    onMenuClick: (() -> Unit)? = {},
    // Issue #2293: entry points to the standing-share surfaces; null hides the link.
    onOpenSharedWithMe: (() -> Unit)? = null,
    onOpenSharedByMe: (() -> Unit)? = null,
    viewModel: ContactSharesViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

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
                        stringResource(R.string.shares_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            StandingSharesBanner(onOpenSharedWithMe)
            StandingSharesLinks(onOpenSharedWithMe, onOpenSharedByMe)
            PrimaryTabRow(
                selectedTabIndex = if (state.selectedTab == SharesTab.INCOMING) 0 else 1
            ) {
                Tab(
                    selected = state.selectedTab == SharesTab.INCOMING,
                    onClick = { viewModel.selectTab(SharesTab.INCOMING) },
                    text = { Text(stringResource(R.string.shares_tab_incoming)) },
                    modifier = Modifier.focusRing(placement = FocusRingPlacement.Inside)
                )
                Tab(
                    selected = state.selectedTab == SharesTab.OUTGOING,
                    onClick = { viewModel.selectTab(SharesTab.OUTGOING) },
                    text = { Text(stringResource(R.string.shares_tab_outgoing)) },
                    modifier = Modifier.focusRing(placement = FocusRingPlacement.Inside)
                )
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val list = if (state.selectedTab ==
                    SharesTab.INCOMING
                ) {
                    state.incoming
                } else {
                    state.outgoing
                }
                RefreshableContent(
                    isRefreshing = state.isLoading && list.isNotEmpty(),
                    onRefresh = viewModel::load,
                    modifier = Modifier.fillMaxSize()
                ) {
                    when {
                        state.isLoading && list.isEmpty() -> LoadingSkeleton()

                        list.isEmpty() && state.error == null -> EmptyState(
                            title = stringResource(
                                if (state.selectedTab == SharesTab.INCOMING) {
                                    R.string.shares_incoming_empty
                                } else {
                                    R.string.shares_outgoing_empty
                                }
                            )
                        )

                        list.isEmpty() && state.error != null -> {
                            state.error?.let { error ->
                                ErrorState(error = error, onRetry = viewModel::load)
                            }
                        }

                        else -> {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(list, key = { it.id }) { share ->
                                    val outgoing = state.selectedTab == SharesTab.OUTGOING
                                    ShareRow(
                                        share = share,
                                        otherUsername = state.usernames[
                                            (if (outgoing) share.toUserId else share.fromUserId).toString()
                                        ],
                                        outgoing = outgoing,
                                        accepting = state.acceptingShare?.id == share.id,
                                        onAccept = { viewModel.openAccept(share) },
                                        onDecline = { viewModel.requestDecline(share) }
                                    )
                                }
                                val nextCursor =
                                    if (state.selectedTab == SharesTab.INCOMING) {
                                        state.incomingNextCursor
                                    } else {
                                        state.outgoingNextCursor
                                    }
                                if (nextCursor != null) {
                                    item(key = "load-more") {
                                        Column(
                                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            state.loadMoreError?.let { error ->
                                                Text(
                                                    text = error.localizedMessage(),
                                                    color = MaterialTheme.colorScheme.error,
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            }
                                            TextButton(
                                                onClick = viewModel::loadMore,
                                                enabled = !state.loadingMore,
                                                modifier = Modifier.buttonFocusRing()
                                            ) {
                                                Text(stringResource(R.string.action_load_more))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    state.error?.let { error ->
        val message = error.localizedMessage()
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }

    val pendingDeclineId = state.declinePendingId
    val decliningShare = (state.incoming + state.outgoing).firstOrNull { it.id == pendingDeclineId }
    if (decliningShare != null) {
        AlertDialog(
            onDismissRequest = { if (!state.declining) viewModel.cancelDecline() },
            title = { Text(stringResource(R.string.shares_decline_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.shares_decline_confirm_message,
                        decliningShare.contactDisplayName
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.confirmDecline() },
                    enabled = !state.declining,
                    modifier = Modifier.testTag("decline-confirm").buttonFocusRing()
                ) {
                    Text(stringResource(R.string.shares_decline))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.cancelDecline() },
                    enabled = !state.declining,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (state.acceptingShare != null) {
        AcceptContactShareDialog(
            previewLoading = state.previewLoading,
            preview = state.preview,
            previewError = state.previewError,
            confirmAction = state.confirmAction,
            confirming = state.confirming,
            onActionChange = viewModel::setConfirmAction,
            onConfirm = viewModel::confirmAccept,
            onDismiss = viewModel::closeAccept
        )
    }
}

/**
 * Issue #2615: the drawer badge counts pending standing shares, but this screen opens on the
 * legacy one-time tab, where they never appear. The banner says so and jumps to them.
 */
@Composable
private fun StandingSharesBanner(onOpenSharedWithMe: (() -> Unit)?) {
    if (onOpenSharedWithMe == null) return
    if (!isServerFeatureSupported(ServerFeature.SHARE_GRANTS)) return
    val pending = LocalPendingShareGrantCount.current
    if (pending <= 0) return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = pluralStringResource(R.plurals.shares_pending_count, pending, pending),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onOpenSharedWithMe,
                modifier = Modifier.testTag("review-pending-shares").buttonFocusRing()
            ) {
                Text(stringResource(R.string.shares_review))
            }
        }
    }
}

/** The standing-share entry points, with the pending count on "Shared with me". */
@Composable
private fun StandingSharesLinks(
    onOpenSharedWithMe: (() -> Unit)?,
    onOpenSharedByMe: (() -> Unit)?
) {
    if (onOpenSharedWithMe == null && onOpenSharedByMe == null) return
    // Issue #2527: `/share-grants*` needs a v1.7.0 server.
    if (!isServerFeatureSupported(ServerFeature.SHARE_GRANTS)) return
    val pending = LocalPendingShareGrantCount.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        onOpenSharedWithMe?.let { open ->
            TextButton(
                onClick = open,
                modifier = Modifier.testTag("open-shared-with-me").buttonFocusRing()
            ) {
                Text(stringResource(R.string.shares_open_shared_with_me))
                if (pending > 0) {
                    val description = pluralStringResource(
                        R.plurals.shares_pending_count,
                        pending,
                        pending
                    )
                    Badge(
                        modifier = Modifier.padding(start = 6.dp).semantics {
                            contentDescription = description
                        }
                    ) { Text(pending.toString()) }
                }
            }
        }
        onOpenSharedByMe?.let { open ->
            TextButton(
                onClick = open,
                modifier = Modifier.testTag("open-shared-by-me").buttonFocusRing()
            ) {
                Text(stringResource(R.string.shares_open_shared_by_me))
            }
        }
    }
}

@Composable
private fun ShareRow(
    share: ContactShare,
    otherUsername: String?,
    outgoing: Boolean,
    accepting: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Outlined.Share,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = share.contactDisplayName.ifBlank { share.id },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(
                    if (outgoing) R.string.shares_to else R.string.shares_from,
                    otherUsername ?: (if (outgoing) share.toUserId else share.fromUserId).toString()
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        StatusLabel(share.status)
        if (!outgoing && share.status == ContactShareStatuses.PENDING) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = onAccept,
                    enabled = !accepting,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.shares_accept))
                }
                TextButton(onClick = onDecline, modifier = Modifier.buttonFocusRing()) {
                    Text(
                        stringResource(R.string.shares_decline),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusLabel(status: String) {
    val (labelRes, color) = when (status) {
        ContactShareStatuses.ACCEPTED ->
            R.string.shares_status_accepted to
                MaterialTheme.colorScheme.tertiary

        ContactShareStatuses.DECLINED ->
            R.string.shares_status_declined to
                MaterialTheme.colorScheme.error

        else -> R.string.shares_status_pending to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = stringResource(labelRes),
        style = MaterialTheme.typography.labelMedium,
        color = color
    )
}
