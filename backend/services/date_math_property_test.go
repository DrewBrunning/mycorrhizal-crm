package services

import (
	"fmt"
	"testing"
	"time"
	_ "time/tzdata" // the zones below must resolve on a host without system tzdata

	"mycorrhizal/internal/clock"
	"mycorrhizal/models"

	"github.com/stretchr/testify/require"
	"pgregory.net/rapid"
)

// date_math_property_test.go: property tests over the calendar arithmetic that
// birthdays, occasions, cadence and reminder recurrence share (issue #3450):
// DaysUntilBirthday, calendarDaysBetween, addMonths, addYears and
// CalculateNextReminderTime. Inputs span 1900-2400 in UTC and three zones
// chosen for their hostile offsets — America/New_York (ordinary DST),
// Australia/Lord_Howe (30-minute DST shift, UTC+10:30/+11) and Pacific/Apia
// (skipped 30 Dec 2011 when it crossed the date line). The budget follows
// -rapid.checks / RAPID_CHECKS like the other property suites.
//
// The documented rules are docs/adrs/0015-temporal-semantics.md: a stored
// 29-Feb advances to 1 March in a non-leap year (Rule 6) and a monthly cadence
// clamps to the last day of a shorter month. Reminder recurrence anchor drift
// (a Jan 31 monthly reminder walking to the 28th and staying there) is a
// separate, undecided policy question tracked in #3458 — these tests assert
// only the one-step guarantees, never a multi-step anchor.

var propertyZoneNames = []string{"UTC", "America/New_York", "Australia/Lord_Howe", "Pacific/Apia"}

var (
	propertyMinInstant = time.Date(1900, 1, 1, 0, 0, 0, 0, time.UTC).Unix()
	propertyMaxInstant = time.Date(2400, 12, 31, 23, 59, 59, 0, time.UTC).Unix()
)

func drawZone(t *rapid.T) *time.Location {
	name := rapid.SampledFrom(propertyZoneNames).Draw(t, "zone")
	loc, err := time.LoadLocation(name)
	require.NoError(t, err)
	return loc
}

// propertyTransitions are instants near the offset changes the zones are here
// to exercise: Apia's skipped 30 Dec 2011, New York spring-forward/fall-back,
// Lord Howe's 30-minute shifts, and the leap-day neighbourhoods.
var propertyTransitions = []time.Time{
	time.Date(2011, 12, 30, 12, 0, 0, 0, time.UTC),
	time.Date(2027, 3, 14, 7, 0, 0, 0, time.UTC),
	time.Date(2027, 11, 7, 6, 0, 0, 0, time.UTC),
	time.Date(2027, 4, 3, 15, 0, 0, 0, time.UTC),
	time.Date(2027, 10, 2, 15, 30, 0, 0, time.UTC),
	time.Date(2027, 2, 28, 23, 0, 0, 0, time.UTC),
	time.Date(2028, 2, 29, 0, 0, 0, 0, time.UTC),
	time.Date(2100, 3, 1, 0, 0, 0, 0, time.UTC),
}

// drawInstantIn draws an instant in 1900-2400 expressed in loc, half the time
// uniformly and half the time within three days of a hostile transition.
func drawInstantIn(t *rapid.T, loc *time.Location, label string) time.Time {
	if rapid.Bool().Draw(t, label+"Near") {
		anchor := rapid.SampledFrom(propertyTransitions).Draw(t, label+"Anchor")
		return anchor.Add(time.Duration(rapid.Int64Range(-3*86400, 3*86400).Draw(t, label+"Offset")) * time.Second).In(loc)
	}
	return time.Unix(rapid.Int64Range(propertyMinInstant, propertyMaxInstant).Draw(t, label), 0).In(loc)
}

// drawMonthDay draws any valid month/day pair, including 02-29.
func drawMonthDay(t *rapid.T) (time.Month, int) {
	m := time.Month(rapid.IntRange(1, 12).Draw(t, "month"))
	// 2000 is a leap year, so it yields the maximum day count (29 for Feb).
	max := time.Date(2000, m+1, 0, 0, 0, 0, 0, time.UTC).Day()
	return m, rapid.IntRange(1, max).Draw(t, "day")
}

func civilDay(y int, m time.Month, d int) time.Time {
	return time.Date(y, m, d, 0, 0, 0, 0, time.UTC)
}

// qualifies reports whether the calendar day is a celebration of the stored
// month/day: the day itself, or 1 March for a stored 29-Feb in a non-leap year.
func qualifies(day time.Time, m time.Month, d int) bool {
	if day.Month() == m && day.Day() == d {
		return true
	}
	return m == time.February && d == 29 && !isLeapYear(day.Year()) &&
		day.Month() == time.March && day.Day() == 1
}

func TestDaysUntilBirthday_Property(t *testing.T) {
	rapid.Check(t, func(t *rapid.T) {
		loc := drawZone(t)
		now := drawInstantIn(t, loc, "now")
		m, d := drawMonthDay(t)
		stored := fmt.Sprintf("--%02d-%02d", m, d)

		got := DaysUntilBirthday(stored, now)
		require.GreaterOrEqual(t, got, 0, "now=%s stored=%s", now, stored)
		require.LessOrEqual(t, got, 366, "now=%s stored=%s", now, stored)

		ny, nm, nd := now.Date()
		today := civilDay(ny, nm, nd)

		target := today.AddDate(0, 0, got)
		require.True(t, qualifies(target, m, d),
			"today+%d = %s is not a celebration of %s (now=%s)", got, target.Format("2006-01-02"), stored, now)

		for k := 0; k < got; k++ {
			earlier := today.AddDate(0, 0, k)
			require.False(t, qualifies(earlier, m, d),
				"%s (today+%d) already celebrates %s but the count was %d (now=%s)",
				earlier.Format("2006-01-02"), k, stored, got, now)
		}

		// The full-date form must agree with the year-less form.
		require.Equal(t, got, DaysUntilBirthday(fmt.Sprintf("1990-%02d-%02d", m, d), now))

		// The occasion resolver must name the same calendar day.
		days, date, ok := resolveAnnualOccurrence(int(m), d, now)
		require.True(t, ok)
		require.Equal(t, got, days)
		require.Equal(t, target.Format("2006-01-02"), date)
	})
}

func TestCalendarDaysBetween_Property(t *testing.T) {
	rapid.Check(t, func(t *rapid.T) {
		loc := drawZone(t)
		a := drawInstantIn(t, loc, "a")
		// b is within ~±4 years of a, at an arbitrary time of day.
		b := a.Add(time.Duration(rapid.Int64Range(-4*366*86400, 4*366*86400).Draw(t, "delta")) * time.Second)

		ay, am, ad := a.Date()
		by, bm, bd := b.Date()
		want := int(civilDay(by, bm, bd).Sub(civilDay(ay, am, ad)).Hours() / 24)

		require.Equal(t, want, calendarDaysBetween(a, b), "a=%s b=%s", a, b)
		require.Equal(t, 0, calendarDaysBetween(a, a))
		// Same wall-clock days compared from a's side are independent of the
		// time of day within each day.
		aMid := time.Date(ay, am, ad, 12, 0, 0, 0, loc)
		require.Equal(t, calendarDaysBetween(a, b), calendarDaysBetween(aMid, b))
	})
}

func propDaysInMonth(y int, m time.Month) int {
	return time.Date(y, m+1, 0, 0, 0, 0, 0, time.UTC).Day()
}

func TestAddMonths_Property(t *testing.T) {
	rapid.Check(t, func(t *rapid.T) {
		// Reminder maths runs in UTC (CalculateNextReminderTime normalises).
		in := drawInstantIn(t, time.UTC, "in")
		months := rapid.IntRange(1, 120).Draw(t, "months")

		got := addMonths(in, months)

		idx := int(in.Month()) - 1 + months
		wantYear := in.Year() + idx/12
		wantMonth := time.Month(idx%12 + 1)
		wantDay := in.Day()
		if dim := propDaysInMonth(wantYear, wantMonth); wantDay > dim {
			wantDay = dim // clamp to the last real day, never overflow into the next month
		}
		require.Equal(t, wantYear, got.Year(), "in=%s months=%d got=%s", in, months, got)
		require.Equal(t, wantMonth, got.Month(), "in=%s months=%d got=%s", in, months, got)
		require.Equal(t, wantDay, got.Day(), "in=%s months=%d got=%s", in, months, got)
		gh, gm, gs := got.Clock()
		ih, im, is := in.Clock()
		require.Equal(t, [3]int{ih, im, is}, [3]int{gh, gm, gs}, "time of day is preserved")
	})
}

func TestAddYears_Property(t *testing.T) {
	rapid.Check(t, func(t *rapid.T) {
		in := drawInstantIn(t, time.UTC, "in")
		years := rapid.IntRange(1, 100).Draw(t, "years")

		got := addYears(in, years)

		wantMonth, wantDay := in.Month(), in.Day()
		if wantMonth == time.February && wantDay == 29 && !isLeapYear(in.Year()+years) {
			// Rule 6: 29 February advances to 1 March, never clamps to the 28th.
			wantMonth, wantDay = time.March, 1
		}
		require.Equal(t, in.Year()+years, got.Year(), "in=%s years=%d got=%s", in, years, got)
		require.Equal(t, wantMonth, got.Month(), "in=%s years=%d got=%s", in, years, got)
		require.Equal(t, wantDay, got.Day(), "in=%s years=%d got=%s", in, years, got)
		gh, gm, gs := got.Clock()
		ih, im, is := in.Clock()
		require.Equal(t, [3]int{ih, im, is}, [3]int{gh, gm, gs}, "time of day is preserved")
	})
}

// TestCalculateNextReminderTime_Property checks the one-step guarantees of
// every recurrence against an independent oracle built from the same
// documented rules. It deliberately does not iterate the function: whether a
// monthly reminder keeps its original day-of-month across short months
// (Jan 31 -> Feb 28 -> Mar 28, or back to Mar 31) is the undecided anchor
// policy of #3458, so no multi-step property is asserted here.
func TestCalculateNextReminderTime_Property(t *testing.T) {
	defer SetClock(clock.NewFake(time.Unix(0, 0)))()
	recurrences := []string{"weekly", "monthly", "quarterly", "six-months", "yearly"}
	rapid.Check(t, func(t *rapid.T) {
		loc := drawZone(t)
		now := drawInstantIn(t, loc, "now")
		remindAt := drawInstantIn(t, loc, "remindAt")
		recurrence := rapid.SampledFrom(recurrences).Draw(t, "recurrence")
		var fromCompletion *bool
		switch rapid.IntRange(0, 2).Draw(t, "fromCompletion") {
		case 0: // nil defaults to true
		case 1:
			v := true
			fromCompletion = &v
		case 2:
			v := false
			fromCompletion = &v
		}
		SetClock(clock.NewFake(now))

		got := CalculateNextReminderTime(models.Reminder{RemindAt: remindAt, Recurrence: recurrence, ReoccurFromCompletion: fromCompletion}, loc)

		nowUTC, remindUTC := now.UTC(), remindAt.UTC()
		remindDay := civilDay(remindUTC.Year(), remindUTC.Month(), remindUTC.Day())
		localNow := now.In(loc)
		today := civilDay(localNow.Year(), localNow.Month(), localNow.Day())
		base := remindDay // never the stored time of day (issue #4454)
		if fromCompletion == nil || *fromCompletion {
			if !remindUTC.After(nowUTC) && !remindDay.After(today) {
				base = today
			}
		}
		var want time.Time
		switch recurrence {
		case "weekly":
			want = base.Add(7 * 24 * time.Hour)
		case "monthly":
			want = addMonths(base, 1)
		case "quarterly":
			want = addMonths(base, 3)
		case "six-months":
			want = addMonths(base, 6)
		case "yearly":
			want = addYears(base, 1)
		}
		require.True(t, want.Equal(got), "recurrence=%s base=%s want=%s got=%s", recurrence, base, want, got)
		require.True(t, got.After(base), "next occurrence must be strictly after its base: base=%s got=%s", base, got)
		require.Equal(t, time.UTC, got.Location(), "reminder maths is UTC")
		require.True(t, got.Equal(civilDay(got.Year(), got.Month(), got.Day())), "reminders are stored at 00:00 UTC: got=%s", got)
	})
}

// TestCalendarDaysBetween_ApiaSkippedDay pins the example the property test
// found: Pacific/Apia skipped 30 Dec 2011, so 29 Dec -> 31 Dec is two calendar
// days even though only 24 absolute hours elapse.
func TestCalendarDaysBetween_ApiaSkippedDay(t *testing.T) {
	apia, err := time.LoadLocation("Pacific/Apia")
	require.NoError(t, err)
	a := time.Date(2011, 12, 29, 0, 0, 0, 0, apia)
	b := time.Date(2011, 12, 31, 0, 0, 0, 0, apia)
	require.Equal(t, 2, calendarDaysBetween(a, b))
	require.Equal(t, -2, calendarDaysBetween(b, a))
	require.Equal(t, 2, DaysUntilBirthday("--12-31", a))
}

// TestDaysUntilBirthday_ApiaSkippedDay pins the nightly counterexample (issue
// #4511): on 29 Dec 2011 in Apia a 30 Dec birthday is one calendar day off,
// not "today", although that day never happened there.
func TestDaysUntilBirthday_ApiaSkippedDay(t *testing.T) {
	apia, err := time.LoadLocation("Pacific/Apia")
	require.NoError(t, err)
	now := time.Date(2011, 12, 29, 12, 0, 0, 0, apia)

	require.Equal(t, 1, DaysUntilBirthday("--12-30", now))
	days, date, ok := resolveAnnualOccurrence(12, 30, now)
	require.True(t, ok)
	require.Equal(t, 1, days)
	require.Equal(t, "2011-12-30", date)
}
