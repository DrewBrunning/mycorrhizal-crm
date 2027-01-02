package services

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/i18n"
	"mycorrhizal/internal/dbfault"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// captureResend installs a fake Resend API endpoint that records each
// rendered reminder email and answers with the requested status, so the
// schedule-math mutation tests can assert what sendReminderEmail actually
// sends rather than only that it did not error.
type capturedResendEmail struct {
	To      string
	Subject string
	HTML    string
}

func captureResend(t *testing.T, status int) (<-chan capturedResendEmail, config.Config) {
	t.Helper()
	emails := make(chan capturedResendEmail, 4)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			To      []string `json:"to"`
			Subject string   `json:"subject"`
			HTML    string   `json:"html"`
		}
		_ = json.NewDecoder(r.Body).Decode(&body)
		emails <- capturedResendEmail{
			To:      strings.Join(body.To, ","),
			Subject: body.Subject,
			HTML:    body.HTML,
		}
		if status != 0 && status != http.StatusOK {
			w.WriteHeader(status)
			_, _ = w.Write([]byte(`{"message":"injected failure"}`))
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]string{"id": "email_ok"})
	}))
	t.Cleanup(srv.Close)
	orig := resendBaseURLOverride
	resendBaseURLOverride = srv.URL + "/"
	t.Cleanup(func() { resendBaseURLOverride = orig })

	cfg := config.Config{
		UseResend:        true,
		ResendAPIKey:     "test",
		ResendFromEmail:  "noreply@example.com",
		ReminderTimezone: "UTC",
	}
	return emails, cfg
}

func nextCapturedEmail(t *testing.T, emails <-chan capturedResendEmail) capturedResendEmail {
	t.Helper()
	select {
	case e := <-emails:
		return e
	case <-time.After(3 * time.Second):
		t.Fatal("expected a reminder email to be sent")
		return capturedResendEmail{}
	}
}

func newReminderEmailUser(t *testing.T, db *gorm.DB, language, dateFormat string) models.User {
	t.Helper()
	user := models.User{Username: "reminder-email-user", Password: "password123", Email: "reminder@example.com"}
	require.NoError(t, db.Create(&user).Error)
	user.Language = language
	user.DateFormat = dateFormat
	return user
}

func warningMessages(rec *logtest.Recorder) []string {
	var out []string
	for _, w := range rec.Warnings() {
		out = append(out, w.Message)
	}
	return out
}

// Empty language and date format fall back to English and the EU default
// (DD.MM.YYYY), and the rendered digest names the reminder's contact.
func TestSendReminderEmail_DefaultLanguageDateFormatAndContactName(t *testing.T) {
	require.NoError(t, i18n.Init())
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)
	logtest.Guard(t)

	user := newReminderEmailUser(t, db, "", "")
	contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&contact).Error)
	reminder := models.Reminder{
		UserID:    user.ID,
		ContactID: &contact.ID,
		Message:   "Follow up with Ada",
		RemindAt:  time.Date(2030, time.June, 15, 9, 0, 0, 0, time.UTC),
	}

	emails, cfg := captureResend(t, http.StatusOK)
	require.NoError(t, sendReminderEmail(context.Background(), user, []models.Reminder{reminder}, cfg, db))

	email := nextCapturedEmail(t, emails)
	assert.Equal(t, "Your Daily Reminders", email.Subject)
	assert.Contains(t, email.HTML, "Ada Lovelace")
	assert.Contains(t, email.HTML, "Follow up with Ada")
	assert.Contains(t, email.HTML, "15.06.2030", "empty date format must default to EU DD.MM.YYYY")
}

// A configured language and date format are what the email renders, not the
// hard-coded English/EU defaults.
func TestSendReminderEmail_UsesConfiguredLanguageAndDateFormat(t *testing.T) {
	require.NoError(t, i18n.Init())
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)
	logtest.Guard(t)

	user := newReminderEmailUser(t, db, "de", "us")
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Grace",
		Lastname:  "Hopper",
		Birthday:  "--06-15",
	}
	require.NoError(t, db.Create(&contact).Error)
	reminder := models.Reminder{
		UserID:    user.ID,
		ContactID: &contact.ID,
		Message:   "Catch up with Grace",
		RemindAt:  time.Date(2030, time.June, 15, 9, 0, 0, 0, time.UTC),
	}

	emails, cfg := captureResend(t, http.StatusOK)
	require.NoError(t, sendReminderEmail(context.Background(), user, []models.Reminder{reminder}, cfg, db))

	email := nextCapturedEmail(t, emails)
	assert.Equal(t, "Tägliche Erinnerungen", email.Subject)
	assert.Contains(t, email.HTML, "Kontakt")
	assert.Contains(t, email.HTML, "Grace Hopper")
	assert.Contains(t, email.HTML, "06/15/2030")
	assert.Contains(t, email.HTML, "06/15", "birthday date must use the configured US format")
}

// A known contact resolves to its name; a dangling contact id and a reminder
// with no contact id both fall back to the localized unknown-contact label.
func TestSendReminderEmail_ContactNamesAndUnknownFallbacks(t *testing.T) {
	require.NoError(t, i18n.Init())
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)
	logtest.Guard(t)

	user := newReminderEmailUser(t, db, "en", "iso")
	contact := models.Contact{UserID: user.ID, Firstname: "Grace", Lastname: "Hopper"}
	require.NoError(t, db.Create(&contact).Error)
	missingID := contact.ID + 999
	at := time.Date(2030, time.June, 15, 9, 0, 0, 0, time.UTC)
	reminders := []models.Reminder{
		{UserID: user.ID, ContactID: &contact.ID, Message: "known-contact", RemindAt: at},
		{UserID: user.ID, ContactID: &missingID, Message: "missing-contact", RemindAt: at},
		{UserID: user.ID, Message: "no-contact", RemindAt: at},
	}

	emails, cfg := captureResend(t, http.StatusOK)
	require.NoError(t, sendReminderEmail(context.Background(), user, reminders, cfg, db))

	email := nextCapturedEmail(t, emails)
	assert.Contains(t, email.HTML, "known-contact")
	assert.Contains(t, email.HTML, "missing-contact")
	assert.Contains(t, email.HTML, "no-contact")
	assert.Contains(t, email.HTML, "Grace Hopper")
	assert.Contains(t, email.HTML, "Unknown")
	assert.NotContains(t, email.HTML, "Grace Hopper Unknown")
}

// Reminders with no ContactID must skip the contact batch lookup entirely:
// the only query sendReminderEmail issues is the birthday lookup.
func TestSendReminderEmail_ReminderWithoutContactSkipsContactLookup(t *testing.T) {
	require.NoError(t, i18n.Init())
	useFakeClock(t, reminderTestNow)
	db := dbtest.New(t, dbtest.WithFaults())
	logtest.Guard(t)

	user := newReminderEmailUser(t, db, "en", "iso")
	reminder := models.Reminder{
		UserID:   user.ID,
		Message:  "no linked contact",
		RemindAt: time.Date(2030, time.June, 15, 9, 0, 0, 0, time.UTC),
	}

	inj := dbfault.For(db)
	require.NotNil(t, inj)
	inj.Record()
	emails, cfg := captureResend(t, http.StatusOK)
	require.NoError(t, sendReminderEmail(context.Background(), user, []models.Reminder{reminder}, cfg, db))

	email := nextCapturedEmail(t, emails)
	assert.Contains(t, email.HTML, "no linked contact")
	assert.Contains(t, email.HTML, "Unknown")
	stmts := inj.Statements()
	require.Len(t, stmts, 1, "only the birthday query should run when no reminder has a contact")
	assert.Equal(t, "query", stmts[0].Verb)
	assert.Equal(t, "contacts", stmts[0].Table)
}

// A failed contact or birthday lookup is logged and the digest still renders
// and sends with whatever data succeeded.
func TestSendReminderEmail_FailedLookupsStillSend(t *testing.T) {
	require.NoError(t, i18n.Init())
	useFakeClock(t, reminderTestNow)

	t.Run("contact lookup fails", func(t *testing.T) {
		db := dbtest.New(t, dbtest.WithFaults())
		user := newReminderEmailUser(t, db, "en", "iso")
		contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
		require.NoError(t, db.Create(&contact).Error)
		birthday := models.Contact{UserID: user.ID, Firstname: "Birthday", Lastname: "Person", Birthday: "--06-15"}
		require.NoError(t, db.Create(&birthday).Error)
		reminder := models.Reminder{
			UserID:    user.ID,
			ContactID: &contact.ID,
			Message:   "contact lookup failure",
			RemindAt:  time.Date(2030, time.June, 15, 9, 0, 0, 0, time.UTC),
		}

		rec := logtest.Capture(t)
		emails, cfg := captureResend(t, http.StatusOK)
		inj := dbfault.For(db)
		require.NotNil(t, inj)
		inj.FailNth(1)
		require.NoError(t, sendReminderEmail(context.Background(), user, []models.Reminder{reminder}, cfg, db))

		fired, ok := inj.Fired()
		require.True(t, ok, "expected the first query to be the contact lookup")
		assert.Equal(t, "query", fired.Verb)
		assert.Equal(t, "contacts", fired.Table)

		email := nextCapturedEmail(t, emails)
		assert.Contains(t, email.HTML, "contact lookup failure")
		assert.Contains(t, email.HTML, "Unknown")
		assert.NotContains(t, email.HTML, "Ada Lovelace")
		assert.Contains(t, email.HTML, "Birthday Person", "the birthday lookup must still run after a failed contact lookup")

		msgs := warningMessages(rec)
		assert.Contains(t, msgs, "Failed to batch-fetch contacts for reminder email")
		assert.NotContains(t, msgs, "Failed to fetch birthdays for email, continuing without them")
	})

	t.Run("birthday lookup fails", func(t *testing.T) {
		db := dbtest.New(t, dbtest.WithFaults())
		user := newReminderEmailUser(t, db, "en", "iso")
		contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
		require.NoError(t, db.Create(&contact).Error)
		birthday := models.Contact{UserID: user.ID, Firstname: "Birthday", Lastname: "Person", Birthday: "--06-15"}
		require.NoError(t, db.Create(&birthday).Error)
		reminder := models.Reminder{
			UserID:    user.ID,
			ContactID: &contact.ID,
			Message:   "birthday lookup failure",
			RemindAt:  time.Date(2030, time.June, 15, 9, 0, 0, 0, time.UTC),
		}

		rec := logtest.Capture(t)
		emails, cfg := captureResend(t, http.StatusOK)
		inj := dbfault.For(db)
		require.NotNil(t, inj)
		inj.FailNth(2)
		require.NoError(t, sendReminderEmail(context.Background(), user, []models.Reminder{reminder}, cfg, db))

		fired, ok := inj.Fired()
		require.True(t, ok, "expected the second query to be the birthday lookup")
		assert.Equal(t, "query", fired.Verb)
		assert.Equal(t, "contacts", fired.Table)

		email := nextCapturedEmail(t, emails)
		assert.Contains(t, email.HTML, "birthday lookup failure")
		assert.Contains(t, email.HTML, "Ada Lovelace")
		assert.NotContains(t, email.HTML, "Birthday Person")

		msgs := warningMessages(rec)
		assert.Contains(t, msgs, "Failed to fetch birthdays for email, continuing without them")
		assert.NotContains(t, msgs, "Failed to batch-fetch contacts for reminder email")
	})
}

// A user with no email address is skipped with an explicit warning before any
// rendering or sending work happens.
func TestSendReminderEmail_MissingEmailSkipsBeforeRendering(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "no-email-user", Password: "password123"}

	rec := logtest.Capture(t)
	emails, cfg := captureResend(t, http.StatusOK)
	require.NoError(t, sendReminderEmail(context.Background(), user, nil, cfg, db))

	msgs := warningMessages(rec)
	assert.Contains(t, msgs, "Skipping reminder email because user email is missing")
	select {
	case e := <-emails:
		t.Fatalf("unexpected email sent: %+v", e)
	default:
	}
}

func TestSendReminderEmail_PropagatesSendFailure(t *testing.T) {
	require.NoError(t, i18n.Init())
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)
	_ = logtest.Capture(t)

	user := newReminderEmailUser(t, db, "en", "iso")
	contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&contact).Error)
	reminder := models.Reminder{
		UserID:    user.ID,
		ContactID: &contact.ID,
		Message:   "send failure",
		RemindAt:  time.Date(2030, time.June, 15, 9, 0, 0, 0, time.UTC),
	}

	_, cfg := captureResend(t, http.StatusInternalServerError)
	require.Error(t, sendReminderEmail(context.Background(), user, []models.Reminder{reminder}, cfg, db))
}

// Batch cadence derivation must apply the union of named qualifying types
// without narrowing an empty-list (default) policy's activities.
func TestListOverdueCadences_BatchQualifyingTypeFilter(t *testing.T) {
	db, user, _ := setupCadenceServiceTestDB(t)
	now := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)

	defaultContact := models.Contact{UserID: user.ID, Firstname: "Default"}
	require.NoError(t, db.Create(&defaultContact).Error)
	seedActivity(t, db, user, defaultContact, models.InteractionTypeMeal, now.AddDate(0, 0, -40))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: defaultContact.VCardUID, TargetIntervalDays: 30,
	}).Error)

	namedContact := models.Contact{UserID: user.ID, Firstname: "Named"}
	require.NoError(t, db.Create(&namedContact).Error)
	seedActivity(t, db, user, namedContact, models.InteractionTypeCall, now.AddDate(0, 0, -40))
	seedActivity(t, db, user, namedContact, models.InteractionTypeMeal, now.AddDate(0, 0, -1))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: namedContact.VCardUID, TargetIntervalDays: 30,
		QualifyingTypes: []string{models.InteractionTypeCall},
	}).Error)

	unlistedContact := models.Contact{UserID: user.ID, Firstname: "Unlisted"}
	require.NoError(t, db.Create(&unlistedContact).Error)
	seedActivity(t, db, user, unlistedContact, models.InteractionTypeMeal, now.AddDate(0, 0, -1))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: unlistedContact.VCardUID, TargetIntervalDays: 30,
		QualifyingTypes: []string{models.InteractionTypeCall},
	}).Error)

	visitContact := models.Contact{UserID: user.ID, Firstname: "Visit"}
	require.NoError(t, db.Create(&visitContact).Error)
	seedActivity(t, db, user, visitContact, models.InteractionTypeVisit, now.AddDate(0, 0, -40))
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: visitContact.VCardUID, TargetIntervalDays: 30,
		QualifyingTypes: []string{models.InteractionTypeVisit},
	}).Error)

	overdue, err := ListOverdueCadences(db, user.ID, now)
	require.NoError(t, err)
	require.Len(t, overdue, 3)

	byName := make(map[string]OverdueCadence, len(overdue))
	for _, o := range overdue {
		byName[o.ContactName] = o
	}
	require.Contains(t, byName, "Default", "a default policy's meal interaction must not be filtered out by other policies' named types")
	assert.Contains(t, byName, "Named")
	assert.Contains(t, byName, "Visit")
	assert.NotContains(t, byName, "Unlisted")
	assert.Equal(t, 10, byName["Named"].Health.OverdueBy, "the unlisted meal must not reset the named policy's cadence")
}

func TestDeriveHealth_OverdueBoundary(t *testing.T) {
	now := time.Date(2026, time.March, 10, 12, 0, 0, 0, time.UTC)
	at := func(day int) *time.Time {
		t := time.Date(2026, time.March, day, 0, 0, 0, 0, time.UTC)
		return &t
	}
	cases := []struct {
		name         string
		last         *time.Time
		intervalDays int
		wantOverdue  int
	}{
		{"due tomorrow is not overdue", at(10), 1, 0},
		{"due today is not overdue", at(9), 1, 0},
		{"due yesterday is one day overdue", at(8), 1, 1},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			health := deriveHealth(tc.last, tc.intervalDays, now)
			assert.Equal(t, tc.wantOverdue, health.OverdueBy)
		})
	}
}

// SendReminders returns the number of successful per-channel sends; a
// decremented tally would report a negative count even though delivery worked.
func TestSendReminders_ReturnsSuccessfulSendCount(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db, _ := setupRouter(t)

	user := newReminderEmailUser(t, db, "en", "iso")
	contact := models.Contact{UserID: user.ID, Firstname: "Due", Lastname: "Person"}
	require.NoError(t, db.Create(&contact).Error)
	byMail := true
	reminder := models.Reminder{
		UserID:     user.ID,
		ContactID:  &contact.ID,
		Message:    "count the successful send",
		ByMail:     &byMail,
		RemindAt:   reminderTestNow.Add(-time.Hour),
		Recurrence: "once",
	}
	require.NoError(t, db.Create(&reminder).Error)

	orig := sendReminderEmailFn
	sendReminderEmailFn = func(context.Context, models.User, []models.Reminder, config.Config, *gorm.DB) error {
		return nil
	}
	t.Cleanup(func() { sendReminderEmailFn = orig })

	cfg := config.Config{
		UseResend:        true,
		ResendAPIKey:     "test",
		ResendFromEmail:  "noreply@example.com",
		ReminderTime:     "12:00",
		ReminderTimezone: "UTC",
	}
	n, err := SendReminders(db, cfg)
	require.NoError(t, err)
	assert.Equal(t, 1, n, "one successful channel send must be counted")
}

// With no due reminders there is nothing to look up deliveries for: the
// sendRemindersAt pass must query reminders and users only.
func TestSendRemindersAt_NoRemindersSkipsDeliveryLookup(t *testing.T) {
	useFakeClock(t, reminderTestNow)
	db := dbtest.New(t, dbtest.WithFaults())
	inj := dbfault.For(db)
	require.NotNil(t, inj)
	inj.Record()

	n, err := sendRemindersAt(db, config.Config{ReminderTimezone: "UTC"}, reminderTestNow)
	require.NoError(t, err)
	assert.Zero(t, n)

	stmts := inj.Statements()
	require.Len(t, stmts, 2, "only the reminder fetch and the user scan should run")
	assert.Equal(t, "query", stmts[0].Verb)
	assert.Equal(t, "reminders", stmts[0].Table)
	assert.Equal(t, "query", stmts[1].Verb)
	assert.Equal(t, "users", stmts[1].Table)
}

func hasLogMessage(rec *logtest.Recorder, message string) bool {
	for _, r := range rec.Records() {
		if r.Message == message {
			return true
		}
	}
	return false
}

// The emitted webhooks summary is logged only when the run actually emitted
// at least one overdue webhook.
func TestProcessOverdueCadences_LogsOnlyWhenEmitting(t *testing.T) {
	now := time.Date(2026, time.October, 20, 12, 0, 0, 0, time.UTC)

	t.Run("no overdue policy logs no emitted summary", func(t *testing.T) {
		useFakeClock(t, now)
		db := dbtest.New(t)
		user := models.User{Username: "cadence-log-idle", Password: "x", Email: "cadence-log-idle@example.com"}
		require.NoError(t, db.Create(&user).Error)
		contact := models.Contact{UserID: user.ID, Firstname: "NotDue"}
		require.NoError(t, db.Create(&contact).Error)
		require.NoError(t, db.Create(&models.CadencePolicy{
			UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30,
		}).Error)
		rec := logtest.Capture(t)

		emitted, err := ProcessOverdueCadences(db, config.Config{ReminderTimezone: "UTC"})
		require.NoError(t, err)
		assert.Zero(t, emitted)
		assert.False(t, hasLogMessage(rec, "cadence: emitted overdue webhooks"))
	})

	t.Run("overdue policy logs the emitted summary", func(t *testing.T) {
		useFakeClock(t, now)
		db := dbtest.New(t)
		t.Cleanup(WaitForWebhookGoroutines)
		user := models.User{Username: "cadence-log", Password: "x", Email: "cadence-log@example.com"}
		require.NoError(t, db.Create(&user).Error)
		contact := models.Contact{UserID: user.ID, Firstname: "Neglected"}
		require.NoError(t, db.Create(&contact).Error)
		require.NoError(t, db.Create(&models.Activity{
			UserID: user.ID, Title: "Last call", Date: now.AddDate(0, 0, -40),
			Type: models.InteractionTypeCall, Contacts: []models.Contact{contact},
		}).Error)
		require.NoError(t, db.Create(&models.CadencePolicy{
			UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30,
		}).Error)

		rec := logtest.Capture(t)
		emitted, err := ProcessOverdueCadences(db, config.Config{ReminderTimezone: "UTC"})
		require.NoError(t, err)
		assert.Equal(t, 1, emitted)
		assert.True(t, hasLogMessage(rec, "cadence: emitted overdue webhooks"))
	})
}

// A far-future current date exercises the skip-ahead estimate for every
// recurrence: the next occurrence must stay anchored to the original schedule
// and not overshoot it.
func TestNextScheduledOccurrence_ShortcutFarFuture(t *testing.T) {
	anchor := time.Date(2000, time.January, 31, 0, 0, 0, 0, time.UTC)
	current := time.Date(2035, time.June, 15, 0, 0, 0, 0, time.UTC)
	cases := []struct {
		recurrence string
		want       time.Time
	}{
		{"weekly", time.Date(2035, time.June, 18, 0, 0, 0, 0, time.UTC)},
		{"monthly", time.Date(2035, time.June, 30, 0, 0, 0, 0, time.UTC)},
		{"quarterly", time.Date(2035, time.July, 31, 0, 0, 0, 0, time.UTC)},
		{"six-months", time.Date(2035, time.July, 31, 0, 0, 0, 0, time.UTC)},
		{"yearly", time.Date(2036, time.January, 31, 0, 0, 0, 0, time.UTC)},
	}
	for _, tc := range cases {
		t.Run(tc.recurrence, func(t *testing.T) {
			assert.Equal(t, tc.want, NextScheduledOccurrence(anchor, current, tc.recurrence))
		})
	}
}
