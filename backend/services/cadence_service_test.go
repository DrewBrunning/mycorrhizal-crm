package services

import (
	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func setupCadenceServiceTestDB(t *testing.T) (*gorm.DB, models.User, models.Contact) {
	logtest.Guard(t) // issue #1474: happy-path tests fail on unexpected warn/error logs
	t.Helper()

	db := dbtest.New(t)

	user := models.User{Username: "cadence-tester", Password: "x", Email: "cadence@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	return db, user, contact
}

// seedActivity attaches one activity (with the given type and date) to the
// contact via the many2many join, mirroring how CreateActivity writes.
func seedActivity(t *testing.T, db *gorm.DB, user models.User, contact models.Contact, typ string, date time.Time) {
	t.Helper()
	activity := models.Activity{
		UserID: user.ID, Title: "interaction", Date: date, Type: typ,
		Contacts: []models.Contact{contact},
	}
	require.NoError(t, db.Create(&activity).Error)
}

func TestCalendarDaysBetween(t *testing.T) {
	loc := time.UTC
	today := time.Date(2026, 1, 1, 0, 0, 0, 0, loc)

	t.Run("positive gap", func(t *testing.T) {
		got := calendarDaysBetween(today, time.Date(2026, 1, 11, 0, 0, 0, 0, loc))
		assert.Equal(t, 10, got)
	})

	t.Run("negative gap", func(t *testing.T) {
		got := calendarDaysBetween(today, time.Date(2025, 12, 25, 0, 0, 0, 0, loc))
		assert.Equal(t, -7, got)
	})

	t.Run("same day is zero regardless of clock time", func(t *testing.T) {
		late := time.Date(2026, 1, 1, 23, 59, 59, 0, loc)
		assert.Equal(t, 0, calendarDaysBetween(today, late))
	})

	t.Run("year boundary wrap", func(t *testing.T) {
		// Dec 31 -> Jan 1 must be exactly 1 day, not 0 (the classic
		// off-by-one when the year flips mid-interval).
		assert.Equal(t, 1, calendarDaysBetween(
			time.Date(2025, 12, 31, 0, 0, 0, 0, loc),
			time.Date(2026, 1, 1, 0, 0, 0, 0, loc),
		))
	})

	t.Run("DST boundary does not lose a day", func(t *testing.T) {
		// Berlin springs forward 2026-03-29 (23h day): two local midnights
		// are only 23 absolute hours apart, so truncation would say 0 days.
		berlin, err := time.LoadLocation("Europe/Berlin")
		require.NoError(t, err)
		assert.Equal(t, 1, calendarDaysBetween(
			time.Date(2026, 3, 29, 0, 0, 0, 0, berlin),
			time.Date(2026, 3, 30, 0, 0, 0, 0, berlin),
		))
	})
}

func TestComputeCadenceHealth_NoQualifyingInteractionIsUndefined(t *testing.T) {
	db, user, contact := setupCadenceServiceTestDB(t)
	policy := models.CadencePolicy{UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30}
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	health, err := ComputeCadenceHealth(db, user.ID, &policy, now)
	require.NoError(t, err)
	assert.False(t, health.HasQualifyingInteraction)
	assert.Nil(t, health.LastInteraction)
	assert.Nil(t, health.NextDue)
	assert.Zero(t, health.OverdueBy)
}

func TestComputeCadenceHealth_QualifyingInteractionResetsCadence(t *testing.T) {
	db, user, contact := setupCadenceServiceTestDB(t)
	// Last qualifying interaction on Jan 1; interval 30 -> next due Jan 31.
	seedActivity(t, db, user, contact, models.InteractionTypeCall,
		time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC))

	policy := models.CadencePolicy{UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30}
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	health, err := ComputeCadenceHealth(db, user.ID, &policy, now)
	require.NoError(t, err)
	require.True(t, health.HasQualifyingInteraction)
	require.NotNil(t, health.NextDue)
	assert.Equal(t, "2026-01-31", health.NextDue.Format("2006-01-02"))
	// Due today: not overdue.
	assert.Zero(t, health.OverdueBy)
}

func TestComputeCadenceHealth_MostRecentQualifyingInteractionWins(t *testing.T) {
	db, user, contact := setupCadenceServiceTestDB(t)
	// Two qualifying interactions; the most recent must be the one that
	// anchors next_due.
	seedActivity(t, db, user, contact, models.InteractionTypeVisit,
		time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC))
	seedActivity(t, db, user, contact, models.InteractionTypeMeal,
		time.Date(2026, 1, 10, 10, 0, 0, 0, time.UTC))

	policy := models.CadencePolicy{UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30}
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	health, err := ComputeCadenceHealth(db, user.ID, &policy, now)
	require.NoError(t, err)
	require.NotNil(t, health.NextDue)
	assert.Equal(t, "2026-02-09", health.NextDue.Format("2006-01-02"), "next due anchored to Jan 10 + 30 days")
}

func TestComputeCadenceHealth_NonQualifyingInteractionDoesNotReset(t *testing.T) {
	db, user, contact := setupCadenceServiceTestDB(t)
	// photo is the only globally non-qualifying type. A wall of recent photo
	// shares must NOT move next_due — this is the behavioral core of "task
	// completion does not reset cadence": only a qualifying interaction does.
	seedActivity(t, db, user, contact, models.InteractionTypeCall,
		time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC))
	seedActivity(t, db, user, contact, models.InteractionTypePhoto,
		time.Date(2026, 1, 20, 10, 0, 0, 0, time.UTC))
	seedActivity(t, db, user, contact, models.InteractionTypePhoto,
		time.Date(2026, 1, 25, 10, 0, 0, 0, time.UTC))

	policy := models.CadencePolicy{UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30}
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	health, err := ComputeCadenceHealth(db, user.ID, &policy, now)
	require.NoError(t, err)
	require.NotNil(t, health.NextDue)
	assert.Equal(t, "2026-01-31", health.NextDue.Format("2006-01-02"),
		"the two photo interactions must be ignored; next due stays Jan 1 + 30")
	assert.Zero(t, health.OverdueBy)
}

func TestComputeCadenceHealth_OverdueAcrossYearBoundary(t *testing.T) {
	db, user, contact := setupCadenceServiceTestDB(t)
	// Last qualifying interaction Dec 30 2025; interval 30 -> next due
	// Jan 29 2026. The year wrap must not corrupt the overdue computation.
	seedActivity(t, db, user, contact, models.InteractionTypeVisit,
		time.Date(2025, 12, 30, 10, 0, 0, 0, time.UTC))

	policy := models.CadencePolicy{UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30}
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	health, err := ComputeCadenceHealth(db, user.ID, &policy, now)
	require.NoError(t, err)
	require.NotNil(t, health.NextDue)
	assert.Equal(t, "2026-01-29", health.NextDue.Format("2006-01-02"))
	assert.Equal(t, 2, health.OverdueBy, "Jan 31 is 2 whole days past the Jan 29 due date")
}

func TestComputeCadenceHealth_ExplicitQualifyingTypesFilter(t *testing.T) {
	db, user, contact := setupCadenceServiceTestDB(t)
	seedActivity(t, db, user, contact, models.InteractionTypeCall,
		time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC))
	// meal is qualifying globally but NOT in this policy's list, so it must
	// not reset the cadence.
	seedActivity(t, db, user, contact, models.InteractionTypeMeal,
		time.Date(2026, 1, 20, 10, 0, 0, 0, time.UTC))

	policy := models.CadencePolicy{
		UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30,
		QualifyingTypes: []string{models.InteractionTypeCall},
	}
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	health, err := ComputeCadenceHealth(db, user.ID, &policy, now)
	require.NoError(t, err)
	require.NotNil(t, health.NextDue)
	assert.Equal(t, "2026-01-31", health.NextDue.Format("2006-01-02"),
		"the unlisted meal must be ignored; next due stays Jan 1 + 30")
	assert.Zero(t, health.OverdueBy)
}

func TestComputeCadenceHealth_ScopedToUser(t *testing.T) {
	db, user, contact := setupCadenceServiceTestDB(t)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	// Another user's qualifying interaction on the same-named contact's uid
	// must not leak into this user's timeline.
	seedActivity(t, db, otherUser, contact, models.InteractionTypeCall,
		time.Date(2026, 1, 20, 10, 0, 0, 0, time.UTC))

	policy := models.CadencePolicy{UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30}
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	health, err := ComputeCadenceHealth(db, user.ID, &policy, now)
	require.NoError(t, err)
	assert.False(t, health.HasQualifyingInteraction,
		"the other user's activity must not be visible to this user")
}

func TestListOverdueCadences_OnlyOverduePolicies(t *testing.T) {
	db, user, _ := setupCadenceServiceTestDB(t)
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	// Alice: last interaction Jan 1, 30-day interval -> due Jan 31, not overdue.
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&alice).Error)
	seedActivity(t, db, user, alice, models.InteractionTypeCall,
		time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: alice.VCardUID, TargetIntervalDays: 30,
	}).Error)

	// Bob: last interaction Dec 15, 30-day interval -> due Jan 14, 17 days overdue.
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&bob).Error)
	seedActivity(t, db, user, bob, models.InteractionTypeCall,
		time.Date(2025, 12, 15, 10, 0, 0, 0, time.UTC))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: bob.VCardUID, TargetIntervalDays: 30,
	}).Error)

	// Carol: policy with NO qualifying interaction ever -> never overdue.
	carol := models.Contact{UserID: user.ID, Firstname: "Carol"}
	require.NoError(t, db.Create(&carol).Error)
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: carol.VCardUID, TargetIntervalDays: 30,
	}).Error)

	overdue, err := ListOverdueCadences(db, user.ID, now)
	require.NoError(t, err)
	require.Len(t, overdue, 1)
	assert.Equal(t, bob.VCardUID, overdue[0].Policy.EntityID)
	assert.Equal(t, 17, overdue[0].Health.OverdueBy)
	assert.Equal(t, bob.ID, overdue[0].ContactID)
	assert.Equal(t, "Bob", overdue[0].ContactName)
}

// TestListOverdueCadences_ExcludesDeceasedContacts is the regression test for
// issue #1193: a policy on a contact with a recorded death anniversary
// (Card.Anniversaries[kind=death]) must never appear in the overdue list,
// even when its own health derivation would otherwise call it overdue.
func TestListOverdueCadences_ExcludesDeceasedContacts(t *testing.T) {
	db, user, _ := setupCadenceServiceTestDB(t)
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	// Bob: last interaction Dec 15, 30-day interval -> due Jan 14, 17 days overdue.
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&bob).Error)
	seedActivity(t, db, user, bob, models.InteractionTypeCall,
		time.Date(2025, 12, 15, 10, 0, 0, 0, time.UTC))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: bob.VCardUID, TargetIntervalDays: 30,
	}).Error)

	// Deceased: same overdue shape as Bob, but recorded as deceased.
	deceased := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&deceased, &contactmodel.Record{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Deceased"}}},
			Anniversaries: []contactmodel.Anniversary{
				{Kind: "death", Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{
					Year: intPtr(2020), Month: intPtr(5), Day: intPtr(1),
				}}},
			},
		},
	}, "")
	require.NoError(t, db.Create(&deceased).Error)
	seedActivity(t, db, user, deceased, models.InteractionTypeCall,
		time.Date(2025, 12, 15, 10, 0, 0, 0, time.UTC))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: deceased.VCardUID, TargetIntervalDays: 30,
	}).Error)

	overdue, err := ListOverdueCadences(db, user.ID, now)
	require.NoError(t, err)
	require.Len(t, overdue, 1, "the deceased contact's overdue policy must not be listed")
	assert.Equal(t, bob.VCardUID, overdue[0].Policy.EntityID)
}

func TestListOverdueCadences_SortsMostOverdueFirst(t *testing.T) {
	db, user, _ := setupCadenceServiceTestDB(t)
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	type seed struct {
		name  string
		last  string
		days  int
		hours int
	}
	seeds := []seed{
		{"Mildly", "2026-01-01", 10, 0},  // due Jan 11 -> 20 days overdue
		{"Heavily", "2025-11-01", 10, 0}, // due Nov 11 -> 81 days overdue
		{"Fresh", "2026-01-20", 10, 0},   // due Jan 30 -> 1 day overdue
	}
	for _, s := range seeds {
		c := models.Contact{UserID: user.ID, Firstname: s.name}
		require.NoError(t, db.Create(&c).Error)
		last, err := time.Parse("2006-01-02", s.last)
		require.NoError(t, err)
		seedActivity(t, db, user, c, models.InteractionTypeVisit, last.Add(time.Duration(s.hours)*time.Hour))
		require.NoError(t, db.Create(&models.CadencePolicy{
			UserID: user.ID, EntityID: c.VCardUID, TargetIntervalDays: s.days,
		}).Error)
	}

	overdue, err := ListOverdueCadences(db, user.ID, now)
	require.NoError(t, err)
	require.Len(t, overdue, 3)
	assert.Equal(t, "Heavily", overdue[0].ContactName)
	assert.Equal(t, "Mildly", overdue[1].ContactName)
	assert.Equal(t, "Fresh", overdue[2].ContactName)
}

// TestComputeCadenceHealth_ActivityCalendarDayIsUTC pins issue #1823's decided
// semantics (ADR 0015, amendment 2026-10-21): an activity's date is a calendar
// day stored at midnight UTC, so next_due is that UTC date + interval in every
// reminder zone. Before the fix deriveHealth converted the stored value into
// REMINDER_TIMEZONE first, which pulled a 2026-10-22 activity back to the 21st
// west of UTC.
func TestComputeCadenceHealth_ActivityCalendarDayIsUTC(t *testing.T) {
	stored := time.Date(2026, 10, 22, 0, 0, 0, 0, time.UTC)
	cases := []struct {
		name string
		zone string
		// nowUTC is 09:00 on the due day in the case's zone.
		nowUTC   time.Time
		interval int
	}{
		// 09:00 CDT on 2026-10-29 == 14:00Z. The old conversion made the
		// activity 2026-10-21 19:00 local, due 2026-10-28.
		{"west of UTC", "America/Chicago", time.Date(2026, 10, 29, 14, 0, 0, 0, time.UTC), 7},
		// 09:00 NZDT on 2026-10-29 == 2026-10-28 20:00Z.
		{"east of UTC", "Pacific/Auckland", time.Date(2026, 10, 28, 20, 0, 0, 0, time.UTC), 7},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			useFakeClock(t, tc.nowUTC)
			db, user, contact := setupCadenceServiceTestDB(t)
			seedActivity(t, db, user, contact, models.InteractionTypeCall, stored)

			loc, err := time.LoadLocation(tc.zone)
			require.NoError(t, err)
			now := Now().In(loc)
			policy := models.CadencePolicy{UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: tc.interval}

			health, err := ComputeCadenceHealth(db, user.ID, &policy, now)
			require.NoError(t, err)
			require.NotNil(t, health.NextDue)
			require.NotNil(t, health.LastInteraction)
			assert.Equal(t, "2026-10-29", health.NextDue.Format("2006-01-02"),
				"activity day 2026-10-22 + 7 days, independent of %s", tc.zone)
			assert.Equal(t, stored, *health.LastInteraction, "the stored instant is echoed unchanged")
			assert.Zero(t, health.OverdueBy, "due today is not overdue")

			// One reminder-zone day later is exactly one day overdue.
			useFakeClock(t, tc.nowUTC.Add(24*time.Hour))
			later := Now().In(loc)
			health, err = ComputeCadenceHealth(db, user.ID, &policy, later)
			require.NoError(t, err)
			assert.Equal(t, 1, health.OverdueBy)
		})
	}
}

// TestComputeCadenceHealth_ActivityDateIgnoresReminderZoneConversion keeps the
// old timezone test's cross-zone instant (20:00Z on 31 Dec is 09:00 on 1 Jan in
// Auckland) but pins the opposite answer: the interaction is dated 31 Dec
// because that is its UTC date. Converting to the reminder zone would move it
// to 1 Jan and shift next_due a day, which issue #1823 rejects for an
// activity/note calendar day.
func TestComputeCadenceHealth_ActivityDateIgnoresReminderZoneConversion(t *testing.T) {
	nz, err := time.LoadLocation("Pacific/Auckland")
	require.NoError(t, err)
	useFakeClock(t, time.Date(2026, 2, 1, 12, 0, 0, 0, nz))
	db, user, contact := setupCadenceServiceTestDB(t)

	seedActivity(t, db, user, contact, models.InteractionTypeCall,
		time.Date(2025, 12, 31, 20, 0, 0, 0, time.UTC))

	policy := models.CadencePolicy{UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30}
	health, err := ComputeCadenceHealth(db, user.ID, &policy, Now().In(nz))
	require.NoError(t, err)
	require.NotNil(t, health.NextDue)
	assert.Equal(t, "2026-01-30", health.NextDue.Format("2006-01-02"),
		"next_due anchored to the UTC date 2025-12-31 + 30 days")
	assert.Equal(t, 2, health.OverdueBy, "2026-02-01 is 2 whole days past 2026-01-30")
}

// TestListOverdueCadences_NextDueIgnoresReminderZoneConversion covers the batch
// read the dashboard and overdue list use: the same date-only activity must not
// look overdue one day early in a zone west of UTC (issue #1823).
func TestListOverdueCadences_NextDueIgnoresReminderZoneConversion(t *testing.T) {
	chicago, err := time.LoadLocation("America/Chicago")
	require.NoError(t, err)
	// 2026-10-28 09:00 CDT: the activity (Oct 22, 7-day interval) is due Oct 29,
	// so it must not appear. With the old local conversion it was due Oct 28.
	useFakeClock(t, time.Date(2026, 10, 28, 14, 0, 0, 0, time.UTC))
	db, user, contact := setupCadenceServiceTestDB(t)
	seedActivity(t, db, user, contact, models.InteractionTypeCall,
		time.Date(2026, 10, 22, 0, 0, 0, 0, time.UTC))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 7,
	}).Error)

	overdue, err := ListOverdueCadences(db, user.ID, Now().In(chicago))
	require.NoError(t, err)
	assert.Empty(t, overdue, "due tomorrow is not overdue")

	useFakeClock(t, time.Date(2026, 10, 30, 14, 0, 0, 0, time.UTC)) // Oct 30 09:00 CDT
	overdue, err = ListOverdueCadences(db, user.ID, Now().In(chicago))
	require.NoError(t, err)
	require.Len(t, overdue, 1)
	require.NotNil(t, overdue[0].Health.NextDue)
	assert.Equal(t, "2026-10-29", overdue[0].Health.NextDue.Format("2006-01-02"))
	assert.Equal(t, 1, overdue[0].Health.OverdueBy)
}

// TestContactRelationships_DerivesDashboardReason pins the "why is this
// contact here" signal behind the dashboard's Stay in Touch cards (issue
// #1761): a contact with a cadence policy reports its due-in/overdue days, a
// policy-less contact still reports how long ago the last qualifying
// interaction was, and a contact with neither gets a zero-value entry rather
// than being absent from the map.
func TestContactRelationships_DerivesDashboardReason(t *testing.T) {
	db, user, _ := setupCadenceServiceTestDB(t)
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	// Alice: 30-day policy, last interaction Jan 1 -> due today.
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&alice).Error)
	seedActivity(t, db, user, alice, models.InteractionTypeCall,
		time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: alice.VCardUID, TargetIntervalDays: 30,
	}).Error)

	// Bob: no policy, but a qualifying interaction 10 days ago.
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&bob).Error)
	seedActivity(t, db, user, bob, models.InteractionTypeMeal,
		time.Date(2026, 1, 21, 10, 0, 0, 0, time.UTC))

	// Carol: nothing recorded at all.
	carol := models.Contact{UserID: user.ID, Firstname: "Carol"}
	require.NoError(t, db.Create(&carol).Error)

	// Dave: 30-day policy, last interaction Dec 15 -> 17 days overdue.
	dave := models.Contact{UserID: user.ID, Firstname: "Dave"}
	require.NoError(t, db.Create(&dave).Error)
	seedActivity(t, db, user, dave, models.InteractionTypeCall,
		time.Date(2025, 12, 15, 10, 0, 0, 0, time.UTC))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: dave.VCardUID, TargetIntervalDays: 30,
	}).Error)

	got, err := ContactRelationships(db, user.ID, []models.Contact{alice, bob, carol, dave}, now)
	require.NoError(t, err)
	require.Len(t, got, 4, "every requested contact must have an entry")

	aliceRel := got[alice.VCardUID]
	assert.True(t, aliceRel.HasCadence)
	require.NotNil(t, aliceRel.DaysSinceLastInteraction)
	assert.Equal(t, 30, *aliceRel.DaysSinceLastInteraction)
	require.NotNil(t, aliceRel.NextDue)
	assert.Equal(t, "2026-01-31", aliceRel.NextDue.Format("2006-01-02"))
	require.NotNil(t, aliceRel.DaysUntilDue)
	assert.Equal(t, 0, *aliceRel.DaysUntilDue, "due today is 0, not overdue")

	bobRel := got[bob.VCardUID]
	assert.False(t, bobRel.HasCadence)
	require.NotNil(t, bobRel.DaysSinceLastInteraction)
	assert.Equal(t, 10, *bobRel.DaysSinceLastInteraction)
	assert.Nil(t, bobRel.NextDue)
	assert.Nil(t, bobRel.DaysUntilDue)

	carolRel := got[carol.VCardUID]
	assert.False(t, carolRel.HasCadence)
	assert.Nil(t, carolRel.LastInteraction)
	assert.Nil(t, carolRel.DaysSinceLastInteraction)
	assert.Nil(t, carolRel.DaysUntilDue)

	daveRel := got[dave.VCardUID]
	assert.True(t, daveRel.HasCadence)
	require.NotNil(t, daveRel.DaysUntilDue)
	assert.Equal(t, -17, *daveRel.DaysUntilDue, "overdue is a negative days-until-due")
}

// TestContactRelationships_ScopesToUser pins that another user's activities
// and policies never feed the caller's relationship signal (CLAUDE.md trap 5).
func TestContactRelationships_ScopesToUser(t *testing.T) {
	db, user, contact := setupCadenceServiceTestDB(t)
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	other := models.User{Username: "other-cadence", Password: "x", Email: "other-cadence@example.com"}
	require.NoError(t, db.Create(&other).Error)

	// The other user's activity is linked (via the join table) to the caller's
	// contact; ownership scoping must still refuse to read it.
	foreignActivity := models.Activity{
		UserID: other.ID, Title: "not yours", Date: now.AddDate(0, 0, -5),
		Type: models.InteractionTypeCall, Contacts: []models.Contact{contact},
	}
	require.NoError(t, db.Create(&foreignActivity).Error)
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: other.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30,
	}).Error)

	got, err := ContactRelationships(db, user.ID, []models.Contact{contact}, now)
	require.NoError(t, err)
	rel := got[contact.VCardUID]
	assert.False(t, rel.HasCadence, "another user's policy must not count")
	assert.Nil(t, rel.DaysSinceLastInteraction, "another user's activity must not count")
}

// TestContactRelationships_PropagatesQueryFailures pins that both bulk reads
// behind the dashboard reason are hard errors, not silently-empty signals: a
// missing policy table or activity table must surface, so the dashboard can
// abort the composite rather than render a wrong "no interactions" subtitle.
func TestContactRelationships_PropagatesQueryFailures(t *testing.T) {
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	t.Run("cadence policies", func(t *testing.T) {
		logtest.AllowWarnings(t, "the path under test logs the missing-table query error")
		db, user, contact := setupCadenceServiceTestDB(t)
		dbtest.HideTable(t, db, "cadence_policies")

		_, err := ContactRelationships(db, user.ID, []models.Contact{contact}, now)
		require.Error(t, err)
		assert.Contains(t, err.Error(), "loading cadence policies")
	})

	t.Run("qualifying interactions", func(t *testing.T) {
		logtest.AllowWarnings(t, "the path under test logs the missing-table query error")
		db, user, contact := setupCadenceServiceTestDB(t)
		dbtest.HideTable(t, db, "activities")

		_, err := ContactRelationships(db, user.ID, []models.Contact{contact}, now)
		require.Error(t, err)
		assert.Contains(t, err.Error(), "loading last qualifying interactions")
	})
}

// TestReviewArchivedContactsExcludedFromCadence pins issue #4081 for the
// cadence surfaces: archived contacts are "out of rotation", so they must not
// appear in the overdue list or trigger cadence.overdue webhooks. The filter is
// read-time only (archiving leaves the policy and its timeline untouched), and
// unarchiving restores visibility.
func TestReviewArchivedContactsExcludedFromCadence(t *testing.T) {
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	seedOverdueContact := func(t *testing.T, db *gorm.DB, user models.User, first string, archived bool) models.Contact {
		t.Helper()
		c := models.Contact{UserID: user.ID, Firstname: first, Archived: archived}
		require.NoError(t, db.Create(&c).Error)
		seedActivity(t, db, user, c, models.InteractionTypeCall,
			time.Date(2025, 12, 15, 10, 0, 0, 0, time.UTC))
		require.NoError(t, db.Create(&models.CadencePolicy{
			UserID: user.ID, EntityID: c.VCardUID, TargetIntervalDays: 30,
		}).Error)
		return c
	}

	t.Run("overdue list excludes archived contact and unarchiving restores visibility", func(t *testing.T) {
		db, user, _ := setupCadenceServiceTestDB(t)
		active := seedOverdueContact(t, db, user, "Active", false)
		archived := seedOverdueContact(t, db, user, "Archived", true)

		overdue, err := ListOverdueCadences(db, user.ID, now)
		require.NoError(t, err)
		require.Len(t, overdue, 1, "only the unarchived contact may be listed as overdue")
		assert.Equal(t, active.VCardUID, overdue[0].Policy.EntityID)
		assert.Equal(t, active.ID, overdue[0].ContactID)

		// Read-time filter: archiving must never delete the policy or timeline.
		var policyCount int64
		require.NoError(t, db.Model(&models.CadencePolicy{}).
			Where("entity_id = ?", archived.VCardUID).Count(&policyCount).Error)
		assert.EqualValues(t, 1, policyCount, "archiving must not delete the cadence policy")

		require.NoError(t, db.Model(&models.Contact{}).
			Where("id = ?", archived.ID).Update("archived", false).Error)

		overdue, err = ListOverdueCadences(db, user.ID, now)
		require.NoError(t, err)
		require.Len(t, overdue, 2, "unarchiving must restore the contact to the overdue list")
		listed := map[string]bool{}
		for _, o := range overdue {
			listed[o.Policy.EntityID] = true
		}
		assert.True(t, listed[active.VCardUID])
		assert.True(t, listed[archived.VCardUID])
	})

	t.Run("scheduled webhook is suppressed for archived contact", func(t *testing.T) {
		db := setupCadenceJobTestDB(t)
		t.Cleanup(WaitForWebhookGoroutines)
		cfg := config.Config{}

		user := models.User{Username: "archived-webhook", Password: "x", Email: "archived-webhook@example.com"}
		require.NoError(t, db.Create(&user).Error)
		archived := models.Contact{UserID: user.ID, Firstname: "Archived", Archived: true}
		require.NoError(t, db.Create(&archived).Error)
		seedOverduePolicy(t, db, user, archived)

		var hits int32
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			atomic.AddInt32(&hits, 1)
			w.WriteHeader(http.StatusOK)
		}))
		defer server.Close()
		require.NoError(t, db.Create(&models.Webhook{
			UserID: user.ID, Name: "vikunja", URL: server.URL,
			Events: []string{"cadence.overdue"}, Secret: "s", IsActive: true,
		}).Error)

		emitted, err := ProcessOverdueCadences(db, cfg)
		require.NoError(t, err)
		WaitForWebhookGoroutines()

		assert.Zero(t, emitted, "an archived contact's overdue policy must not emit a webhook")
		assert.Zero(t, atomic.LoadInt32(&hits))
		var deliveries int64
		require.NoError(t, db.Model(&models.WebhookDelivery{}).Count(&deliveries).Error)
		assert.Zero(t, deliveries)
		var policyCount int64
		require.NoError(t, db.Model(&models.CadencePolicy{}).
			Where("entity_id = ?", archived.VCardUID).Count(&policyCount).Error)
		assert.EqualValues(t, 1, policyCount, "the archived policy must remain in the database")
	})

	t.Run("scheduled webhook is emitted after unarchiving", func(t *testing.T) {
		db := setupCadenceJobTestDB(t)
		t.Cleanup(WaitForWebhookGoroutines)
		cfg := config.Config{}

		user := models.User{Username: "unarchived-webhook", Password: "x", Email: "unarchived-webhook@example.com"}
		require.NoError(t, db.Create(&user).Error)
		contact := models.Contact{UserID: user.ID, Firstname: "Restored", Archived: true}
		require.NoError(t, db.Create(&contact).Error)
		seedOverduePolicy(t, db, user, contact)
		require.NoError(t, db.Model(&models.Contact{}).
			Where("id = ?", contact.ID).Update("archived", false).Error)

		var hits int32
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			atomic.AddInt32(&hits, 1)
			w.WriteHeader(http.StatusOK)
		}))
		defer server.Close()
		require.NoError(t, db.Create(&models.Webhook{
			UserID: user.ID, Name: "vikunja", URL: server.URL,
			Events: []string{"cadence.overdue"}, Secret: "s", IsActive: true,
		}).Error)

		emitted, err := ProcessOverdueCadences(db, cfg)
		require.NoError(t, err)
		WaitForWebhookGoroutines()

		assert.Equal(t, 1, emitted, "unarchiving must restore cadence.overdue webhook emission")
		assert.Equal(t, int32(1), atomic.LoadInt32(&hits))
	})

}

// TestListOverdueCadences_ExcludesSelfContact is the issue #1793 regression:
// a policy on the auto-created self contact is the user's own relationship
// with themselves, not something to be nudged about.
func TestListOverdueCadences_ExcludesSelfContact(t *testing.T) {
	db, user, self := setupCadenceServiceTestDB(t)
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	require.NoError(t, db.Model(&user).Update("self_contact_vcard_uid", self.VCardUID).Error)
	seedActivity(t, db, user, self, models.InteractionTypeCall,
		time.Date(2025, 12, 15, 10, 0, 0, 0, time.UTC))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: self.VCardUID, TargetIntervalDays: 30,
	}).Error)

	other := models.Contact{UserID: user.ID, Firstname: "Other"}
	require.NoError(t, db.Create(&other).Error)
	seedActivity(t, db, user, other, models.InteractionTypeCall,
		time.Date(2025, 12, 15, 10, 0, 0, 0, time.UTC))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: other.VCardUID, TargetIntervalDays: 30,
	}).Error)

	overdue, err := ListOverdueCadences(db, user.ID, now)
	require.NoError(t, err)
	require.Len(t, overdue, 1, "the self contact's overdue policy must not be listed")
	assert.Equal(t, other.VCardUID, overdue[0].Policy.EntityID)
	assert.Equal(t, "Other", overdue[0].ContactName)
}
