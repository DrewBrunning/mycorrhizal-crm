package services

// Real-server CalDAV round trip (issue #3465 item 4). The CalDAV *pull* path
// has only ever been exercised against hand-written httptest servers; this leg
// seeds objects on a real Radicale/Baikal/Nextcloud calendar, pulls them
// through CalendarSyncService, and (with two-way enabled) edits one event and
// verifies the collection's other objects — an RRULE series and a TZID event
// carrying a VALARM — are still intact on the wire.
//
// It is wired into .github/workflows/carddav-e2e.yml, which reuses the same
// containers as the CardDAV reference-server matrix. Run locally with:
//
//	MYCORRHIZAL_CALDAV_SERVER_ID=radicale \
//	MYCORRHIZAL_CALDAV_SERVER_URL=http://127.0.0.1:5232 \
//	MYCORRHIZAL_CALDAV_USER=syncuser MYCORRHIZAL_CALDAV_PASSWORD=syncsecret \
//	go test ./services -run TestCalDAVReferenceServer_RoundTrip -v

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"strings"
	"testing"
	"time"

	"mycorrhizal/internal/citest"
	"mycorrhizal/models"

	"github.com/emersion/go-webdav"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

type calDAVReferenceLayout struct {
	id             string
	collectionPath func(baseURL, user string) string
}

var calDAVReferenceLayouts = map[string]calDAVReferenceLayout{
	"radicale": {
		id: "radicale",
		collectionPath: func(baseURL, user string) string {
			return baseURL + "/" + url.PathEscape(user) + "/interop/"
		},
	},
	"baikal": {
		id: "baikal",
		collectionPath: func(baseURL, user string) string {
			return baseURL + "/dav.php/calendars/" + url.PathEscape(user) + "/interop/"
		},
	},
	"nextcloud": {
		id: "nextcloud",
		collectionPath: func(baseURL, user string) string {
			return baseURL + "/remote.php/dav/calendars/" + url.PathEscape(user) + "/interop/"
		},
	},
}

func calDAVReferenceEnv(t *testing.T) (serverID, baseURL, user, password string) {
	t.Helper()
	serverID = os.Getenv("MYCORRHIZAL_CALDAV_SERVER_ID")
	if serverID == "" {
		serverID = os.Getenv("MYCORRHIZAL_CARDDAV_SERVER_ID")
	}
	if serverID == "" {
		serverID = "radicale"
	}
	baseURL = strings.TrimRight(os.Getenv("MYCORRHIZAL_CALDAV_SERVER_URL"), "/")
	if baseURL == "" {
		baseURL = strings.TrimRight(os.Getenv("MYCORRHIZAL_CARDDAV_SERVER_URL"), "/")
	}
	user = os.Getenv("MYCORRHIZAL_CALDAV_USER")
	if user == "" {
		user = os.Getenv("MYCORRHIZAL_CARDDAV_USER")
	}
	password = os.Getenv("MYCORRHIZAL_CALDAV_PASSWORD")
	if password == "" {
		password = os.Getenv("MYCORRHIZAL_CARDDAV_PASSWORD")
	}
	if baseURL == "" {
		citest.SkipOrRequire(t, "a real CalDAV server (MYCORRHIZAL_CALDAV_SERVER_URL) is required; run .github/workflows/carddav-e2e.yml")
	}
	if user == "" {
		user = "syncuser"
	}
	if password == "" {
		password = "syncsecret"
	}
	return serverID, baseURL, user, password
}

func calDAVRequest(t *testing.T, user, password, method, rawURL, body, contentType string) *http.Response {
	t.Helper()
	req, err := http.NewRequest(method, rawURL, strings.NewReader(body))
	require.NoError(t, err)
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	req.SetBasicAuth(user, password)
	resp, err := http.DefaultClient.Do(req)
	require.NoError(t, err, "%s %s must reach the server", method, rawURL)
	return resp
}

func ensureCalDAVCollection(t *testing.T, user, password, collectionPath string) {
	t.Helper()
	propfind := `<?xml version="1.0" encoding="utf-8"?>
<D:propfind xmlns:D="DAV:"><D:prop><D:resourcetype/></D:prop></D:propfind>`
	req, err := http.NewRequest("PROPFIND", collectionPath, strings.NewReader(propfind))
	require.NoError(t, err)
	req.Header.Set("Depth", "0")
	req.Header.Set("Content-Type", "application/xml; charset=utf-8")
	req.SetBasicAuth(user, password)
	resp, err := http.DefaultClient.Do(req)
	require.NoError(t, err)
	io.Copy(io.Discard, resp.Body)
	resp.Body.Close()
	if resp.StatusCode == http.StatusMultiStatus {
		return
	}

	mkcalendar := `<?xml version="1.0" encoding="utf-8"?>
<C:mkcalendar xmlns:D="DAV:" xmlns:C="urn:ietf:params:xml:ns:caldav">
  <D:set><D:prop>
    <D:displayname>Interop</D:displayname>
    <C:supported-calendar-component-set><C:comp name="VEVENT"/></C:supported-calendar-component-set>
  </D:prop></D:set>
</C:mkcalendar>`
	resp = calDAVRequest(t, user, password, "MKCALENDAR", collectionPath, mkcalendar, "application/xml; charset=utf-8")
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	require.Contains(t, []int{http.StatusCreated, http.StatusMethodNotAllowed, http.StatusConflict}, resp.StatusCode,
		"MKCALENDAR %s failed: %s (%s)", collectionPath, resp.Status, body)
}

func deleteAllCalDAVObjects(t *testing.T, baseURL, collectionPath, user, password string) {
	t.Helper()
	parsed, err := url.Parse(collectionPath)
	require.NoError(t, err)
	client, err := webdav.NewClient(webdav.HTTPClientWithBasicAuth(http.DefaultClient, user, password), collectionPath)
	require.NoError(t, err)
	infos, err := client.ReadDir(context.Background(), parsed.Path, false)
	if err != nil {
		// Freshly-created collections may not list yet; nothing to delete.
		t.Logf("caldav reference: initial listing: %v", err)
		return
	}
	for _, info := range infos {
		if info.Path == parsed.Path || info.IsDir {
			continue
		}
		resp := calDAVRequest(t, user, password, http.MethodDelete, baseURL+info.Path, "", "")
		io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
	}
}

func seedCalDAVObject(t *testing.T, user, password, collectionPath, name, raw string) {
	t.Helper()
	resp := calDAVRequest(t, user, password, http.MethodPut, collectionPath+name, raw, "text/calendar; charset=utf-8")
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	require.Contains(t, []int{http.StatusCreated, http.StatusNoContent}, resp.StatusCode,
		"PUT %s failed: %s (%s)", name, resp.Status, body)
}

func fetchCalDAVRaw(t *testing.T, user, password, collectionPath, name string) string {
	t.Helper()
	resp := calDAVRequest(t, user, password, http.MethodGet, collectionPath+name, "", "")
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	require.Equal(t, http.StatusOK, resp.StatusCode, "GET %s failed: %s (%s)", name, resp.Status, body)
	return string(body)
}

func TestCalDAVReferenceServer_RoundTrip(t *testing.T) {
	serverID, baseURL, user, password := calDAVReferenceEnv(t)
	layout, ok := calDAVReferenceLayouts[serverID]
	require.True(t, ok, "unknown CalDAV reference server %q — known: radicale, baikal, nextcloud", serverID)
	collectionPath := layout.collectionPath(baseURL, user)

	ensureCalDAVCollection(t, user, password, collectionPath)
	deleteAllCalDAVObjects(t, baseURL, collectionPath, user, password)

	loc, err := time.LoadLocation("Europe/Berlin")
	require.NoError(t, err)
	// The sync window is read from the services clock, which setupCalendarSyncTestDB
	// freezes at calendarTestNow: seeding from the wall clock puts the events
	// outside it once the two drift more than the window apart (issue #4590).
	now := calendarTestNow
	seriesStart := now.AddDate(0, 0, 2).Truncate(time.Minute)
	tzidStart := now.AddDate(0, 0, 4).Truncate(time.Minute)
	expectedOccurrences := []time.Time{seriesStart, seriesStart.AddDate(0, 0, 7), seriesStart.AddDate(0, 0, 14)}
	expectedTZID := tzidStart.UTC()

	seriesICS := fmt.Sprintf(`BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Mycorrhizal Test//EN
BEGIN:VEVENT
UID:interop-rrule
DTSTART;TZID=Europe/Berlin:%s
RRULE:FREQ=WEEKLY;COUNT=3
SUMMARY:Weekly interop series
BEGIN:VALARM
ACTION:DISPLAY
DESCRIPTION:Series reminder
TRIGGER:-PT15M
END:VALARM
END:VEVENT
END:VCALENDAR
`, seriesStart.In(loc).Format("20060102T150405"))

	tzidICS := fmt.Sprintf(`BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Mycorrhizal Test//EN
BEGIN:VEVENT
UID:interop-tzid
DTSTART;TZID=Europe/Berlin:%s
DTEND;TZID=Europe/Berlin:%s
SUMMARY:Timezone interop event
BEGIN:VALARM
ACTION:DISPLAY
DESCRIPTION:TZID reminder
TRIGGER:-PT10M
END:VALARM
END:VEVENT
END:VCALENDAR
`, tzidStart.In(loc).Format("20060102T150405"), tzidStart.In(loc).Add(time.Hour).Format("20060102T150405"))

	plainICS := fmt.Sprintf(`BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Mycorrhizal Test//EN
BEGIN:VEVENT
UID:interop-plain
DTSTART:%s
SUMMARY:Plain interop event
END:VEVENT
END:VCALENDAR
`, now.AddDate(0, 0, 6).Truncate(time.Minute).Format("20060102T150405Z"))

	seedCalDAVObject(t, user, password, collectionPath, "series.ics", seriesICS)
	seedCalDAVObject(t, user, password, collectionPath, "tzid.ics", tzidICS)
	seedCalDAVObject(t, user, password, collectionPath, "plain.ics", plainICS)

	db := setupCalendarSyncTestDB(t)
	cfg := calendarTestConfig()
	syncUser := createCalendarTestUser(t, db)
	sub := newTestSubscription(t, db, cfg, syncUser.ID, collectionPath, user, password)
	service := NewCalendarSyncService(false)

	stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err, "initial CalDAV pull from %s", serverID)
	assert.Equal(t, CalendarSyncStats{Created: 5}, stats, "3 weekly occurrences + the TZID event + the plain event")

	// The RRULE occurrences keep their real dates and the TZID event is
	// converted to the correct UTC instant.
	var links []models.CalendarEventLink
	require.NoError(t, db.Where("subscription_id = ?", sub.ID).Find(&links).Error)
	byUID := map[string]models.CalendarEventLink{}
	for _, link := range links {
		byUID[link.UID] = link
	}
	for _, occurrence := range expectedOccurrences {
		uid := "interop-rrule#" + occurrence.UTC().Format("20060102T150405Z")
		link, ok := byUID[uid]
		require.True(t, ok, "missing RRULE occurrence %s", uid)
		var activity models.Activity
		require.NoError(t, db.First(&activity, link.ActivityID).Error)
		assert.True(t, occurrence.UTC().Equal(activity.Date), "occurrence %s date = %s", uid, activity.Date)
	}
	tzidLink, ok := byUID["interop-tzid"]
	require.True(t, ok, "missing TZID event")
	var tzidActivity models.Activity
	require.NoError(t, db.First(&tzidActivity, tzidLink.ActivityID).Error)
	assert.True(t, expectedTZID.Equal(tzidActivity.Date), "TZID event date = %s, want %s", tzidActivity.Date, expectedTZID)

	// Two-way: edit the plain event locally. The RRULE series and the TZID
	// event are untouched and must still carry their RRULE/TZID/VALARM on the
	// wire — the pull/push cycle must not rewrite or degrade them.
	cfg.CalDAVTwoWayEnabled = true
	plainLink, ok := byUID["interop-plain"]
	require.True(t, ok, "missing plain event")
	require.NoError(t, db.Model(&models.CalendarEventLink{}).Where("id = ?", plainLink.ID).
		UpdateColumn("updated_at", now.Add(-time.Minute)).Error)
	var plainActivity models.Activity
	require.NoError(t, db.First(&plainActivity, plainLink.ActivityID).Error)
	plainActivity.Title = "Plain interop event (edited locally)"
	require.NoError(t, db.Save(&plainActivity).Error)

	stats, err = service.SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err, "two-way sync from %s", serverID)
	assert.Equal(t, 1, stats.Updated, "the local edit must be pushed once")

	require.NoError(t, db.First(&plainLink, plainLink.ID).Error)
	assert.NotEmpty(t, plainLink.RemoteETag, "the stored RemoteETag must be non-empty (SabreDAV may keep the old value on a rewritten PUT)")

	seriesRaw := fetchCalDAVRaw(t, user, password, collectionPath, "series.ics")
	assert.Contains(t, seriesRaw, "RRULE:FREQ=WEEKLY;COUNT=3", "the recurring series must still carry its RRULE")
	assert.Contains(t, seriesRaw, "TZID=Europe/Berlin", "the recurring series must still carry its TZID")
	assert.Contains(t, seriesRaw, "BEGIN:VALARM", "the recurring series must still carry its VALARM")

	tzidRaw := fetchCalDAVRaw(t, user, password, collectionPath, "tzid.ics")
	assert.Contains(t, tzidRaw, "TZID=Europe/Berlin", "the unedited TZID event must survive the push")
	assert.Contains(t, tzidRaw, "BEGIN:VALARM", "the unedited TZID event's VALARM must survive the push")

	plainRaw := fetchCalDAVRaw(t, user, password, collectionPath, "plain.ics")
	assert.Contains(t, plainRaw, "Plain interop event (edited locally)", "the edited event must be pushed")
}
