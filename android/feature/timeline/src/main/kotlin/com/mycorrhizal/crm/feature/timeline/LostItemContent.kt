package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.LossReason
import com.mycorrhizal.crm.domain.repository.LostContent
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.domain.repository.LostKind
import com.mycorrhizal.crm.model.util.ActivityDateRange
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.focusRing

/** What the entry holds, as it is shown and copied. */
internal fun LostItem.text(): String = when (val held = content) {
    is LostContent.Note -> held.input.content.orEmpty()

    is LostContent.Activity ->
        listOf(held.input.title, held.input.location, held.input.description)
            .filterNot { it.isNullOrBlank() }
            .joinToString("\n")

    is LostContent.Interaction -> held.phoneNumber.orEmpty()

    is LostContent.Raw -> held.text
}

@Composable
private fun LostItem.kindLabel(): String = stringResource(
    when (kind) {
        LostKind.NOTE -> R.string.cd_note

        LostKind.ACTIVITY -> R.string.cd_activity

        LostKind.CALL -> if ((content as? LostContent.Interaction)?.missed == true) {
            R.string.loss_kind_missed
        } else {
            R.string.loss_kind_call
        }

        LostKind.MESSAGE -> R.string.loss_kind_message

        LostKind.OTHER -> R.string.loss_kind_other
    }
)

/** The entry's own date; empty when it cannot be read. */
@Composable
private fun LostItem.entryDate(): String {
    val dateFormat = LocalDateFormat.current
    return when (val held = content) {
        is LostContent.Note -> DateFormat.formatTimestamp(held.input.date, dateFormat)

        is LostContent.Activity -> held.input.date?.let {
            ActivityDateRange.format(it, held.input.endDate, dateFormat)
        }.orEmpty()

        is LostContent.Interaction -> DateFormat.formatTimestamp(held.saveAs.date, dateFormat)

        is LostContent.Raw -> ""
    }
}

@Composable
private fun LostItem.why(): String {
    val on = DateFormat.formatTimestamp(lostAt.toString(), LocalDateFormat.current)
    return when (reason) {
        LossReason.DISCARDED -> stringResource(R.string.loss_discarded, on)
        LossReason.EVICTED -> stringResource(R.string.loss_evicted, on)
        LossReason.UNREADABLE -> stringResource(R.string.loss_unreadable)
    }
}

/** The kind, content, contacts, date and reason of one entry. [maxLines] bounds the content. */
@Composable
internal fun LostItemDetails(item: LostItem, modifier: Modifier = Modifier, maxLines: Int) {
    val unknown = stringResource(R.string.dashboard_unknown_contact)
    val names = item.contacts.joinToString { it.name ?: unknown }
    val maybeSent =
        if (item.mayHaveBeenSent) stringResource(R.string.loss_maybe_sent) else ""
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = item.kindLabel(), style = MaterialTheme.typography.titleSmall)
        Text(
            text = item.text(),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis
        )
        listOf(names, item.entryDate(), item.why(), maybeSent)
            .filter { it.isNotBlank() }
            .forEach {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
    }
}

@Composable
internal fun LostRow(item: LostItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    LostItemDetails(
        item = item,
        maxLines = ROW_LINES,
        modifier = modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

private const val ROW_LINES = 3
