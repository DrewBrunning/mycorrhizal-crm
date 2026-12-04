package com.mycorrhizal.crm.feature.timeline

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.mycorrhizal.crm.model.network.Reminder
import com.mycorrhizal.crm.ui.R
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Overdue / Upcoming split of a reminder list (#3256). Order within a group is the input order. */
data class ReminderGroups<T>(val overdue: List<T>, val upcoming: List<T>)

/**
 * The shared date-only overdue rule (#3256, #3269): overdue means strictly
 * before [today], so a reminder due today is upcoming. Calendar digits,
 * deliberately not zone-shifted (web's `isBeforeLocalToday` parity).
 */
fun isReminderOverdue(remindAt: String?, today: LocalDate): Boolean {
    val raw = remindAt?.takeIf { it.isNotBlank() } ?: return false
    val due = runCatching { LocalDate.parse(raw.take(10)) }.getOrNull() ?: return false
    return due.isBefore(today)
}

/**
 * Groups any reminder-like list (the contact list's [Reminder] and the
 * dashboard's `DashboardReminder`) by the same rule (#3269).
 */
fun <T> groupRemindersBy(
    reminders: List<T>,
    today: LocalDate,
    remindAt: (T) -> String?
): ReminderGroups<T> {
    val (overdue, upcoming) = reminders.partition {
        isReminderOverdue(remindAt(it), today)
    }
    return ReminderGroups(overdue, upcoming)
}

/** A reminder due today is [ReminderGroups.upcoming]: overdue means strictly before [today]. */
fun groupReminders(
    reminders: List<Reminder>,
    today: LocalDate = LocalDate.now()
): ReminderGroups<Reminder> = groupRemindersBy(reminders, today) { it.remindAt }

enum class RelativeUnit { DAY, WEEK, MONTH }

/**
 * A signed relative distance from today: negative [amount] is in the past.
 * [unit] is DAY below 14 days, WEEK below 60, otherwise MONTH; this mirrors
 * web's `relativeReminderDate` (frontend/src/utils/reminderGrouping.ts), so keep
 * the thresholds in step (#3253, #3256).
 */
data class RelativeReminderDate(val unit: RelativeUnit, val amount: Int)

fun relativeReminderDate(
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

/** Localized "3 days ago" / "in 4 weeks"; today, yesterday and tomorrow have their own words. */
@Composable
fun RelativeReminderDate.localized(): String {
    if (unit == RelativeUnit.DAY) {
        when (amount) {
            0 -> return stringResource(R.string.reminder_relative_today)
            -1 -> return stringResource(R.string.reminder_relative_yesterday)
            1 -> return stringResource(R.string.reminder_relative_tomorrow)
        }
    }
    val count = kotlin.math.abs(amount)
    val past = amount < 0
    val res = when (unit) {
        RelativeUnit.DAY -> if (past) R.plurals.reminder_relative_days_ago else R.plurals.reminder_relative_days_in
        RelativeUnit.WEEK -> if (past) R.plurals.reminder_relative_weeks_ago else R.plurals.reminder_relative_weeks_in
        RelativeUnit.MONTH -> if (past) R.plurals.reminder_relative_months_ago else R.plurals.reminder_relative_months_in
    }
    return pluralStringResource(res, count, count)
}
