package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.model.network.ExternalActivity
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.LifeEvent
import com.mycorrhizal.crm.model.util.ActivityDateRange
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.activityTypeLabel
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.giftStatusLabelRes
import com.mycorrhizal.crm.ui.components.lifeEventTypeLabel
import com.mycorrhizal.crm.ui.markdown.MarkdownText

private const val UNSENT_PREVIEW_LIMIT = 3

/**
 * The unified timeline section for a contact detail page (Phase 2 item 10).
 * Renders the merged activity/note/reminder entries grouped under the row's
 * date. Rendering is delegated to the dedicated list screens' item composables
 * for consistency; this section is a flat merge for display, and tapping an
 * item routes to the matching edit form.
 */
@Composable
fun TimelineSection(
    items: List<TimelineItem>,
    onEditActivity: (Int) -> Unit,
    onEditNote: (Int) -> Unit,
    onEditReminder: (Int) -> Unit,
    onCompleteReminder: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onUndoCompletion: (Int) -> Unit = {},
    previewLimit: Int = TIMELINE_PREVIEW_LIMIT,
    unsent: List<UnsentItem> = emptyList(),
    onUnsentClick: (UnsentItem) -> Unit = {},
    onShowAllUnsent: () -> Unit = {}
) {
    Column(modifier = modifier) {
        if (unsent.isNotEmpty()) {
            UnsentItemsSection(unsent.newestFirst().take(UNSENT_PREVIEW_LIMIT), onUnsentClick)
            if (unsent.size > UNSENT_PREVIEW_LIMIT) {
                TextButton(
                    onClick = onShowAllUnsent,
                    modifier = Modifier.padding(horizontal = 8.dp).buttonFocusRing()
                ) {
                    Text(stringResource(R.string.unsent_show_all, unsent.size))
                }
            }
        }
        if (items.isEmpty()) {
            if (unsent.isNotEmpty()) return
            Text(
                text = stringResource(R.string.timeline_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            return
        }
        // Issue #1401 (web T78 parity): only the most recent few render here — a bounded
        // preview, so a contact with hundreds of events (e.g. Immich photo appearances)
        // can't bury the profile. The rest is behind the explorer's "View all".
        items.take(previewLimit).forEach { item ->
            TimelineItemRow(
                item = item,
                onEditActivity = onEditActivity,
                onEditNote = onEditNote,
                onEditReminder = onEditReminder,
                onCompleteReminder = onCompleteReminder,
                onUndoCompletion = onUndoCompletion
            )
        }
    }
}

/**
 * One timeline row with its tap/complete/undo actions — shared by the contact page's bounded
 * [TimelineSection] preview and the explorer's lazy list, so both offer identical actions.
 */
@Composable
fun TimelineItemRow(
    item: TimelineItem,
    onEditActivity: (Int) -> Unit,
    onEditNote: (Int) -> Unit,
    onEditReminder: (Int) -> Unit = {},
    onCompleteReminder: (Int) -> Unit = {},
    onUndoCompletion: (Int) -> Unit = {}
) {
    when (item) {
        is TimelineItem.ActivityItem -> {
            // Issue #2006: only a multi-day activity adds its range; a single day keeps the
            // type-only subtitle the row always had.
            val range = ActivityDateRange.rangeOrNull(
                item.activity.date,
                item.activity.endDate,
                LocalDateFormat.current
            )
            val type = item.activity.type?.takeIf { it.isNotBlank() }
                ?.let { activityTypeLabel(it) }
            TimelineActivityRow(
                item.activity.title.orEmpty(),
                listOfNotNull(type, range).joinToString(" · "),
                onClick = { onEditActivity(item.activity.id) }
            )
        }

        is TimelineItem.NoteItem -> TimelineNoteRow(
            item.note.content.orEmpty(),
            onClick = { onEditNote(item.note.id) }
        )

        is TimelineItem.ReminderItem -> TimelineReminderRow(
            message = item.reminder.message.orEmpty(),
            recurrence = item.reminder.recurrence,
            completed = item.reminder.completed,
            onClick = { onEditReminder(item.reminder.id) },
            onComplete = { onCompleteReminder(item.reminder.id) }
        )

        is TimelineItem.CompletionItem -> TimelineCompletionRow(
            message = item.completion.message.orEmpty(),
            onUndo = { onUndoCompletion(item.completion.id) }
        )

        is TimelineItem.ExternalActivityItem -> TimelineExternalActivityRow(item.activity)

        is TimelineItem.LifeEventItem -> TimelineLifeEventRow(item.lifeEvent)

        is TimelineItem.GiftItem -> TimelineGiftRow(item.gift)
    }
}

/** Issue #1401: a life event row (explorer only); not editable from the timeline, like web. */
@Composable
private fun TimelineLifeEventRow(lifeEvent: LifeEvent) {
    val typeLabel = lifeEvent.type?.takeIf { it.isNotBlank() }?.let {
        lifeEventTypeLabel(
            it
        )
    }.orEmpty()
    TimelineRowBase(
        icon = { Icon(Icons.Outlined.Event, contentDescription = null) },
        title = lifeEvent.description?.takeIf { it.isNotBlank() } ?: typeLabel,
        subtitle = typeLabel,
        onClick = {}
    )
}

/** Issue #1401: a gift row (explorer only); not editable from the timeline, like web. */
@Composable
private fun TimelineGiftRow(gift: Gift) {
    val status = giftStatusLabelRes(
        gift.status
    )?.let { stringResource(it) } ?: stringResource(R.string.gifts_status_idea)
    TimelineRowBase(
        icon = { Icon(Icons.Outlined.CardGiftcard, contentDescription = null) },
        title = gift.description,
        subtitle = status,
        onClick = {}
    )
}

@Composable
private fun TimelineRowBase(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    // Issue #2134: note text is stored Markdown; every other title is plain text.
    markdownTitle: Boolean = false
) {
    androidx.compose.material3.ListItem(
        headlineContent = {
            if (markdownTitle) {
                MarkdownText(
                    source = title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        supportingContent = {
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        leadingContent = { icon() },
        trailingContent = trailing?.let { { it() } },
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClick = onClick)
    )
}

@Composable
private fun TimelineActivityRow(title: String, type: String, onClick: () -> Unit) {
    TimelineRowBase(
        icon = {
            Icon(
                Icons.AutoMirrored.Outlined.EventNote,
                contentDescription = stringResource(R.string.cd_activity)
            )
        },
        title = title,
        subtitle = type,
        onClick = onClick
    )
}

@Composable
private fun TimelineNoteRow(content: String, onClick: () -> Unit) {
    TimelineRowBase(
        icon = {
            Icon(
                Icons.AutoMirrored.Outlined.StickyNote2,
                contentDescription = stringResource(R.string.cd_note)
            )
        },
        title = content,
        subtitle = "",
        onClick = onClick,
        markdownTitle = true
    )
}

@Composable
private fun TimelineReminderRow(
    message: String,
    recurrence: String?,
    completed: Boolean,
    onClick: () -> Unit,
    onComplete: () -> Unit
) {
    TimelineRowBase(
        icon = {
            Icon(
                Icons.Outlined.Notifications,
                contentDescription = stringResource(R.string.cd_reminder)
            )
        },
        title = message,
        subtitle = recurrence ?: "",
        onClick = onClick,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!completed) {
                    androidx.compose.material3.IconButton(
                        onClick = onComplete,
                        modifier = Modifier.focusRing(CircleShape)
                    ) {
                        Icon(
                            Icons.Outlined.CalendarToday,
                            contentDescription = stringResource(R.string.cd_complete_reminder)
                        )
                    }
                }
            }
        }
    )
}

/** A completed reminder's timeline row (web's "Reminder completed"). Undo deletes it. */
@Composable
private fun TimelineCompletionRow(message: String, onUndo: () -> Unit) {
    TimelineRowBase(
        icon = {
            Icon(
                Icons.Outlined.Notifications,
                contentDescription = stringResource(R.string.cd_reminder),
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = stringResource(R.string.reminder_completed),
        subtitle = message,
        onClick = {},
        trailing = {
            IconButton(onClick = onUndo, modifier = Modifier.focusRing(shape = CircleShape)) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = stringResource(R.string.cd_undo_completion),
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    )
}

/**
 * Issue #836: an ExternalActivity row (e.g. Immich's `photo-appearance`).
 * Not clickable or editable, matching web — this substrate has no edit
 * affordance. Title/subtitle mirror web's ContactTimeline row exactly.
 */
@Composable
private fun TimelineExternalActivityRow(activity: ExternalActivity) {
    val personName = (activity.payload?.get("person_name") as? String)
        ?: (activity.payload?.get("name") as? String)
        ?: activity.sourceSystem.orEmpty()
    val title = if (activity.type == "photo-appearance") {
        stringResource(R.string.timeline_external_activity_photo_appearance)
    } else {
        stringResource(R.string.timeline_external_activity_unknown, activity.type.orEmpty())
    }
    TimelineRowBase(
        icon = { Icon(Icons.Outlined.Link, contentDescription = null) },
        title = title,
        subtitle = stringResource(
            R.string.timeline_external_activity_from_system,
            personName,
            activity.sourceSystem.orEmpty()
        ),
        onClick = {}
    )
}
