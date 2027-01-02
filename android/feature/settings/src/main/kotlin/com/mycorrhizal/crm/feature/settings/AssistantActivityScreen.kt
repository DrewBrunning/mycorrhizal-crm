package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.MCP_CALL_RESULTS
import com.mycorrhizal.crm.model.network.MCP_CREDENTIAL_SESSION
import com.mycorrhizal.crm.model.network.McpCallDetail
import com.mycorrhizal.crm.model.network.McpCallItem
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.formatInstant

private val TouchTarget = 48.dp

/**
 * Settings > Account > Assistant activity (#3354, ADR 0047 section 5): a read-only list of what AI
 * assistants did through MCP, newest first, with the web card's filters, cursor "Load more" and a
 * detail dialog of the server's masked summaries (rendered as plain text, never as markup).
 */
@Composable
fun AssistantActivityScreen(
    onBack: () -> Unit,
    viewModel: AssistantActivityViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SettingsScaffold(
        title = stringResource(R.string.assistant_activity_title),
        onBack = onBack
    ) { padding ->
        AssistantActivityContent(
            state = state,
            onToolChange = viewModel::onToolChange,
            onResultChange = viewModel::onResultChange,
            onSinceChange = viewModel::onSinceChange,
            onUntilChange = viewModel::onUntilChange,
            onApply = viewModel::applyFilters,
            onClear = viewModel::clearFilters,
            onRetry = viewModel::load,
            onLoadMore = viewModel::loadMore,
            onOpen = viewModel::openDetail,
            onCloseDetail = viewModel::closeDetail,
            modifier = padding
        )
    }
}

@Composable
@Suppress("LongParameterList")
internal fun AssistantActivityContent(
    state: AssistantActivityUiState,
    onToolChange: (String) -> Unit,
    onResultChange: (String) -> Unit,
    onSinceChange: (String) -> Unit,
    onUntilChange: (String) -> Unit,
    onApply: () -> Unit,
    onClear: () -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onOpen: (Int) -> Unit,
    onCloseDetail: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Text(
                stringResource(R.string.assistant_activity_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item {
            FilterBar(
                state,
                onToolChange,
                onResultChange,
                onSinceChange,
                onUntilChange,
                onApply,
                onClear
            )
        }
        when {
            state.isLoading -> item { LoadingIndicator() }

            state.loadError != null -> item {
                ErrorState(error = state.loadError, onRetry = onRetry)
            }

            state.items.isEmpty() -> item {
                EmptyState(
                    title = stringResource(
                        if (state.hasAppliedFilters) {
                            R.string.assistant_activity_empty_filtered
                        } else {
                            R.string.assistant_activity_empty
                        }
                    )
                )
            }

            else -> {
                item {
                    Text(
                        pluralStringResource(
                            R.plurals.assistant_activity_showing,
                            state.items.size,
                            state.items.size
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                items(
                    state.items,
                    key = { it.id }
                ) { call -> CallRow(call, onClick = { onOpen(call.id) }) }
                item { LoadMoreFooter(state, onLoadMore) }
            }
        }
    }
    DetailDialog(state.detail, onClose = onCloseDetail)
}

@Composable
private fun LoadingIndicator() {
    val label = stringResource(R.string.assistant_activity_loading)
    Box(
        modifier = Modifier.fillMaxWidth().padding(24.dp).semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) { CircularProgressIndicator() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("LongParameterList")
private fun FilterBar(
    state: AssistantActivityUiState,
    onToolChange: (String) -> Unit,
    onResultChange: (String) -> Unit,
    onSinceChange: (String) -> Unit,
    onUntilChange: (String) -> Unit,
    onApply: () -> Unit,
    onClear: () -> Unit
) {
    val groupLabel = stringResource(R.string.assistant_activity_filters)
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.semantics { contentDescription = groupLabel }
    ) {
        ThemedOutlinedTextField(
            value = state.toolDraft,
            onValueChange = onToolChange,
            label = { Text(stringResource(R.string.assistant_activity_filter_tool)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            stringResource(R.string.assistant_activity_filter_result),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ResultChip(
                "",
                stringResource(R.string.assistant_activity_result_all),
                state.resultDraft,
                onResultChange
            )
            MCP_CALL_RESULTS.forEach { result ->
                val label = mcpResultLabelRes(result)?.let { stringResource(it) } ?: result
                ResultChip(result, label, state.resultDraft, onResultChange)
            }
        }
        ThemedOutlinedTextField(
            value = state.sinceDraft,
            onValueChange = onSinceChange,
            label = { Text(stringResource(R.string.assistant_activity_filter_from)) },
            isError = state.dateInvalid,
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        ThemedOutlinedTextField(
            value = state.untilDraft,
            onValueChange = onUntilChange,
            label = { Text(stringResource(R.string.assistant_activity_filter_to)) },
            isError = state.dateInvalid,
            singleLine = true,
            supportingText = if (state.dateInvalid) {
                { Text(stringResource(R.string.assistant_activity_date_invalid)) }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onApply,
                modifier = Modifier.heightIn(min = TouchTarget).buttonFocusRing()
            ) { Text(stringResource(R.string.assistant_activity_apply)) }
            TextButton(
                onClick = onClear,
                modifier = Modifier.heightIn(min = TouchTarget).buttonFocusRing()
            ) { Text(stringResource(R.string.assistant_activity_clear)) }
        }
    }
}

@Composable
private fun ResultChip(value: String, label: String, selected: String, onSelect: (String) -> Unit) {
    FilterChip(
        selected = selected == value,
        onClick = { onSelect(value) },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.heightIn(
            min = TouchTarget
        ).focusRing().semantics { this.selected = selected == value }
    )
}

@Composable
private fun CallRow(call: McpCallItem, onClick: () -> Unit) {
    val whenText = formatInstant(call.createdAt)
    val resultText = mcpResultLabelRes(call.result)?.let { stringResource(it) } ?: call.result
    val credential = credentialLabel(call)
    val description = stringResource(
        R.string.assistant_activity_row_description,
        call.tool,
        resultText,
        credential,
        whenText
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .focusRing()
            .clickable(
                onClickLabel = stringResource(R.string.assistant_activity_view),
                onClick = onClick
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(vertical = 8.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(call.tool, style = MaterialTheme.typography.bodyLarge)
            Text(
                resultText,
                style = MaterialTheme.typography.labelMedium,
                color = if (call.result == "succeeded") {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
        }
        Text(
            "$credential · $whenText",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (call.reasonCode.isNotEmpty()) {
            Text(
                reasonText(call.reasonCode),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun credentialLabel(call: McpCallItem): String = when {
    call.credentialKind == MCP_CREDENTIAL_SESSION -> stringResource(
        R.string.assistant_activity_credential_session
    )

    call.tokenName.isNotEmpty() -> call.tokenName

    else -> stringResource(R.string.assistant_activity_credential_deleted)
}

/** A known reason is translated; one this client has no text for shows the raw code, never nothing. */
@Composable
private fun reasonText(code: String): String = mcpReasonLabelRes(code)?.let { stringResource(it) }
    ?: stringResource(R.string.assistant_activity_reason_unknown, code)

@Composable
private fun LoadMoreFooter(state: AssistantActivityUiState, onLoadMore: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        state.loadMoreError?.let {
            Text(
                it.localizedMessage(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        if (state.isLoadingMore) {
            LoadingIndicator()
        } else if (state.canLoadMore) {
            OutlinedButton(
                onClick = onLoadMore,
                modifier = Modifier.heightIn(min = TouchTarget).buttonFocusRing()
            ) { Text(stringResource(R.string.assistant_activity_load_more)) }
        }
    }
}

@Composable
private fun DetailDialog(detail: AssistantCallDetailState, onClose: () -> Unit) {
    if (detail is AssistantCallDetailState.Closed) return
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.assistant_activity_detail_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                when (detail) {
                    is AssistantCallDetailState.Loading -> LoadingIndicator()

                    is AssistantCallDetailState.Failed -> Text(
                        detail.error.localizedMessage(),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )

                    is AssistantCallDetailState.Loaded -> DetailBody(detail.detail)

                    AssistantCallDetailState.Closed -> Unit
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onClose,
                modifier = Modifier.heightIn(min = TouchTarget).buttonFocusRing()
            ) {
                Text(stringResource(R.string.assistant_activity_close))
            }
        }
    )
}

@Composable
private fun DetailBody(d: McpCallDetail) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val resultText = mcpResultLabelRes(d.result)?.let { stringResource(it) } ?: d.result
        Text(
            stringResource(R.string.assistant_activity_detail_privacy),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        DetailLine(stringResource(R.string.assistant_activity_tool), d.tool)
        if (d.operation.isNotEmpty()) {
            DetailLine(
                stringResource(R.string.assistant_activity_operation),
                d.operation
            )
        }
        DetailLine(stringResource(R.string.assistant_activity_result), resultText)
        if (d.reasonCode.isNotEmpty()) {
            DetailLine(
                stringResource(R.string.assistant_activity_reason),
                reasonText(d.reasonCode)
            )
        }
        DetailLine(
            stringResource(R.string.assistant_activity_credential),
            when {
                d.credentialKind == MCP_CREDENTIAL_SESSION -> stringResource(
                    R.string.assistant_activity_credential_session
                )

                d.tokenName.isNotEmpty() -> d.tokenName

                else -> stringResource(R.string.assistant_activity_credential_deleted)
            }
        )
        DetailLine(stringResource(R.string.assistant_activity_when), formatInstant(d.createdAt))
        DetailLine(
            stringResource(R.string.assistant_activity_duration),
            stringResource(R.string.assistant_activity_duration_ms, d.durationMs)
        )
        d.requestId?.takeIf { it.isNotEmpty() }?.let {
            DetailLine(
                stringResource(R.string.assistant_activity_request_id),
                it
            )
        }
        MaskedBlock(
            stringResource(R.string.assistant_activity_params),
            d.params,
            d.paramsTruncated,
            stringResource(R.string.assistant_activity_params_truncated)
        )
        MaskedBlock(
            stringResource(R.string.assistant_activity_response),
            d.response,
            d.responseTruncated,
            stringResource(R.string.assistant_activity_response_truncated)
        )
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MaskedBlock(
    label: String,
    value: Map<String, Any?>?,
    truncated: Boolean,
    truncatedLabel: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() }
        )
        if (truncated) {
            Text(
                truncatedLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
        val text = renderMaskedSummary(value)
        if (text.isEmpty()) {
            Text(
                stringResource(R.string.assistant_activity_nothing_recorded),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            SelectionContainer {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}
