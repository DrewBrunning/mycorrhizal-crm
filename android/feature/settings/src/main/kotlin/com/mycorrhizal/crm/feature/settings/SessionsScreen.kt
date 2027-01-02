package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerCapabilities
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.network.SessionInfo
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.DataLossDialog
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.formatInstant

/**
 * Issue #3896: Settings > Account > Active sessions. One row per signed-in session with its short
 * device description, IP, last-seen and expiry times, a "This device" chip on the current session,
 * and confirm-gated actions to revoke one session or log out every other device. Signing out this
 * device follows the Settings > Log out path (see [SessionsViewModel]).
 */
@Composable
fun SessionsScreen(
    onBack: () -> Unit,
    onLoggedOut: () -> Unit,
    viewModel: SessionsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val currentOnLoggedOut = rememberUpdatedState(onLoggedOut)
    val dataLoss by viewModel.dataLoss.collectAsStateWithLifecycle()

    LaunchedEffect(events) {
        when (events) {
            SettingsEvent.LoggedOut -> {
                viewModel.onEventShown()
                currentOnLoggedOut.value()
            }

            else -> Unit
        }
    }

    SessionsContent(
        state = state,
        onBack = onBack,
        onRetry = viewModel::load,
        onRevoke = viewModel::revoke,
        onRevokeOthers = viewModel::revokeOthers
    )

    dataLoss?.let {
        DataLossDialog(
            prompt = it,
            confirmLabel = stringResource(R.string.settings_sessions_revoke_current),
            plainTitle = stringResource(R.string.settings_sessions_revoke_current_dialog_title),
            onChoice = viewModel::onDataLoss,
            plainBody = stringResource(R.string.settings_sessions_revoke_current_dialog_body)
        )
    }
}

@Suppress("LongMethod")
@Composable
fun SessionsContent(
    state: SessionsUiState,
    onBack: () -> Unit = {},
    onRetry: () -> Unit = {},
    onRevoke: (SessionInfo) -> Unit = {},
    onRevokeOthers: () -> Unit = {}
) {
    var pendingRevoke by remember { mutableStateOf<SessionInfo?>(null) }
    var confirmRevokeOthers by remember { mutableStateOf(false) }

    SettingsScaffold(
        title = stringResource(R.string.settings_sessions_title),
        onBack = onBack
    ) { padding ->
        SettingsColumn(modifier = padding) {
            val otherCount = state.sessions.count { !it.current }
            state.error?.let { error ->
                Text(
                    text = error.localizedMessage(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }
            state.messageRes?.let { res ->
                Text(
                    text = stringResource(res),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
            state.revokedOthersCount?.let { count ->
                Text(
                    text = pluralStringResource(
                        R.plurals.settings_sessions_revoke_others_success,
                        count,
                        count
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }

            val loadError = state.loadError
            when {
                state.isLoading && state.sessions.isEmpty() -> Box(
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }

                state.sessions.isEmpty() && loadError != null -> ErrorState(
                    error = loadError,
                    onRetry = onRetry
                )

                state.sessions.isEmpty() -> Text(
                    text = stringResource(R.string.settings_sessions_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                else -> {
                    val unknownTime = stringResource(R.string.settings_sessions_unknown_time)
                    val actionLabels = sessionActionLabels(state.sessions, unknownTime)
                    state.sessions.forEach { session ->
                        SessionRow(
                            session = session,
                            deviceLabel = deviceClientLabel(session.userAgent),
                            lastSeen = formatInstant(session.lastSeenAt),
                            expires = formatInstant(session.expiresAt),
                            actionLabel = actionLabels[session.id],
                            busy = session.id in state.busyIds,
                            onRevoke = {
                                if (session.current) {
                                    onRevoke(session)
                                } else {
                                    pendingRevoke = session
                                }
                            }
                        )
                    }
                    if (otherCount > 0) {
                        TextButton(
                            onClick = { confirmRevokeOthers = true },
                            enabled = !state.isRevokingOthers,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.buttonFocusRing()
                        ) {
                            Text(stringResource(R.string.settings_sessions_revoke_others_button))
                        }
                    }
                }
            }
        }
    }

    pendingRevoke?.let { session ->
        AlertDialog(
            onDismissRequest = { pendingRevoke = null },
            title = { Text(stringResource(R.string.settings_sessions_revoke_dialog_title)) },
            text = {
                Text(
                    stringResource(
                        if (session.deviceGrantLinked) {
                            R.string.settings_sessions_revoke_dialog_body_linked
                        } else {
                            R.string.settings_sessions_revoke_dialog_body_unlinked
                        },
                        deviceClientLabel(session.userAgent)
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRevoke = null
                        onRevoke(session)
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_sessions_revoke))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRevoke = null },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }

    if (confirmRevokeOthers) {
        AlertDialog(
            onDismissRequest = { confirmRevokeOthers = false },
            title = { Text(stringResource(R.string.settings_sessions_revoke_others_dialog_title)) },
            text = {
                Text(
                    stringResource(
                        if (serverRevokesDeviceGrants()) {
                            R.string.settings_sessions_revoke_others_dialog_body_revokes
                        } else {
                            R.string.settings_sessions_revoke_others_dialog_body
                        }
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRevokeOthers = false
                        onRevokeOthers()
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_sessions_revoke_others_button))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmRevokeOthers = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }
}

/**
 * Whether the connected server is known to revoke device grants with sessions, and sessions with
 * grants (issue #4049). False for an unknown version: never claim biometrics were turned off.
 */
@Composable
internal fun serverRevokesDeviceGrants(): Boolean {
    val version = LocalServerVersion.current
    return version != null &&
        ServerCapabilities.isSupported(version, ServerFeature.SESSION_DEVICE_GRANT_REVOKE)
}

@Composable
private fun deviceClientLabel(userAgent: String): String = formatUserAgent(userAgent).ifBlank {
    stringResource(R.string.settings_sessions_unknown_device)
}

/**
 * The non-current sessions' accessible button names, web-style: "Revoke <device>, last active
 * <time>", with "(session N)" appended only when two names would otherwise collide (#3271).
 */
@Composable
private fun sessionActionLabels(
    sessions: List<SessionInfo>,
    unknownTime: String
): Map<String, String> {
    val labels = linkedMapOf<String, String>()
    val seen = mutableMapOf<String, Int>()
    sessions.filterNot { it.current }.forEach { session ->
        val device = deviceClientLabel(session.userAgent)
        val lastSeen = formatInstant(session.lastSeenAt).ifBlank { unknownTime }
        val base = stringResource(R.string.settings_sessions_revoke_named, device, lastSeen)
        val occurrence = (seen[base] ?: 0) + 1
        seen[base] = occurrence
        labels[session.id] = if (occurrence == 1) {
            base
        } else {
            stringResource(
                R.string.settings_sessions_revoke_named_duplicate,
                device,
                lastSeen,
                occurrence
            )
        }
    }
    return labels
}

@Composable
private fun SessionRow(
    session: SessionInfo,
    deviceLabel: String,
    lastSeen: String,
    expires: String,
    actionLabel: String?,
    busy: Boolean,
    onRevoke: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("session-row-${session.id}")
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Weighted without filling: the chip is measured first, so a long name wraps
            // instead of squeezing the chip out.
            Text(
                text = deviceLabel,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (session.current) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Text(
                        text = stringResource(R.string.settings_sessions_this_device),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }
        // An unrecognised client (the app itself sends OkHttp's default) still needs telling
        // apart, so show what it sent.
        val rawUserAgent = session.userAgent.trim()
        if (rawUserAgent.isNotEmpty() && formatUserAgent(rawUserAgent).isBlank()) {
            Text(
                text = rawUserAgent,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (session.ip.isNotBlank()) {
            Text(
                text = session.ip,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (lastSeen.isNotBlank()) {
            Text(
                text = stringResource(
                    R.string.settings_label_value,
                    stringResource(R.string.settings_sessions_last_seen),
                    lastSeen
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (expires.isNotBlank()) {
            Text(
                text = stringResource(
                    R.string.settings_label_value,
                    stringResource(R.string.settings_sessions_expiry),
                    expires
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (session.current && busy) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(end = 8.dp).size(20.dp),
                    strokeWidth = 2.dp
                )
            }
            TextButton(
                onClick = onRevoke,
                enabled = !busy,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier
                    .semantics { actionLabel?.let { contentDescription = it } }
                    .buttonFocusRing()
            ) {
                Text(
                    stringResource(
                        if (session.current) {
                            R.string.settings_sessions_revoke_current
                        } else {
                            R.string.settings_sessions_revoke
                        }
                    )
                )
            }
        }
    }
}
