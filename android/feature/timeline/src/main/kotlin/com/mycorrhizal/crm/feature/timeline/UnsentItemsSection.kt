package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.model.util.ActivityDateRange
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.markdown.MarkdownText

/**
 * ADR 0052: the "Not sent yet" group — notes and activities that exist only on this phone, above
 * the server's rows. Renders nothing when [items] is empty. [showContacts] names each item's
 * contacts, for the lists that cover more than one.
 */
@Composable
fun UnsentItemsSection(
    items: List<UnsentItem>,
    onItemClick: (UnsentItem) -> Unit,
    modifier: Modifier = Modifier,
    showContacts: Boolean = false
) {
    if (items.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.unsent_heading),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics { heading() }
        )
        items.newestFirst().forEach { item ->
            // Keyed, so a reorder is not announced as a state change of another row.
            key(item.localId) { UnsentRow(item, showContacts, onClick = { onItemClick(item) }) }
        }
    }
}

/**
 * The group as the first entry of a list. It is always there and never zero-height: a list resting
 * at the top stays anchored to it, so a newly queued item appears in view instead of above it.
 */
internal fun LazyListScope.unsentGroup(
    items: List<UnsentItem>,
    onItemClick: (UnsentItem) -> Unit,
    showContacts: Boolean = false
) {
    item(key = "unsent") {
        Box(modifier = Modifier.fillMaxWidth().heightIn(min = 1.dp)) {
            UnsentItemsSection(items, onItemClick, showContacts = showContacts)
        }
    }
}

/**
 * A screen with queued items and no server rows: the group, then the loading skeleton or the error
 * with Retry, and never the "nothing here" state.
 */
@Composable
internal fun UnsentOnlyList(
    items: List<UnsentItem>,
    onItemClick: (UnsentItem) -> Unit,
    isLoading: Boolean,
    error: ApiError?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    showContacts: Boolean = false,
    contentPadding: PaddingValues = PaddingValues()
) {
    LazyColumn(modifier = modifier.fillMaxSize(), contentPadding = contentPadding) {
        unsentGroup(items, onItemClick, showContacts)
        if (isLoading || error != null) {
            item(key = "below-unsent") {
                Box(modifier = Modifier.fillParentMaxHeight(BELOW_FRACTION)) {
                    if (isLoading) {
                        LoadingSkeleton()
                    } else if (error != null) {
                        ErrorState(error = error, onRetry = onRetry)
                    }
                }
            }
        }
    }
}

@Composable
private fun UnsentRow(item: UnsentItem, showContacts: Boolean, onClick: () -> Unit) {
    val isNote = item.kind == UnsentKind.NOTE
    val kind = stringResource(if (isNote) R.string.cd_note else R.string.cd_activity)
    val text = (if (isNote) item.note?.content else item.activity?.title).orEmpty()
    val date = unsentDate(item)
    val unknown = stringResource(R.string.dashboard_unknown_contact)
    val names = if (showContacts) item.contacts.joinToString { it.name ?: unknown } else ""
    val status = unsentStatus(item)
    val spoken = listOf(kind, text, date, names, status.text)
        .filter { it.isNotBlank() }
        .joinToString()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(
            imageVector = status.icon,
            contentDescription = null,
            tint = if (item.state == UnsentState.FAILED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(24.dp).testTag(status.tag)
        )
        Column(modifier = Modifier.weight(1f)) {
            if (isNote) {
                MarkdownText(source = text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            listOf(date, names, status.text).filter { it.isNotBlank() }.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** The item's own date, as its row and sheet show it. */
@Composable
internal fun unsentDate(item: UnsentItem): String {
    val dateFormat = LocalDateFormat.current
    return if (item.kind == UnsentKind.NOTE) {
        DateFormat.formatTimestamp(item.entryDate, dateFormat)
    } else {
        item.entryDate?.let { ActivityDateRange.format(it, item.activity?.endDate, dateFormat) }
            .orEmpty()
    }
}

internal data class UnsentStatus(val icon: ImageVector, val tag: String, val text: String)

@Composable
internal fun unsentStatus(item: UnsentItem): UnsentStatus = when (item.state) {
    UnsentState.PENDING -> if (item.serverKeepsFailing) {
        UnsentStatus(
            Icons.Outlined.WarningAmber,
            "unsent-icon-failing",
            stringResource(R.string.unsent_server_failing)
        )
    } else {
        UnsentStatus(
            Icons.Outlined.Schedule,
            "unsent-icon-waiting",
            stringResource(R.string.unsent_waiting)
        )
    }

    UnsentState.FAILED -> {
        val failure = item.failure ?: ApiError.Unknown(IllegalStateException("No stored reason"))
        UnsentStatus(
            Icons.Outlined.ErrorOutline,
            "unsent-icon-failed",
            stringResource(R.string.unsent_not_saved, failure.localizedMessage())
        )
    }

    UnsentState.NEEDS_REVIEW -> UnsentStatus(
        Icons.AutoMirrored.Outlined.HelpOutline,
        "unsent-icon-review",
        stringResource(R.string.unsent_needs_review)
    )
}

private const val BELOW_FRACTION = 0.6f
