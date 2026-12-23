package services

import (
	"context"
	"errors"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Birthday filter (issue #3441): one rule inside GetUpcomingBirthdays so the
// dashboard widget, GET /contacts/birthdays, the daily email and the
// birthday.occurred webhook all agree.

func TestGetUpcomingBirthdays_BirthdayFilterModes(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "bfilter", Password: "password123", Email: "bf@example.com"}
	require.NoError(t, db.Create(&user).Error)
	now := time.Date(2026, 6, 10, 0, 0, 0, 0, time.UTC)
	family := models.Circle{UserID: user.ID, Name: "Family"}
	friends := models.Circle{UserID: user.ID, Name: "Friends"}
	require.NoError(t, db.Create(&family).Error)
	require.NoError(t, db.Create(&friends).Error)

	mk := func(name, bday string, archived bool, circles ...models.Circle) {
		c := models.Contact{UserID: user.ID, Firstname: name, Birthday: bday, Archived: archived}
		require.NoError(t, db.Create(&c).Error)
		require.NoError(t, db.First(&c, c.ID).Error)
		for _, circle := range circles {
			require.NoError(t, db.Create(&models.CircleMember{CircleID: circle.ID, UserID: user.ID, MemberVCardUID: c.VCardUID}).Error)
		}
	}
	mk("Ann", "1990-06-11", false, family)
	mk("Bob", "1990-06-12", false, friends)
	mk("Cy", "1990-06-13", false, family, friends)
	mk("Di", "1990-06-14", false)
	mk("Eve", "1990-06-15", true, family) // archived: never listed

	apply := func(mode string, selected ...models.Circle) {
		require.NoError(t, db.Model(&models.Circle{}).Where("user_id = ?", user.ID).UpdateColumn("birthday_filter", false).Error)
		for _, c := range selected {
			require.NoError(t, db.Model(&models.Circle{}).Where("id = ?", c.ID).UpdateColumn("birthday_filter", true).Error)
		}
		require.NoError(t, db.Model(&models.User{}).Where("id = ?", user.ID).Update("birthday_filter_mode", mode).Error)
	}
	names := func() []string {
		got, err := GetUpcomingBirthdays(db, user.ID, now)
		require.NoError(t, err)
		out := []string{}
		for _, b := range got {
			out = append(out, b.Name)
		}
		return out
	}

	t.Run("no filter configured keeps today's behaviour", func(t *testing.T) {
		assert.Equal(t, []string{"Ann", "Bob", "Cy", "Di"}, names())
	})
	t.Run("all mode ignores flagged circles", func(t *testing.T) {
		apply(models.BirthdayFilterModeAll, family)
		assert.Equal(t, []string{"Ann", "Bob", "Cy", "Di"}, names())
	})
	t.Run("only these circles lists just their members", func(t *testing.T) {
		apply(models.BirthdayFilterModeInclude, family)
		assert.Equal(t, []string{"Ann", "Cy"}, names())
	})
	t.Run("only these circles with two circles is a union", func(t *testing.T) {
		apply(models.BirthdayFilterModeInclude, family, friends)
		assert.Equal(t, []string{"Ann", "Bob", "Cy"}, names())
	})
	t.Run("all except omits members of any excluded circle", func(t *testing.T) {
		apply(models.BirthdayFilterModeExclude, friends)
		assert.Equal(t, []string{"Ann", "Di"}, names())
	})
	t.Run("a filtered-out contact keeps its birthday on the card", func(t *testing.T) {
		apply(models.BirthdayFilterModeInclude, family)
		var bob models.Contact
		require.NoError(t, db.Where("user_id = ? AND firstname = ?", user.ID, "Bob").First(&bob).Error)
		assert.Equal(t, "1990-06-12", bob.Birthday)
	})
	t.Run("filtered contacts do not consume the top-five fallback", func(t *testing.T) {
		// Six far-off birthdays in an excluded circle must not crowd out a
		// visible one: the filter runs before the cap.
		for i := 0; i < 6; i++ {
			mk("Far"+string(rune('A'+i)), "1990-07-0"+string(rune('1'+i)), false, friends)
		}
		mk("Visible", "1990-07-20", false, family)
		apply(models.BirthdayFilterModeExclude, friends)
		assert.Contains(t, names(), "Visible")
	})
	t.Run("another user's circle membership never matches", func(t *testing.T) {
		other := models.User{Username: "bother", Password: "password123", Email: "bo@example.com"}
		require.NoError(t, db.Create(&other).Error)
		foreign := models.Circle{UserID: other.ID, Name: "Foreign", BirthdayFilter: true}
		require.NoError(t, db.Create(&foreign).Error)
		di := models.Contact{}
		require.NoError(t, db.Where("user_id = ? AND firstname = ?", user.ID, "Di").First(&di).Error)
		require.NoError(t, db.Create(&models.CircleMember{CircleID: foreign.ID, UserID: other.ID, MemberVCardUID: di.VCardUID}).Error)
		apply(models.BirthdayFilterModeExclude, friends)
		assert.Contains(t, names(), "Di", "a circle owned by someone else cannot exclude my contact")
	})
	t.Run("archived contacts stay excluded under every mode", func(t *testing.T) {
		apply(models.BirthdayFilterModeAll)
		assert.NotContains(t, names(), "Eve")
	})
	t.Run("a 29 Feb birthday is filtered like any other", func(t *testing.T) {
		leapNow := time.Date(2027, 3, 1, 0, 0, 0, 0, time.UTC)
		mk("Leap", "2000-02-29", false, friends)
		apply(models.BirthdayFilterModeExclude, friends)
		got, err := GetUpcomingBirthdays(db, user.ID, leapNow)
		require.NoError(t, err)
		for _, b := range got {
			assert.NotEqual(t, "Leap", b.Name)
		}
		apply(models.BirthdayFilterModeInclude, friends)
		got, err = GetUpcomingBirthdays(db, user.ID, leapNow)
		require.NoError(t, err)
		require.Len(t, got, 1)
		assert.Equal(t, "Leap", got[0].Name)
	})
}

// TestGetUpcomingOccasions_BirthdayFilter pins issue #3736: the dashboard's
// Upcoming Occasions card must apply the same birthday filter as Upcoming
// Birthdays to its birthday rows. The setting governs birthdays, so a
// filtered-out contact's anniversary row stays listed.
func TestGetUpcomingOccasions_BirthdayFilter(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "occ-bfilter", Password: "password123", Email: "obf@example.com"}
	require.NoError(t, db.Create(&user).Error)
	now := time.Date(2026, 6, 10, 0, 0, 0, 0, time.UTC)
	family := models.Circle{UserID: user.ID, Name: "Family"}
	work := models.Circle{UserID: user.ID, Name: "Work"}
	require.NoError(t, db.Create(&family).Error)
	require.NoError(t, db.Create(&work).Error)

	mk := func(name, birthday, anniversary string, circles ...models.Circle) {
		c := models.Contact{UserID: user.ID, Firstname: name, Birthday: birthday, Anniversary: anniversary}
		require.NoError(t, db.Create(&c).Error)
		require.NoError(t, db.First(&c, c.ID).Error)
		for _, circle := range circles {
			require.NoError(t, db.Create(&models.CircleMember{CircleID: circle.ID, UserID: user.ID, MemberVCardUID: c.VCardUID}).Error)
		}
	}
	mk("Alice", "1990-06-13", "2010-06-13", family)
	mk("Bob", "1990-06-13", "", work)
	mk("Cara", "1990-06-13", "", family)
	mk("Dana", "", "2010-06-13", family)

	namesBySource := func() map[string][]string {
		got, err := GetUpcomingOccasions(db, user.ID, now, 30, false)
		require.NoError(t, err)
		out := map[string][]string{}
		for _, o := range got {
			out[o.Source] = append(out[o.Source], o.ContactName)
		}
		return out
	}

	t.Run("no filter configured keeps today's behaviour", func(t *testing.T) {
		got := namesBySource()
		assert.ElementsMatch(t, []string{"Alice", "Bob", "Cara"}, got["birthday"])
		assert.ElementsMatch(t, []string{"Alice", "Dana"}, got["anniversary"])
	})
	t.Run("all except excludes only the excluded contacts' birthdays", func(t *testing.T) {
		require.NoError(t, ReplaceBirthdayFilter(db, user.ID, BirthdayFilterSelection{
			Mode: models.BirthdayFilterModeExclude, CircleIDs: []string{family.ID},
		}))
		got := namesBySource()
		assert.Equal(t, []string{"Bob"}, got["birthday"])
		assert.ElementsMatch(t, []string{"Alice", "Dana"}, got["anniversary"], "anniversaries are not birthdays")
	})
	t.Run("only selected circles restricts birthday rows to their members", func(t *testing.T) {
		require.NoError(t, ReplaceBirthdayFilter(db, user.ID, BirthdayFilterSelection{
			Mode: models.BirthdayFilterModeInclude, CircleIDs: []string{work.ID},
		}))
		got := namesBySource()
		assert.Equal(t, []string{"Bob"}, got["birthday"])
		assert.ElementsMatch(t, []string{"Alice", "Dana"}, got["anniversary"])
	})
	t.Run("all mode ignores flagged circles", func(t *testing.T) {
		require.NoError(t, ReplaceBirthdayFilter(db, user.ID, BirthdayFilterSelection{
			Mode: models.BirthdayFilterModeAll,
		}))
		got := namesBySource()
		assert.ElementsMatch(t, []string{"Alice", "Bob", "Cara"}, got["birthday"])
	})
}

// TestSendRemindersAt_BirthdayFilterGovernsEmailAndWebhook pins the other two
// surfaces that share GetUpcomingBirthdays: the daily digest (a birthday-only
// user) and the birthday.occurred webhook. A filtered-out contact whose
// birthday is today produces neither; the same contact unfiltered produces
// both.
func TestSendRemindersAt_BirthdayFilterGovernsEmailAndWebhook(t *testing.T) {
	db, _ := setupRouter(t)
	t.Cleanup(WaitForWebhookGoroutines)

	user := models.User{Username: "bfilter-mail", Password: "password123", Email: "bfm@example.com"}
	require.NoError(t, db.Create(&user).Error)
	kids := models.Circle{UserID: user.ID, Name: "Friends' kids"}
	require.NoError(t, db.Create(&kids).Error)
	kid := models.Contact{UserID: user.ID, Firstname: "Kid", Birthday: "2015-06-10"}
	require.NoError(t, db.Create(&kid).Error)
	require.NoError(t, db.First(&kid, kid.ID).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: kids.ID, UserID: user.ID, MemberVCardUID: kid.VCardUID}).Error)

	hits, body := newTestWebhookServer(t, db, user.ID, "birthday.occurred")

	var emails int32
	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, _ models.User, _ []models.Reminder, _ config.Config, _ *gorm.DB) error {
		atomic.AddInt32(&emails, 1)
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{UseResend: true, ResendAPIKey: "k", ResendFromEmail: "noreply@example.com", ReminderTime: "12:00"}
	now := time.Date(2026, 6, 10, 12, 0, 0, 0, time.UTC)

	// Excluded: neither the digest nor the webhook runs.
	require.NoError(t, ReplaceBirthdayFilter(db, user.ID, BirthdayFilterSelection{Mode: models.BirthdayFilterModeExclude, CircleIDs: []string{kids.ID}}))
	_, err := sendRemindersAt(db, cfg, now)
	require.NoError(t, err)
	WaitForWebhookGoroutines()
	assert.Zero(t, atomic.LoadInt32(&emails), "a filtered-out birthday must not send the digest")
	assert.Zero(t, atomic.LoadInt32(hits), "a filtered-out birthday must not fire birthday.occurred")

	// Filter cleared: both fire.
	require.NoError(t, ReplaceBirthdayFilter(db, user.ID, BirthdayFilterSelection{Mode: models.BirthdayFilterModeAll}))
	_, err = sendRemindersAt(db, cfg, now)
	require.NoError(t, err)
	WaitForWebhookGoroutines()
	assert.EqualValues(t, 1, atomic.LoadInt32(&emails))
	assert.EqualValues(t, 1, atomic.LoadInt32(hits))
	assert.Contains(t, string(*body), "Kid")
}

// TestAccountBundleImport_BirthdayFilterNeverOverwritesDestination: a bundle's
// birthday filter is adopted only while the destination is on "all". A
// destination that already chose its own filter keeps it, and the imported
// circles are not flagged into it.
func TestAccountBundleImport_BirthdayFilterNeverOverwritesDestination(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "bf-dest", Password: "password123", Email: "bfd@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Model(&models.User{}).Where("id = ?", user.ID).
		UpdateColumn("birthday_filter_mode", models.BirthdayFilterModeInclude).Error)

	bundle := &models.AccountBundle{
		Format: models.AccountBundleFormat, Version: models.AccountBundleVersion,
		BirthdayFilterMode: models.BirthdayFilterModeExclude,
		Plan: models.AccountBundlePlan{Circles: []models.AccountBundleCircle{
			{ID: "11111111-1111-4111-8111-111111111111", Name: "Kids", MemberUIDs: []string{}, BirthdayFilter: true},
		}},
	}
	_, _, err := ExecuteSourceImportWithActions(t.Context(), db, user.ID, MapAccountBundle(bundle), map[string]SourceContactAction{}, nil)
	require.NoError(t, err)

	got, err := LoadBirthdayFilter(db, user.ID)
	require.NoError(t, err)
	assert.Equal(t, models.BirthdayFilterModeInclude, got.Mode, "the destination's own filter is kept")
	assert.Empty(t, got.CircleIDs, "imported circles are not flagged into the destination's filter")

	// And onto a destination still on "all" the filter is adopted.
	fresh := models.User{Username: "bf-fresh", Password: "password123", Email: "bff@example.com"}
	require.NoError(t, db.Create(&fresh).Error)
	_, _, err = ExecuteSourceImportWithActions(t.Context(), db, fresh.ID, MapAccountBundle(bundle), map[string]SourceContactAction{}, nil)
	require.NoError(t, err)
	got, err = LoadBirthdayFilter(db, fresh.ID)
	require.NoError(t, err)
	assert.Equal(t, models.BirthdayFilterModeExclude, got.Mode)
	assert.Len(t, got.CircleIDs, 1)
}

func TestBirthdayFilter_ServiceEdgesAndStorageFailures(t *testing.T) {
	db, _ := setupRouter(t)
	logtest.AllowWarnings(t, "the failure-path subtests hide tables on purpose")
	user := models.User{Username: "bf-edge", Password: "password123", Email: "bfe@example.com"}
	require.NoError(t, db.Create(&user).Error)
	circle := models.Circle{UserID: user.ID, Name: "Kids"}
	require.NoError(t, db.Create(&circle).Error)

	t.Run("an unknown user reads as all", func(t *testing.T) {
		got, err := LoadBirthdayFilter(db, 987654)
		require.NoError(t, err)
		assert.Equal(t, BirthdayFilterSelection{Mode: models.BirthdayFilterModeAll, CircleIDs: []string{}}, got)
	})
	t.Run("an unknown mode is rejected by the service too", func(t *testing.T) {
		_, appErr := ValidateBirthdayFilter(db, user.ID, models.BirthdayFilterInput{Mode: "bogus"})
		require.NotNil(t, appErr)
	})
	t.Run("duplicate circle ids collapse", func(t *testing.T) {
		sel, appErr := ValidateBirthdayFilter(db, user.ID, models.BirthdayFilterInput{
			Mode: models.BirthdayFilterModeInclude, CircleIDs: []string{circle.ID, circle.ID}})
		require.Nil(t, appErr)
		assert.Equal(t, []string{circle.ID}, sel.CircleIDs)
	})
	t.Run("an empty stored mode reads as all", func(t *testing.T) {
		require.NoError(t, db.Exec("PRAGMA ignore_check_constraints = ON").Error)
		require.NoError(t, db.Exec("UPDATE users SET birthday_filter_mode = '' WHERE id = ?", user.ID).Error)
		require.NoError(t, db.Exec("PRAGMA ignore_check_constraints = OFF").Error)
		got, err := LoadBirthdayFilter(db, user.ID)
		require.NoError(t, err)
		assert.Equal(t, models.BirthdayFilterModeAll, got.Mode)
	})
	t.Run("storage failures surface as errors", func(t *testing.T) {
		failDB, _ := setupRouter(t)
		u := models.User{Username: "bf-edge-fail", Password: "password123", Email: "bfef@example.com"}
		require.NoError(t, failDB.Create(&u).Error)
		c := models.Circle{UserID: u.ID, Name: "X"}
		require.NoError(t, failDB.Create(&c).Error)
		dbtest.HideTable(t, failDB, "circles")
		_, err := LoadBirthdayFilter(failDB, u.ID)
		require.Error(t, err, "listing the selected circles fails")
		_, appErr := ValidateBirthdayFilter(failDB, u.ID, models.BirthdayFilterInput{Mode: "include", CircleIDs: []string{c.ID}})
		require.NotNil(t, appErr)
		require.Error(t, ReplaceBirthdayFilter(failDB, u.ID, BirthdayFilterSelection{Mode: "include", CircleIDs: []string{c.ID}}))
		_, err = GetUpcomingBirthdays(failDB, u.ID, time.Date(2026, 6, 10, 0, 0, 0, 0, time.UTC))
		assert.Error(t, err, "the filter reads circles, so a broken schema is an error, not an unfiltered list")
	})
	t.Run("flagging the selected circles fails", func(t *testing.T) {
		failDB, _ := setupRouter(t)
		u := models.User{Username: "bf-edge-fail3", Password: "password123", Email: "bfef3@example.com"}
		require.NoError(t, failDB.Create(&u).Error)
		c := models.Circle{UserID: u.ID, Name: "Z"}
		require.NoError(t, failDB.Create(&c).Error)
		require.NoError(t, failDB.Exec(`CREATE TRIGGER fail_flag_circle BEFORE UPDATE OF birthday_filter ON circles
			WHEN NEW.birthday_filter = 1 BEGIN SELECT RAISE(ABORT, 'injected flag failure'); END`).Error)
		require.Error(t, ReplaceBirthdayFilter(failDB, u.ID, BirthdayFilterSelection{Mode: "include", CircleIDs: []string{c.ID}}))
	})
	t.Run("a failing user read surfaces as an error", func(t *testing.T) {
		failDB, _ := setupRouter(t)
		u := models.User{Username: "bf-edge-fail2", Password: "password123", Email: "bfef2@example.com"}
		require.NoError(t, failDB.Create(&u).Error)
		dbtest.HideTable(t, failDB, "users")
		_, err := LoadBirthdayFilter(failDB, u.ID)
		require.Error(t, err)
		c := models.Circle{ID: "11111111-1111-4111-8111-111111111111", UserID: u.ID, Name: "Y"}
		require.NoError(t, failDB.Create(&c).Error)
		require.Error(t, ReplaceBirthdayFilter(failDB, u.ID, BirthdayFilterSelection{Mode: "all"}), "writing the mode fails")
	})
}

// TestAccountBundleImport_BirthdayFilterStorageFailuresAbortTheImport: a write
// failure while adopting the bundle's filter fails the import rather than
// silently dropping the setting.
func TestAccountBundleImport_BirthdayFilterStorageFailuresAbortTheImport(t *testing.T) {
	logtest.AllowWarnings(t, "the import logs the failure it returns")
	bundle := &models.AccountBundle{
		Format: models.AccountBundleFormat, Version: models.AccountBundleVersion,
		BirthdayFilterMode: models.BirthdayFilterModeExclude,
		Plan: models.AccountBundlePlan{Circles: []models.AccountBundleCircle{
			{ID: "11111111-1111-4111-8111-111111111111", Name: "Kids", MemberUIDs: []string{}, BirthdayFilter: true},
		}},
	}
	t.Run("reading the destination's mode fails", func(t *testing.T) {
		db, _ := setupRouter(t)
		user := models.User{Username: "bf-imp-read", Password: "password123", Email: "bfir@example.com"}
		require.NoError(t, db.Create(&user).Error)
		failRead := func(tx *gorm.DB) {
			if strings.Contains(tx.Statement.SQL.String(), "birthday_filter_mode") {
				_ = tx.AddError(errors.New("injected mode read failure"))
			}
		}
		require.NoError(t, db.Callback().Row().After("gorm:row").Register("test:fail-mode-read-row", failRead))
		require.NoError(t, db.Callback().Query().After("gorm:query").Register("test:fail-mode-read", failRead))
		_, _, err := ExecuteSourceImportWithActions(t.Context(), db, user.ID, MapAccountBundle(bundle), map[string]SourceContactAction{}, nil)
		assert.Error(t, err)
	})
	t.Run("writing the adopted mode fails", func(t *testing.T) {
		db, _ := setupRouter(t)
		user := models.User{Username: "bf-imp-write", Password: "password123", Email: "bfiw@example.com"}
		require.NoError(t, db.Create(&user).Error)
		require.NoError(t, db.Exec(`CREATE TRIGGER fail_filter_mode_write BEFORE UPDATE OF birthday_filter_mode ON users
			BEGIN SELECT RAISE(ABORT, 'injected mode write failure'); END`).Error)
		_, _, err := ExecuteSourceImportWithActions(t.Context(), db, user.ID, MapAccountBundle(bundle), map[string]SourceContactAction{}, nil)
		assert.Error(t, err)
	})
}
