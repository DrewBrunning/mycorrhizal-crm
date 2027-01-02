package com.mycorrhizal.crm.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerCapabilities
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.model.network.ContactAddressSuggestion
import com.mycorrhizal.crm.model.network.formatSuggestionAddress
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AppCard
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.relationshipRoleLabel
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The "propose data" screen (T104 + address suggestions): buttons that trigger
 * the two inference engines, the relationship-suggestion result banner, and
 * the address-suggestion review list with explicit Apply per row.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataScreen(
    // Issue #1758: a top-level drawer destination; null hides the hamburger (no drawer at Expanded).
    onMenuClick: (() -> Unit)? = {},
    onCustomExport: () -> Unit = {},
    onRestoreBundle: () -> Unit = {},
    onUnsentItems: () -> Unit = {},
    viewModel: DataViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    // Issue #1264: the account bundle is a user-controlled file outside app
    // storage, so it goes through the SAF create-document picker (not the
    // share sheet the lossy per-format exports use).
    val bundleDestination = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportAccountBundle { bytes ->
                withContext(Dispatchers.IO) { writeBundle(context, uri, bytes) }
            }
        }
    }

    // Issue #4429: the bundle holds private and secret items unencrypted, so the
    // picker opens only after the user confirms that.
    var confirmingBundle by rememberSaveable { mutableStateOf(false) }

    DataContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onMenuClick = onMenuClick,
        onCustomExport = onCustomExport,
        onRestoreBundle = onRestoreBundle,
        onUnsentItems = onUnsentItems,
        onExportBundle = { confirmingBundle = true },
        onExport = viewModel::export,
        onSuggestRelationships = viewModel::suggestRelationships,
        onScanAddressSuggestions = viewModel::scanAddressSuggestions,
        onApplySuggestion = viewModel::applySuggestion
    )

    if (confirmingBundle) {
        BundleExportConfirmDialog(
            onConfirm = {
                confirmingBundle = false
                bundleDestination.launch(viewModel.accountBundleFileName())
            },
            onDismiss = { confirmingBundle = false }
        )
    }

    // A finished dataset export is written to the cache and handed to the
    // share sheet via FileProvider (the ContactDetail single-contact export
    // pattern). Consumed exactly once.
    state.exported?.let { export ->
        LaunchedEffect(export.kind) {
            shareExportFile(context, export)
            viewModel.onExportHandled()
        }
    }

    state.error?.let { error ->
        val message = error.localizedMessage()
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }

    state.infoRes?.let { res ->
        val message = state.infoCount?.let { stringResource(res, it) } ?: stringResource(res)
        LaunchedEffect(message) {
            snackbarHostState.showSnackbar(message)
            viewModel.onInfoShown()
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataContent(
    state: DataUiState,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onMenuClick: (() -> Unit)? = {},
    onCustomExport: () -> Unit = {},
    onRestoreBundle: () -> Unit = {},
    onUnsentItems: () -> Unit = {},
    onExportBundle: () -> Unit = {},
    onExport: (DataExportKind) -> Unit = {},
    onSuggestRelationships: () -> Unit = {},
    onScanAddressSuggestions: () -> Unit = {},
    onApplySuggestion: (ContactAddressSuggestion) -> Unit = {}
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    // Issue #1758: a top-level drawer destination opens the drawer (no Back arrow);
                    // null at Expanded width where the rail replaces it.
                    onMenuClick?.let { onMenu ->
                        IconButton(
                            onClick = onMenu,
                            modifier = Modifier.focusRing(shape = CircleShape)
                        ) {
                            Icon(
                                Icons.Outlined.Menu,
                                contentDescription = stringResource(R.string.cd_menu)
                            )
                        }
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.settings_data),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ADR 0052: only while there is something to show (#4328 makes it permanent).
            state.unsent?.let { summary ->
                UnsentItemsRow(summary, onClick = onUnsentItems)
                HorizontalDivider()
            }
            Text(
                text = stringResource(R.string.data_export_section),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = stringResource(R.string.data_export_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Issue #4429: covers the CSV and the bundle rows below.
            Text(
                text = stringResource(R.string.data_export_sensitivity_notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Issue #1264 / ADR 0028 Decision 3: the full-fidelity, re-importable
            // backup. First in the list — it is the export a Local profile's
            // only copy of the data depends on.
            ExportRow(
                labelRes = R.string.data_export_bundle,
                exporting = state.isExporting,
                onClick = onExportBundle,
                modifier = Modifier.testTag("export-account-bundle")
            )
            if (state.canRestoreBundle) {
                ExportRow(
                    labelRes = R.string.data_restore_bundle,
                    exporting = state.isExporting,
                    onClick = onRestoreBundle,
                    modifier = Modifier.testTag("restore-account-bundle")
                )
            }
            ExportRow(
                labelRes = R.string.data_export_csv,
                exporting = state.isExporting,
                onClick = { onExport(DataExportKind.CSV) }
            )
            ExportRow(
                labelRes = R.string.data_export_vcard4,
                exporting = state.isExporting,
                onClick = { onExport(DataExportKind.VCF4) }
            )
            ExportRow(
                labelRes = R.string.data_export_vcard3,
                exporting = state.isExporting,
                onClick = { onExport(DataExportKind.VCF3) }
            )
            ExportRow(
                labelRes = R.string.data_export_jscontact,
                exporting = state.isExporting,
                onClick = { onExport(DataExportKind.JSCONTACT) }
            )
            // Issue #692: the audit-log export endpoint shipped in v0.6.1, so on
            // a v0.6.0 server the row is hidden rather than 404ing.
            if (ServerCapabilities.isSupported(
                    LocalServerVersion.current,
                    ServerFeature.AUDIT_EXPORT
                )
            ) {
                ExportRow(
                    labelRes = R.string.data_export_audit,
                    exporting = state.isExporting,
                    onClick = { onExport(DataExportKind.AUDIT_CSV) }
                )
            }
            // Issue #835 (web parity, T9 follow-up): pick sections + opt in to
            // sensitive data for one export, instead of the fixed rows above.
            ExportRow(
                labelRes = R.string.data_export_custom,
                exporting = state.isExporting,
                onClick = onCustomExport
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Text(
                text = stringResource(R.string.data_relationships_section),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = stringResource(R.string.data_relationships_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            state.suggestedRelationshipCount?.let { count ->
                Text(
                    text = if (count > 0) {
                        pluralStringResource(R.plurals.data_relationships_generated, count, count)
                    } else {
                        stringResource(R.string.data_relationships_none)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val suggestingLabel = stringResource(R.string.a11y_state_saving)
            Button(
                onClick = onSuggestRelationships,
                enabled = !state.isSuggestingRelationships,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        if (state.isSuggestingRelationships) {
                            stateDescription =
                                suggestingLabel
                        }
                    }.buttonFocusRing()
            ) {
                if (state.isSuggestingRelationships) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 8.dp).size(18.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(
                    stringResource(R.string.settings_suggest_relationships),
                    textAlign = TextAlign.Center
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Text(
                text = stringResource(R.string.data_address_section),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = stringResource(R.string.data_address_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val loadingLabel = stringResource(R.string.a11y_state_loading)
            // Filled Button, matching the sibling "Suggest relationships"
            // primary action above — the two scans are peer affordances.
            Button(
                onClick = onScanAddressSuggestions,
                enabled = !state.suggestionsLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { if (state.suggestionsLoading) stateDescription = loadingLabel }.buttonFocusRing()
            ) {
                if (state.suggestionsLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 8.dp).size(18.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(stringResource(R.string.data_suggest_addresses), textAlign = TextAlign.Center)
            }

            if (state.suggestionsLoaded) {
                if (state.addressSuggestions.isEmpty()) {
                    Text(
                        text = stringResource(R.string.data_address_suggestions_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.addressSuggestions.forEach { suggestion ->
                        AddressSuggestionRow(
                            suggestion = suggestion,
                            pending = state.applyingKey == suggestionKey(suggestion),
                            onApply = { onApplySuggestion(suggestion) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BundleExportConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.data_bundle_confirm_title)) },
        text = {
            Text(
                text = stringResource(R.string.data_bundle_confirm_message),
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.data_bundle_confirm_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun AddressSuggestionRow(
    suggestion: ContactAddressSuggestion,
    pending: Boolean,
    onApply: () -> Unit
) {
    AppCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = suggestion.contactName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = formatSuggestionAddress(suggestion.address),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = reasonLabel(suggestion),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp)
            ) {
                TextButton(
                    onClick = onApply,
                    enabled = !pending,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Icon(
                        Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                    Text(stringResource(R.string.data_apply_address))
                }
            }
        }
    }
}

@Composable
private fun reasonLabel(suggestion: ContactAddressSuggestion): String =
    when (suggestion.sourceKind) {
        "household" -> stringResource(R.string.data_address_reason_household, suggestion.sourceName)

        else -> {
            val relation = relationshipRoleLabel(
                suggestion.relationType?.takeIf { it.isNotBlank() } ?: "related_to"
            )
            stringResource(
                R.string.data_address_reason_relationship,
                suggestion.sourceName,
                relation
            )
        }
    }

private fun suggestionKey(suggestion: ContactAddressSuggestion): String =
    "${suggestion.contactVCardUid}|${suggestion.addressKey}"

/**
 * One full-dataset export row. Filled-button peers to the two suggestion
 * scans above; every row is disabled while an export is in flight so two
 * formats can't race the single one-shot slot.
 */
@Composable
internal fun UnsentItemsRow(summary: UnsentSummary, onClick: () -> Unit) {
    ListItem(
        supportingContent = {
            Column {
                if (!summary.available) {
                    Text(stringResource(R.string.unsent_unavailable_summary))
                } else {
                    val unsent = summary.unsent
                    Text(
                        if (unsent > 0) {
                            pluralStringResource(R.plurals.unsent_waiting_count, unsent, unsent)
                        } else {
                            stringResource(R.string.unsent_none)
                        }
                    )
                    val unseen = summary.unseenLosses
                    if (unseen > 0) {
                        Text(
                            pluralStringResource(R.plurals.unsent_losses_count, unseen, unseen),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        },
        trailingContent = {
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.testTag("unsent-items-chevron")
            )
        },
        modifier = Modifier
            .testTag("unsent-items")
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClick = onClick)
    ) { Text(stringResource(R.string.unsent_title)) }
}

@Composable
internal fun ExportRow(
    labelRes: Int,
    exporting: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val loadingLabel = stringResource(R.string.a11y_state_loading)
    OutlinedButton(
        onClick = onClick,
        enabled = !exporting,
        modifier = modifier
            .fillMaxWidth()
            .semantics { if (exporting) stateDescription = loadingLabel }.buttonFocusRing()
    ) {
        if (exporting) {
            CircularProgressIndicator(
                modifier = Modifier.padding(end = 8.dp).size(18.dp),
                strokeWidth = 2.dp
            )
        }
        Text(stringResource(labelRes), textAlign = TextAlign.Center)
    }
}

/** Writes [bytes] to the SAF [uri] the user picked. A provider that yields no stream is a failure. */
@Suppress("TooGenericExceptionCaught")
private fun writeBundle(
    context: android.content.Context,
    uri: android.net.Uri,
    bytes: ByteArray
): Result<Unit> = try {
    val stream = context.contentResolver.openOutputStream(uri, "wt")
        ?: throw java.io.IOException("No output stream for $uri")
    stream.use { it.write(bytes) }
    Result.success(Unit)
} catch (e: Exception) {
    Result.failure(e)
}
