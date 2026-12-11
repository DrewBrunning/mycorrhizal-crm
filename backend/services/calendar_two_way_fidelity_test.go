package services

import (
	"context"
	"net/http"
	"strings"
	"testing"
	"time"

	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/emersion/go-ical"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3445: a two-way push must edit the remote object, not rebuild it.
// These pin the data-loss cases: recurring series, attendees/organizer/alarms,
// TZID and X- properties, and the never-unconditional retry.

const recurringSeriesEvent = "BEGIN:VEVENT\nUID:series-1\nSUMMARY:Weekly sync\nDTSTART:20260105T090000Z\nDTEND:20260105T100000Z\n" +
	"RRULE:FREQ=WEEKLY;COUNT=400\nATTENDEE;CN=Bob:mailto:bob@example.com\nEND:VEVENT"

func TestTwoWayFidelity_RecurringOccurrenceEditIsNeverPushed(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(recurringSeriesEvent), `"etag-series-1"`)
	defer mock.Close()
	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	require.Greater(t, stats.Created, 1, "the series imports as several occurrence activities")

	link, activity := loadLinkAndActivity(t, db, sub)
	require.Contains(t, link.UID, "#", "an occurrence link carries the occurrence in its UID")
	editActivityLocally(t, db, sub, &activity, "Renamed occurrence")

	for i := 0; i < 2; i++ { // twice: the second run must not push either
		_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
		require.NoError(t, err)
	}
	assert.Zero(t, mock.putCount(), "editing one occurrence must not PUT anything to the series resource")
	assert.Zero(t, mock.gets, "nothing is even fetched for a read-only series")

	_, activity = loadLinkAndActivity(t, db, sub)
	assert.Equal(t, "Renamed occurrence", activity.Title, "the local edit stays local")
}

// richEventDay is the local (Berlin) calendar day of the rich event: a few days
// ahead, so it is inside the sync window whenever the tests run.
func richEventDay() string { return time.Now().UTC().AddDate(0, 0, 3).Format("20060102") }

// richSingleEvent is one event carrying everything the old rebuild destroyed.
func richSingleEvent() string {
	day := richEventDay()
	return "BEGIN:VTIMEZONE\nTZID:Europe/Berlin\nBEGIN:STANDARD\nDTSTART:19701025T030000\nTZOFFSETFROM:+0200\nTZOFFSETTO:+0100\nEND:STANDARD\nEND:VTIMEZONE\n" +
		"BEGIN:VEVENT\nUID:event-1\nSUMMARY:Planning\nDESCRIPTION:Agenda\nLOCATION:Berlin\n" +
		"DTSTART;TZID=Europe/Berlin:" + day + "T100000\nDTEND;TZID=Europe/Berlin:" + day + "T110000\n" +
		"ORGANIZER;CN=Alice:mailto:alice@example.com\nATTENDEE;CN=Bob;PARTSTAT=ACCEPTED:mailto:bob@example.com\n" +
		"X-FOO:bar\nBEGIN:VALARM\nACTION:DISPLAY\nTRIGGER:-PT15M\nDESCRIPTION:Reminder\nEND:VALARM\nEND:VEVENT"
}

func TestTwoWayFidelity_SingleEventKeepsEveryOtherLine(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(richSingleEvent()), `"etag-1"`)
	defer mock.Close()
	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	_, activity := loadLinkAndActivity(t, db, sub)
	editActivityLocally(t, db, sub, &activity, "Planning (moved to room 2)")

	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	require.Equal(t, 1, mock.putCount())
	put := mock.lastPut()
	assert.Equal(t, `"etag-1"`, put.ifMatch)
	body := strings.ReplaceAll(put.body, "\r\n", "\n")
	for _, want := range []string{
		"SUMMARY:Planning (moved to room 2)",
		"DESCRIPTION:Agenda",
		"LOCATION:Berlin",
		"DTSTART;TZID=Europe/Berlin:" + richEventDay() + "T100000",
		"DTEND;TZID=Europe/Berlin:" + richEventDay() + "T110000",
		"ORGANIZER;CN=Alice:mailto:alice@example.com",
		"ATTENDEE;CN=Bob;PARTSTAT=ACCEPTED:mailto:bob@example.com",
		"X-FOO:bar",
		"BEGIN:VTIMEZONE",
		"TZID:Europe/Berlin",
		"BEGIN:VALARM",
		"TRIGGER:-PT15M",
		"END:VALARM",
	} {
		assert.Contains(t, body, want, "the pushed object must still contain %q", want)
	}
	assert.NotContains(t, body, "SUMMARY:Planning\n", "the old title is replaced")
}

func TestTwoWayFidelity_ChangedTimeMovesDTENDAndLocationEditsLand(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(richSingleEvent()), `"etag-1"`)
	defer mock.Close()
	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	_, activity := loadLinkAndActivity(t, db, sub)
	activity.Location = ""
	activity.Description = "New agenda"
	activity.Date = activity.Date.Add(2 * time.Hour)
	editActivityLocally(t, db, sub, &activity, activity.Title)

	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	body := strings.ReplaceAll(mock.lastPut().body, "\r\n", "\n")
	assert.Contains(t, body, "DESCRIPTION:New agenda")
	assert.NotContains(t, body, "LOCATION:", "a cleared location is removed")
	assert.Contains(t, body, "DTSTART:"+activity.Date.UTC().Format("20060102T150405Z"), "a changed start is written in UTC")
	assert.Contains(t, body, "DTEND:"+activity.Date.UTC().Add(time.Hour).Format("20060102T150405Z"), "the event keeps its one-hour length")
	assert.Contains(t, body, "X-FOO:bar")
	assert.Contains(t, body, "TRIGGER:-PT15M")
}

func TestTwoWayFidelity_A412TriggersOneRefetchAndAConditionalRetry(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-1"`)
	defer mock.Close()
	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)
	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	_, activity := loadLinkAndActivity(t, db, sub)
	editActivityLocally(t, db, sub, &activity, "Local rename")

	// The first PUT loses a race: the object changed after our GET.
	mock.mu.Lock()
	mock.gets = 0
	gets := 0
	mock.onGet = func(m *mockCalendarServer) {
		gets++
		if gets == 2 {
			m.etag = `"etag-3"`
		}
	}
	first := true
	mock.putStatus = func(ifMatch string) int {
		if first {
			first = false
			mock.etag = `"etag-2"` // the remote moves on before the retry's GET
			return http.StatusPreconditionFailed
		}
		return http.StatusOK
	}
	mock.mu.Unlock()

	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	require.Equal(t, 2, mock.putCount())
	assert.Equal(t, 2, mock.gets, "exactly one re-fetch after the 412")
	assert.Equal(t, `"etag-1"`, mock.puts[0].ifMatch)
	assert.Equal(t, `"etag-3"`, mock.puts[1].ifMatch, "the retry carries the re-fetched ETag")
	for _, p := range mock.puts {
		assert.NotEmpty(t, p.ifMatch, "no unconditional PUT, ever")
	}
}

func TestTwoWayFidelity_TwoRejectionsRecordAConflictAndLeaveTheEditPending(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test legitimately logs: calendar push conflict")
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-1"`)
	defer mock.Close()
	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)
	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	_, activity := loadLinkAndActivity(t, db, sub)
	editActivityLocally(t, db, sub, &activity, "Local rename")

	mock.mu.Lock()
	mock.putStatus = func(string) int { return http.StatusPreconditionFailed }
	mock.mu.Unlock()

	stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err, "a conflict is recorded, not a failed run")
	assert.Equal(t, 2, stats.Skipped, "the unchanged remote is skipped on import, and the unpushed edit is counted as skipped")
	assert.Equal(t, 2, mock.putCount())
	for _, p := range mock.puts {
		assert.NotEmpty(t, p.ifMatch)
	}
	link, _ := loadLinkAndActivity(t, db, sub)
	assert.Equal(t, "etag-1", link.RemoteETag, "the link is not advanced past an edit that was not pushed")

	// The edit is still pending, so the next sync tries again and succeeds.
	mock.mu.Lock()
	mock.putStatus = nil
	mock.mu.Unlock()
	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	assert.Equal(t, 3, mock.putCount())
}

func TestTwoWayFidelity_RemoteObjectThatIsNotAPlainSingleEventIsLeftAlone(t *testing.T) {
	cases := map[string]string{
		"recurring master under a plain UID": "BEGIN:VEVENT\nUID:event-1\nSUMMARY:S\nDTSTART:" + icalDate(2) + "\nRRULE:FREQ=DAILY;COUNT=1\nEND:VEVENT",
	}
	for name, vevent := range cases {
		t.Run(name, func(t *testing.T) {
			cal, err := decodeTestCalendar(vcalendarWith(vevent))
			require.NoError(t, err)
			assert.False(t, mergeActivityIntoCalendar(cal, "event-1", &testActivity), "must refuse to rewrite")
		})
	}
	t.Run("a UID the object does not contain", func(t *testing.T) {
		cal, err := decodeTestCalendar(vcalendarWith(importedVEvent("S")))
		require.NoError(t, err)
		assert.False(t, mergeActivityIntoCalendar(cal, "another-uid", &testActivity))
	})
	t.Run("a master with overrides sharing its UID", func(t *testing.T) {
		two := importedVEvent("S") + "\nBEGIN:VEVENT\nUID:event-1\nRECURRENCE-ID:" + icalDate(2) + "\nSUMMARY:O\nDTSTART:" + icalDate(2) + "\nEND:VEVENT"
		cal, err := decodeTestCalendar(vcalendarWith(two))
		require.NoError(t, err)
		assert.False(t, mergeActivityIntoCalendar(cal, "event-1", &testActivity))
	})
}

var testActivity = models.Activity{Title: "T", Date: time.Now().UTC()}

func decodeTestCalendar(raw string) (*ical.Calendar, error) {
	return ical.NewDecoder(strings.NewReader(raw)).Decode()
}

func TestTwoWayFidelity_RemoteTurnedRecurringSinceImportIsNotRewritten(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-1"`)
	defer mock.Close()
	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)
	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	_, activity := loadLinkAndActivity(t, db, sub)
	editActivityLocally(t, db, sub, &activity, "Local rename")

	// Between the import and the push the remote event became a series.
	mock.mu.Lock()
	mock.onGet = func(m *mockCalendarServer) {
		m.event = vcalendarWith("BEGIN:VEVENT\nUID:event-1\nSUMMARY:S\nDTSTART:" + icalDate(2) + "\nRRULE:FREQ=DAILY;COUNT=3\nEND:VEVENT")
	}
	mock.mu.Unlock()

	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	assert.Zero(t, mock.putCount(), "an object that is no longer a plain single event must not be rewritten")
}

func TestTwoWayFidelity_RemoteEventGoneBetweenImportAndPushFailsTheRunWithoutWriting(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test legitimately logs: subscription sync failed")
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-1"`)
	defer mock.Close()
	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)
	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	_, activity := loadLinkAndActivity(t, db, sub)
	editActivityLocally(t, db, sub, &activity, "Local rename")

	mock.mu.Lock()
	mock.onGet = func(m *mockCalendarServer) { m.event = "" } // 404 on the push's GET
	mock.mu.Unlock()

	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.ErrorIs(t, err, ErrCalendarNotFound)
	assert.Zero(t, mock.putCount(), "nothing is created from a local edit when the remote object is gone")
}

func TestTwoWayFidelity_MultiDayLocalRangeReplacesTheRemoteTimes(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	withDuration := "BEGIN:VEVENT\nUID:event-1\nSUMMARY:Trip\nDTSTART:" + icalDate(2) + "\nDURATION:PT1H\nX-KEEP:yes\nEND:VEVENT"
	mock := newMockCalendarServer(vcalendarWith(withDuration), `"etag-1"`)
	defer mock.Close()
	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)
	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	_, activity := loadLinkAndActivity(t, db, sub)
	end := activity.Date.AddDate(0, 0, 2)
	activity.EndDate = &end
	editActivityLocally(t, db, sub, &activity, activity.Title)

	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	body := strings.ReplaceAll(mock.lastPut().body, "\r\n", "\n")
	assert.Contains(t, body, "DTSTART;VALUE=DATE:")
	assert.Contains(t, body, "DTEND;VALUE=DATE:")
	assert.NotContains(t, body, "DURATION", "DTEND and DURATION are mutually exclusive")
	assert.Contains(t, body, "X-KEEP:yes")
}

func TestSameOptionalTime(t *testing.T) {
	now := time.Now()
	later := now.Add(time.Hour)
	assert.True(t, sameOptionalTime(nil, nil))
	assert.False(t, sameOptionalTime(&now, nil))
	assert.False(t, sameOptionalTime(nil, &now))
	assert.True(t, sameOptionalTime(&now, &now))
	assert.False(t, sameOptionalTime(&now, &later))
}

func TestTwoWayFidelity_AFailingOrGarbledFetchFailsTheRunWithoutWriting(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test legitimately logs: subscription sync failed")
	cases := map[string]struct {
		set  func(m *mockCalendarServer)
		want error
	}{
		"server error":  {func(m *mockCalendarServer) { m.getStatus = http.StatusInternalServerError }, ErrCalendarUnreachable},
		"not iCalendar": {func(m *mockCalendarServer) { m.getBody = "this is not an iCalendar object" }, ErrCalendarInvalidData},
	}
	for name, tc := range cases {
		t.Run(name, func(t *testing.T) {
			db := setupCalendarSyncTestDB(t)
			cfg := twoWayConfig()
			user := createCalendarTestUser(t, db)

			mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-1"`)
			defer mock.Close()
			sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
			service := NewCalendarSyncService(false)
			_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
			require.NoError(t, err)
			_, activity := loadLinkAndActivity(t, db, sub)
			editActivityLocally(t, db, sub, &activity, "Local rename")

			mock.mu.Lock()
			tc.set(mock)
			mock.mu.Unlock()

			_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
			require.ErrorIs(t, err, tc.want)
			assert.Zero(t, mock.putCount(), "a push never writes after a failed read")
		})
	}
}
