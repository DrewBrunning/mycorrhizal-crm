package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

/**
 * M25: notification-channel configuration (ntfy, Gotify and push) — distinct from
 * Android's own local OS notification channels (`MycorrhizalNotificationChannels.kt`,
 * the app's local alerts). These channels are the server-side per-user config
 * that delivers reminders. The push switch is account-wide: it covers browsers
 * and phones alike. Subscribing a browser for Web Push stays on the web.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationChannelsScreen(
    onBack: () -> Unit,
    viewModel: NotificationChannelsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.focusRing(shape = CircleShape)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.settings_notifications_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        }
    ) { padding ->
        NotificationChannelsContent(
            state = state,
            onNtfyUrlChange = viewModel::onNtfyUrlChange,
            onNtfyTopicChange = viewModel::onNtfyTopicChange,
            onNtfyTokenChange = viewModel::onNtfyTokenChange,
            onClearNtfyToken = viewModel::onClearNtfyToken,
            onNotifyNtfyChange = viewModel::onNotifyNtfyChange,
            onGotifyUrlChange = viewModel::onGotifyUrlChange,
            onGotifyTokenChange = viewModel::onGotifyTokenChange,
            onNotifyGotifyChange = viewModel::onNotifyGotifyChange,
            onNotifyPushChange = viewModel::onNotifyPushChange,
            onTest = viewModel::test,
            onSave = viewModel::save,
            onReenable = viewModel::reenable,
            onRetry = viewModel::load,
            modifier = Modifier.padding(padding)
        )
    }
}

/** Stateless body for [NotificationChannelsScreen] — testable directly (see NotificationChannelsScreenTest). */
@Composable
fun NotificationChannelsContent(
    state: NotificationChannelsUiState,
    modifier: Modifier = Modifier,
    onNtfyUrlChange: (String) -> Unit = {},
    onNtfyTopicChange: (String) -> Unit = {},
    onNtfyTokenChange: (String) -> Unit = {},
    onClearNtfyToken: () -> Unit = {},
    onNotifyNtfyChange: (Boolean) -> Unit = {},
    onGotifyUrlChange: (String) -> Unit = {},
    onGotifyTokenChange: (String) -> Unit = {},
    onNotifyGotifyChange: (Boolean) -> Unit = {},
    onNotifyPushChange: (Boolean) -> Unit = {},
    onTest: (String) -> Unit = {},
    onSave: () -> Unit = {},
    onReenable: (channel: String, deviceKind: String?, deviceId: Int?) -> Unit = { _, _, _ -> },
    onRetry: () -> Unit = {}
) {
    val saveError = state.saveError
    val writeInFlight = state.isSaving || state.testingChannel != null
    val tokenErrorField = saveError?.notificationTokenField()
    val tokenError = saveError?.takeIf {
        tokenErrorField == "ntfy_token" || tokenErrorField == "gotify_token"
    }
    val tokenErrorText = tokenError?.let { it.localizedMessage() }
    val genericSaveError = saveError?.takeIf { tokenErrorField == null }
    val ntfyUrlChanged = state.ntfyUrl.trim().isNotBlank() &&
        state.ntfyUrl.trim() != state.ntfySavedUrl
    val gotifyUrlChanged = state.gotifyUrl.trim().isNotBlank() &&
        state.gotifyUrl.trim() != state.gotifySavedUrl
    val ntfyTokenFocusRequester = remember { FocusRequester() }
    val ntfyTokenBringIntoView = remember { BringIntoViewRequester() }
    val gotifyTokenFocusRequester = remember { FocusRequester() }
    val gotifyTokenBringIntoView = remember { BringIntoViewRequester() }
    val gotifyTokenAvailable = state.gotifyHasToken || state.gotifyToken.isNotBlank()

    LaunchedEffect(tokenErrorField) {
        when (tokenErrorField) {
            "ntfy_token" -> {
                withFrameNanos { }
                ntfyTokenBringIntoView.bringIntoView()
                ntfyTokenFocusRequester.requestFocus()
            }

            "gotify_token" -> {
                withFrameNanos { }
                gotifyTokenBringIntoView.bringIntoView()
                gotifyTokenFocusRequester.requestFocus()
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (state.isLoading) {
            Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                CircularProgressIndicator()
            }
        } else if (!state.configLoaded) {
            // No form until the stored config is known: saving blanks would clear it (#4178).
            state.loadError?.let { ErrorState(error = it, onRetry = onRetry) }
            NotificationDeliveryHealthSection(state = state, onReenable = onReenable)
        } else {
            Text(
                text = stringResource(R.string.settings_notifications_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            state.loadError?.let {
                Text(
                    it.localizedMessage(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }
            genericSaveError?.let {
                Text(
                    it.localizedMessage(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }

            // ntfy
            Text(
                stringResource(R.string.settings_notifications_ntfy),
                style = MaterialTheme.typography.titleMedium
            )
            ChannelToggle(
                label = stringResource(R.string.settings_notifications_ntfy_enable),
                checked = state.notifyNtfy,
                onCheckedChange = onNotifyNtfyChange
            )
            ThemedOutlinedTextField(
                value = state.ntfyUrl,
                onValueChange = onNtfyUrlChange,
                label = { Text(stringResource(R.string.settings_notifications_ntfy_url)) },
                supportingText = privateAddressWarning(state.ntfyUrl),
                placeholder = { Text("https://ntfy.sh") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            ThemedOutlinedTextField(
                value = state.ntfyTopic,
                onValueChange = onNtfyTopicChange,
                label = { Text(stringResource(R.string.settings_notifications_ntfy_topic)) },
                placeholder = { Text("my-reminders") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            ThemedOutlinedTextField(
                value = state.ntfyToken,
                onValueChange = onNtfyTokenChange,
                label = { Text(stringResource(R.string.settings_notifications_ntfy_token)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = tokenErrorField == "ntfy_token",
                supportingText = {
                    if (tokenErrorField == "ntfy_token" && tokenErrorText != null) {
                        Text(
                            tokenErrorText,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Assertive
                            }
                        )
                    } else {
                        Text(
                            stringResource(
                                when {
                                    state.clearNtfyToken ->
                                        R.string.settings_notifications_ntfy_token_hint_removing

                                    state.ntfyHasToken && ntfyUrlChanged ->
                                        R.string.settings_notifications_token_hint_url_changed

                                    state.ntfyHasToken ->
                                        R.string.settings_notifications_ntfy_token_hint_existing

                                    else -> R.string.settings_notifications_ntfy_token_hint_new
                                }
                            )
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .bringIntoViewRequester(ntfyTokenBringIntoView)
                    .focusRequester(ntfyTokenFocusRequester)
            )
            if (state.ntfyHasToken && !state.clearNtfyToken) {
                TextButton(onClick = onClearNtfyToken, modifier = Modifier.buttonFocusRing()) {
                    Text(stringResource(R.string.settings_notifications_ntfy_token_remove))
                }
            }
            TestButton(
                enabled = !writeInFlight &&
                    state.notifyNtfy && state.ntfyUrl.isNotBlank() && state.ntfyTopic.isNotBlank(),
                testing = state.testingChannel == "ntfy",
                onClick = { onTest("ntfy") }
            )

            // Gotify
            Text(
                stringResource(R.string.settings_notifications_gotify),
                style = MaterialTheme.typography.titleMedium
            )
            ChannelToggle(
                label = stringResource(R.string.settings_notifications_gotify_enable),
                checked = state.notifyGotify,
                onCheckedChange = onNotifyGotifyChange
            )
            ThemedOutlinedTextField(
                value = state.gotifyUrl,
                onValueChange = onGotifyUrlChange,
                label = { Text(stringResource(R.string.settings_notifications_gotify_url)) },
                supportingText = privateAddressWarning(state.gotifyUrl),
                placeholder = { Text("http://gotify:8080") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            ThemedOutlinedTextField(
                value = state.gotifyToken,
                onValueChange = onGotifyTokenChange,
                label = { Text(stringResource(R.string.settings_notifications_gotify_token)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = tokenErrorField == "gotify_token",
                supportingText = {
                    if (tokenErrorField == "gotify_token" && tokenErrorText != null) {
                        Text(
                            tokenErrorText,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Assertive
                            }
                        )
                    } else {
                        Text(
                            stringResource(
                                when {
                                    state.gotifyHasToken && gotifyUrlChanged ->
                                        R.string.settings_notifications_token_hint_url_changed

                                    state.gotifyHasToken ->
                                        R.string.settings_notifications_gotify_token_hint_existing

                                    else -> R.string.settings_notifications_gotify_token_hint_new
                                }
                            )
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .bringIntoViewRequester(gotifyTokenBringIntoView)
                    .focusRequester(gotifyTokenFocusRequester)
            )
            TestButton(
                enabled = !writeInFlight && state.notifyGotify && state.gotifyUrl.isNotBlank() &&
                    gotifyTokenAvailable,
                testing = state.testingChannel == "gotify",
                onClick = { onTest("gotify") }
            )
            if (!gotifyTokenAvailable) {
                Text(
                    stringResource(R.string.settings_notifications_gotify_test_needs_token),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Test result
            state.testResult["ntfy"]?.let { result ->
                Text(
                    text = resultMessage(
                        "ntfy",
                        result.ok,
                        result.error?.localizedMessage()
                            ?: notificationReasonLabel(
                                result.reason ?: "unknown",
                                result.reasonParams?.status
                            )
                    ),
                    color = if (result.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            state.testResult["gotify"]?.let { result ->
                Text(
                    text = resultMessage(
                        "gotify",
                        result.ok,
                        result.error?.localizedMessage()
                            ?: notificationReasonLabel(
                                result.reason ?: "unknown",
                                result.reasonParams?.status
                            )
                    ),
                    color = if (result.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            // Push (browsers and phones)
            Text(
                stringResource(R.string.settings_notifications_push),
                style = MaterialTheme.typography.titleMedium
            )
            ChannelToggle(
                label = stringResource(R.string.settings_notifications_push_enable),
                checked = state.notifyPush,
                onCheckedChange = onNotifyPushChange
            )
            Text(
                stringResource(R.string.settings_notifications_push_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val savingLabel = stringResource(R.string.a11y_state_saving)
            Button(
                onClick = onSave,
                enabled = !writeInFlight,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { if (state.isSaving) stateDescription = savingLabel }.buttonFocusRing()
            ) {
                if (state.isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 8.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(stringResource(R.string.settings_notifications_save))
            }

            NotificationDeliveryHealthSection(state = state, onReenable = onReenable)
        }
    }
}

@Composable
private fun ChannelToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    // #199: a bare Switch has no text/contentDescription of its own — the
    // adjacent label Text was a separate, unassociated node, so TalkBack
    // announced the switch with no name at all. Modifier.toggleable on the
    // row merges the label into the switch's accessible name (the standard
    // Material3 labeled-switch pattern).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing()
            .toggleable(value = checked, onValueChange = onCheckedChange, role = Role.Switch),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = null,
            modifier = Modifier.focusRing(shape = CircleShape)
        )
    }
}

/** Advisory supporting text for a server address that the server may refuse to reach. */
private fun privateAddressWarning(url: String): (@Composable () -> Unit)? =
    if (isPrivateAddressUrl(url)) {
        { Text(stringResource(R.string.settings_notifications_private_url_warning)) }
    } else {
        null
    }

@Composable
private fun TestButton(enabled: Boolean, testing: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().buttonFocusRing()
    ) {
        if (testing) {
            CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp), strokeWidth = 2.dp)
        } else {
            Icon(Icons.Outlined.PlayArrow, contentDescription = null)
        }
        Text(
            stringResource(
                if (testing) R.string.settings_notifications_testing else R.string.settings_notifications_test
            ),
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

@Composable
private fun resultMessage(channel: String, ok: Boolean, error: String?): String = if (ok) {
    stringResource(
        R.string.settings_notifications_test_success,
        stringResource(
            if (channel ==
                "ntfy"
            ) {
                R.string.settings_notifications_ntfy
            } else {
                R.string.settings_notifications_gotify
            }
        )
    )
} else {
    stringResource(
        R.string.settings_notifications_test_failed,
        error ?: stringResource(R.string.error_client_unknown)
    )
}

private fun ApiError.notificationTokenField(): String? {
    val code = when (this) {
        is ApiError.Client -> reason?.code
        is ApiError.Server -> reason?.code
        else -> null
    }
    if (code != ErrorReasonCode.INTEGRATION_PASSWORD_REENTRY_REQUIRED) return null
    val field = when (this) {
        is ApiError.Client -> details?.get("field") as? String
        is ApiError.Server -> details?.get("field") as? String
        else -> null
    }
    return field?.takeIf { it == "ntfy_token" || it == "gotify_token" }
}
