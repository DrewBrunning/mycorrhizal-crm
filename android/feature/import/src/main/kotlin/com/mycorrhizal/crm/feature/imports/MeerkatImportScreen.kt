package com.mycorrhizal.crm.feature.imports

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.importStepSemantics

/**
 * Issue #2013: "Import from Meerkat" — connect to a running Meerkat over its
 * API, review the result through the shared import review step, confirm. See
 * [MeerkatImportViewModel] for the server round-trip.
 */
@Composable
fun MeerkatImportScreen(
    onBack: () -> Unit,
    onDone: () -> Unit,
    viewModel: MeerkatImportViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    MeerkatImportScreenContent(
        uiState = state,
        // The ViewModel cancels the server session in onCleared, so the app-bar
        // icon, the system back button and gesture all clean up the same way.
        onBack = onBack,
        onDone = onDone,
        onBaseUrlChange = viewModel::onBaseUrlChange,
        onAuthModeChange = viewModel::onAuthModeChange,
        onApiTokenChange = viewModel::onApiTokenChange,
        onUsernameChange = viewModel::onUsernameChange,
        onPasswordChange = viewModel::onPasswordChange,
        onConnect = viewModel::connect,
        onAcceptUntestedChange = viewModel::onAcceptUntestedChange,
        onStart = viewModel::startImport,
        onRowActionChange = viewModel::setRowAction,
        onResolveAll = viewModel::resolveAll,
        onConfirm = viewModel::confirm,
        onErrorShown = viewModel::onErrorShown
    )
}

/** Stateless content, split out so it is testable without a Hilt-backed ViewModel. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeerkatImportScreenContent(
    uiState: MeerkatImportUiState,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    onDone: () -> Unit = {},
    onBaseUrlChange: (String) -> Unit = {},
    onAuthModeChange: (MeerkatAuthMode) -> Unit = {},
    onApiTokenChange: (String) -> Unit = {},
    onUsernameChange: (String) -> Unit = {},
    onPasswordChange: (String) -> Unit = {},
    onConnect: () -> Unit = {},
    onAcceptUntestedChange: (Boolean) -> Unit = {},
    onStart: () -> Unit = {},
    onRowActionChange: (Int, String) -> Unit = { _, _ -> },
    onResolveAll: () -> Unit = {},
    onConfirm: () -> Unit = {},
    onErrorShown: () -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnErrorShown = rememberUpdatedState(onErrorShown)
    val errorMessage = uiState.errorRes?.let {
        stringResource(
            it
        )
    } ?: uiState.error?.localizedMessage() ?: uiState.errorText
    // Issue #2652: a connect failure stays on the form until the next attempt instead of
    // vanishing in a 4 s snackbar; the other steps keep the transient snackbar.
    val stepOrder = MeerkatImportStep.entries
    val stepIndex = stepOrder.indexOf(uiState.step).coerceAtLeast(0)
    val inlineError = uiState.step == MeerkatImportStep.CONNECT

    Scaffold(
        modifier = modifier,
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
                        stringResource(R.string.meerkat_import_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .importStepSemantics(stepIndex, stepOrder.size)
                .testTag("import-step-progress")
        ) {
            when (uiState.step) {
                MeerkatImportStep.WORKING -> Column(modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = stringResource(R.string.meerkat_import_working),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp).testTag("meerkat-import-working")
                    )
                    LoadingSkeleton()
                }

                MeerkatImportStep.CONNECT -> ConnectStep(
                    uiState = uiState,
                    onBaseUrlChange = onBaseUrlChange,
                    onAuthModeChange = onAuthModeChange,
                    onApiTokenChange = onApiTokenChange,
                    onUsernameChange = onUsernameChange,
                    onPasswordChange = onPasswordChange,
                    onConnect = onConnect,
                    onAcceptUntestedChange = onAcceptUntestedChange,
                    onStart = onStart,
                    errorMessage = errorMessage.takeIf { inlineError }
                )

                MeerkatImportStep.REVIEW -> uiState.preview?.let { preview ->
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (preview.lossReport.isNotEmpty()) {
                            SourceImportLossReport(
                                issues = preview.lossReport,
                                headerText = pluralStringResource(
                                    R.plurals.meerkat_import_loss,
                                    preview.lossReport.size,
                                    preview.lossReport.size
                                ),
                                tagPrefix = "meerkat-import"
                            )
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            ImportReviewStep(
                                rows = preview.rows,
                                rowActions = uiState.rowActions,
                                onRowActionChange = onRowActionChange,
                                onResolveAll = onResolveAll,
                                onConfirm = onConfirm
                            )
                        }
                    }
                }

                MeerkatImportStep.RESULT -> uiState.result?.let { result ->
                    ImportResultReport(
                        result = result.toImportResult(),
                        onDone = onDone,
                        summary = pluralStringResource(
                            R.plurals.meerkat_import_result,
                            result.created,
                            result.created,
                            result.updated,
                            result.skipped
                        ),
                        summaryTag = "meerkat-import-result",
                        doneTag = "meerkat-import-done"
                    )
                }
            }
        }
    }

    if (errorMessage != null && !inlineError) {
        LaunchedEffect(errorMessage) {
            snackbarHostState.showErrorSnackbar(errorMessage)
            currentOnErrorShown.value()
        }
    }
}

/** The selected-state checkmark the login toggle shows; null when unselected. */
@Composable
private fun checkIcon(selected: Boolean, tag: String): (@Composable () -> Unit)? = if (selected) {
    {
        Icon(
            Icons.Filled.Check,
            contentDescription = null,
            modifier = Modifier.size(FilterChipDefaults.IconSize).testTag(tag)
        )
    }
} else {
    null
}

@Suppress("LongMethod", "LongParameterList") // one linear form: address, credential, summary
@Composable
private fun ConnectStep(
    uiState: MeerkatImportUiState,
    onBaseUrlChange: (String) -> Unit,
    onAuthModeChange: (MeerkatAuthMode) -> Unit,
    onApiTokenChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onConnect: () -> Unit,
    onAcceptUntestedChange: (Boolean) -> Unit,
    onStart: () -> Unit,
    errorMessage: String?
) {
    val connected = uiState.connected
    val locked = connected != null
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
    ) {
        if (uiState.unavailable) {
            Text(
                text = stringResource(R.string.meerkat_import_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("meerkat-import-unavailable")
            )
            return@Column
        }
        Text(
            text = stringResource(R.string.meerkat_import_description),
            style = MaterialTheme.typography.bodyMedium
        )
        ThemedOutlinedTextField(
            value = uiState.baseUrl,
            onValueChange = onBaseUrlChange,
            label = { Text(stringResource(R.string.meerkat_import_url_label)) },
            supportingText = { Text(stringResource(R.string.meerkat_import_url_help)) },
            singleLine = true,
            enabled = !locked,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().testTag("meerkat-import-url")
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = uiState.authMode == MeerkatAuthMode.TOKEN,
                onClick = { onAuthModeChange(MeerkatAuthMode.TOKEN) },
                enabled = !locked,
                leadingIcon = checkIcon(
                    uiState.authMode == MeerkatAuthMode.TOKEN,
                    "meerkat-import-mode-token-check"
                ),
                label = { Text(stringResource(R.string.meerkat_import_mode_token)) },
                modifier = Modifier.testTag("meerkat-import-mode-token").focusRing()
            )
            FilterChip(
                selected = uiState.authMode == MeerkatAuthMode.PASSWORD,
                onClick = { onAuthModeChange(MeerkatAuthMode.PASSWORD) },
                enabled = !locked,
                leadingIcon = checkIcon(
                    uiState.authMode == MeerkatAuthMode.PASSWORD,
                    "meerkat-import-mode-password-check"
                ),
                label = { Text(stringResource(R.string.meerkat_import_mode_password)) },
                modifier = Modifier.testTag("meerkat-import-mode-password").focusRing()
            )
        }
        if (uiState.authMode == MeerkatAuthMode.TOKEN) {
            ThemedOutlinedTextField(
                value = uiState.apiToken,
                onValueChange = onApiTokenChange,
                label = { Text(stringResource(R.string.meerkat_import_token_label)) },
                supportingText = { Text(stringResource(R.string.meerkat_import_token_help)) },
                singleLine = true,
                enabled = !locked,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false
                ),
                secure = true,
                modifier = Modifier.fillMaxWidth().testTag("meerkat-import-token")
            )
        } else {
            ThemedOutlinedTextField(
                value = uiState.username,
                onValueChange = onUsernameChange,
                label = { Text(stringResource(R.string.meerkat_import_username_label)) },
                singleLine = true,
                enabled = !locked,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().testTag("meerkat-import-username")
            )
            ThemedOutlinedTextField(
                value = uiState.password,
                onValueChange = onPasswordChange,
                label = { Text(stringResource(R.string.meerkat_import_password_label)) },
                supportingText = { Text(stringResource(R.string.meerkat_import_password_help)) },
                singleLine = true,
                enabled = !locked,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false
                ),
                secure = true,
                modifier = Modifier.fillMaxWidth().testTag("meerkat-import-password")
            )
        }
        if (errorMessage != null) {
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("meerkat-import-error")
                    .semantics { liveRegion = LiveRegionMode.Assertive }
            )
        }
        if (connected == null) {
            Button(
                onClick = onConnect,
                enabled = uiState.canConnect,
                modifier = Modifier.fillMaxWidth().testTag("meerkat-import-connect").buttonFocusRing()
            ) {
                Text(
                    stringResource(
                        if (uiState.isConnecting) {
                            R.string.meerkat_import_connecting
                        } else {
                            R.string.meerkat_import_connect
                        }
                    )
                )
            }
        } else {
            ConnectedSummary(uiState, connected.totals.contacts, onAcceptUntestedChange, onStart)
        }
    }
}

@Composable
private fun ConnectedSummary(
    uiState: MeerkatImportUiState,
    contacts: Int,
    onAcceptUntestedChange: (Boolean) -> Unit,
    onStart: () -> Unit
) {
    val connected = uiState.connected ?: return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (connected.insecureTransport) {
            Text(
                text = stringResource(R.string.meerkat_import_insecure),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("meerkat-import-insecure")
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        if (!connected.version.supported) {
            Text(
                text = untestedReasonRes(connected.version.reasonCode)?.let { stringResource(it) }
                    ?: stringResource(R.string.meerkat_import_untested, connected.version.reason),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("meerkat-import-untested")
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            Row(
                modifier = Modifier
                    .testTag("meerkat-import-try-anyway")
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .focusRing(placement = FocusRingPlacement.Row)
                    .toggleable(
                        value = uiState.acceptUntested,
                        role = Role.Checkbox,
                        onValueChange = onAcceptUntestedChange
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Checkbox(
                    checked = uiState.acceptUntested,
                    onCheckedChange = null,
                    modifier = Modifier.focusRing()
                )
                Text(stringResource(R.string.meerkat_import_try_anyway))
            }
        }
        Text(
            text = pluralStringResource(R.plurals.meerkat_import_found, contacts, contacts),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("meerkat-import-found")
        )
        Button(
            onClick = onStart,
            enabled = uiState.canStart,
            modifier = Modifier.testTag("meerkat-import-start").buttonFocusRing()
        ) {
            Text(stringResource(R.string.meerkat_import_start))
        }
    }
}

/**
 * The translated sentence for a server `reason_code`, or null for a code this
 * client does not know — the caller then shows the server's English `reason`.
 */
@StringRes
internal fun untestedReasonRes(reasonCode: String): Int? = when (reasonCode) {
    "meerkat_version_older_than_supported" -> R.string.meerkat_import_untested_older
    "meerkat_version_newer_than_tested" -> R.string.meerkat_import_untested_newer
    else -> null
}
