package com.mycorrhizal.crm.feature.settings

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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.repository.DeviceGrantSummary
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Issue #3301: enrolled biometric devices (issue #722 device grants), reached
 * from Settings → Privacy & security. Lists label/created/last-used, revokes
 * one device, or revokes every device after a lost/stolen phone. Revoking
 * removes the server grant; that device's next exchange fails closed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceGrantsScreen(onBack: () -> Unit, viewModel: DeviceGrantsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    DeviceGrantsContent(
        state = state,
        onBack = onBack,
        onRefresh = viewModel::load,
        onRevoke = viewModel::revoke,
        onRevokeAll = viewModel::revokeAll
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceGrantsContent(
    state: DeviceGrantsUiState,
    onBack: () -> Unit = {},
    onRefresh: () -> Unit = {},
    onRevoke: (DeviceGrantSummary) -> Unit = {},
    onRevokeAll: () -> Unit = {}
) {
    var revokeAllOpen by remember { mutableStateOf(false) }

    Scaffold(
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
                        stringResource(R.string.settings_device_grants_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        }
    ) { padding ->
        RefreshableContent(
            isRefreshing = state.isLoading && state.devices.isNotEmpty(),
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().padding(padding)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Outside the list branch: an empty list must not hide either (issue #4430).
                DeviceGrantsBanners(state)
                DeviceGrantsList(
                    state = state,
                    onRetry = onRefresh,
                    onRevoke = onRevoke,
                    onRevokeAll = { revokeAllOpen = true },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    if (revokeAllOpen) {
        AlertDialog(
            onDismissRequest = { revokeAllOpen = false },
            title = { Text(stringResource(R.string.settings_device_grants_revoke_all_title)) },
            text = {
                Text(
                    stringResource(
                        if (serverRevokesDeviceGrants()) {
                            R.string.settings_device_grants_revoke_all_body_revokes
                        } else {
                            R.string.settings_device_grants_revoke_all_body
                        }
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        revokeAllOpen = false
                        onRevokeAll()
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_device_grants_revoke_all_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { revokeAllOpen = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }
}

@Composable
private fun DeviceGrantsBanners(state: DeviceGrantsUiState) {
    Column {
        // With no devices to show, the error takes the whole page instead.
        state.error?.takeIf { state.devices.isNotEmpty() }?.let { error ->
            Text(
                text = error.localizedMessage(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Assertive }
            )
        }
        state.revokedAllCount?.let { count ->
            Text(
                text = pluralStringResource(
                    R.plurals.settings_device_grants_revoke_all_success,
                    count,
                    count
                ),
                color = MaterialTheme.colorScheme.tertiary,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
private fun DeviceGrantsList(
    state: DeviceGrantsUiState,
    onRetry: () -> Unit,
    onRevoke: (DeviceGrantSummary) -> Unit,
    onRevokeAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val error = state.error
    if (state.isLoading && state.devices.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    } else if (state.devices.isEmpty() && error != null) {
        ErrorState(error = error, onRetry = onRetry, modifier = modifier)
    } else if (state.devices.isEmpty()) {
        EmptyState(
            title = stringResource(R.string.settings_device_grants_empty),
            body = stringResource(R.string.settings_device_grants_empty_body),
            modifier = modifier
        )
    } else {
        val actionLabels = deviceActionLabels(state.devices)
        LazyColumn(modifier = modifier.fillMaxSize()) {
            items(state.devices, key = { it.id }) { device ->
                DeviceGrantRow(
                    device = device,
                    actionLabel = actionLabels.getValue(device.id),
                    revoking = state.revokingId == device.id,
                    enabled = !state.isRevokingAll,
                    onRevoke = { onRevoke(device) }
                )
                HorizontalDivider()
            }
            item {
                TextButton(
                    onClick = onRevokeAll,
                    enabled = !state.isRevokingAll && state.revokingId == null,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        .buttonFocusRing()
                ) {
                    Text(
                        text = stringResource(R.string.settings_device_grants_revoke_all),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

/**
 * Each row's Revoke button name, "Revoke <device>, last used <time>", with "(device N)" appended
 * only when two names would otherwise collide (#4599, as the Sessions screen does).
 */
@Composable
private fun deviceActionLabels(devices: List<DeviceGrantSummary>): Map<Long, String> {
    val labels = mutableMapOf<Long, String>()
    val seen = mutableMapOf<String, Int>()
    devices.forEach { device ->
        val name = device.label.ifBlank { stringResource(R.string.settings_device_grants_unnamed) }
        val lastUsed = device.lastUsedAt?.let(::formatDeviceTime)
            ?: stringResource(R.string.settings_device_grants_never_used)
        val base = stringResource(R.string.settings_device_grants_revoke_named, name, lastUsed)
        val occurrence = (seen[base] ?: 0) + 1
        seen[base] = occurrence
        labels[device.id] = if (occurrence == 1) {
            base
        } else {
            stringResource(
                R.string.settings_device_grants_revoke_named_duplicate,
                name,
                lastUsed,
                occurrence
            )
        }
    }
    return labels
}

@Composable
private fun DeviceGrantRow(
    device: DeviceGrantSummary,
    actionLabel: String,
    revoking: Boolean,
    enabled: Boolean,
    onRevoke: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.label.ifBlank {
                    stringResource(R.string.settings_device_grants_unnamed)
                },
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(
                    R.string.settings_device_grants_created,
                    device.createdAt?.let(::formatDeviceTime)
                        ?: stringResource(R.string.settings_device_grants_unknown)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(
                    R.string.settings_device_grants_last_used,
                    device.lastUsedAt?.let(::formatDeviceTime)
                        ?: stringResource(R.string.settings_device_grants_never_used)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(
            onClick = onRevoke,
            enabled = enabled && !revoking,
            // While revoking, the visible "Revoking…" text is the name.
            modifier = Modifier
                .semantics { if (!revoking) contentDescription = actionLabel }
                .buttonFocusRing()
        ) {
            Text(
                text = stringResource(
                    if (revoking) {
                        R.string.settings_device_grants_revoking
                    } else {
                        R.string.settings_device_grants_revoke
                    }
                )
            )
        }
    }
}

/** Format the server ISO timestamp, falling back to the raw value on a bad one. */
private fun formatDeviceTime(iso: String): String = runCatching {
    OffsetDateTime.parse(iso).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
}.getOrDefault(iso)
