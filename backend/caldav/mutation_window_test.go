package caldav

// Edges of the calendar time-range filter and path parsing, written to raise
// the caldav-backend mutation floor (issue #4596).

import (
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/emersion/go-ical"
	"github.com/emersion/go-webdav/caldav"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func day(y int, m time.Month, d int) time.Time { return time.Date(y, m, d, 0, 0, 0, 0, time.UTC) }

// event builds a VEVENT; zero times and an empty rule leave the property out.
func event(start, end time.Time, rrule string) ical.Event {
	e := *ical.NewEvent()
	if !start.IsZero() {
		e.Props.SetDate(ical.PropDateTimeStart, start)
	}
	if !end.IsZero() {
		e.Props.SetDate(ical.PropDateTimeEnd, end)
	}
	if rrule != "" {
		e.Props.SetText(ical.PropRecurrenceRule, rrule) // as calendarObjectFromLifeEvent sets it
	}
	return e
}

func TestLifeEventHasCalendarDate(t *testing.T) {
	month, dayOf := 3, 4
	assert.False(t, lifeEventHasCalendarDate(nil))
	assert.False(t, lifeEventHasCalendarDate(&models.LifeEvent{}))
	assert.False(t, lifeEventHasCalendarDate(&models.LifeEvent{Date: &contactmodel.PartialDate{Month: &month}}))
	assert.False(t, lifeEventHasCalendarDate(&models.LifeEvent{Date: &contactmodel.PartialDate{Day: &dayOf}}))
	assert.True(t, lifeEventHasCalendarDate(&models.LifeEvent{Date: &contactmodel.PartialDate{Month: &month, Day: &dayOf}}))
}

func TestEventInWindow(t *testing.T) {
	start, end := day(2026, 1, 1), day(2027, 12, 31)
	in := func(dtstart time.Time, rrule string) bool {
		e := event(dtstart, time.Time{}, rrule)
		return eventInWindow(&e, dtstart, start, end)
	}
	assert.True(t, in(start, ""), "the window is inclusive at the start")
	assert.True(t, in(end, ""), "and at the end")
	assert.False(t, in(day(1990, 6, 1), ""))
	assert.False(t, in(day(1990, 6, 1), "FREQ=MONTHLY"))
	assert.True(t, in(day(1990, 6, 1), "FREQ=YEARLY"))
	assert.True(t, in(day(1990, 1, 1), "FREQ=YEARLY"), "an occurrence on the first day")
	assert.True(t, in(day(1990, 12, 31), "FREQ=YEARLY"), "an occurrence on the last day")

	// Only the last year of the window holds an occurrence.
	e := event(day(1990, 6, 1), time.Time{}, "FREQ=YEARLY")
	assert.True(t, eventInWindow(&e, day(1990, 6, 1), day(2026, 7, 1), day(2027, 6, 1)))
	// The scan stops fifty years after the window opens.
	assert.True(t, eventInWindow(&e, day(1990, 6, 1), day(2000, 7, 1), day(2090, 1, 1)))
}

func TestEventInWindow_AnnualOccurrenceOutsideWindowIsFalse(t *testing.T) {
	e := event(day(1990, 12, 31), time.Time{}, "FREQ=YEARLY")
	assert.False(t, eventInWindow(&e, day(1990, 12, 31), day(2026, 1, 1), day(2026, 6, 1)),
		"an annual date after the window end must not match")
}

func TestRangeOverlapsWindow(t *testing.T) {
	start, end := day(2026, 3, 1), day(2026, 3, 31)
	overlaps := func(from, to time.Time) bool {
		e := event(from, to, "")
		return rangeOverlapsWindow(&e, from, start, end)
	}
	assert.True(t, overlaps(day(2026, 2, 20), day(2026, 3, 5)))
	assert.False(t, overlaps(day(2026, 2, 1), day(2026, 3, 1)), "DTEND is exclusive")
	assert.False(t, overlaps(day(2026, 3, 10), day(2026, 3, 10)), "an empty range")
	e := event(day(2026, 3, 10), time.Time{}, "")
	assert.False(t, rangeOverlapsWindow(&e, day(2026, 3, 10), day(2026, 4, 1), day(2026, 4, 2)))
}

func TestFilterObjectsByWindow_KeepsWhatCannotBeTested(t *testing.T) {
	object := func(e ical.Event) caldav.CalendarObject {
		cal := ical.NewCalendar()
		cal.Children = append(cal.Children, e.Component)
		return caldav.CalendarObject{Data: cal}
	}
	objects := []caldav.CalendarObject{
		object(event(time.Time{}, time.Time{}, "")),
		object(event(day(2000, 1, 1), time.Time{}, "")),
	}
	filter := func(from, to time.Time) int {
		q := &caldav.CalendarQuery{CompFilter: caldav.CompFilter{Name: "VCALENDAR",
			Comps: []caldav.CompFilter{{Name: "VEVENT", Start: from, End: to}}}}
		return len(filterObjectsByWindow(append([]caldav.CalendarObject(nil), objects...), q))
	}
	require.Equal(t, 1, filter(day(2026, 1, 1), day(2026, 2, 1)), "no DTSTART is kept, an old event is not")
	assert.Equal(t, 2, filter(day(2026, 1, 1), time.Time{}), "a half-open window keeps everything")
	assert.Equal(t, 2, filter(time.Time{}, day(2026, 2, 1)))
}

func TestExtractUIDFromPath_RefusesNonObjects(t *testing.T) {
	for _, path := range []string{"", "/caldav/calendars/u/interactions/", "/caldav/calendars/u/" + calendarName + "/", "/x/.ics"} {
		assert.Empty(t, extractUIDFromPath(path), path)
	}
	assert.Equal(t, "interaction-1", extractUIDFromPath("/c/u/interactions/interaction-1.ics"))
}
