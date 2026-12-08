package controllers

import (
	"bytes"
	"encoding/json"
	"fmt"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Characterization tests for the note/activity REST write paths (issue #3349,
// ADR 0047 §3). They pin the behaviour — error ordering, details, stale-write
// byte-identity — that moved into services/note_write.go and
// services/activity_write.go, so the extraction is provably behaviour-preserving.

func charDo(t *testing.T, h http.Handler, method, path string, body any, hdr map[string]string) *httptest.ResponseRecorder {
	t.Helper()
	var buf bytes.Buffer
	if body != nil {
		require.NoError(t, json.NewEncoder(&buf).Encode(body))
	}
	req := httptest.NewRequest(method, path, &buf)
	req.Header.Set("Content-Type", "application/json")
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, req)
	return w
}

func charErr(t *testing.T, w *httptest.ResponseRecorder) map[string]any {
	t.Helper()
	var m map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &m))
	return m
}

func TestCharacterization_NoteCreateErrorOrdering(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/contacts/:id/notes", middleware.ValidateJSONMiddleware(&models.NoteInput{}), CreateNote)
	router.POST("/notes", middleware.ValidateJSONMiddleware(&models.NoteInput{}), CreateUnassignedNote)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	date := time.Date(2026, 1, 2, 0, 0, 0, 0, time.UTC)

	// Contact-scoped: a missing contact (404, with details.id) wins over empty content.
	w := charDo(t, router, "POST", "/contacts/9999/notes", map[string]any{"content": "", "date": date}, nil)
	assert.Equal(t, http.StatusNotFound, w.Code)
	assert.Contains(t, w.Body.String(), "9999")

	// Unassigned: empty content (422) wins over a missing contact_id.
	w = charDo(t, router, "POST", "/notes", map[string]any{"content": "", "date": date, "contact_id": 9999}, nil)
	assert.Equal(t, http.StatusUnprocessableEntity, w.Code)
	assert.Contains(t, w.Body.String(), "note_requires_content_or_image")

	// Unassigned with a missing contact and content: 404 with no details.id.
	w = charDo(t, router, "POST", "/notes", map[string]any{"content": "x", "date": date, "contact_id": 9999}, nil)
	assert.Equal(t, http.StatusNotFound, w.Code)
	assert.NotContains(t, w.Body.String(), "9999")

	// awaiting_images permits empty content.
	w = charDo(t, router, "POST", "/notes", map[string]any{"content": "", "date": date, "awaiting_images": true}, nil)
	assert.Equal(t, http.StatusOK, w.Code)

	// A foreign user's contact is a 404, not a link.
	other := models.User{Username: "other", Password: "password123", Email: "o@example.com"}
	require.NoError(t, db.Create(&other).Error)
	foreign := models.Contact{UserID: other.ID, Firstname: "F"}
	require.NoError(t, db.Create(&foreign).Error)
	w = charDo(t, router, "POST", "/notes", map[string]any{"content": "x", "date": date, "contact_id": foreign.ID}, nil)
	assert.Equal(t, http.StatusNotFound, w.Code)
	w = charDo(t, router, "POST", fmt.Sprintf("/contacts/%d/notes", foreign.ID), map[string]any{"content": "x", "date": date}, nil)
	assert.Equal(t, http.StatusNotFound, w.Code)
	var n int64
	require.NoError(t, db.Model(&models.Note{}).Where("user_id = ?", user.ID).Count(&n).Error)
	assert.Equal(t, int64(1), n, "only the awaiting_images note exists")
}

func TestCharacterization_NoteUpdateOrderingAndStale(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/notes/:id", middleware.ValidateJSONMiddleware(&models.NoteInput{}), UpdateNote)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	date := time.Date(2026, 1, 2, 0, 0, 0, 0, time.UTC)
	note := models.Note{UserID: user.ID, Content: "orig", Date: date}
	require.NoError(t, db.Create(&note).Error)
	path := fmt.Sprintf("/notes/%d", note.ID)

	// Stale If-Match wins over invalid (empty) content, and leaves the row untouched.
	var before models.Note
	require.NoError(t, db.First(&before, note.ID).Error)
	w := charDo(t, router, "PUT", path, map[string]any{"content": "", "date": date}, map[string]string{"If-Match": `"99"`})
	assert.Equal(t, http.StatusPreconditionFailed, w.Code)
	body := charErr(t, w)["error"].(map[string]any)
	assert.Equal(t, "PRECONDITION_FAILED", fmt.Sprint(body["code"]))
	assert.Contains(t, w.Body.String(), `"expected_revision":`+fmt.Sprint(before.Revision))
	var after models.Note
	require.NoError(t, db.First(&after, note.ID).Error)
	assert.Equal(t, before, after)

	// Empty content with no images: 422.
	w = charDo(t, router, "PUT", path, map[string]any{"content": " ", "date": date}, nil)
	assert.Equal(t, http.StatusUnprocessableEntity, w.Code)

	// Missing contact: 404; row unchanged.
	w = charDo(t, router, "PUT", path, map[string]any{"content": "new", "date": date, "contact_id": 9999}, nil)
	assert.Equal(t, http.StatusNotFound, w.Code)
	require.NoError(t, db.First(&after, note.ID).Error)
	assert.Equal(t, before, after)

	// Another user's note id is a 404.
	other := models.User{Username: "other", Password: "password123", Email: "o@example.com"}
	require.NoError(t, db.Create(&other).Error)
	foreign := models.Note{UserID: other.ID, Content: "theirs", Date: date}
	require.NoError(t, db.Create(&foreign).Error)
	w = charDo(t, router, "PUT", fmt.Sprintf("/notes/%d", foreign.ID), map[string]any{"content": "x", "date": date}, nil)
	assert.Equal(t, http.StatusNotFound, w.Code)

	// Success bumps content.
	w = charDo(t, router, "PUT", path, map[string]any{"content": "new", "date": date}, map[string]string{"If-Match": fmt.Sprint(before.Revision)})
	assert.Equal(t, http.StatusOK, w.Code)
	assert.Contains(t, w.Body.String(), "Note updated successfully")
}

func TestCharacterization_ActivityWriteSemantics(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/activities", middleware.ValidateJSONMiddleware(&models.ActivityInput{}), CreateActivity)
	router.PUT("/activities/:id", middleware.ValidateJSONMiddleware(&models.ActivityInput{}), UpdateActivity)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	c1 := models.Contact{UserID: user.ID, Firstname: "A"}
	require.NoError(t, db.Create(&c1).Error)
	other := models.User{Username: "other", Password: "password123", Email: "o@example.com"}
	require.NoError(t, db.Create(&other).Error)
	foreign := models.Contact{UserID: other.ID, Firstname: "F"}
	require.NoError(t, db.Create(&foreign).Error)

	// Foreign contact id: 404, nothing created.
	w := charDo(t, router, "POST", "/activities", map[string]any{"title": "t", "date": "2026-01-02T00:00:00Z", "contact_ids": []uint{c1.ID, foreign.ID}}, nil)
	assert.Equal(t, http.StatusNotFound, w.Code)
	var n int64
	require.NoError(t, db.Model(&models.Activity{}).Count(&n).Error)
	assert.Zero(t, n)

	// End before start: 400 on end_date.
	w = charDo(t, router, "POST", "/activities", map[string]any{"title": "t", "date": "2026-01-02T00:00:00Z", "end_date": "2026-01-01T00:00:00Z"}, nil)
	assert.Equal(t, http.StatusBadRequest, w.Code)
	assert.Contains(t, w.Body.String(), "end_date")

	// GeoPulse stay ref is idempotent: second create returns the first.
	body := map[string]any{"title": "stay", "date": "2026-01-02T00:00:00Z", "external_ref": "geopulse:stay:abc", "contact_ids": []uint{c1.ID}}
	w = charDo(t, router, "POST", "/activities", body, nil)
	require.Equal(t, http.StatusOK, w.Code)
	assert.Contains(t, w.Body.String(), "Activity created successfully")
	w = charDo(t, router, "POST", "/activities", body, nil)
	require.Equal(t, http.StatusOK, w.Code)
	assert.Contains(t, w.Body.String(), "Activity already exists")
	require.NoError(t, db.Model(&models.Activity{}).Count(&n).Error)
	assert.Equal(t, int64(1), n)

	var act models.Activity
	require.NoError(t, db.First(&act).Error)
	path := fmt.Sprintf("/activities/%v", act.ID)
	var before models.Activity
	require.NoError(t, db.Preload("Contacts").First(&before, "id = ?", act.ID).Error)

	// Stale If-Match: 412, row + associations unchanged even with new contact_ids.
	w = charDo(t, router, "PUT", path, map[string]any{"title": "changed", "date": "2026-01-02T00:00:00Z", "contact_ids": []uint{}}, map[string]string{"If-Match": "99"})
	assert.Equal(t, http.StatusPreconditionFailed, w.Code)
	var after models.Activity
	require.NoError(t, db.Preload("Contacts").First(&after, "id = ?", act.ID).Error)
	assert.Equal(t, before, after)

	// Omitted contact_ids keeps links; omitted type/external_ref keep values.
	w = charDo(t, router, "PUT", path, map[string]any{"title": "renamed", "date": "2026-01-02T00:00:00Z"}, nil)
	require.Equal(t, http.StatusOK, w.Code)
	require.NoError(t, db.Preload("Contacts").First(&after, "id = ?", act.ID).Error)
	assert.Equal(t, "renamed", after.Title)
	assert.Len(t, after.Contacts, 1)
	assert.Equal(t, "geopulse:stay:abc", after.ExternalRef)

	// Empty contact_ids clears links.
	w = charDo(t, router, "PUT", path, map[string]any{"title": "renamed", "date": "2026-01-02T00:00:00Z", "contact_ids": []uint{}}, nil)
	require.Equal(t, http.StatusOK, w.Code)
	require.NoError(t, db.Preload("Contacts").First(&after, "id = ?", act.ID).Error)
	assert.Empty(t, after.Contacts)

	// Foreign contact on update: 404.
	w = charDo(t, router, "PUT", path, map[string]any{"title": "x", "date": "2026-01-02T00:00:00Z", "contact_ids": []uint{foreign.ID}}, nil)
	assert.Equal(t, http.StatusNotFound, w.Code)
}
