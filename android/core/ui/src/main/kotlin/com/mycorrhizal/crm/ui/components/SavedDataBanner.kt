package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.currentToday
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Issue #2629: the one banner a cached screen shows when its refresh failed and the rows on
 * screen come from the offline mirror ("Showing saved data" + Retry). It is announced politely
 * when it appears. A screen shows it from a flag set where the cache was served (the list
 * ViewModel's `showingSavedData`, the contact record's `servedFromCache`), never from a guess.
 */
@Composable
fun SavedDataBanner(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    lastSyncedAt: String? = null
) {
    val subtitle = lastSyncedAt?.let { savedDataLastUpdated(it) }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier
            .fillMaxWidth()
            .testTag("saved-data-banner")
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.padding(start = 16.dp, end = 8.dp)
        ) {
            Column(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(
                    text = stringResource(R.string.saved_data_banner_message),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("saved-data-last-synced")
                    )
                }
            }
            TextButton(onClick = onRetry, modifier = Modifier.focusRing()) {
                Text(stringResource(R.string.action_retry))
            }
        }
    }
}

/** "Last updated 2 days ago" (ADR 0048); null when the timestamp cannot be parsed. */
@Composable
private fun savedDataLastUpdated(iso: String): String? {
    val instant = runCatching { Instant.parse(iso) }.getOrNull() ?: return null
    val syncedDate = instant.atZone(ZoneId.systemDefault()).toLocalDate()
    val days = ChronoUnit.DAYS.between(syncedDate, currentToday).toInt()
    val relative = when {
        days <= 0 -> stringResource(R.string.reminder_relative_today)

        days == 1 -> stringResource(R.string.reminder_relative_yesterday)

        days < 14 -> pluralStringResource(R.plurals.reminder_relative_days_ago, days, days)

        days < 60 -> {
            val weeks = days / 7
            pluralStringResource(R.plurals.reminder_relative_weeks_ago, weeks, weeks)
        }

        else -> {
            val months = days / 30
            pluralStringResource(R.plurals.reminder_relative_months_ago, months, months)
        }
    }
    return stringResource(R.string.saved_data_banner_last_updated, relative)
}
