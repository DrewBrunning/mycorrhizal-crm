package caldav

// Issue #3464: the CalDAV paths name the owner (/caldav/calendars/<username>/)
// but the server must never trust that path for authorization. These tests
// authenticate as B and aim every read at A's collection or A's event: the
// response must be a 404 (or, for a REPORT, B's own objects only) and must
// never carry A's data.

import (
	"net/http"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

const propfindBody = `<?xml version="1.0" encoding="utf-8"?>` +
	`<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:displayname/></d:prop></d:propfind>`

const calendarQueryBody = `<?xml version="1.0" encoding="utf-8"?>` +
	`<c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">` +
	`<d:prop><d:getetag/><c:calendar-data/></d:prop>` +
	`<c:filter><c:comp-filter name="VCALENDAR"><c:comp-filter name="VEVENT"/></c:comp-filter></c:filter>` +
	`</c:calendar-query>`

func TestHandlerCrossUserPathsNeverServeAnotherUsersCalendar(t *testing.T) {
	gin.SetMode(gin.TestMode)
	db := dbtest.New(t)

	alice := models.User{Username: "alice", Password: "password123!A", Email: "alice@example.com"}
	bob := models.User{Username: "bob", Password: "password123!A", Email: "bob@example.com"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)

	aliceEvent := models.Activity{
		UserID: alice.ID,
		Title:  "Alice private lunch",
		Date:   time.Date(2026, 8, 1, 12, 0, 0, 0, time.UTC),
	}
	bobEvent := models.Activity{
		UserID: bob.ID,
		Title:  "Bob public lunch",
		Date:   time.Date(2026, 8, 2, 12, 0, 0, 0, time.UTC),
	}
	require.NoError(t, db.Create(&aliceEvent).Error)
	require.NoError(t, db.Create(&bobEvent).Error)

	h := NewHandler(db).GinHandler()

	aliceCalendar := "/caldav/calendars/" + alice.Username + "/"
	aliceEvents := aliceCalendar + "interactions/"
	aliceObject := aliceEvents + "interaction-" + aliceEvent.UUID + ".ics"
	bobCalendar := "/caldav/calendars/" + bob.Username + "/"
	bobEvents := bobCalendar + "interactions/"
	bobObject := bobEvents + "interaction-" + bobEvent.UUID + ".ics"

	// Positive control: B's own event is readable, so a 404 below is about
	// ownership, not a broken handler or session.
	w := doCalDAV(t, h, bob, http.MethodGet, bobObject, "", "")
	require.Equal(t, http.StatusOK, w.Code)
	assert.Contains(t, w.Body.String(), "SUMMARY:Bob public lunch")

	t.Run("GET another user's event is 404 and never leaks its title", func(t *testing.T) {
		w := doCalDAV(t, h, bob, http.MethodGet, aliceObject, "", "")
		assert.Equal(t, http.StatusNotFound, w.Code, "B must not read A's interaction object by path")
		assert.NotContains(t, w.Body.String(), "Alice private lunch")
		assert.NotContains(t, w.Body.String(), "BEGIN:VCALENDAR")
	})

	t.Run("PROPFIND another user's calendar is 404 or empty", func(t *testing.T) {
		w := doCalDAV(t, h, bob, "PROPFIND", aliceCalendar, propfindBody, "application/xml")
		assert.NotEqual(t, http.StatusInternalServerError, w.Code, "a cross-user PROPFIND must not be a server fault")
		assert.NotContains(t, w.Body.String(), "Alice private lunch")
		// go-webdav may answer 404 or an empty multistatus for a home-set
		// path the caller does not own; neither may describe A's calendar.
		assert.NotContains(t, w.Body.String(), alice.Username, "the response must not describe A's calendar")
	})

	t.Run("REPORT another user's collection returns B-only data", func(t *testing.T) {
		w := doCalDAV(t, h, bob, "REPORT", aliceEvents, calendarQueryBody, "application/xml")
		assert.NotEqual(t, http.StatusInternalServerError, w.Code, "a cross-user REPORT must not be a server fault")
		assert.NotContains(t, w.Body.String(), "Alice private lunch", "REPORT must never expose A's event")
		// The backend lists only the caller's rows, so a non-404 REPORT is
		// B's own collection, never A's.
		if w.Code != http.StatusNotFound {
			assert.Contains(t, w.Body.String(), "Bob public lunch", "a 2xx REPORT must contain only B's events")
		}
	})
}
