package com.mycorrhizal.crm.feature.timeline

import com.mycorrhizal.crm.model.network.Reminder
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Overdue / Upcoming split of a reminder list (#3256). Order within a group is the input order. */
internal data class ReminderGroups(val overdue: List<Reminder>, val upcoming: List<Reminder>)

/** A reminder due today is [ReminderGroups.upcoming]: overdue means strictly before [today]. */
internal fun groupReminders(
    reminders: List<Reminder>,
    today: LocalDate = LocalDate.now()
): ReminderGroups {
    val (overdue, upcoming) = reminders.partition { it.isOverdue(today) }
    return ReminderGroups(overdue, upcoming)
}

internal enum class RelativeUnit { DAY, WEEK, MONTH }

/**
 * A signed relative distance from today: negative [amount] is in the past.
 * [unit] is DAY below 14 days, WEEK below 60, otherwise MONTH; this mirrors
 * web's `relativeReminderDate` (frontend/src/utils/reminderGrouping.ts), so keep
 * the thresholds in step (#3253, #3256).
 */
internal data class RelativeReminderDate(val unit: RelativeUnit, val amount: Int)

internal fun relativeReminderDate(
    remindAt: String?,
    today: LocalDate = LocalDate.now()
): RelativeReminderDate? {
    val raw = remindAt?.takeIf { it.isNotBlank() } ?: return null
    // Calendar digits, deliberately not zone-shifted (same as isOverdue).
    val due = runCatching { LocalDate.parse(raw.take(10)) }.getOrNull() ?: return null
    val days = ChronoUnit.DAYS.between(today, due).toInt()
    val abs = kotlin.math.abs(days)
    return when {
        abs < 14 -> RelativeReminderDate(RelativeUnit.DAY, days)
        abs < 60 -> RelativeReminderDate(RelativeUnit.WEEK, days / 7)
        else -> RelativeReminderDate(RelativeUnit.MONTH, days / 30)
    }
}
