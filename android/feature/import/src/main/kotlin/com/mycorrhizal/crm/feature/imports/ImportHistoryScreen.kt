package com.mycorrhizal.crm.feature.imports

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.network.ImportRun
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.formatInstant
import com.mycorrhizal.crm.ui.isServerFeatureSupported

/**
 * Issue #834 (web parity, issue #651): the persisted import-run history —
 * web's Data-settings table (`DataSettingsPage.tsx`'s "When/Format/Created/
 * Updated/Skipped/Errors" columns), rendered here as a card list (mobile
 * layout, same fields).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportHistoryScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ImportHistoryViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // Issue #2464: the itemized report replaces the list; back returns to the list.
    BackHandler(enabled = state.reportOpen) { viewModel.closeReport() }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = { if (state.reportOpen) viewModel.closeReport() else onBack() },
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
                        stringResource(
                            if (state.reportOpen) {
                                R.string.import_history_report_title
                            } else {
                                R.string.import_history_title
                            }
                        ),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                    navigationIconContentColor = MaterialTheme.colorScheme.onPrimary,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimary
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        val report = state.report
        when {
            state.isReportLoading -> LoadingSkeleton(
                modifier = Modifier.padding(padding).testTag("import-history-report-loading")
            )

            report != null -> ImportResultReport(
                result = report.toImportResult(),
                onDone = viewModel::closeReport,
                doneLabel = R.string.action_close,
                modifier = Modifier.padding(padding).testTag("import-history-report")
            )

            state.isLoading -> LoadingSkeleton(
                modifier = Modifier.padding(padding).testTag("import-history-loading")
            )

            state.runs.isEmpty() ->
                EmptyState(
                    title = stringResource(R.string.import_history_empty),
                    modifier = Modifier.padding(padding)
                )

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).testTag("import-history-list"),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.runs, key = { it.id }) { run ->
                    ImportRunCard(run, onViewReport = { viewModel.openReport(run.id) })
                }
            }
        }
    }

    state.error?.let { error ->
        val message = error.localizedMessage()
        LaunchedEffect(message) {
            snackbarHostState.showSnackbar(message)
            viewModel.onErrorShown()
        }
    }
}

@Composable
private fun ImportRunCard(run: ImportRun, onViewReport: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("import-history-row-${run.id}"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = formatLabel(run.format),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = formatInstant(run.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // Issue #2626: one sentence ("3 created, 1 updated, 2 skipped, 0 errors") with real
            // plurals, instead of four "Label: n" fragments. The error count keeps its red when > 0.
            val created = pluralStringResource(
                R.plurals.import_history_created_count,
                run.created,
                run.created
            )
            val updated = pluralStringResource(
                R.plurals.import_history_updated_count,
                run.updated,
                run.updated
            )
            val skipped = pluralStringResource(
                R.plurals.import_history_skipped_count,
                run.skipped,
                run.skipped
            )
            val errors = pluralStringResource(
                R.plurals.import_history_error_count,
                run.errorCount,
                run.errorCount
            )
            val errorColor = if (run.errorCount > 0) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            Text(
                text = buildAnnotatedString {
                    append("$created, $updated, $skipped, ")
                    withStyle(SpanStyle(color = errorColor)) { append(errors) }
                },
                style = MaterialTheme.typography.bodySmall
            )
            // Issue #2464: only runs that stored per-row issues have a report to open.
            // Issue #2527: and only a v1.7.0+ server serves one (`GET /contacts/import/history/:id`).
            if (run.issueCount > 0 && isServerFeatureSupported(ServerFeature.IMPORT_RUN_REPORT)) {
                TextButton(
                    onClick = onViewReport,
                    modifier = Modifier.testTag("import-history-report-${run.id}").focusRing()
                ) {
                    Text(stringResource(R.string.import_history_view_report))
                }
            }
        }
    }
}

@Composable
private fun formatLabel(format: String): String = when (format) {
    "csv" -> stringResource(R.string.import_history_format_csv)
    "vcf" -> stringResource(R.string.import_history_format_vcf)
    "jscontact" -> stringResource(R.string.import_history_format_jscontact)
    "records" -> stringResource(R.string.import_history_format_records)
    "monica" -> stringResource(R.string.import_history_format_monica)
    "meerkat" -> stringResource(R.string.import_history_format_meerkat)
    else -> format
}
