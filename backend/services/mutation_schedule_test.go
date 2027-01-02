package services

// Edges of occasion and reminder date arithmetic, written to raise the
// schedule-math mutation floor (issue #4596).

import (
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestLifeEventHasMonthDay_Ranges(t *testing.T) {
	has := func(m, d int) bool { return lifeEventHasMonthDay(&contactmodel.PartialDate{Month: &m, Day: &d}) }
	for _, ok := range [][2]int{{1, 1}, {12, 31}, {2, 29}} {
		assert.True(t, has(ok[0], ok[1]), "%v", ok)
	}
	for _, bad := range [][2]int{{0, 1}, {13, 1}, {1, 0}, {1, 32}, {2, 30}} {
		assert.False(t, has(bad[0], bad[1]), "%v", bad)
	}
}

func TestOccasionDateMonthDay_Shapes(t *testing.T) {
	m, d, ok := occasionDateMonthDay("--03-04")
	assert.Equal(t, []any{3, 4, true}, []any{m, d, ok})
	for _, bad := range []string{"03-04", "--13-04", "--03-99"} {
		_, _, ok := occasionDateMonthDay(bad)
		assert.False(t, ok, bad)
	}
}

func TestFormatReminderBirthday_MonthNameBounds(t *testing.T) {
	assert.Equal(t, "Jan", shortMonthName("01"))
	assert.Equal(t, "Dec", shortMonthName("12"))
	assert.Equal(t, "January", fullMonthName("01"))
	assert.Equal(t, "December", fullMonthName("12"))
	for _, bad := range []string{"00", "13", "xx"} {
		require.NotPanics(t, func() {
			assert.Equal(t, bad, shortMonthName(bad))
			assert.Equal(t, bad, fullMonthName(bad))
		})
	}
	assert.Equal(t, "7", unpad("07"))
	assert.Equal(t, "17", unpad("17"))
}

// Every source includes an occasion exactly at the edge of the window, orders
// by days then contact, and drops the next day.
func TestUpcomingOccasions_WindowEdgeAndOrder(t *testing.T) {
	w := newSessionWorld(t)
	now := time.Date(2026, 3, 1, 12, 0, 0, 0, time.UTC)
	const days = 10
	edge, month, dayOf := "--03-11", 3, 11
	contacts := make([]models.Contact, 2)
	for i := range contacts {
		contacts[i] = models.Contact{UserID: w.user.ID, Firstname: "C", Birthday: edge, Anniversary: edge}
		require.NoError(t, w.db.Create(&contacts[i]).Error)
		require.NoError(t, w.db.Create(&models.LifeEvent{UserID: w.user.ID, EntityID: contacts[i].VCardUID, Type: "move", Remind: true,
			Date: &contactmodel.PartialDate{Month: &month, Day: &dayOf}}).Error)
		require.NoError(t, w.db.Create(&models.OccasionObligation{UserID: w.user.ID, EntityID: contacts[i].VCardUID,
			Label: "gift", Kind: models.OccasionObligationKindGift, Active: true, AnchorMonth: &month, AnchorDay: &dayOf}).Error)
	}
	early := models.Contact{UserID: w.user.ID, Firstname: "E", Birthday: "--03-02"}
	require.NoError(t, w.db.Create(&early).Error)

	got, err := GetUpcomingOccasions(w.db, w.user.ID, now, days, true)
	require.NoError(t, err)
	require.Len(t, got, 9)
	assert.Equal(t, early.ID, got[0].ContactID, "soonest first although its contact is newest")
	for i := 2; i < len(got); i++ {
		assert.LessOrEqual(t, got[i-1].ContactID, got[i].ContactID)
	}
	list, err := GetGiftShoppingList(w.db, w.user.ID, now, days, true)
	require.NoError(t, err)
	require.Len(t, list, 2)
	assert.Less(t, list[0].ContactID, list[1].ContactID)

	got, err = GetUpcomingOccasions(w.db, w.user.ID, now, days-1, true)
	require.NoError(t, err)
	assert.Len(t, got, 1)
	list, err = GetGiftShoppingList(w.db, w.user.ID, now, days-1, true)
	require.NoError(t, err)
	assert.Empty(t, list)
}

func TestMatchGiftForObligation_NewestInsideTheWindow(t *testing.T) {
	now := time.Date(2026, 3, 1, 0, 0, 0, 0, time.UTC)
	start := now.AddDate(0, 0, -giftMatchWindowDays)
	gift := func(id string, at time.Time) models.Gift { return models.Gift{ID: id, Date: &at} }
	match := func(gifts ...models.Gift) string {
		got, _ := matchGiftForObligation(gifts, models.OccasionObligation{}, start, now)
		return got.ID
	}
	assert.Equal(t, "edge", match(gift("edge", start)))
	assert.Equal(t, "today", match(gift("today", now)))
	assert.Empty(t, match(gift("old", start.Add(-time.Hour)), gift("future", now.Add(time.Hour))))
	assert.Equal(t, "newer", match(gift("newer", now.Add(-time.Hour)), gift("older", now.Add(-48*time.Hour))))
}

// Each month-name and separator format, for a dated and a year-less birthday.
func TestFormatBirthdayForUser_ShortValuesPassThrough(t *testing.T) {
	assert.Equal(t, "--1", formatBirthdayForUser("--1", "eu"))
	assert.Equal(t, "--", formatBirthdayForUser("--", "eu"))
	assert.Equal(t, "04.03.", formatBirthdayForUser("--03-04", "eu"))
	assert.Equal(t, "04.03.2000", formatBirthdayForUser("2000-03-04", "eu"))
}
