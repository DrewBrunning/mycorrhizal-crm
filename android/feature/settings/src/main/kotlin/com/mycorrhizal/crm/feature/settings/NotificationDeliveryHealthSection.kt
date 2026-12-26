package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.model.network.HEALTH_DEVICE_WEB
import com.mycorrhizal.crm.model.network.HEALTH_STATE_DISABLED
import com.mycorrhizal.crm.model.network.HEALTH_STATE_FAILING
import com.mycorrhizal.crm.model.network.NotificationChannelHealth
import com.mycorrhizal.crm.model.network.NotificationDeviceHealth
import com.mycorrhizal.crm.model.network.NotificationHealth
import com.mycorrhizal.crm.model.network.NotificationReasonParams
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.formatInstant

/**
 * Per-channel delivery health (#3157/#3359), matching the web model: state, last
 * success/failure, consecutive failures, a translated reason, and — once a channel or
 * device is disabled — a Re-enable that clears the state and sends a test. Absent
 * entirely against a server that predates the endpoint (`state.health == null`).
 * Each row is one merged TalkBack node that reads the name and the state together;
 * Re-enable stays its own 48dp-high control.
 */
@Composable
fun NotificationDeliveryHealthSection(
    state: NotificationChannelsUiState,
    onReenable: (channel: String, deviceKind: String?, deviceId: Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    val health = state.health ?: return
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.notif_health_title),
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            stringResource(R.string.notif_health_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        health.channels.forEach { channel ->
            val name = channelName(channel.channel)
            HealthRow(
                name = name,
                state = channel.state,
                lastSuccessAt = channel.lastSuccessAt,
                lastFailureAt = channel.lastFailureAt,
                consecutiveFailures = channel.consecutiveFailures,
                reason = channel.reason,
                reasonParams = channel.reasonParams,
                onlyChannel = channel.onlyEnabledChannel,
                reenabling = state.reenablingKey == healthKey(channel.channel),
                onReenable = { onReenable(channel.channel, null, null) }
            )
            channel.devices.forEach { device ->
                val deviceName = deviceName(device)
                HealthRow(
                    name = deviceName,
                    state = device.state,
                    lastSuccessAt = device.lastSuccessAt,
                    lastFailureAt = device.lastFailureAt,
                    consecutiveFailures = device.consecutiveFailures,
                    reason = device.reason,
                    reasonParams = device.reasonParams,
                    onlyChannel = false,
                    reenabling = state.reenablingKey ==
                        healthKey(channel.channel, device.kind, device.id),
                    onReenable = { onReenable(channel.channel, device.kind, device.id) },
                    modifier = Modifier.padding(start = 16.dp)
                )
            }
        }
        if (health.channels.any { it.channel == "email" }) {
            Text(
                stringResource(R.string.notif_health_email_bounce_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        state.reenableOutcome?.let { outcome ->
            val message = if (outcome.ok) {
                stringResource(
                    R.string.notif_health_reenable_success,
                    outcomeName(state.health, outcome.key)
                )
            } else {
                stringResource(
                    R.string.notif_health_reenable_test_failed,
                    outcomeName(state.health, outcome.key),
                    outcome.error?.localizedMessage()
                        ?: notificationReasonLabel(
                            outcome.reason ?: "unknown",
                            outcome.reasonParams?.status
                        )
                )
            }
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = if (outcome.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun HealthRow(
    name: String,
    state: String,
    lastSuccessAt: String?,
    lastFailureAt: String?,
    consecutiveFailures: Int,
    reason: String,
    reasonParams: NotificationReasonParams?,
    onlyChannel: Boolean,
    reenabling: Boolean,
    onReenable: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stateLabel = stateLabel(state)
    val reasonText = if (reason.isEmpty()) {
        ""
    } else {
        notificationReasonLabel(reason, reasonParams?.status)
    }
    val rowDescription = stringResource(R.string.notif_health_row_description, name, stateLabel)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // One TalkBack node: the channel name, its state, then the detail lines.
        Column(
            modifier = Modifier.semantics(
                mergeDescendants = true
            ) { stateDescription = stateLabel },
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                rowDescription,
                style = MaterialTheme.typography.bodyMedium,
                color = if (state == HEALTH_STATE_DISABLED || state == HEALTH_STATE_FAILING) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
            val success = if (lastSuccessAt != null) {
                stringResource(R.string.notif_health_last_success, formatInstant(lastSuccessAt))
            } else {
                stringResource(R.string.notif_health_never)
            }
            Text(
                success,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (lastFailureAt != null) {
                Text(
                    stringResource(
                        R.string.notif_health_last_failure,
                        formatInstant(lastFailureAt)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (consecutiveFailures > 0) {
                Text(
                    stringResource(R.string.notif_health_failures, consecutiveFailures),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (state == HEALTH_STATE_FAILING && reasonText.isNotEmpty()) {
                Text(
                    stringResource(R.string.notif_health_why, reasonText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (state == HEALTH_STATE_FAILING && onlyChannel) {
                Text(
                    stringResource(R.string.notif_health_only_channel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (state == HEALTH_STATE_DISABLED) {
                Text(
                    stringResource(
                        R.string.notif_health_disabled_notice,
                        reasonText.ifEmpty { stringResource(R.string.notif_health_reason_unknown) }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        if (state == HEALTH_STATE_DISABLED) {
            val label = stringResource(R.string.notif_health_reenable_named, name)
            OutlinedButton(
                onClick = onReenable,
                enabled = !reenabling,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .buttonFocusRing()
                    .semantics { contentDescription = label }
            ) {
                if (reenabling) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 8.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(
                    stringResource(
                        if (reenabling) R.string.notif_health_reenabling else R.string.notif_health_reenable
                    )
                )
            }
        }
    }
}

@Composable
private fun stateLabel(state: String): String = stringResource(
    when (state) {
        HEALTH_STATE_FAILING -> R.string.notif_health_state_failing
        HEALTH_STATE_DISABLED -> R.string.notif_health_state_disabled
        else -> R.string.notif_health_state_ok
    }
)

@Composable
private fun channelName(channel: String): String = stringResource(
    when (channel) {
        "email" -> R.string.notif_health_channel_email
        "ntfy" -> R.string.notif_health_channel_ntfy
        "gotify" -> R.string.notif_health_channel_gotify
        else -> R.string.notif_health_channel_push
    }
)

@Composable
private fun deviceName(device: NotificationDeviceHealth): String = device.label.ifEmpty {
    stringResource(
        if (device.kind == HEALTH_DEVICE_WEB) {
            R.string.notif_health_device_browser
        } else {
            R.string.notif_health_device_mobile
        }
    )
}

/** An unknown reason class (a newer server) reads as the generic text, never a raw token. */
@Composable
internal fun notificationReasonLabel(reason: String, status: Int?): String {
    val code = status ?: 0
    return when (reason) {
        "auth_rejected" -> stringResource(R.string.notif_health_reason_auth_rejected, code)

        "endpoint_not_found" -> stringResource(
            R.string.notif_health_reason_endpoint_not_found,
            code
        )

        "rate_limited" -> stringResource(R.string.notif_health_reason_rate_limited)

        "provider_unavailable" -> stringResource(
            R.string.notif_health_reason_provider_unavailable,
            code
        )

        "request_rejected" -> stringResource(R.string.notif_health_reason_request_rejected, code)

        "unreachable" -> stringResource(R.string.notif_health_reason_unreachable)

        "blocked_address" -> stringResource(R.string.notif_health_reason_blocked_address)

        "not_configured" -> stringResource(R.string.notif_health_reason_not_configured)

        else -> stringResource(R.string.notif_health_reason_unknown)
    }
}

/** Display name for a re-enable outcome key: the device label if it names one, else the channel. */
@Composable
private fun outcomeName(health: NotificationHealth?, key: String): String {
    val channels: List<NotificationChannelHealth> = health?.channels.orEmpty()
    val parts = key.split(":")
    if (parts.size == 3) {
        val device = channels.firstOrNull { it.channel == parts[0] }
            ?.devices?.firstOrNull { it.kind == parts[1] && it.id.toString() == parts[2] }
        return if (device != null) deviceName(device) else channelName(parts[0])
    }
    return channelName(key)
}
