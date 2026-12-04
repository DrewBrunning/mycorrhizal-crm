package com.mycorrhizal.crm.feature.timeline

import com.mycorrhizal.crm.model.network.Reminder
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReminderGroupingTest {
    private val today = LocalDate.of(2026, 8, 10)

    private fun at(offsetDays: Long) = "${today.plusDays(offsetDays)}T00:00:00Z"

    private fun rel(offsetDays: Long) = relativeReminderDate(at(offsetDays), today)

    @Test
    fun `days below 14 use day granularity`() {
        assertEquals(RelativeReminderDate(RelativeUnit.DAY, 0), rel(0))
        assertEquals(RelativeReminderDate(RelativeUnit.DAY, -1), rel(-1))
        assertEquals(RelativeReminderDate(RelativeUnit.DAY, 1), rel(1))
        assertEquals(RelativeReminderDate(RelativeUnit.DAY, 13), rel(13))
        assertEquals(RelativeReminderDate(RelativeUnit.DAY, -13), rel(-13))
    }

    @Test
    fun `14 to 59 days use week granularity`() {
        assertEquals(RelativeReminderDate(RelativeUnit.WEEK, 2), rel(14))
        assertEquals(RelativeReminderDate(RelativeUnit.WEEK, 4), rel(28))
        assertEquals(RelativeReminderDate(RelativeUnit.WEEK, -4), rel(-28))
        assertEquals(RelativeReminderDate(RelativeUnit.WEEK, 8), rel(59))
    }

    @Test
    fun `60 days and beyond use month granularity`() {
        assertEquals(RelativeReminderDate(RelativeUnit.MONTH, 2), rel(60))
        assertEquals(RelativeReminderDate(RelativeUnit.MONTH, -6), rel(-180))
    }

    @Test
    fun `missing or malformed dates have no relative text`() {
        assertNull(relativeReminderDate(null, today))
        assertNull(relativeReminderDate("", today))
        assertNull(relativeReminderDate("garbage", today))
    }

    @Test
    fun `grouping splits overdue from upcoming and keeps order`() {
        val reminders = listOf(
            Reminder(id = 1, remindAt = at(-9)),
            Reminder(id = 2, remindAt = at(-1)),
            Reminder(id = 3, remindAt = at(0)),
            Reminder(id = 4, remindAt = at(30)),
            Reminder(id = 5, remindAt = null)
        )
        val groups = groupReminders(reminders, today)
        assertEquals(listOf(1, 2), groups.overdue.map { it.id })
        // Due today, in the future, and undated are all Upcoming.
        assertEquals(listOf(3, 4, 5), groups.upcoming.map { it.id })
    }
}
