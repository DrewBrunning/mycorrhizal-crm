package services

import (
	"context"
	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// reminderTestNow pins the reminder job and job-lock tests off the wall clock.
var reminderTestNow = time.Date(2030, time.June, 15, 12, 0, 0, 0, time.UTC)

// sendRemindersT runs SendReminders and returns the successful-send count — a
// thin wrapper keeping the many call sites one-liners after SendReminders grew
// a count return (issue #391).
//
// It deliberately does NOT assert err == nil. Since #391 SendReminders returns
// an aggregate error whenever *any* channel send fails, and the channel tests
// below drive real fake HTTP servers whose delivery can transiently hiccup
// under CI's parallel `-race` load. Those tests assert on the outcome that
// actually matters — the NotificationDelivery row's status, the fake server's
// hit count — which still fails loudly on a real regression; a genuine
// all-channels-broken bug fails those same assertions. The error-propagation
// contract itself is covered by sendRemindersExpectErrT and the
// SendRemindersWithRateLimit / job_runs tests.
func sendRemindersT(t *testing.T, db *gorm.DB, cfg config.Config) int {
	t.Helper()
	n, err := SendReminders(db, cfg)
	if err != nil {
		t.Logf("SendReminders returned a non-fatal error (outcome assertions below still apply): %v", err)
	}
	return n
}

// sendRemindersExpectErrT runs SendReminders expecting at least one channel
// send to fail (isolation / SSRF-block tests): the aggregate error must now
// propagate (issue #391) rather than vanish.
func sendRemindersExpectErrT(t *testing.T, db *gorm.DB, cfg config.Config) {
	t.Helper()
	_, err := SendReminders(db, cfg)
	require.Error(t, err, "a channel send failure must surface as an aggregate error")
}

// setupRouter returns a fresh copy of the real migrated schema (dbtest.New,
// CLAUDE.md backend trap #1 -- never AutoMigrate) and a router that injects it.
func setupRouter(t testing.TB) (*gorm.DB, *gin.Engine) {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)

	db := dbtest.New(t)

	router := gin.Default()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Next()
	})

	return db, router
}

// seedTestUser inserts one user and returns it. Import/parse tests used to
// fetch a user that setupRouter never seeds; the discarded error left the id
// at 0 and the test passed against the wrong user (issue #3478).
func seedTestUser(t *testing.T, db *gorm.DB) models.User {
	t.Helper()
	user := models.User{Username: "test-user", Password: "password123!A", Email: "test-user@example.com"}
	require.NoError(t, db.Create(&user).Error)
	return user
}

// TestAddMonths tests the month addition helper for edge cases
func TestAddMonths(t *testing.T) {
	tests := []struct {
		name     string
		start    time.Time
		months   int
		expected time.Time
	}{
		{
			name:     "Jan 31 + 1 month = Feb 28 (non-leap year)",
			start:    time.Date(2023, 1, 31, 12, 0, 0, 0, time.UTC),
			months:   1,
			expected: time.Date(2023, 2, 28, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Jan 31 + 1 month = Feb 29 (leap year)",
			start:    time.Date(2024, 1, 31, 12, 0, 0, 0, time.UTC),
			months:   1,
			expected: time.Date(2024, 2, 29, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Jan 30 + 1 month = Feb 28 (non-leap year)",
			start:    time.Date(2023, 1, 30, 12, 0, 0, 0, time.UTC),
			months:   1,
			expected: time.Date(2023, 2, 28, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Jan 29 + 1 month = Feb 28 (non-leap year)",
			start:    time.Date(2023, 1, 29, 12, 0, 0, 0, time.UTC),
			months:   1,
			expected: time.Date(2023, 2, 28, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Jan 28 + 1 month = Feb 28 (no clamping needed)",
			start:    time.Date(2023, 1, 28, 12, 0, 0, 0, time.UTC),
			months:   1,
			expected: time.Date(2023, 2, 28, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Jan 15 + 1 month = Feb 15 (normal case)",
			start:    time.Date(2023, 1, 15, 12, 0, 0, 0, time.UTC),
			months:   1,
			expected: time.Date(2023, 2, 15, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Mar 31 + 1 month = Apr 30",
			start:    time.Date(2023, 3, 31, 12, 0, 0, 0, time.UTC),
			months:   1,
			expected: time.Date(2023, 4, 30, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Aug 31 + 3 months (quarterly) = Nov 30",
			start:    time.Date(2023, 8, 31, 12, 0, 0, 0, time.UTC),
			months:   3,
			expected: time.Date(2023, 11, 30, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Aug 31 + 6 months = Feb 28",
			start:    time.Date(2023, 8, 31, 12, 0, 0, 0, time.UTC),
			months:   6,
			expected: time.Date(2024, 2, 29, 12, 0, 0, 0, time.UTC), // 2024 is a leap year
		},
		{
			name:     "Dec 31 + 1 month = Jan 31 (year rollover)",
			start:    time.Date(2023, 12, 31, 12, 0, 0, 0, time.UTC),
			months:   1,
			expected: time.Date(2024, 1, 31, 12, 0, 0, 0, time.UTC),
		},
	}

	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			result := addMonths(tt.start, tt.months)
			assert.Equal(t, tt.expected, result, "Expected %v but got %v", tt.expected, result)
		})
	}
}

// TestAddYears tests the year addition helper for edge cases
func TestAddYears(t *testing.T) {
	tests := []struct {
		name     string
		start    time.Time
		years    int
		expected time.Time
	}{
		{
			name:     "Feb 29 2024 + 1 year = Mar 1 2025 (leap to non-leap advances to Mar 1)",
			start:    time.Date(2024, 2, 29, 12, 0, 0, 0, time.UTC),
			years:    1,
			expected: time.Date(2025, 3, 1, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Feb 28 2023 + 1 year = Feb 28 2024 (normal case)",
			start:    time.Date(2023, 2, 28, 12, 0, 0, 0, time.UTC),
			years:    1,
			expected: time.Date(2024, 2, 28, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Feb 29 2024 + 4 years = Feb 29 2028 (leap to leap)",
			start:    time.Date(2024, 2, 29, 12, 0, 0, 0, time.UTC),
			years:    4,
			expected: time.Date(2028, 2, 29, 12, 0, 0, 0, time.UTC),
		},
		{
			name:     "Jan 15 2023 + 1 year = Jan 15 2024 (normal case)",
			start:    time.Date(2023, 1, 15, 12, 0, 0, 0, time.UTC),
			years:    1,
			expected: time.Date(2024, 1, 15, 12, 0, 0, 0, time.UTC),
		},
	}

	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			result := addYears(tt.start, tt.years)
			assert.Equal(t, tt.expected, result, "Expected %v but got %v", tt.expected, result)
		})
	}
}

// TestCalculateNextReminderTimeMonthlyEdgeCases tests monthly recurrence edge cases
func TestCalculateNextReminderTimeMonthlyEdgeCases(t *testing.T) {
	reoccurFalse := false

	tests := []struct {
		name     string
		reminder models.Reminder
		expected time.Time
	}{
		{
			name: "Monthly from Jan 31 should go to Feb 28",
			reminder: models.Reminder{
				RemindAt:              time.Date(2023, 1, 31, 12, 0, 0, 0, time.UTC),
				Recurrence:            "monthly",
				ReoccurFromCompletion: &reoccurFalse,
			},
			expected: time.Date(2023, 2, 28, 0, 0, 0, 0, time.UTC),
		},
		{
			name: "Monthly from Mar 31 should go to Apr 30",
			reminder: models.Reminder{
				RemindAt:              time.Date(2023, 3, 31, 12, 0, 0, 0, time.UTC),
				Recurrence:            "monthly",
				ReoccurFromCompletion: &reoccurFalse,
			},
			expected: time.Date(2023, 4, 30, 0, 0, 0, 0, time.UTC),
		},
		{
			name: "Quarterly from Aug 31 should go to Nov 30",
			reminder: models.Reminder{
				RemindAt:              time.Date(2023, 8, 31, 12, 0, 0, 0, time.UTC),
				Recurrence:            "quarterly",
				ReoccurFromCompletion: &reoccurFalse,
			},
			expected: time.Date(2023, 11, 30, 0, 0, 0, 0, time.UTC),
		},
		{
			name: "Yearly from Feb 29 leap year advances to Mar 1 in non-leap year",
			reminder: models.Reminder{
				RemindAt:              time.Date(2024, 2, 29, 12, 0, 0, 0, time.UTC),
				Recurrence:            "yearly",
				ReoccurFromCompletion: &reoccurFalse,
			},
			expected: time.Date(2025, 3, 1, 0, 0, 0, 0, time.UTC),
		},
	}

	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			result := CalculateNextReminderTime(tt.reminder, time.UTC)
			assert.Equal(t, tt.expected, result, "Expected %v but got %v", tt.expected, result)
		})
	}
}

// TestCalculateNextReminderTimeUTCConsistency tests that times are handled in UTC
func TestCalculateNextReminderTimeUTCConsistency(t *testing.T) {
	reoccurFalse := false

	// Create a reminder with a non-UTC timezone
	pst, _ := time.LoadLocation("America/Los_Angeles")
	remindAt := time.Date(2023, 1, 15, 9, 0, 0, 0, pst)

	reminder := models.Reminder{
		RemindAt:              remindAt,
		Recurrence:            "weekly",
		ReoccurFromCompletion: &reoccurFalse,
	}

	result := CalculateNextReminderTime(reminder, time.UTC)

	// Result should be in UTC
	assert.Equal(t, time.UTC, result.Location(), "Result should be in UTC")

	// Seven days after the stored UTC calendar day, at 00:00 UTC (issue #4454)
	assert.Equal(t, time.Date(2023, 1, 22, 0, 0, 0, 0, time.UTC), result)
}

// TestReviewCalculateNextReminderUsesReminderZone pins issue #4082: a
// completion-anchored recurrence takes its "today" calendar day from the
// deployment's reminder zone (ADR 0015 Rule 4) while still storing the result
// at 00:00 UTC. The table is the issue's BDD example set, including the
// UTC-boundary disagreements in both directions, the DST change, and
// month-end/leap-day clamping in a non-UTC zone.
func TestReviewCalculateNextReminderUsesReminderZone(t *testing.T) {
	fromCompletion := true
	weekly := func(remindAt time.Time) models.Reminder {
		return models.Reminder{
			RemindAt:              remindAt,
			Recurrence:            "weekly",
			ReoccurFromCompletion: &fromCompletion,
		}
	}

	cases := []struct {
		name string
		zone string
		now  time.Time
		due  time.Time
		want time.Time
	}{
		{
			name: "Asia/Tokyo at 16:00Z is already the next local day",
			zone: "Asia/Tokyo",
			now:  time.Date(2026, 8, 7, 16, 0, 0, 0, time.UTC),
			due:  time.Date(2026, 8, 7, 0, 0, 0, 0, time.UTC),
			want: time.Date(2026, 8, 15, 0, 0, 0, 0, time.UTC),
		},
		{
			name: "America/Chicago at 02:00Z is still the previous local day (due 7th)",
			zone: "America/Chicago",
			now:  time.Date(2026, 8, 8, 2, 0, 0, 0, time.UTC),
			due:  time.Date(2026, 8, 7, 0, 0, 0, 0, time.UTC),
			want: time.Date(2026, 8, 14, 0, 0, 0, 0, time.UTC),
		},
		{
			name: "America/Chicago keeps the stored due day 8th after local today 7th",
			zone: "America/Chicago",
			now:  time.Date(2026, 8, 8, 2, 0, 0, 0, time.UTC),
			due:  time.Date(2026, 8, 8, 0, 0, 0, 0, time.UTC),
			want: time.Date(2026, 8, 15, 0, 0, 0, 0, time.UTC),
		},
		{
			name: "UTC uses the UTC calendar day",
			zone: "UTC",
			now:  time.Date(2026, 8, 7, 16, 0, 0, 0, time.UTC),
			due:  time.Date(2026, 8, 7, 0, 0, 0, 0, time.UTC),
			want: time.Date(2026, 8, 14, 0, 0, 0, 0, time.UTC),
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			useFakeClock(t, tc.now)
			loc, err := time.LoadLocation(tc.zone)
			require.NoError(t, err)
			got := CalculateNextReminderTime(weekly(tc.due), loc)
			assert.Equal(t, tc.want, got)
			assert.Equal(t, time.UTC, got.Location(), "day-granular reminders are stored at 00:00 UTC")
		})
	}

	t.Run("DST change does not shift the day", func(t *testing.T) {
		useFakeClock(t, time.Date(2026, 11, 1, 12, 0, 0, 0, time.UTC))
		loc, err := time.LoadLocation("America/New_York")
		require.NoError(t, err)
		got := CalculateNextReminderTime(weekly(time.Date(2026, 11, 1, 0, 0, 0, 0, time.UTC)), loc)
		assert.Equal(t, time.Date(2026, 11, 8, 0, 0, 0, 0, time.UTC), got)
	})

	t.Run("nil location falls back to UTC", func(t *testing.T) {
		useFakeClock(t, time.Date(2026, 8, 7, 16, 0, 0, 0, time.UTC))
		got := CalculateNextReminderTime(weekly(time.Date(2026, 8, 7, 0, 0, 0, 0, time.UTC)), nil)
		assert.Equal(t, time.Date(2026, 8, 14, 0, 0, 0, 0, time.UTC), got)
	})

	t.Run("schedule-anchored recurrence ignores the reminder zone", func(t *testing.T) {
		useFakeClock(t, time.Date(2026, 8, 7, 16, 0, 0, 0, time.UTC))
		loc, err := time.LoadLocation("Asia/Tokyo")
		require.NoError(t, err)
		reoccurFalse := false
		reminder := models.Reminder{
			RemindAt:              time.Date(2026, 8, 7, 0, 0, 0, 0, time.UTC),
			Recurrence:            "weekly",
			ReoccurFromCompletion: &reoccurFalse,
		}
		got := CalculateNextReminderTime(reminder, loc)
		assert.Equal(t, time.Date(2026, 8, 14, 0, 0, 0, 0, time.UTC), got)
	})

	t.Run("month-end and leap-day clamping in a non-UTC zone", func(t *testing.T) {
		chicago, err := time.LoadLocation("America/Chicago")
		require.NoError(t, err)
		clampingCases := []struct {
			name       string
			now        time.Time
			due        time.Time
			recurrence string
			want       time.Time
		}{
			{
				name:       "monthly from Jan 31 clamps to Feb 28 in a non-leap year",
				now:        time.Date(2026, 2, 1, 2, 0, 0, 0, time.UTC), // Jan 31 20:00 CST
				due:        time.Date(2026, 1, 31, 0, 0, 0, 0, time.UTC),
				recurrence: "monthly",
				want:       time.Date(2026, 2, 28, 0, 0, 0, 0, time.UTC),
			},
			{
				name:       "monthly from Jan 31 clamps to Feb 29 in a leap year",
				now:        time.Date(2028, 2, 1, 2, 0, 0, 0, time.UTC), // Jan 31 20:00 CST
				due:        time.Date(2028, 1, 31, 0, 0, 0, 0, time.UTC),
				recurrence: "monthly",
				want:       time.Date(2028, 2, 29, 0, 0, 0, 0, time.UTC),
			},
			{
				name:       "yearly from Feb 29 advances to Mar 1 in a non-leap year",
				now:        time.Date(2028, 3, 1, 2, 0, 0, 0, time.UTC), // Feb 29 20:00 CST
				due:        time.Date(2028, 2, 29, 0, 0, 0, 0, time.UTC),
				recurrence: "yearly",
				want:       time.Date(2029, 3, 1, 0, 0, 0, 0, time.UTC),
			},
		}
		for _, tc := range clampingCases {
			t.Run(tc.name, func(t *testing.T) {
				useFakeClock(t, tc.now)
				reminder := models.Reminder{
					RemindAt:              tc.due,
					Recurrence:            tc.recurrence,
					ReoccurFromCompletion: &fromCompletion,
				}
				got := CalculateNextReminderTime(reminder, chicago)
				assert.Equal(t, tc.want, got)
			})
		}
	})
}

// TestCalculateNextReminderTime_ReturnsUTCMidnight pins issue #4454: whatever
// time of day or offset the stored remind_at carries, every recurring result is
// exactly 00:00 UTC, counted from the stored value's UTC calendar day, for both
// completion-anchored (still in the future) and schedule-anchored reminders.
func TestCalculateNextReminderTime_ReturnsUTCMidnight(t *testing.T) {
	useFakeClock(t, time.Date(2026, 1, 10, 12, 0, 0, 0, time.UTC))
	newYork, err := time.LoadLocation("America/New_York")
	require.NoError(t, err)
	utcDay := func(y int, m time.Month, d int) time.Time { return time.Date(y, m, d, 0, 0, 0, 0, time.UTC) }

	inputs := []struct {
		name     string
		remindAt time.Time
		want     map[string]time.Time
	}{
		{
			// 2026-03-01T14:00Z: the UTC day is 1 March.
			name:     "+10:00 midnight",
			remindAt: time.Date(2026, 3, 2, 0, 0, 0, 0, time.FixedZone("", 10*3600)),
			want: map[string]time.Time{
				"weekly": utcDay(2026, 3, 8), "monthly": utcDay(2026, 4, 1), "quarterly": utcDay(2026, 6, 1),
				"six-months": utcDay(2026, 9, 1), "yearly": utcDay(2027, 3, 1),
			},
		},
		{
			// 2026-03-02T05:00Z: every step but yearly crosses the 8 March DST change.
			name:     "New York midnight across a DST change",
			remindAt: time.Date(2026, 3, 2, 0, 0, 0, 0, newYork),
			want: map[string]time.Time{
				"weekly": utcDay(2026, 3, 9), "monthly": utcDay(2026, 4, 2), "quarterly": utcDay(2026, 6, 2),
				"six-months": utcDay(2026, 9, 2), "yearly": utcDay(2027, 3, 2),
			},
		},
		{
			// 2026-02-01T04:30Z: the UTC day is 1 February, so nothing clamps.
			name:     "-05:00 late evening on a month end",
			remindAt: time.Date(2026, 1, 31, 23, 30, 0, 0, time.FixedZone("", -5*3600)),
			want: map[string]time.Time{
				"weekly": utcDay(2026, 2, 8), "monthly": utcDay(2026, 3, 1), "quarterly": utcDay(2026, 5, 1),
				"six-months": utcDay(2026, 8, 1), "yearly": utcDay(2027, 2, 1),
			},
		},
		{
			// Already correct before the fix; must not change.
			name:     "UTC midnight",
			remindAt: utcDay(2026, 3, 2),
			want: map[string]time.Time{
				"weekly": utcDay(2026, 3, 9), "monthly": utcDay(2026, 4, 2), "quarterly": utcDay(2026, 6, 2),
				"six-months": utcDay(2026, 9, 2), "yearly": utcDay(2027, 3, 2),
			},
		},
	}
	fromCompletion, fromSchedule := true, false
	anchors := []struct {
		name string
		flag *bool
	}{
		{"completion by default", nil},
		{"completion", &fromCompletion},
		{"schedule", &fromSchedule},
	}
	for _, in := range inputs {
		for _, anchor := range anchors {
			for _, recurrence := range []string{"weekly", "monthly", "quarterly", "six-months", "yearly"} {
				t.Run(in.name+"/"+anchor.name+"/"+recurrence, func(t *testing.T) {
					got := CalculateNextReminderTime(models.Reminder{
						RemindAt:              in.remindAt,
						Recurrence:            recurrence,
						ReoccurFromCompletion: anchor.flag,
					}, time.UTC)
					assert.Equal(t, in.want[recurrence], got)
				})
			}
		}
	}
}

// TestCalculateNextReminderTime_LifeEventAndOccasionKeepLocalHour pins the
// exception in issue #4454: life-event and occasion reminders are 09:00 instants
// in the reminder zone, not days at 00:00 UTC. Rescheduling them keeps that
// instant as the base and writes it in the reminder zone (the digest compares
// remind_at as text), so next year's one comes due on the event's own local
// date and not the day before.
func TestCalculateNextReminderTime_LifeEventAndOccasionKeepLocalHour(t *testing.T) {
	sourceID := "0b9f7a52-5d43-4c1e-9a3f-2f4f6a1c9d10"
	links := []struct {
		name                string
		lifeEvent, occasion *string
	}{
		{name: "life event", lifeEvent: &sourceID},
		{name: "occasion", occasion: &sourceID},
	}
	fromSchedule := false

	for _, zone := range []string{"Pacific/Auckland", "America/Chicago"} {
		for _, link := range links {
			for _, anchor := range []*bool{nil, &fromSchedule} {
				name := zone + "/" + link.name + "/completion"
				if anchor != nil {
					name = zone + "/" + link.name + "/schedule"
				}
				t.Run(name, func(t *testing.T) {
					loc, err := time.LoadLocation(zone)
					require.NoError(t, err)
					useFakeClock(t, time.Date(2026, 3, 10, 12, 0, 0, 0, loc))
					db, _ := setupRouter(t)
					user := models.User{Username: "event-hour", Password: "password123", Email: "eventhour@example.com"}
					require.NoError(t, db.Create(&user).Error)
					contact := models.Contact{UserID: user.ID, Firstname: "Event", Lastname: "Hour"}
					require.NoError(t, db.Create(&contact).Error)
					byMail := true
					reminder := models.Reminder{
						UserID: user.ID, ContactID: &contact.ID, Message: "anniversary", ByMail: &byMail,
						RemindAt: time.Date(2026, 3, 14, 9, 0, 0, 0, loc), Recurrence: "yearly",
						ReoccurFromCompletion: anchor,
						LifeEventID:           link.lifeEvent, OccasionObligationID: link.occasion,
					}

					// Completed four days early.
					reminder.RemindAt = CalculateNextReminderTime(reminder, loc)
					require.NoError(t, db.Create(&reminder).Error)

					var sent []string
					originalSender := sendReminderEmailFn
					sendReminderEmailFn = func(_ context.Context, _ models.User, reminders []models.Reminder, _ config.Config, _ *gorm.DB) error {
						for _, r := range reminders {
							sent = append(sent, r.Message)
						}
						return nil
					}
					defer func() { sendReminderEmailFn = originalSender }()
					cfg := config.Config{UseResend: true, ResendAPIKey: "k", ResendFromEmail: "n@example.com", ReminderTime: "06:00", ReminderTimezone: zone}

					_, err = sendRemindersAt(db, cfg, time.Date(2027, 3, 13, 6, 0, 0, 0, loc))
					require.NoError(t, err)
					assert.Empty(t, sent, "not due the day before the event")
					assert.Equal(t, "2027-03-14", reminder.RemindAt.In(loc).Format(time.DateOnly), "local date of next occurrence")

					sent = nil
					_, err = sendRemindersAt(db, cfg, time.Date(2027, 3, 14, 6, 0, 0, 0, loc))
					require.NoError(t, err)
					assert.Equal(t, []string{"anniversary"}, sent, "due on the event's local date")
				})
			}
		}
	}
}

// A linked reminder the user has edited is a day at 00:00 UTC like any other,
// so rescheduling must not shift it into the reminder zone (west of UTC that
// would be the previous day).
func TestCalculateNextReminderTime_EditedLifeEventReminderStaysUTCDay(t *testing.T) {
	loc, err := time.LoadLocation("America/Chicago")
	require.NoError(t, err)
	useFakeClock(t, time.Date(2026, 3, 10, 12, 0, 0, 0, time.UTC))
	sourceID := "0b9f7a52-5d43-4c1e-9a3f-2f4f6a1c9d10"

	got := CalculateNextReminderTime(models.Reminder{
		RemindAt: time.Date(2026, 3, 14, 0, 0, 0, 0, time.UTC), Recurrence: "yearly", LifeEventID: &sourceID,
	}, loc)

	assert.Equal(t, time.Date(2027, 3, 14, 0, 0, 0, 0, time.UTC), got)
}

func TestSendReminders(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	user := models.User{Username: "reminder-user", Password: "password123", Email: "owner@example.com"}
	if err := db.Create(&user).Error; err != nil {
		t.Fatal(err)
	}

	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Jane",
		Lastname:  "Doe",
	}
	db.Create(&contact)

	// Create test reminder which should be sent
	reoccurFalse := false
	byMailTrue := true
	reminder := models.Reminder{
		UserID:                user.ID,
		ContactID:             &contact.ID,
		Message:               "Test reminder",
		ByMail:                &byMailTrue,
		RemindAt:              reminderTestNow.Add(-1 * time.Hour), // already due today
		Recurrence:            "once",
		ReoccurFromCompletion: &reoccurFalse,
	}

	db.Create(&reminder)

	var (
		calledUser      models.User
		calledReminders []models.Reminder
		callCount       int
	)

	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
		calledUser = u
		calledReminders = reminders
		callCount++
		return nil
	}
	defer func() {
		sendReminderEmailFn = originalSender
	}()

	config := config.Config{
		UseResend:       true,
		ResendAPIKey:    "test_api_key",
		ResendFromEmail: "noreply@example.com",
		ReminderTime:    "12:00",
	}

	_, err := SendReminders(db, config)
	assert.NoError(t, err)

	assert.Equal(t, 1, callCount)
	assert.Equal(t, user.ID, calledUser.ID)
	if assert.Len(t, calledReminders, 1) {
		assert.Equal(t, reminder.ID, calledReminders[0].ID)
	}

	// After sending email, reminder should still exist but marked as email_sent=true
	var updatedReminder models.Reminder
	result := db.First(&updatedReminder, reminder.ID)
	assert.NoError(t, result.Error)
	assert.True(t, updatedReminder.EmailSent, "EmailSent should be true after email is sent")
	assert.NotNil(t, updatedReminder.LastSent, "LastSent should be set after email is sent")
}

// TestSendReminders_ExcludesCompletedAndAlreadySentReminders pins down SendReminders'
// eligibility filter (`completed = false AND email_sent = false`) had never
// been exercised with an already-completed or already-sent reminder sitting
// alongside a genuinely eligible one — only ever tested against reminders
// already in the eligible state. A broken filter here means silent
// re-spamming (already-sent reminders re-emailed) or silent starvation
// (eligible reminders wrongly excluded), neither of which shows up in normal
// monitoring.
func TestSendReminders_ExcludesCompletedAndAlreadySentReminders(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	user := models.User{Username: "reminder-filter-user", Password: "password123", Email: "owner2@example.com"}
	require.NoError(t, db.Create(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "Jane", Lastname: "Doe"}
	require.NoError(t, db.Create(&contact).Error)

	reoccurFalse := false
	byMailTrue := true
	makeReminder := func(message string, completed, emailSent bool) models.Reminder {
		r := models.Reminder{
			UserID:                user.ID,
			ContactID:             &contact.ID,
			Message:               message,
			ByMail:                &byMailTrue,
			RemindAt:              reminderTestNow.Add(-1 * time.Hour),
			Recurrence:            "once",
			ReoccurFromCompletion: &reoccurFalse,
			Completed:             completed,
			EmailSent:             emailSent,
		}
		require.NoError(t, db.Create(&r).Error)
		return r
	}

	eligible := makeReminder("eligible", false, false)
	alreadyCompleted := makeReminder("already completed", true, false)
	alreadySent := makeReminder("already sent", false, true)

	var calledReminders []models.Reminder
	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
		calledReminders = reminders
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{UseResend: true, ResendAPIKey: "test_api_key", ResendFromEmail: "noreply@example.com", ReminderTime: "12:00"}
	sendRemindersT(t, db, cfg)

	if assert.Len(t, calledReminders, 1, "only the genuinely eligible reminder must be picked up") {
		assert.Equal(t, eligible.ID, calledReminders[0].ID)
	}

	var stillCompleted models.Reminder
	require.NoError(t, db.First(&stillCompleted, alreadyCompleted.ID).Error)
	assert.False(t, stillCompleted.EmailSent, "an already-completed reminder must not be touched by the send pass")

	var stillSent models.Reminder
	require.NoError(t, db.First(&stillSent, alreadySent.ID).Error)
	assert.False(t, stillSent.Completed, "an already-sent reminder must not be marked completed by the send pass")
}

func TestSendRemindersWithRateLimit_FirstRun(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	// Set a short interval for testing
	originalInterval := ReminderMinInterval
	ReminderMinInterval = 100 * time.Millisecond
	defer func() { ReminderMinInterval = originalInterval }()

	user := models.User{Username: "rate-limit-user", Password: "password123", Email: "ratelimit@example.com"}
	db.Create(&user)

	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Rate",
		Lastname:  "Limit",
	}
	db.Create(&contact)

	byMailTrue := true
	reminder := models.Reminder{
		UserID:     user.ID,
		ContactID:  &contact.ID,
		Message:    "Rate limit test",
		ByMail:     &byMailTrue,
		RemindAt:   reminderTestNow.Add(-1 * time.Hour),
		Recurrence: "weekly",
	}
	db.Create(&reminder)

	callCount := 0
	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
		callCount++
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{
		UseResend:       true,
		ResendAPIKey:    "test_api_key",
		ResendFromEmail: "noreply@example.com",
		ReminderTime:    "12:00",
	}

	// First run should execute
	_, err := SendRemindersWithRateLimit(db, cfg)
	assert.NoError(t, err)
	assert.Equal(t, 1, callCount, "First run should send reminders")

	// Verify job execution was recorded
	var job models.JobExecution
	err = db.Where("job_name = ?", models.JobNameDailyReminders).First(&job).Error
	assert.NoError(t, err)
	assert.NotZero(t, job.LastRunAt)
}

func TestSendRemindersWithRateLimit_RateLimited(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	// Set a long interval to ensure rate limiting
	originalInterval := ReminderMinInterval
	ReminderMinInterval = 1 * time.Hour
	defer func() { ReminderMinInterval = originalInterval }()

	user := models.User{Username: "rate-limit-user2", Password: "password123", Email: "ratelimit2@example.com"}
	db.Create(&user)

	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Rate2",
		Lastname:  "Limit2",
	}
	db.Create(&contact)

	byMailTrue := true
	reminder := models.Reminder{
		UserID:     user.ID,
		ContactID:  &contact.ID,
		Message:    "Rate limit test 2",
		ByMail:     &byMailTrue,
		RemindAt:   reminderTestNow.Add(-1 * time.Hour),
		Recurrence: "weekly",
	}
	db.Create(&reminder)

	callCount := 0
	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
		callCount++
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{
		UseResend:       true,
		ResendAPIKey:    "test_api_key",
		ResendFromEmail: "noreply@example.com",
		ReminderTime:    "12:00",
	}

	// First run should execute
	_, err := SendRemindersWithRateLimit(db, cfg)
	assert.NoError(t, err)
	assert.Equal(t, 1, callCount, "First run should send reminders")

	// Second run immediately after should be rate limited
	_, err = SendRemindersWithRateLimit(db, cfg)
	assert.ErrorIs(t, err, ErrJobSkipped, "a rate-limited run is reported as skipped (issue #391)")
	assert.Equal(t, 1, callCount, "Second run should be rate limited - no additional sends")
}

func TestSendRemindersWithRateLimit_AllowsAfterInterval(t *testing.T) {
	clk := useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	// Set a very short interval, driven by a fake clock (issue #1494) so the
	// test advances time instead of sleeping.
	originalInterval := ReminderMinInterval
	ReminderMinInterval = 50 * time.Millisecond
	defer func() { ReminderMinInterval = originalInterval }()

	user := models.User{Username: "rate-limit-user3", Password: "password123", Email: "ratelimit3@example.com"}
	db.Create(&user)

	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Rate3",
		Lastname:  "Limit3",
	}
	db.Create(&contact)

	byMailTrue := true
	reminder := models.Reminder{
		UserID:     user.ID,
		ContactID:  &contact.ID,
		Message:    "Rate limit test 3",
		ByMail:     &byMailTrue,
		RemindAt:   reminderTestNow.Add(-1 * time.Hour),
		Recurrence: "weekly",
	}
	db.Create(&reminder)

	callCount := 0
	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
		callCount++
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{
		UseResend:       true,
		ResendAPIKey:    "test_api_key",
		ResendFromEmail: "noreply@example.com",
		ReminderTime:    "12:00",
	}

	// First run
	_, err := SendRemindersWithRateLimit(db, cfg)
	assert.NoError(t, err)
	assert.Equal(t, 1, callCount)

	// Record initial last run time
	var job models.JobExecution
	require.NoError(t, db.Where("job_name = ?", models.JobNameDailyReminders).First(&job).Error)
	firstRunTime := job.LastRunAt

	// Let the interval pass
	clk.Advance(100 * time.Millisecond)

	// Create another reminder that's due now (since the first one was updated)
	reminder2 := models.Reminder{
		UserID:     user.ID,
		ContactID:  &contact.ID,
		Message:    "Rate limit test 3 - second",
		ByMail:     &byMailTrue,
		RemindAt:   reminderTestNow.Add(-1 * time.Hour),
		Recurrence: "weekly",
	}
	db.Create(&reminder2)

	// Should now be allowed to run again
	_, err = SendRemindersWithRateLimit(db, cfg)
	assert.NoError(t, err)
	assert.Equal(t, 2, callCount, "Should allow run after interval passes")

	// Verify last run time was updated
	require.NoError(t, db.Where("job_name = ?", models.JobNameDailyReminders).First(&job).Error)
	assert.True(t, job.LastRunAt.After(firstRunTime), "LastRunAt should be updated after second run")
}

// TestAcquireJobLock_LockedByAnotherInstance covers the branch where a
// different instance currently holds a fresh (non-stale) lock: acquisition
// must fail and leave the lock untouched.
func TestAcquireJobLock_LockedByAnotherInstance(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	now := reminderTestNow
	lockedAt := now.Add(-1 * time.Minute) // fresh, well within the 5-minute stale timeout
	job := models.JobExecution{
		JobName:   models.JobNameDailyReminders,
		LastRunAt: now.Add(-2 * time.Hour), // old enough to clear the min-interval check
		LockedAt:  &lockedAt,
		LockedBy:  "some-other-instance-12345",
	}
	require.NoError(t, db.Create(&job).Error)

	acquired, err := acquireJobLockT(t, db, models.JobNameDailyReminders, 1*time.Hour)
	assert.NoError(t, err)
	assert.False(t, acquired, "should not acquire a lock currently held by another instance")

	var reloaded models.JobExecution
	require.NoError(t, db.Where("job_name = ?", models.JobNameDailyReminders).First(&reloaded).Error)
	assert.Equal(t, "some-other-instance-12345", reloaded.LockedBy, "lock owner should be unchanged")
}

// TestAcquireJobLock_TakesOverStaleLock covers the branch where another
// instance's lock is older than the 5-minute staleness timeout: acquisition
// must succeed and take over the lock.
func TestAcquireJobLock_TakesOverStaleLock(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	now := reminderTestNow
	lockedAt := now.Add(-10 * time.Minute) // past the 5-minute stale timeout
	job := models.JobExecution{
		JobName:   models.JobNameDailyReminders,
		LastRunAt: now.Add(-2 * time.Hour),
		LockedAt:  &lockedAt,
		LockedBy:  "crashed-instance-99999",
	}
	require.NoError(t, db.Create(&job).Error)

	acquired, err := acquireJobLockT(t, db, models.JobNameDailyReminders, 1*time.Hour)
	assert.NoError(t, err)
	assert.True(t, acquired, "should take over a stale lock from a crashed instance")

	var reloaded models.JobExecution
	require.NoError(t, db.Where("job_name = ?", models.JobNameDailyReminders).First(&reloaded).Error)
	assert.NotEqual(t, "crashed-instance-99999", reloaded.LockedBy, "lock owner should have been taken over")
}

// TestReleaseJobLock_LockTakenByAnotherInstance covers the guard in
// releaseJobLock where the lock is no longer held by the calling instance
// (e.g. it was taken over as stale by someone else in the meantime): release
// must no-op without error and without clobbering the new owner's lock.
func TestReleaseJobLock_LockTakenByAnotherInstance(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	now := reminderTestNow
	job := models.JobExecution{
		JobName:   models.JobNameDailyReminders,
		LastRunAt: now.Add(-2 * time.Hour),
		LockedAt:  &now,
		LockedBy:  "a-different-instance",
	}
	require.NoError(t, db.Create(&job).Error)

	err := releaseJobLock(db, models.JobNameDailyReminders, true)
	assert.NoError(t, err, "releasing a lock held by another instance should be a no-op, not an error")

	var reloaded models.JobExecution
	require.NoError(t, db.Where("job_name = ?", models.JobNameDailyReminders).First(&reloaded).Error)
	assert.Equal(t, "a-different-instance", reloaded.LockedBy, "lock owner should be unchanged by the no-op release")
	assert.NotNil(t, reloaded.LockedAt, "lock should still be held since our instance never owned it")
}

// TestFormatDateForUser covers all the date-format branches.
func TestFormatDateForUser(t *testing.T) {
	ts := time.Date(2026, 3, 7, 0, 0, 0, 0, time.UTC)

	assert.Equal(t, "03/07/2026", formatDateForUser(ts, "us"))
	assert.Equal(t, "2026-03-07", formatDateForUser(ts, "iso"))
	assert.Equal(t, "07.03.2026", formatDateForUser(ts, "eu"))
	assert.Equal(t, "07/03/2026", formatDateForUser(ts, "ca"))
	assert.Equal(t, "07-03-2026", formatDateForUser(ts, "eu-hyphen"))
	assert.Equal(t, "Mar 7, 2026", formatDateForUser(ts, "us-mmm"))
	assert.Equal(t, "March 7, 2026", formatDateForUser(ts, "us-mmmm"))
	assert.Equal(t, "7 Mar, 2026", formatDateForUser(ts, "eu-mmm"))
	assert.Equal(t, "07 March, 2026", formatDateForUser(ts, "eu-mmmm"))
	assert.Equal(t, "07.03.2026", formatDateForUser(ts, ""), "unrecognized/empty format should fall back to EU default")
}

// TestFormatBirthdayForUser covers the empty-string guard, both the
// year-unknown (--MM-DD) and full (YYYY-MM-DD) branches across all
// date formats, and the too-short fallbacks that return the raw string.
func TestFormatBirthdayForUser(t *testing.T) {
	assert.Equal(t, "", formatBirthdayForUser("", "us"), "empty birthday returns empty string")

	// Year-unknown format, all date formats.
	assert.Equal(t, "03/07", formatBirthdayForUser("--03-07", "us"))
	assert.Equal(t, "03-07", formatBirthdayForUser("--03-07", "iso"))
	assert.Equal(t, "07.03.", formatBirthdayForUser("--03-07", "eu"))
	assert.Equal(t, "07/03", formatBirthdayForUser("--03-07", "ca"))
	assert.Equal(t, "07-03", formatBirthdayForUser("--03-07", "eu-hyphen"))
	assert.Equal(t, "Mar 7", formatBirthdayForUser("--03-07", "us-mmm"))
	assert.Equal(t, "March 7", formatBirthdayForUser("--03-07", "us-mmmm"))
	assert.Equal(t, "7 Mar", formatBirthdayForUser("--03-07", "eu-mmm"))
	assert.Equal(t, "07 March", formatBirthdayForUser("--03-07", "eu-mmmm"))

	// Year-unknown but too short to extract month/day - returned as-is.
	assert.Equal(t, "--03", formatBirthdayForUser("--03", "us"))

	// Full YYYY-MM-DD format, all date formats.
	assert.Equal(t, "03/07/2020", formatBirthdayForUser("2020-03-07", "us"))
	assert.Equal(t, "2020-03-07", formatBirthdayForUser("2020-03-07", "iso"))
	assert.Equal(t, "07.03.2020", formatBirthdayForUser("2020-03-07", "eu"))
	assert.Equal(t, "07/03/2020", formatBirthdayForUser("2020-03-07", "ca"))
	assert.Equal(t, "07-03-2020", formatBirthdayForUser("2020-03-07", "eu-hyphen"))
	assert.Equal(t, "Mar 7, 2020", formatBirthdayForUser("2020-03-07", "us-mmm"))
	assert.Equal(t, "March 7, 2020", formatBirthdayForUser("2020-03-07", "us-mmmm"))
	assert.Equal(t, "7 Mar, 2020", formatBirthdayForUser("2020-03-07", "eu-mmm"))
	assert.Equal(t, "07 March, 2020", formatBirthdayForUser("2020-03-07", "eu-mmmm"))

	// Neither prefix pattern nor long enough - returned as-is.
	assert.Equal(t, "2020-3-7", formatBirthdayForUser("2020-3-7", "us"))
}

// TestSendReminderEmail_MissingEmailSkips covers the early-return guard when
// the user has no email address configured.
func TestSendReminderEmail_MissingEmailSkips(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "no-email-user", Password: "password123"}
	require.NoError(t, db.Create(&user).Error)

	cfg := config.Config{}

	err := sendReminderEmail(context.Background(), user, nil, cfg, db)
	assert.NoError(t, err, "missing email should be skipped silently, not an error")
}

// TestSendReminderEmail_NoChannelConfiguredRendersWithoutSending exercises
// the full render path of sendReminderEmail (reminder items, birthday items
// including today/tomorrow/future badge branches, contact name lookup) while
// SendEmail's no-channel-configured guard prevents any real network call.
func TestSendReminderEmail_NoChannelConfiguredRendersWithoutSending(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	user := models.User{
		Username:   "email-render-user",
		Password:   "password123",
		Email:      "render@example.com",
		Language:   "en",
		DateFormat: "iso",
	}
	require.NoError(t, db.Create(&user).Error)

	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Jane",
		Lastname:  "Doe",
	}
	require.NoError(t, db.Create(&contact).Error)

	now := reminderTestNow
	reminder := models.Reminder{
		UserID:    user.ID,
		ContactID: &contact.ID,
		Message:   "Follow up",
		RemindAt:  now,
	}

	cfg := config.Config{} // UseResend=false, UseSMTP=false -> EmailEnabled() == false

	err := sendReminderEmail(context.Background(), user, []models.Reminder{reminder}, cfg, db)
	assert.NoError(t, err, "no channel configured should render but not error")
}

// TestCalculateNextReminderTime_OnceReturnsOriginal covers the "once"
// recurrence branch, which is a no-op (the reminder is deleted elsewhere).
func TestCalculateNextReminderTime_OnceReturnsOriginal(t *testing.T) {
	remindAt := time.Date(2026, 5, 1, 9, 0, 0, 0, time.UTC)
	reminder := models.Reminder{
		RemindAt:   remindAt,
		Recurrence: "once",
	}

	result := CalculateNextReminderTime(reminder, time.UTC)
	assert.Equal(t, remindAt, result)
}

// TestCalculateNextReminderTime_SixMonths covers the "six-months" recurrence
// branch.
func TestCalculateNextReminderTime_SixMonths(t *testing.T) {
	reoccurFalse := false
	reminder := models.Reminder{
		RemindAt:              time.Date(2023, 8, 31, 12, 0, 0, 0, time.UTC),
		Recurrence:            "six-months",
		ReoccurFromCompletion: &reoccurFalse,
	}

	result := CalculateNextReminderTime(reminder, time.UTC)
	assert.Equal(t, time.Date(2024, 2, 29, 0, 0, 0, 0, time.UTC), result) // 2024 is a leap year
}

// TestCalculateNextReminderTime_UnrecognizedRecurrence covers the default
// branch for an unknown/invalid recurrence value.
func TestCalculateNextReminderTime_UnrecognizedRecurrence(t *testing.T) {
	reoccurFalse := false
	remindAt := time.Date(2026, 5, 1, 9, 0, 0, 0, time.UTC)
	reminder := models.Reminder{
		RemindAt:              remindAt,
		Recurrence:            "bogus",
		ReoccurFromCompletion: &reoccurFalse,
	}

	result := CalculateNextReminderTime(reminder, time.UTC)
	assert.Equal(t, remindAt, result, "unrecognized recurrence should return the original RemindAt unchanged")
}

// TestCalculateNextReminderTime_ReoccurFromCompletionDefaultTrue_FutureRemindAt
// covers the reoccurFromCompletion=true path (including the nil-defaults-to-
// true case) when RemindAt is still in the future: baseTime should be the
// original RemindAt's UTC calendar day, not "now" (issue #4454).
func TestCalculateNextReminderTime_ReoccurFromCompletionDefaultTrue_FutureRemindAt(t *testing.T) {
	// Pinned just before midnight UTC: a wall-clock read near the day boundary
	// is exactly where the old time.Now() version could disagree with itself.
	useFakeClock(t, time.Date(2030, 6, 15, 23, 59, 59, 0, time.UTC))
	remindAt := Now().UTC().Add(48 * time.Hour)
	reminder := models.Reminder{
		RemindAt:              remindAt,
		Recurrence:            "weekly",
		ReoccurFromCompletion: nil, // nil defaults to true
	}

	result := CalculateNextReminderTime(reminder, time.UTC)
	expected := time.Date(2030, 6, 24, 0, 0, 0, 0, time.UTC)
	assert.Equal(t, expected, result)
}

// TestCalculateNextReminderTime_ReoccurFromCompletionTrue_PastRemindAt covers
// the reoccurFromCompletion=true path when RemindAt is in the past: baseTime
// should be today (date only), not the stale original RemindAt.
func TestCalculateNextReminderTime_ReoccurFromCompletionTrue_PastRemindAt(t *testing.T) {
	reoccurTrue := true
	useFakeClock(t, time.Date(2030, 6, 15, 23, 59, 59, 0, time.UTC))
	remindAt := Now().UTC().Add(-48 * time.Hour)
	reminder := models.Reminder{
		RemindAt:              remindAt,
		Recurrence:            "weekly",
		ReoccurFromCompletion: &reoccurTrue,
	}

	result := CalculateNextReminderTime(reminder, time.UTC)

	expected := time.Date(2030, 6, 22, 0, 0, 0, 0, time.UTC)
	assert.Equal(t, expected, result)
}

// TestSendReminders_BirthdayOnlyUserIncluded covers the branch in
// SendReminders that scans all users for a birthday falling today even when
// they have no due reminders, and includes them in the email/webhook run.
func TestSendReminders_BirthdayOnlyUserIncluded(t *testing.T) {
	db, _ := setupRouter(t)

	user := models.User{Username: "birthday-only-user", Password: "password123", Email: "bdayonly@example.com"}
	require.NoError(t, db.Create(&user).Error)

	today := reminderTestNow.UTC()
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Birthday",
		Lastname:  "Person",
		Birthday:  today.AddDate(-30, 0, 0).Format("2006-01-02"), // same month/day, 30 years ago
	}
	require.NoError(t, db.Create(&contact).Error)

	var (
		calledUser      models.User
		calledReminders []models.Reminder
		callCount       int
	)
	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
		calledUser = u
		calledReminders = reminders
		callCount++
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{
		UseResend:       true,
		ResendAPIKey:    "test_api_key",
		ResendFromEmail: "noreply@example.com",
		ReminderTime:    "12:00",
	}

	_, err := sendRemindersAt(db, cfg, reminderTestNow)
	assert.NoError(t, err)

	assert.Equal(t, 1, callCount, "birthday-only user (no due reminders) should still trigger an email")
	assert.Equal(t, user.ID, calledUser.ID)
	assert.Empty(t, calledReminders, "user has no reminders, only a birthday")
}

// TestSendReminders_EmailDisabledPreservesReminders covers the
// !config.EmailEnabled() branch: due reminders must be left with
// EmailSent=false (not mutated) so they're picked up again once email is
// configured.
func TestSendReminders_EmailDisabledPreservesReminders(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	user := models.User{Username: "email-disabled-user", Password: "password123", Email: "disabled@example.com"}
	require.NoError(t, db.Create(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "No", Lastname: "Email"}
	require.NoError(t, db.Create(&contact).Error)

	byMailTrue := true
	reminder := models.Reminder{
		UserID:     user.ID,
		ContactID:  &contact.ID,
		Message:    "Should not be sent",
		ByMail:     &byMailTrue,
		RemindAt:   reminderTestNow.Add(-1 * time.Hour),
		Recurrence: "once",
	}
	require.NoError(t, db.Create(&reminder).Error)

	cfg := config.Config{} // no UseResend/UseSMTP -> EmailEnabled() == false

	_, err := SendReminders(db, cfg)
	assert.NoError(t, err)

	var reloaded models.Reminder
	require.NoError(t, db.First(&reloaded, reminder.ID).Error)
	assert.False(t, reloaded.EmailSent, "reminder should be preserved (not marked sent) while email is disabled")
	assert.Nil(t, reloaded.LastSent)
}

// --- DATE-02 (issue #483): deterministic digest day boundary -----------------
//
// The daily digest must decide "which reminders are due today" against the
// configured reminder zone (REMINDER_TIMEZONE), not the server's local zone,
// and the suite must be able to drive it at a fixed clock. sendRemindersAt is
// the clock-injected seam (SendReminders passes time.Now().In(...)); these
// tests use it so they pass on any calendar day.

// TestSendRemindersAt_DayBoundaryUsesReminderZone pins the digest's end-of-day
// boundary against a half-hour-offset zone (Asia/Kolkata, +05:30 — the offset
// class that breaks naive hour arithmetic). A single fixed UTC instant is used;
// in the reminder zone it is already March 15, so a "15 March" reminder is due
// that run, while under a UTC digest the same instant is still March 14 and the
// same reminder is not.
func TestSendRemindersAt_DayBoundaryUsesReminderZone(t *testing.T) {
	fixedInstant := time.Date(2026, 3, 14, 22, 0, 0, 0, time.UTC) // Mar 15 03:30 in Asia/Kolkata

	for _, tt := range []struct {
		name         string
		zone         string
		wantMessages []string
	}{
		{
			name:         "reminder zone Asia/Kolkata: the instant is Mar 15, the 15th is due",
			zone:         "Asia/Kolkata",
			wantMessages: []string{"due-14-march", "due-15-march"},
		},
		{
			name:         "UTC: the same instant is Mar 14, the 15th is not due yet",
			zone:         "UTC",
			wantMessages: []string{"due-14-march"},
		},
	} {
		t.Run(tt.name, func(t *testing.T) {
			db, _ := setupRouter(t)
			user := models.User{Username: "instant-boundary", Password: "password123", Email: "instant@example.com"}
			require.NoError(t, db.Create(&user).Error)
			contact := models.Contact{UserID: user.ID, Firstname: "Due", Lastname: "Boundary"}
			require.NoError(t, db.Create(&contact).Error)

			f := false
			byMail := true
			// Canonical day-granular write path: the client sends Z (UTC)
			// midnight of the calendar day (reminder_controller.go zeroes the
			// time-of-day and keeps the zone).
			r14 := models.Reminder{UserID: user.ID, ContactID: &contact.ID, Message: "due-14-march",
				RemindAt: time.Date(2026, 3, 14, 0, 0, 0, 0, time.UTC), Recurrence: "once", ReoccurFromCompletion: &f, ByMail: &byMail}
			r15 := models.Reminder{UserID: user.ID, ContactID: &contact.ID, Message: "due-15-march",
				RemindAt: time.Date(2026, 3, 15, 0, 0, 0, 0, time.UTC), Recurrence: "once", ReoccurFromCompletion: &f, ByMail: &byMail}
			require.NoError(t, db.Create(&r14).Error)
			require.NoError(t, db.Create(&r15).Error)

			var sent []string
			originalSender := sendReminderEmailFn
			sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
				for _, r := range reminders {
					sent = append(sent, r.Message)
				}
				return nil
			}
			defer func() { sendReminderEmailFn = originalSender }()

			cfg := config.Config{UseResend: true, ResendAPIKey: "k", ResendFromEmail: "n@example.com", ReminderTime: "06:00", ReminderTimezone: tt.zone}
			// sendRemindersAt expects now already expressed in the reminder zone.
			now := fixedInstant.In(cfg.GetReminderLocation())
			_, err := sendRemindersAt(db, cfg, now)
			require.NoError(t, err)

			assert.Equal(t, tt.wantMessages, sent, "the digest must fetch against the %s day boundary", tt.zone)
		})
	}
}

// TestSendRemindersAt_LeapDayBirthdayReachesTheDigestOnMarchFirstNonLeap pins
// DATE-01 Rule 6 at the digest level: a stored 29-Feb birthday is celebrated
// (DaysUntilBirthday == 0) on 1 March of a non-leap year, and only then — so
// the birthday-only user is emailed on 2025-03-01 but neither on 2025-02-28
// (the celebration is still tomorrow) nor on 2024-03-01 (a leap year, whose
// occurrence was the day before).
func TestSendRemindersAt_LeapDayBirthdayReachesTheDigestOnMarchFirstNonLeap(t *testing.T) {
	for _, tt := range []struct {
		name     string
		now      time.Time
		wantCall bool
	}{
		{"Mar 1 2025 (non-leap): the leap-day birthday is today", time.Date(2025, 3, 1, 6, 0, 0, 0, time.UTC), true},
		{"Feb 28 2025 (non-leap): the celebration is tomorrow", time.Date(2025, 2, 28, 6, 0, 0, 0, time.UTC), false},
		{"Mar 1 2024 (leap): the real occurrence was yesterday", time.Date(2024, 3, 1, 6, 0, 0, 0, time.UTC), false},
	} {
		t.Run(tt.name, func(t *testing.T) {
			db, _ := setupRouter(t)
			user := models.User{Username: "leap-digest", Password: "password123", Email: "leapdigest@example.com"}
			require.NoError(t, db.Create(&user).Error)
			require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Leapling", Lastname: "Digest", Birthday: "2000-02-29", Archived: false}).Error)

			callCount := 0
			originalSender := sendReminderEmailFn
			sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
				callCount++
				return nil
			}
			defer func() { sendReminderEmailFn = originalSender }()

			cfg := config.Config{UseResend: true, ResendAPIKey: "k", ResendFromEmail: "n@example.com", ReminderTime: "06:00"}
			_, err := sendRemindersAt(db, cfg, tt.now)
			require.NoError(t, err)

			if tt.wantCall {
				assert.Equal(t, 1, callCount, "the birthday-only user must be emailed when the leap-day birthday is today")
			} else {
				assert.Zero(t, callCount, "no email when the leap-day birthday is not today")
			}
		})
	}
}

// TestSendRemindersAt_RunsOncePerCalendarDayOnTheSameDay pins the #526
// "never doubled" half of the DST rule at the delivery layer: two digest
// passes on the same day produce exactly one email for a due reminder — the
// legacy email_sent mirror (and the sent delivery row) de-duplicates the
// second pass, which is what stands between a repeated-hour day and a doubled
// email if the scheduler ever fired twice.
func TestSendRemindersAt_RunsOncePerCalendarDayOnTheSameDay(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "once-a-day", Password: "password123", Email: "once@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Once", Lastname: "ADay"}
	require.NoError(t, db.Create(&contact).Error)

	f := false
	byMail := true
	reminder := models.Reminder{UserID: user.ID, ContactID: &contact.ID, Message: "fold-day",
		RemindAt: time.Date(2026, 3, 8, 0, 0, 0, 0, time.UTC), Recurrence: "weekly", ReoccurFromCompletion: &f, ByMail: &byMail}
	require.NoError(t, db.Create(&reminder).Error)

	callCount := 0
	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
		callCount++
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{UseResend: true, ResendAPIKey: "k", ResendFromEmail: "n@example.com", ReminderTime: "06:00"}
	now := time.Date(2026, 3, 8, 6, 0, 0, 0, time.UTC)

	// First pass sends (and marks email_sent); the second pass the same day
	// must find nothing left to send.
	_, err := sendRemindersAt(db, cfg, now)
	require.NoError(t, err)
	_, err = sendRemindersAt(db, cfg, now)
	require.NoError(t, err)

	assert.Equal(t, 1, callCount, "two same-day passes must yield exactly one send")

	var reloaded models.Reminder
	require.NoError(t, db.First(&reloaded, reminder.ID).Error)
	assert.True(t, reloaded.EmailSent)
}

// TestReviewReminderDigestNoEmptyEmailForNonMailReminder pins issue #4080:
// the email digest must not dispatch an empty "reminders" email for a user
// whose only due reminders have ByMail=false and who has no birthday today.
// A birthday today still makes the digest run (birthdays are carried by email
// only), and the push-style channels still deliver a ByMail=false reminder.
func TestReviewReminderDigestNoEmptyEmailForNonMailReminder(t *testing.T) {
	digestNow := time.Date(2026, 8, 7, 6, 0, 0, 0, time.UTC)
	digestCfg := config.Config{
		UseResend:        true,
		ResendAPIKey:     "test_api_key",
		ResendFromEmail:  "noreply@example.com",
		ReminderTime:     "06:00",
		ReminderTimezone: "UTC",
	}

	type digestCapture struct {
		calls   int
		batches [][]models.Reminder
	}
	captureEmails := func(t *testing.T) *digestCapture {
		t.Helper()
		c := &digestCapture{}
		original := sendReminderEmailFn
		sendReminderEmailFn = func(_ context.Context, _ models.User, reminders []models.Reminder, _ config.Config, _ *gorm.DB) error {
			c.calls++
			c.batches = append(c.batches, append([]models.Reminder(nil), reminders...))
			return nil
		}
		t.Cleanup(func() { sendReminderEmailFn = original })
		return c
	}

	type reminderMode int
	const (
		noReminder reminderMode = iota
		mailReminder
		noMailReminder
	)
	cases := []struct {
		name                 string
		mode                 reminderMode
		birthdayOffset       int // -1 = no birthday contact, 0 = today, >0 = days ahead
		wantEmail            bool
		wantReminderMessages []string
	}{
		{
			name:           "ByMail=false and no birthday today sends no email",
			mode:           noMailReminder,
			birthdayOffset: -1,
			wantEmail:      false,
		},
		{
			name:                 "ByMail=true sends one email with the reminder",
			mode:                 mailReminder,
			birthdayOffset:       -1,
			wantEmail:            true,
			wantReminderMessages: []string{"mail-eligible"},
		},
		{
			name:           "only a birthday today still sends one email",
			mode:           noReminder,
			birthdayOffset: 0,
			wantEmail:      true,
		},
		{
			name:           "ByMail=false reminder plus a birthday today sends one email",
			mode:           noMailReminder,
			birthdayOffset: 0,
			wantEmail:      true,
		},
		{
			name:           "ByMail=false reminder plus a birthday next week sends no email",
			mode:           noMailReminder,
			birthdayOffset: 7,
			wantEmail:      false,
		},
	}

	for _, tt := range cases {
		t.Run(tt.name, func(t *testing.T) {
			db := setupNotificationTestDB(t)
			user := models.User{
				Username: "digest-review",
				Password: "password123!A",
				Email:    "digest-review@example.com",
				Language: "en",
			}
			require.NoError(t, db.Create(&user).Error)

			contact := models.Contact{UserID: user.ID, Firstname: "Due", Lastname: "Person"}
			require.NoError(t, db.Create(&contact).Error)

			if tt.birthdayOffset >= 0 {
				birthday := models.Contact{
					UserID:    user.ID,
					Firstname: "Birthday",
					Lastname:  "Person",
					Birthday:  digestNow.AddDate(-30, 0, tt.birthdayOffset).Format("2006-01-02"),
				}
				require.NoError(t, db.Create(&birthday).Error)
			}

			if tt.mode != noReminder {
				byMail := tt.mode == mailReminder
				message := "no-mail-reminder"
				if byMail {
					message = "mail-eligible"
				}
				reminder := models.Reminder{
					UserID:     user.ID,
					ContactID:  &contact.ID,
					Message:    message,
					ByMail:     &byMail,
					RemindAt:   time.Date(2026, 8, 7, 0, 0, 0, 0, time.UTC),
					Recurrence: "once",
				}
				require.NoError(t, db.Create(&reminder).Error)
			}

			capture := captureEmails(t)
			_, err := sendRemindersAt(db, digestCfg, digestNow)
			require.NoError(t, err)

			if !tt.wantEmail {
				assert.Zero(t, capture.calls, "the email sender must not be called for a non-mail-only digest")
				assert.Empty(t, capture.batches)
				return
			}
			require.Equal(t, 1, capture.calls, "exactly one digest email should be sent")
			require.Len(t, capture.batches, 1)
			var gotMessages []string
			for _, r := range capture.batches[0] {
				gotMessages = append(gotMessages, r.Message)
			}
			assert.Equal(t, tt.wantReminderMessages, gotMessages)
		})
	}

	t.Run("other channels still send the ByMail=false reminder", func(t *testing.T) {
		db := setupNotificationTestDB(t)
		fake := newFakeChannelServer(t, nil)
		user := newNotificationUser(t, db, true, false, false, fake.URL(), "")

		contact := models.Contact{UserID: user.ID, Firstname: "Push", Lastname: "Only"}
		require.NoError(t, db.Create(&contact).Error)
		byMail := false
		reminder := models.Reminder{
			UserID:     user.ID,
			ContactID:  &contact.ID,
			Message:    "push-only reminder",
			ByMail:     &byMail,
			RemindAt:   time.Date(2026, 8, 7, 0, 0, 0, 0, time.UTC),
			Recurrence: "once",
		}
		require.NoError(t, db.Create(&reminder).Error)

		capture := captureEmails(t)
		_, err := sendRemindersAt(db, digestCfg, digestNow)
		require.NoError(t, err)

		assert.Zero(t, capture.calls, "email must be skipped when the only reminder has ByMail=false")
		assert.Equal(t, 1, fake.count(), "the ntfy channel must still deliver the ByMail=false reminder")
		var deliveries []models.NotificationDelivery
		require.NoError(t, db.Where("reminder_id = ?", reminder.ID).Find(&deliveries).Error)
		require.Len(t, deliveries, 1)
		assert.Equal(t, string(models.ChannelNtfy), deliveries[0].Channel)
		assert.Equal(t, "sent", deliveries[0].Status)
	})
}

// Issue #3458 (decision A): schedule-anchored recurrence keeps the ORIGINAL
// anchor day and clamps per step instead of drifting.
func TestNextScheduledOccurrence_MonthlyFromJan31KeepsAnchorDay(t *testing.T) {
	anchor := time.Date(2025, time.January, 31, 0, 0, 0, 0, time.UTC)
	want := []time.Time{
		time.Date(2025, time.February, 28, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.March, 31, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.April, 30, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.May, 31, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.June, 30, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.July, 31, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.August, 31, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.September, 30, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.October, 31, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.November, 30, 0, 0, 0, 0, time.UTC),
		time.Date(2025, time.December, 31, 0, 0, 0, 0, time.UTC),
		time.Date(2026, time.January, 31, 0, 0, 0, 0, time.UTC),
	}
	cur := anchor
	for i, w := range want {
		cur = NextScheduledOccurrence(anchor, cur, "monthly")
		assert.Equal(t, w, cur, "step %d", i+1)
	}
}

func TestNextScheduledOccurrence_YearlyFromFeb29(t *testing.T) {
	anchor := time.Date(2024, time.February, 29, 0, 0, 0, 0, time.UTC)
	want := []time.Time{
		time.Date(2025, time.March, 1, 0, 0, 0, 0, time.UTC),
		time.Date(2026, time.March, 1, 0, 0, 0, 0, time.UTC),
		time.Date(2027, time.March, 1, 0, 0, 0, 0, time.UTC),
		time.Date(2028, time.February, 29, 0, 0, 0, 0, time.UTC),
	}
	cur := anchor
	for i, w := range want {
		cur = NextScheduledOccurrence(anchor, cur, "yearly")
		assert.Equal(t, w, cur, "step %d", i+1)
	}
}

func TestNextScheduledOccurrence_QuarterlySixMonthlyWeeklyAndFarPast(t *testing.T) {
	anchor := time.Date(2025, time.November, 30, 0, 0, 0, 0, time.UTC)
	assert.Equal(t, time.Date(2026, time.February, 28, 0, 0, 0, 0, time.UTC),
		NextScheduledOccurrence(anchor, anchor, "quarterly"))
	assert.Equal(t, time.Date(2026, time.May, 30, 0, 0, 0, 0, time.UTC),
		NextScheduledOccurrence(anchor, anchor, "six-months"))
	assert.Equal(t, time.Date(2025, time.December, 7, 0, 0, 0, 0, time.UTC),
		NextScheduledOccurrence(anchor, anchor, "weekly"))

	// A current far past the anchor lands on the next series element, not on
	// anchor+1 step and not on a drifted day: 31 Jan anchor, current 15 Jun 2030.
	jan31 := time.Date(2025, time.January, 31, 0, 0, 0, 0, time.UTC)
	assert.Equal(t, time.Date(2030, time.June, 30, 0, 0, 0, 0, time.UTC),
		NextScheduledOccurrence(jan31, time.Date(2030, time.June, 15, 0, 0, 0, 0, time.UTC), "monthly"))
	// Unknown / once: unchanged.
	assert.Equal(t, anchor, NextScheduledOccurrence(anchor, anchor, "once"))
	// Current before the anchor still yields the first step after it.
	assert.Equal(t, time.Date(2025, time.December, 30, 0, 0, 0, 0, time.UTC),
		NextScheduledOccurrence(anchor, anchor.AddDate(-1, 0, 0), "monthly"))
}

// The skip-ahead estimate must agree with walking the series from step 1.
func TestNextScheduledOccurrence_SkipAheadMatchesWalk(t *testing.T) {
	for _, rec := range []string{"weekly", "monthly", "quarterly", "six-months", "yearly"} {
		for _, anchor := range []time.Time{
			time.Date(2024, time.January, 31, 0, 0, 0, 0, time.UTC),
			time.Date(2024, time.February, 29, 0, 0, 0, 0, time.UTC),
			time.Date(2023, time.August, 30, 0, 0, 0, 0, time.UTC),
		} {
			for offset := 0; offset < 4000; offset += 37 {
				cur := anchor.AddDate(0, 0, offset)
				walked := 1
				for !stepForTest(anchor, rec, walked).After(cur) {
					walked++
				}
				assert.Equal(t, stepForTest(anchor, rec, walked), NextScheduledOccurrence(anchor, cur, rec), "%s anchor %s +%dd", rec, anchor.Format("2006-01-02"), offset)
			}
		}
	}
}

func stepForTest(anchor time.Time, rec string, n int) time.Time {
	switch rec {
	case "weekly":
		return anchor.AddDate(0, 0, 7*n)
	case "monthly":
		return addMonths(anchor, n)
	case "quarterly":
		return addMonths(anchor, 3*n)
	case "six-months":
		return addMonths(anchor, 6*n)
	}
	return addYears(anchor, n)
}
