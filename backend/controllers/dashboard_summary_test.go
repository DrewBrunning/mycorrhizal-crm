package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func getDashboardSummary(t *testing.T, path string, router http.Handler) models.DashboardResponse {
	t.Helper()
	req, _ := http.NewRequest("GET", path, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var resp models.DashboardResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	return resp
}

// Issue #3254: the summary counts are always on the wire, even at zero.
func TestDashboardSummary_ZeroFieldsAreSerialized(t *testing.T) {
	_, router := setupRouter(t)
	router.GET("/dashboard", GetDashboard)
	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	var raw map[string]json.RawMessage
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))
	for _, k := range []string{"contacts_total", "favorites_total", "reminders_due_week_total"} {
		assert.JSONEqf(t, "0", string(raw[k]), "%s must be present as 0", k)
	}
}

func TestDashboardSummary_ContactsAndFavoritesTotals(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/dashboard", GetDashboard)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	// More favorites than the capped favorites block (10) shows.
	const favs = 13
	for i := 0; i < favs; i++ {
		require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Fav", IsFavorite: true}).Error)
	}
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Plain"}).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Arch", Archived: true}).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "ArchFav", Archived: true, IsFavorite: true}).Error)

	// Another user's contacts must never be counted.
	other := models.User{Username: "other-summary", Password: "x", Email: "other-summary@example.com"}
	require.NoError(t, db.Create(&other).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: other.ID, Firstname: "Theirs", IsFavorite: true}).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: other.ID, Firstname: "Theirs2"}).Error)

	resp := getDashboardSummary(t, "/dashboard", router)
	assert.Len(t, resp.Favorites, 10, "favorites block stays capped")
	assert.Equal(t, favs, resp.FavoritesTotal, "favorites_total is the true count")
	assert.Equal(t, favs+1, resp.ContactsTotal, "archived and other users' contacts are excluded")
}

// Issue #3254: week window is today through day 7 inclusive in the viewer's
// zone; overdue, completed, day 8 and other users' reminders are out.
func TestDashboardSummary_RemindersDueWeekBoundary(t *testing.T) {
	// 02:00Z on 10 Nov is 20:00 on 9 Nov in Chicago.
	router, uid, create := viewerTZRouter(t, time.Date(2026, 11, 10, 2, 0, 0, 0, time.UTC))
	chi, err := time.LoadLocation("America/Chicago")
	require.NoError(t, err)
	at := func(day int, hour int) time.Time { return time.Date(2026, 11, day, hour, 0, 0, 0, chi) }
	c1 := &models.Contact{UserID: uid, Firstname: "C"}
	create(c1)
	mk := func(remindAt time.Time, completed bool, user uint) {
		cid := c1.ID
		if user != uid {
			oc := &models.Contact{UserID: user, Firstname: "O"}
			create(oc)
			cid = oc.ID
		}
		create(&models.Reminder{ContactID: &cid, UserID: user, Message: "m", Recurrence: "once", RemindAt: remindAt, Completed: completed})
	}
	mk(at(8, 23), false, uid)  // yesterday: overdue, out
	mk(at(9, 0), false, uid)   // today 00:00: in
	mk(at(9, 23), false, uid)  // today late: in (earlier than "now+0")
	mk(at(16, 23), false, uid) // day 7 late: in
	mk(at(17, 0), false, uid)  // day 8 start: out
	mk(at(10, 9), true, uid)   // completed: out
	other := models.User{Username: "other-week", Password: "x", Email: "other-week@example.com"}
	create(&other)
	mk(at(10, 9), false, other.ID) // someone else's: out

	resp := getDashboardSummary(t, "/dashboard?tz=America/Chicago", router)
	assert.Equal(t, 3, resp.RemindersDueWeekTotal)
}

func TestDashboardSummary_RemindersDueWeekUsesRequestClockZone(t *testing.T) {
	// Without tz the server zone (UTC) decides: 02:00Z on 10 Nov is 10 Nov.
	router, uid, create := viewerTZRouter(t, time.Date(2026, 11, 10, 2, 0, 0, 0, time.UTC))
	c1 := &models.Contact{UserID: uid, Firstname: "C"}
	create(c1)
	create(&models.Reminder{ContactID: &c1.ID, UserID: uid, Message: "m", Recurrence: "once", RemindAt: time.Date(2026, 11, 9, 20, 0, 0, 0, time.UTC)})
	resp := getDashboardSummary(t, "/dashboard", router)
	assert.Equal(t, 0, resp.RemindersDueWeekTotal, "9 Nov is before today in UTC")
}
