package services

import (
	"context"
	"fmt"
	"io"
	"mycorrhizal/config"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// ---------------------------------------------------------------------------
// T13 two-way calendar sync (T13)
//
// Conflict policy under test (documented in pushLocalEdits' doc comment):
// local-wins on both-changed, no automatic deletions in either direction.
// The mock server below serves events with ETags via REPORT and records PUTs
// (body + If-Match), so every case is exercised against a real HTTP client.
// ---------------------------------------------------------------------------

// mockCalendarServer is a minimal CalDAV collection under test: serves one
// event with an ETag on REPORT, and records PUTs. putStatus can force a 412
// on the first PUT to exercise the both-changed retry path.
type mockCalendarServer struct {
	server    *httptest.Server
	mu        sync.Mutex
	event     string // the current remote VEVENT (inside a VCALENDAR)
	etag      string
	puts      []mockPut
	putStatus func(ifMatch string) int // nil => 200
	gets      int                      // GETs of the event object (the push's read-merge-write fetch)
	// onGet, when set, runs inside each GET (mock lock held) and may change
	// m.event / m.etag to emulate a concurrent remote edit.
	onGet func(m *mockCalendarServer)
	// getStatus / getBody, when set, override the GET response (a failing or
	// garbled fetch during the push).
	getStatus int
	getBody   string
}

type mockPut struct {
	body    string
	ifMatch string
}

func newMockCalendarServer(event, etag string) *mockCalendarServer {
	m := &mockCalendarServer{event: event, etag: etag}
	m.server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		m.mu.Lock()
		defer m.mu.Unlock()
		if r.Method == http.MethodGet {
			m.gets++
			if m.onGet != nil {
				m.onGet(m)
			}
			if m.getStatus != 0 {
				w.WriteHeader(m.getStatus)
				return
			}
			if m.getBody != "" {
				_, _ = io.WriteString(w, m.getBody)
				return
			}
			if m.event == "" {
				w.WriteHeader(http.StatusNotFound)
				return
			}
			w.Header().Set("Content-Type", "text/calendar; charset=utf-8")
			if m.etag != "" {
				w.Header().Set("ETag", m.etag)
			}
			_, _ = io.WriteString(w, m.event)
			return
		}
		if r.Method == http.MethodPut {
			body, _ := io.ReadAll(r.Body)
			ifMatch := r.Header.Get("If-Match")
			status := http.StatusOK
			if m.putStatus != nil {
				status = m.putStatus(ifMatch)
			}
			m.puts = append(m.puts, mockPut{body: string(body), ifMatch: ifMatch})
			w.Header().Set("ETag", `"etag-after-put"`)
			w.WriteHeader(status)
			return
		}
		// REPORT (calendar-query). The getetag is emitted exactly as the test
		// supplied it (strong, weak W/"..." or bare); the sync transport
		// normalizes the wire form before go-webdav unquotes it (issue #2003).
		// An empty event means an empty collection (the remote event vanished).
		w.Header().Set("Content-Type", "application/xml; charset=utf-8")
		w.WriteHeader(http.StatusMultiStatus)
		if m.event == "" {
			fmt.Fprint(w, `<?xml version="1.0" encoding="utf-8"?>`+"\n"+
				`<d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">`+"\n"+
				`</d:multistatus>`)
			return
		}
		escaped := strings.ReplaceAll(strings.ReplaceAll(m.event, "&", "&amp;"), "<", "&lt;")
		fmt.Fprintf(w, `<?xml version="1.0" encoding="utf-8"?>`+"\n"+
			`<d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">`+"\n"+
			`<d:response><d:href>/calendars/test/event1.ics</d:href>`+"\n"+
			`<d:propstat><d:prop><c:calendar-data>%s</c:calendar-data><d:getetag>%s</d:getetag></d:prop>`+"\n"+
			`<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>`+"\n"+
			`</d:multistatus>`, escaped, m.etag)
	}))
	return m
}

func (m *mockCalendarServer) Close() { m.server.Close() }

func (m *mockCalendarServer) putCount() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.puts)
}

func (m *mockCalendarServer) lastPut() *mockPut {
	m.mu.Lock()
	defer m.mu.Unlock()
	if len(m.puts) == 0 {
		return nil
	}
	return &m.puts[len(m.puts)-1]
}

func twoWayConfig() config.Config {
	cfg := calendarTestConfig()
	cfg.CalDAVTwoWayEnabled = true
	return cfg
}

func vcalendarWith(vevent string) string {
	return "BEGIN:VCALENDAR\nVERSION:2.0\nPRODID:-//Test//EN\n" + vevent + "\nEND:VCALENDAR"
}

func importedVEvent(summary string) string {
	return "BEGIN:VEVENT\nUID:event-1\nSUMMARY:" + summary + "\nDTSTART:" + icalDate(2) + "\nEND:VEVENT"
}

// loadLinkAndActivity fetches the subscription's single link + its activity.
func loadLinkAndActivity(t *testing.T, db *gorm.DB, sub *models.CalendarSubscription) (models.CalendarEventLink, models.Activity) {
	t.Helper()
	var link models.CalendarEventLink
	require.NoError(t, db.Where("subscription_id = ?", sub.ID).First(&link).Error)
	var activity models.Activity
	require.NoError(t, db.First(&activity, link.ActivityID).Error)
	return link, activity
}

// editActivityLocally renames the activity after backdating the link's
// updated_at by a minute, so the "edited since last sync" ordering
// (activity.UpdatedAt after link.UpdatedAt) is explicit instead of depending
// on the wall-clock resolution between two saves.
func editActivityLocally(t *testing.T, db *gorm.DB, sub *models.CalendarSubscription, activity *models.Activity, title string) {
	t.Helper()
	link, _ := loadLinkAndActivity(t, db, sub)
	require.NoError(t, db.Model(&models.CalendarEventLink{}).Where("id = ?", link.ID).
		UpdateColumn("updated_at", time.Now().Add(-time.Minute)).Error)
	activity.Title = title
	require.NoError(t, db.Save(activity).Error)
}

func TestTwoWay_LocalOnlyChangePushesWithIfMatch(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-remote-1"`)
	defer mock.Close()

	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	assert.Equal(t, CalendarSyncStats{Created: 1}, stats)

	link, activity := loadLinkAndActivity(t, db, sub)
	assert.Equal(t, "etag-remote-1", link.RemoteETag, "the remote ETag must be captured on import")
	assert.Equal(t, "/calendars/test/event1.ics", link.RemotePath, "the remote path must be captured on import")

	// Local edit: user renames the activity. Remote stays unchanged.
	editActivityLocally(t, db, sub, &activity, "Local rename")

	stats, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	assert.Equal(t, CalendarSyncStats{Skipped: 1, Updated: 1}, stats, "import skips the unchanged remote, push updates the local edit")

	put := mock.lastPut()
	require.NotNil(t, put, "a local edit must be pushed back out")
	assert.Equal(t, `"etag-remote-1"`, put.ifMatch, "the push must carry the stored ETag as If-Match")
	assert.Contains(t, put.body, "Local rename")
	assert.Contains(t, put.body, "UID:event-1", "the push must reuse the remote event's UID so it updates in place")

	// No sync loop: a subsequent sync sees the pushed content as in sync and
	// must not push again.
	pushesBefore := mock.putCount()
	stats, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	assert.Equal(t, pushesBefore, mock.putCount(), "an unchanged state must not be pushed again")
	_ = stats
}

// TestTwoWay_PushRetryReusesRemoteUIDNoDuplicate is the INT-03 (#466) case for
// the caldav-push-event operation: after a push fails transiently, the next
// sync retries it, and the retry PUT targets the same remote object (same UID,
// same If-Match ETag) — a retry cannot create a duplicate event.
func TestTwoWay_PushRetryReusesRemoteUIDNoDuplicate(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: subscription sync failed")
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-remote-1"`)
	defer mock.Close()

	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	// Local edit, then make the first push attempt fail transiently.
	_, activity := loadLinkAndActivity(t, db, sub)
	editActivityLocally(t, db, sub, &activity, "Local rename")

	var putAttempts int
	mock.mu.Lock()
	mock.putStatus = func(string) int {
		putAttempts++
		if putAttempts == 1 {
			return http.StatusInternalServerError
		}
		return http.StatusOK
	}
	mock.mu.Unlock()

	// First sync: the push fails, so the run errors and the edit stays pending.
	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.ErrorIs(t, err, ErrCalendarUnreachable, "a failed push must surface as a run error")
	var reloaded models.CalendarSubscription
	require.NoError(t, db.First(&reloaded, sub.ID).Error)
	assert.Nil(t, reloaded.TerminalFailureAt, "a transient push failure is not terminal")

	// Second sync: the push is retried and lands.
	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	mock.mu.Lock()
	defer mock.mu.Unlock()
	require.Len(t, mock.puts, 2, "the push was retried exactly once")
	for i, p := range mock.puts {
		assert.Contains(t, p.body, "UID:event-1", "PUT %d must target the remote event's own UID", i)
		assert.Equal(t, `"etag-remote-1"`, p.ifMatch, "PUT %d must carry the stored If-Match so it updates in place", i)
	}
}

// TestTwoWay_WeakAndBareETagsImportAndPush guards the issue #2003 acceptance
// case: a REPORT carrying a weak or bare getetag imports cleanly, an unchanged
// rerun is a no-op, and a local edit pushes with the normalized strong
// If-Match. (If-Match compares strong entity-tags per RFC 9110; a server whose
// stored validator is weak or bare may not match it — the next test pins that
// 412/local-wins path.)
func TestTwoWay_WeakAndBareETagsImportAndPush(t *testing.T) {
	cases := map[string]struct {
		wire   string
		stored string
	}{
		"weak": {wire: `W/"weak-etag-1"`, stored: "weak-etag-1"},
		"bare": {wire: `bare-etag-1`, stored: "bare-etag-1"},
	}
	for name, tc := range cases {
		t.Run(name, func(t *testing.T) {
			db := setupCalendarSyncTestDB(t)
			cfg := twoWayConfig()
			user := createCalendarTestUser(t, db)

			mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), tc.wire)
			defer mock.Close()

			sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
			service := NewCalendarSyncService(false)

			stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
			require.NoError(t, err)
			assert.Equal(t, CalendarSyncStats{Created: 1}, stats)

			link, activity := loadLinkAndActivity(t, db, sub)
			assert.Equal(t, tc.stored, link.RemoteETag,
				"the weak/bare wire ETag must be stored in the normalized strong form")

			// A second run with no local edit is a no-op.
			_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
			require.NoError(t, err)
			assert.Equal(t, 0, mock.putCount(), "an unchanged imported event must not be pushed")

			// A local edit pushes one PUT with the normalized If-Match.
			editActivityLocally(t, db, sub, &activity, "Local rename")

			_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
			require.NoError(t, err)
			require.Equal(t, 1, mock.putCount(), "the local edit must be pushed exactly once when accepted")
			put := mock.lastPut()
			require.NotNil(t, put)
			assert.Equal(t, `"`+tc.stored+`"`, put.ifMatch,
				"the push must send the normalized strong If-Match, not the weak/bare wire form")
			assert.Contains(t, put.body, "Local rename")

			// The pushed state must not be pushed again.
			_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
			require.NoError(t, err)
			assert.Equal(t, 1, mock.putCount(), "the pushed content must converge and not re-push")
		})
	}
}

// TestTwoWay_WeakAndBareETagsWireFormMismatchNeverPushesUnconditionally pins the
// other branch: a server that only accepts its own weak/bare wire form rejects
// the normalized strong If-Match with 412. Since issue #3445 the push never
// retries without a precondition (that overwrote whatever the remote held), so
// the edit is not pushed: exactly two conditional PUTs, no unconditional one,
// and the local edit stays on the activity for the next sync.
func TestTwoWay_WeakAndBareETagsWireFormMismatchNeverPushesUnconditionally(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test legitimately logs: calendar push conflict")
	cases := map[string]struct {
		wire   string
		stored string
	}{
		"weak": {wire: `W/"weak-etag-1"`, stored: "weak-etag-1"},
		"bare": {wire: `bare-etag-1`, stored: "bare-etag-1"},
	}
	for name, tc := range cases {
		t.Run(name, func(t *testing.T) {
			db := setupCalendarSyncTestDB(t)
			cfg := twoWayConfig()
			user := createCalendarTestUser(t, db)

			mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), tc.wire)
			defer mock.Close()

			// Emulate a server that string-compares If-Match against the exact
			// validator it issued: our normalized strong form does not match.
			mock.putStatus = func(ifMatch string) int {
				if ifMatch == "" || ifMatch == tc.wire {
					return http.StatusOK
				}
				return http.StatusPreconditionFailed
			}

			sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
			service := NewCalendarSyncService(false)

			_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
			require.NoError(t, err)

			_, activity := loadLinkAndActivity(t, db, sub)
			editActivityLocally(t, db, sub, &activity, "Local edit")

			_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
			require.NoError(t, err, "a push conflict is recorded, it does not fail the sync")

			require.Equal(t, 2, mock.putCount(), "one attempt plus exactly one retry after re-fetching")
			for i, p := range mock.puts {
				assert.Equal(t, `"`+tc.stored+`"`, p.ifMatch, "PUT %d must stay conditional", i)
			}
			assert.Equal(t, 2, mock.gets, "each attempt re-fetches the remote object")

			_, activity = loadLinkAndActivity(t, db, sub)
			assert.Equal(t, "Local edit", activity.Title, "the local edit must not be lost")
		})
	}
}

// TestTwoWay_EmptyETagImportsAndPushesWithoutIfMatch is the issue #2003
// follow-up acceptance case: an empty <getetag> must not fail the whole sync
// in go-webdav's strconv.Unquote(""), and a later local edit is pushed
// without a precondition because there is no validator to compare.
func TestTwoWay_EmptyETagImportsAndPushesWithoutIfMatch(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	// An empty string renders a paired-empty <d:getetag></d:getetag>.
	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), "")
	defer mock.Close()

	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err, "an empty getetag must not fail the sync")
	assert.Equal(t, CalendarSyncStats{Created: 1}, stats)

	link, activity := loadLinkAndActivity(t, db, sub)
	assert.Empty(t, link.RemoteETag, "an empty wire ETag degrades to an empty stored validator")

	editActivityLocally(t, db, sub, &activity, "Local rename")

	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	require.Equal(t, 1, mock.putCount(), "the local edit must still be pushed")
	assert.Equal(t, "", mock.lastPut().ifMatch, "without a validator the push must not invent one")
	assert.Contains(t, mock.lastPut().body, "Local rename")
}

// TestPutCalendarObjectPreservesEscapedResponseETag pins the write-path
// counterpart of the transport normalization: the ETag stored after a PUT is
// the server's opaque value, not the intermediate strconv.Quote escaping. A
// backslash is valid in an RFC 9110 opaque-tag, and keeping the extra escape
// would make every later If-Match miss (spurious 412 on each push).
func TestPutCalendarObjectPreservesEscapedResponseETag(t *testing.T) {
	base := &cannedRoundTripper{resp: &http.Response{
		StatusCode: http.StatusOK,
		Header:     http.Header{"Etag": []string{`"a\b"`}},
		Body:       io.NopCloser(strings.NewReader("")),
	}}
	client := &http.Client{Transport: &calendarRoundTripper{base: base}}
	remoteURL, err := url.Parse("https://remote.example/calendars/test/event1.ics")
	require.NoError(t, err)

	cal := activityToICalendar("event-1", &models.Activity{Title: "Pushed", Date: Now()})
	etag, status, err := putCalendarObject(context.Background(), client, remoteURL, cal, "")
	require.NoError(t, err)
	assert.Equal(t, http.StatusOK, status)
	assert.Equal(t, `a\b`, etag, "the stored ETag must be the opaque value the server issued")
}

func TestTwoWay_RemoteOnlyChangePullsWithoutPush(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-remote-1"`)
	defer mock.Close()

	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	// Remote changes; local stays untouched.
	mock.mu.Lock()
	mock.event = vcalendarWith(importedVEvent("Remote change"))
	mock.etag = `"etag-remote-2"`
	mock.mu.Unlock()

	stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	assert.Equal(t, CalendarSyncStats{Updated: 1}, stats)

	_, activity := loadLinkAndActivity(t, db, sub)
	assert.Equal(t, "Remote change", activity.Title, "a remote-only change pulls into the activity")
	assert.Equal(t, 0, mock.putCount(), "a remote-only change must not push anything")
}

// TestTwoWay_BothChanged_LocalFieldsWinOnTheFreshRemoteObject: when both sides
// edited, the push reads the remote object as it is NOW, replaces only the four
// synced fields (local-wins for those) and PUTs it with the ETag it just read,
// so nothing else the remote changed is overwritten (issue #3445).
func TestTwoWay_BothChanged_LocalFieldsWinOnTheFreshRemoteObject(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-remote-1"`)
	defer mock.Close()

	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	// Local edit AND remote edit before the next sync.
	_, activity := loadLinkAndActivity(t, db, sub)
	editActivityLocally(t, db, sub, &activity, "Local edit wins")

	mock.mu.Lock()
	mock.event = vcalendarWith("BEGIN:VEVENT\nUID:event-1\nSUMMARY:Remote edit\nDTSTART:" + icalDate(2) + "\nX-REMOTE-ONLY:kept\nEND:VEVENT")
	mock.etag = `"etag-remote-2"`
	mock.mu.Unlock()

	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	require.Equal(t, 1, mock.putCount(), "one conditional PUT")
	put := mock.puts[0]
	assert.Equal(t, `"etag-remote-2"`, put.ifMatch, "the PUT carries the ETag of the object it just read, not the stale stored one")
	assert.Contains(t, put.body, "SUMMARY:Local edit wins")
	assert.Contains(t, put.body, "X-REMOTE-ONLY:kept", "what the remote changed outside the synced fields survives")

	_, activity = loadLinkAndActivity(t, db, sub)
	assert.Equal(t, "Local edit wins", activity.Title, "the local edit must survive a both-changed sync (local-wins)")
}

func TestTwoWay_LocalDeleteIsRespectedAndNotPushed(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-remote-1"`)
	defer mock.Close()

	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	// User deletes the imported activity.
	_, _ = loadLinkAndActivity(t, db, sub)
	require.NoError(t, db.Where("title = ?", "Original").Delete(&models.Activity{}).Error)

	stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	assert.Equal(t, CalendarSyncStats{Skipped: 2}, stats, "the deleted activity is not re-imported and nothing is pushed")
	assert.Equal(t, 0, mock.putCount(), "a local deletion must never be pushed to the remote calendar")
}

func TestTwoWay_RemoteDeleteDoesNotDeleteLocalActivity(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := twoWayConfig()
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-remote-1"`)
	defer mock.Close()

	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	// The event disappears from the remote (could be deleted — or just moved
	// out of the rolling window). The local activity must survive untouched.
	mock.mu.Lock()
	mock.event = ""
	mock.mu.Unlock()

	stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	assert.Equal(t, CalendarSyncStats{}, stats)

	_, activity := loadLinkAndActivity(t, db, sub)
	assert.Equal(t, "Original", activity.Title, "an absent remote event must not delete the local activity")
	assert.False(t, activity.DeletedAt.Valid)
}

func TestTwoWay_DisabledConfigNeverPushes(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := calendarTestConfig() // CalDAVTwoWayEnabled = false
	user := createCalendarTestUser(t, db)

	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-remote-1"`)
	defer mock.Close()

	sub := newTestSubscription(t, db, cfg, user.ID, mock.server.URL+"/calendars/test/", "", "")
	service := NewCalendarSyncService(false)

	_, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)

	_, activity := loadLinkAndActivity(t, db, sub)
	editActivityLocally(t, db, sub, &activity, "Edited")

	_, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	assert.Equal(t, 0, mock.putCount(), "two-way is opt-in; default config must never write to the remote")
}
