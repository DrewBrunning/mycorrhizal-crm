package controllers

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"strconv"
	"strings"
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4063: POST /contacts/:id/reminders passed the raw path value to GORM's
// inline-condition form, which treats a non-numeric string as SQL.

const reminderBody = `{"message":"call","remind_at":"2030-01-02T00:00:00Z","recurrence":"once","by_mail":false}`

// injectionSeed returns the router's own user's contact and a second user's
// contact.
func injectionSeed(t *testing.T, db *gorm.DB) (own, foreign models.Contact) {
	t.Helper()
	var user models.User
	require.NoError(t, db.First(&user).Error)
	other := models.User{Username: "victim", Password: "password123", Email: "victim@example.com"}
	require.NoError(t, db.Create(&other).Error)
	own = models.Contact{UserID: user.ID, Firstname: "Own"}
	require.NoError(t, db.Create(&own).Error)
	foreign = models.Contact{UserID: other.ID, Firstname: "Foreign"}
	require.NoError(t, db.Create(&foreign).Error)
	return own, foreign
}

func sendRaw(router http.Handler, method, path, body string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, path, strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

func reminderCount(t *testing.T, db *gorm.DB) int64 {
	t.Helper()
	var n int64
	require.NoError(t, db.Unscoped().Model(&models.Reminder{}).Count(&n).Error)
	return n
}

func TestCreateReminderMalformedContactIDIs400(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/contacts/:id/reminders", withValidated(func() any { return &models.ReminderInput{} }), CreateReminder)
	injectionSeed(t, db)

	for _, id := range []string{"abc", "not-a-number", "-1", "1.5", "null,null", "99999999999999999999999"} {
		w := sendRaw(router, http.MethodPost, "/contacts/"+url.PathEscape(id)+"/reminders", reminderBody)
		assert.Equal(t, http.StatusBadRequest, w.Code, "id %q: %s", id, w.Body.String())
		assert.Contains(t, w.Body.String(), `"INVALID_INPUT"`, "id %q", id)
	}
	assert.Zero(t, reminderCount(t, db))
}

func TestCreateReminderContactIDPathSQLInjection(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/contacts/:id/reminders", withValidated(func() any { return &models.ReminderInput{} }), CreateReminder)
	own, foreign := injectionSeed(t, db)

	f := strconv.FormatUint(uint64(foreign.ID), 10)
	o := strconv.FormatUint(uint64(own.ID), 10)
	for _, payload := range []string{
		o + " ) OR 1=1 --",
		f + " ) OR 1=1 --",
		"0 ) OR contacts.id = " + f + " --",
		"id = " + f + " OR 1=1",
	} {
		w := sendRaw(router, http.MethodPost, "/contacts/"+url.PathEscape(payload)+"/reminders", reminderBody)
		assert.Equal(t, http.StatusBadRequest, w.Code, "payload %q: %s", payload, w.Body.String())
	}
	assert.Zero(t, reminderCount(t, db), "no reminder may be created for any contact")
}

func TestCreateReminderForeignContactIDIs404(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/contacts/:id/reminders", withValidated(func() any { return &models.ReminderInput{} }), CreateReminder)
	_, foreign := injectionSeed(t, db)

	for _, id := range []string{strconv.FormatUint(uint64(foreign.ID), 10), "999999", "0"} {
		w := sendRaw(router, http.MethodPost, "/contacts/"+id+"/reminders", reminderBody)
		assert.Equal(t, http.StatusNotFound, w.Code, "id %q: %s", id, w.Body.String())
	}
	assert.Zero(t, reminderCount(t, db))
}

// The other mutating /contacts/:id handlers that load a contact must reject an
// injection-shaped id before any query too.
func TestMutatingContactRoutesRejectInjectionShapedID(t *testing.T) {
	db, router := setupRouter(t)
	_, foreign := injectionSeed(t, db)

	body := withValidated
	router.PUT("/contacts/:id", body(func() any { return &models.ContactRecordInput{} }), UpdateContact)
	router.DELETE("/contacts/:id", DeleteContact)
	router.POST("/contacts/:id/archive", ArchiveContact)
	router.POST("/contacts/:id/unarchive", UnarchiveContact)
	router.POST("/contacts/:id/favorite", FavoriteContact)
	router.POST("/contacts/:id/unfavorite", UnfavoriteContact)
	router.POST("/contacts/:id/notes", body(func() any { return &models.NoteInput{} }), CreateNote)
	router.POST("/contacts/:id/activities", body(func() any { return &models.ContactActivitiesInput{} }), AddContactToActivities)

	id := url.PathEscape("0 ) OR contacts.id = " + strconv.FormatUint(uint64(foreign.ID), 10) + " --")
	for _, rt := range []struct{ method, suffix, body string }{
		{http.MethodPut, "", `{}`},
		{http.MethodDelete, "", ""},
		{http.MethodPost, "/archive", ""},
		{http.MethodPost, "/unarchive", ""},
		{http.MethodPost, "/favorite", ""},
		{http.MethodPost, "/unfavorite", ""},
		{http.MethodPost, "/notes", `{"content":"x","date":"2030-01-02T00:00:00Z"}`},
		{http.MethodPost, "/activities", `{}`},
	} {
		w := sendRaw(router, rt.method, "/contacts/"+id+rt.suffix, rt.body)
		assert.Equal(t, http.StatusBadRequest, w.Code, "%s %s: %s", rt.method, rt.suffix, w.Body.String())
	}

	var after models.Contact
	require.NoError(t, db.First(&after, foreign.ID).Error, "foreign contact must survive")
	assert.Equal(t, "Foreign", after.Firstname)
	assert.False(t, after.Archived)
}
