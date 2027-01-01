package com.mycorrhizal.crm.feature.settings

import android.os.Build
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.data.repository.AppLocale
import com.mycorrhizal.crm.domain.compat.ServerCapabilities
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.domain.repository.AutoLockDelay
import com.mycorrhizal.crm.domain.repository.BiometricEnrollmentStatus
import com.mycorrhizal.crm.model.util.TimeFormatPreference
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.fingerprintOffIcon
import com.mycorrhizal.crm.ui.theme.LocalAutoThemeId

/**
 * Settings > Appearance (issue #1759): language, date format and theme. The date format lives
 * here, beside the other display preferences, so a time format picker (issue #1830) sits naturally
 * next to it.
 */
@Composable
fun AppearanceSettingsScreen(
    onBack: () -> Unit,
    onLocaleChanged: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val currentOnLocaleChanged = rememberUpdatedState(onLocaleChanged)

    LaunchedEffect(events) {
        when (events) {
            // The activity recreates to re-resolve values-XX resources.
            SettingsEvent.LocaleChanged -> {
                viewModel.onEventShown()
                currentOnLocaleChanged.value()
            }

            else -> Unit
        }
    }

    SettingsScaffold(
        title = stringResource(R.string.settings_appearance),
        onBack = onBack
    ) { padding ->
        AppearanceSettingsContent(
            state = state,
            languageInUse = AppLocale.languageTag ?: LANGUAGE_SYSTEM,
            onLanguageChange = viewModel::updateLanguage,
            onDateFormatChange = viewModel::updateDateFormat,
            // Issue #4442: a server before v1.5.0 has no time format to read or save.
            timeFormatSupported = ServerCapabilities.isSupported(
                LocalServerVersion.current,
                ServerFeature.TIME_FORMAT
            ),
            onTimeFormatChange = viewModel::updateTimeFormat,
            onThemeChange = viewModel::setThemePreference,
            onThemeIdChange = viewModel::setThemeId,
            modifier = padding
        )
    }
}

@Composable
fun AppearanceSettingsContent(
    state: SettingsUiState,
    modifier: Modifier = Modifier,
    // #2937: the language actually in use; LANGUAGE_SYSTEM when the UI follows the device.
    languageInUse: String = state.session.language.orEmpty(),
    onLanguageChange: (String) -> Unit = {},
    onDateFormatChange: (String) -> Unit = {},
    timeFormatSupported: Boolean = true,
    onTimeFormatChange: (String) -> Unit = {},
    onThemeChange: (String) -> Unit = {},
    onThemeIdChange: (String) -> Unit = {}
) {
    SettingsColumn(modifier = modifier) {
        SettingsDropdown(
            label = stringResource(R.string.settings_language),
            value = languageInUse,
            options = listOf(LANGUAGE_SYSTEM, "en", "de", "it", "es", "fr", "nl"),
            optionLabel = { lang ->
                if (lang == LANGUAGE_SYSTEM) {
                    stringResource(R.string.settings_theme_system)
                } else {
                    languageName(lang)
                }
            },
            onSelect = onLanguageChange
        )
        SettingsDropdown(
            label = stringResource(R.string.settings_date_format),
            value = state.session.dateFormat.orEmpty(),
            options = DATE_FORMAT_OPTIONS,
            optionLabel = { fmt -> dateFormatName(fmt) },
            onSelect = onDateFormatChange
        )
        if (timeFormatSupported) {
            SettingsDropdown(
                label = stringResource(R.string.settings_time_format),
                value = timeFormatToken(state.session.timeFormat),
                options = listOf(TIME_FORMAT_AUTO, TIME_FORMAT_12H, TIME_FORMAT_24H),
                optionLabel = { token -> timeFormatName(token) },
                onSelect = onTimeFormatChange
            )
        }
        SettingsDropdown(
            label = stringResource(R.string.settings_theme),
            value = state.themePreference,
            options = listOf(
                AppSettingsRepository.THEME_SYSTEM,
                AppSettingsRepository.THEME_LIGHT,
                AppSettingsRepository.THEME_DARK
            ),
            optionLabel = { pref ->
                when (pref) {
                    AppSettingsRepository.THEME_LIGHT -> stringResource(
                        R.string.settings_theme_light
                    )

                    AppSettingsRepository.THEME_DARK -> stringResource(R.string.settings_theme_dark)

                    else -> stringResource(R.string.settings_theme_system)
                }
            },
            onSelect = onThemeChange
        )
        ThemePicker(themeId = LocalAutoThemeId.current ?: state.themeId, onSelect = onThemeIdChange)
    }
}

/**
 * Settings > Privacy & security (issue #1759): the app lock (one control, biometric sign-in is
 * enrolled inline when it is switched on) and the screenshot block.
 */
@Composable
fun PrivacySettingsScreen(
    onBack: () -> Unit,
    onDeviceGrants: () -> Unit = {},
    onAssistantActivity: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val gating = rememberSettingsGating(state.session.isApiToken)
    SettingsScaffold(
        title = stringResource(R.string.settings_group_privacy),
        onBack = onBack
    ) { padding ->
        PrivacySettingsContent(
            state = state,
            onAppLockChange = { enabled ->
                viewModel.setAppLock(
                    enabled,
                    gating.deviceGrantSignInSupported
                )
            },
            onAutoLockDelayChange = viewModel::setAutoLockDelay,
            onBlockScreenshotsChange = viewModel::setBlockScreenshots,
            onRemoveBiometricSignIn = viewModel::removeBiometricSignIn,
            onSubmitBiometricReauth = viewModel::submitBiometricReauth,
            // The passkey prompt is opened on this Activity context.
            onSubmitBiometricReauthWithPasskey = { password ->
                viewModel.submitBiometricReauthWithPasskey(context, password)
            },
            onCancelBiometricReauth = viewModel::cancelBiometricReauth,
            showDeviceGrants = gating.deviceGrantSignInSupported,
            onDeviceGrants = onDeviceGrants,
            onAssistantActivity = onAssistantActivity,
            modifier = padding
        )
    }
}

@Composable
fun PrivacySettingsContent(
    state: SettingsUiState,
    modifier: Modifier = Modifier,
    onAppLockChange: (Boolean) -> Unit = {},
    onAutoLockDelayChange: (AutoLockDelay) -> Unit = {},
    onBlockScreenshotsChange: (Boolean) -> Unit = {},
    onRemoveBiometricSignIn: () -> Unit = {},
    onSubmitBiometricReauth: (password: String, code: String) -> Unit = { _, _ -> },
    onSubmitBiometricReauthWithPasskey: (password: String) -> Unit = {},
    onCancelBiometricReauth: () -> Unit = {},
    showDeviceGrants: Boolean = false,
    onDeviceGrants: () -> Unit = {},
    onAssistantActivity: () -> Unit = {}
) {
    state.biometricReauth?.let { prompt ->
        BiometricReauthDialog(
            prompt = prompt,
            isBusy = state.isBiometricBusy,
            onSubmit = onSubmitBiometricReauth,
            onCancel = onCancelBiometricReauth,
            onSubmitWithPasskey = onSubmitBiometricReauthWithPasskey
        )
    }
    val gating = rememberSettingsGating(state.session.isApiToken)
    SettingsColumn(modifier = modifier) {
        // Issue #722: the opt-in local app lock — a biometric / device-PIN check before a persisted
        // session resumes. Default off: existing installs behave exactly as before until the user
        // opts in. Devices without a Class 3 biometric or a secure lock screen get the disabled
        // toggle plus the reason, never a toggle that cannot be satisfied.
        SettingsSectionHeader(stringResource(R.string.settings_local_auth))
        if (!state.localAuthSupported) {
            SettingsHelperText(stringResource(R.string.settings_local_auth_unavailable))
        }
        SettingsToggleRow(
            label = stringResource(R.string.settings_local_auth_enable),
            checked = state.requireLocalAuth,
            enabled = state.localAuthSupported,
            onCheckedChange = onAppLockChange
        )
        if (state.requireLocalAuth) {
            SettingsHelperText(stringResource(R.string.settings_local_auth_enable_hint))
            SettingsDropdown(
                label = stringResource(R.string.settings_local_auth_delay),
                value = state.autoLockDelay.name,
                options = AutoLockDelay.entries.map { it.name },
                optionLabel = { lockDelayOptionLabel(it) },
                onSelect = { name -> onAutoLockDelayChange(AutoLockDelay.valueOf(name)) }
            )
        }
        // Issue #722: fully biometric login. Enrollment happens inline when the lock is switched
        // on (SettingsViewModel.setAppLock); here is only its status.
        if (state.isBiometricBusy) {
            CircularProgressIndicator(modifier = Modifier.padding(vertical = 8.dp))
        }
        if (state.biometricEnrollmentStatus == BiometricEnrollmentStatus.ENROLLED) {
            SettingsHelperText(stringResource(R.string.settings_biometric_signin_enabled))
            // The post-login "Sign in with biometrics?" prompt enrolls without switching the lock on
            // (and so did the old Settings button), so an install can hold a grant with the lock off.
            // With the lock on, switching it off revokes the grant; with it off there is no switch to
            // do that, so the revoke stays reachable here.
            // Revoking is a credential route, so an API-token session is not offered it.
            if (!state.requireLocalAuth && gating.credentialRowsSupported) {
                OutlinedButton(
                    onClick = onRemoveBiometricSignIn,
                    enabled = !state.isBiometricBusy,
                    modifier = Modifier.fillMaxWidth().testTag(
                        "biometric-signin-remove"
                    ).buttonFocusRing()
                ) {
                    Icon(
                        imageVector = fingerprintOffIcon(),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_biometric_signin_remove))
                }
            }
        }
        state.biometricErrorRes?.let { res ->
            SettingsHelperText(
                text = stringResource(res),
                color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
            )
        }

        // Issue #3301: manage every device enrolled for biometric sign-in.
        // Reached from another session too, so a lost phone can be revoked.
        if (showDeviceGrants) {
            SettingsNavigationRow(
                title = stringResource(R.string.settings_device_grants_title),
                supporting = stringResource(R.string.settings_device_grants_row_summary),
                onClick = onDeviceGrants
            )
        }

        // #3354 / ADR 0047 section 5: read-only history of what MCP assistants did.
        if (gating.assistantActivitySupported) {
            SettingsNavigationRow(
                stringResource(R.string.assistant_activity_title),
                onClick = onAssistantActivity
            )
        }

        // Issue #1741: opt-in screenshot / screen-recording block (FLAG_SECURE). Default off. The
        // recent-apps preview is blanked on API 33+ regardless; below that this switch is the only
        // thing hiding it.
        SettingsSectionHeader(stringResource(R.string.settings_screen_privacy))
        SettingsToggleRow(
            label = stringResource(R.string.settings_block_screenshots),
            checked = state.blockScreenshots,
            onCheckedChange = onBlockScreenshotsChange
        )
        SettingsHelperText(
            stringResource(R.string.settings_block_screenshots_hint) +
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    " " + stringResource(R.string.settings_block_screenshots_hint_legacy)
                } else {
                    ""
                }
        )
    }
}

private const val TIME_FORMAT_AUTO = "auto"
private const val TIME_FORMAT_12H = "12h"
private const val TIME_FORMAT_24H = "24h"

/** The dropdown's token for the session's `time_format`: not loaded or unknown is automatic. */
private fun timeFormatToken(token: String?): String = when (TimeFormatPreference.fromToken(token)) {
    TimeFormatPreference.AUTO -> TIME_FORMAT_AUTO
    TimeFormatPreference.H12 -> TIME_FORMAT_12H
    TimeFormatPreference.H24 -> TIME_FORMAT_24H
}

@Composable
private fun timeFormatName(token: String): String = stringResource(
    when (token) {
        TIME_FORMAT_12H -> R.string.settings_time_format_12h
        TIME_FORMAT_24H -> R.string.settings_time_format_24h
        else -> R.string.settings_time_format_auto
    }
)
