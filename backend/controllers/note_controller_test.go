package controllers

import (
	"bytes"
	"encoding/json"
	"fmt"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strconv"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestGetContactNotes(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id/notes", GetNotesForContact)

	// Create a contact
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "John",
		Lastname:  "Doe",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Create some notes for the contact
	note1 := models.Note{UserID: user.ID, Content: "First note", Date: time.Now(), ContactID: &contact.ID}
	note2 := models.Note{UserID: user.ID, Content: "Second note", Date: time.Now(), ContactID: &contact.ID}
	require.NoError(t, db.Create(&note1).Error)
	require.NoError(t, db.Create(&note2).Error)

	// Make the request to get notes for the contact
	req, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/notes", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody struct {
		Notes      []models.Note `json:"notes"`
		NextCursor string        `json:"next_cursor"`
		Limit      int           `json:"limit"`
	}
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	// Assert that the notes returned belong to the contact. Both notes are
	// within the default page, so ordering is the T17 (updated_at, id) DESC
	// feed order — the newest-created first.
	assert.Len(t, responseBody.Notes, 2)
	assert.Equal(t, note2.Content, responseBody.Notes[0].Content)
	assert.Equal(t, note1.Content, responseBody.Notes[1].Content)
	// M19: cursor envelope, no total/page (a contact's note history
	// accumulates without bound).
	assert.Empty(t, responseBody.NextCursor, "two notes fit in the default page, so no cursor")
	assert.Equal(t, 25, responseBody.Limit)
}

var noteDateFilterNow = time.Date(2026, time.June, 15, 12, 0, 0, 0, time.UTC)

func TestGetContactNotesSearchAndDateFilter(t *testing.T) {
	db, router := setupRouterWithClock(t, noteDateFilterNow)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id/notes", GetNotesForContact)

	contact := models.Contact{UserID: user.ID, Firstname: "John", Lastname: "Doe"}
	require.NoError(t, db.Create(&contact).Error)

	mkNote := func(content string, daysAgo int) models.Note {
		n := models.Note{
			UserID:    user.ID,
			Content:   content,
			Date:      noteDateFilterNow.AddDate(0, 0, -daysAgo),
			ContactID: &contact.ID,
		}
		require.NoError(t, db.Create(&n).Error)
		return n
	}
	mkNote("Loves climbing", 1)
	mkNote("Met at conference", 3)
	mkNote("Birthday party", 10)

	// Search narrows by content (case-insensitive).
	req, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/notes?search=CLIMBING", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	json.Unmarshal(w.Body.Bytes(), &body)
	notes := body["notes"].([]any)
	assert.Len(t, notes, 1)
	assert.Contains(t, notes[0].(map[string]any)["content"], "climbing")

	// fromDate/toDate filter on the note date, inclusive both ends.
	from := noteDateFilterNow.AddDate(0, 0, -4).Format("2006-01-02")
	to := noteDateFilterNow.AddDate(0, 0, -1).Format("2006-01-02")
	req2, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/notes?fromDate="+from+"&toDate="+to, nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	assert.Equal(t, http.StatusOK, w2.Code)
	json.Unmarshal(w2.Body.Bytes(), &body)
	assert.Len(t, body["notes"].([]any), 2, "the 1- and 3-day-old notes fall inside the window")
}

func TestGetContactNotesPagination(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id/notes", GetNotesForContact)

	contact := models.Contact{UserID: user.ID, Firstname: "John", Lastname: "Doe"}
	require.NoError(t, db.Create(&contact).Error)

	// Distinct updated_at values keep the cursor walk deterministic: give
	// each note an explicit offset so page boundaries can't land on ties.
	base := time.Now().Add(-time.Hour)
	var created []models.Note
	for i, content := range []string{"One", "Two", "Three"} {
		n := models.Note{UserID: user.ID, Content: content, Date: time.Now(), ContactID: &contact.ID}
		require.NoError(t, db.Create(&n).Error)
		require.NoError(t, db.Model(&n).Update("updated_at", base.Add(time.Duration(i)*time.Minute)).Error)
		created = append(created, n)
	}

	req, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/notes?limit=2", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)

	var page1 struct {
		Notes      []models.Note `json:"notes"`
		NextCursor string        `json:"next_cursor"`
	}
	json.Unmarshal(w.Body.Bytes(), &page1)
	require.Len(t, page1.Notes, 2)
	require.NotEmpty(t, page1.NextCursor, "a full page must carry a next_cursor")

	// Follow the cursor to the last page.
	req2, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/notes?limit=2&cursor="+page1.NextCursor, nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	assert.Equal(t, http.StatusOK, w2.Code)

	var page2 struct {
		Notes      []models.Note `json:"notes"`
		NextCursor string        `json:"next_cursor"`
	}
	json.Unmarshal(w2.Body.Bytes(), &page2)
	require.Len(t, page2.Notes, 1)
	assert.Empty(t, page2.NextCursor, "no more rows after the last page")

	// Every note appears exactly once across the walk.
	seen := map[uint]bool{}
	for _, n := range append(page1.Notes, page2.Notes...) {
		seen[n.ID] = true
	}
	require.Len(t, seen, 3)
}

func TestGetContactNotesNotFound(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id/notes", GetNotesForContact)

	req, _ := http.NewRequest("GET", "/contacts/999999/notes", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	mzErrorCode(t, w, http.StatusNotFound, "NOT_FOUND")
}

func TestGetContactNotesMalformedCursor(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id/notes", GetNotesForContact)

	contact := models.Contact{UserID: user.ID, Firstname: "John", Lastname: "Doe"}
	require.NoError(t, db.Create(&contact).Error)

	req, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/notes?cursor=not-a-cursor", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	mzErrorField(t, w, http.StatusBadRequest, "INVALID_INPUT", "cursor")
}

func TestCreateContactNote(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.POST("/contacts/:id/notes", withValidated(func() any { return &models.NoteInput{} }), CreateNote)

	// Create a contact
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Jane",
		Lastname:  "Smith",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Create a note
	now := time.Now()
	newNote := models.NoteInput{
		Content:   "This is a new note.",
		Date:      now,
		ContactID: &contact.ID,
	}

	jsonValue, _ := json.Marshal(newNote)

	req, _ := http.NewRequest("POST", "/contacts/"+strconv.Itoa(int(contact.ID))+"/notes", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")

	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]interface{}
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, "Note created successfully", responseBody["message"])
}

func TestGetNote(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/notes/:id", GetNote)

	// Create a note
	note := models.Note{
		UserID:  user.ID,
		Content: "Note for retrieval.",
	}
	require.NoError(t, db.Create(&note).Error)

	// Make the request to get the note by ID
	req, _ := http.NewRequest("GET", "/notes/"+strconv.Itoa(int(note.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody models.Note
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, note.Content, responseBody.Content)
}

func TestGetNotes(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/notes", GetUnassignedNotes)

	// Create some unassigned notes
	notes := []models.Note{
		{UserID: user.ID, Content: "Unassigned Note 1"},
		{UserID: user.ID, Content: "Unassigned Note 2"},
	}
	require.NoError(t, db.Create(&notes).Error)

	// Make the request to get unassigned notes
	req, _ := http.NewRequest("GET", "/notes", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	noteItems, ok := responseBody["notes"].([]any)
	if !ok {
		t.Fatalf("expected notes array in response")
	}
	assert.Len(t, noteItems, 2)
	// T17: the cursor envelope has no offset-style `page`.
	//
	// `total` IS present here, deliberately, and this assertion was relaxed to
	// say so rather than deleted. T17 removed counts because a contact's note
	// history is unbounded; the unfiled set this endpoint returns is a queue
	// the user drains, and N4's inbox chip is a queue depth. See
	// TestGetUnassignedNotes_TotalCountsWholeSetNotPage.
	assert.NotContains(t, responseBody, "page")
	assert.Contains(t, responseBody, "total")
	assert.EqualValues(t, 2, responseBody["total"])
}

func TestGetNotesSearch(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/notes", GetUnassignedNotes)

	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "Call Alice"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "Call Bob"}).Error)

	req, _ := http.NewRequest("GET", "/notes?search=alice", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	noteItems, ok := responseBody["notes"].([]any)
	if !ok {
		t.Fatalf("expected notes array in response")
	}
	assert.Len(t, noteItems, 1)
	// The total tracks the active search filter, so it stays consistent with
	// the list rendered beside it (see TestGetUnassignedNotes_TotalRespectsSearchFilter).
	assert.EqualValues(t, 1, responseBody["total"])
}

// TestGetNotesSearch_NulByteDoesNotMatchEverything is the unfiled-notes
// sibling of issue #1460: GET /notes?search= turns the term into a
// "%"+term+"%" LIKE pattern (no FTS arm), so an unsanitized NUL truncated the
// pattern to a match-everything "%". NormalizeSearchTerm strips it before the
// pattern is built.
func TestGetNotesSearch_NulByteDoesNotMatchEverything(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/notes", GetUnassignedNotes)

	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "Call Alice"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "Call Bob"}).Error)

	// A NUL-wrapped token that matches nothing must match nothing, not every
	// note (the pre-fix truncation-to-% behavior).
	req, _ := http.NewRequest("GET", "/notes?search="+url.QueryEscape("\x00zzz\x00"), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Empty(t, body["notes"], "a NUL must not truncate the term into a match-everything wildcard")

	// The NUL-wrapped real token still matches.
	req2, _ := http.NewRequest("GET", "/notes?search="+url.QueryEscape("\x00alice\x00"), nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	require.Equal(t, http.StatusOK, w2.Code, w2.Body.String())
	var body2 map[string]any
	require.NoError(t, json.Unmarshal(w2.Body.Bytes(), &body2))
	require.Len(t, body2["notes"], 1)
}

func TestCreateNote(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.POST("/notes", withValidated(func() any { return &models.NoteInput{} }), CreateUnassignedNote)

	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Standalone",
		Lastname:  "Owner",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Create a note
	noteDate := time.Now()
	newNote := models.NoteInput{
		Content:   "This is a standalone note.",
		Date:      noteDate,
		ContactID: &contact.ID,
	}

	jsonValue, _ := json.Marshal(newNote)

	req, _ := http.NewRequest("POST", "/notes", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")

	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, "Note created successfully", responseBody["message"])
}

func TestCreateUnassignedNoteWithoutContactID(t *testing.T) {
	_, router := setupRouter(t)

	router.POST("/notes", middleware.ValidateJSONMiddleware(&models.NoteInput{}), CreateUnassignedNote)

	noteDate := time.Now()
	newNote := models.NoteInput{
		Content: "This is a floating note without a contact.",
		Date:    noteDate,
	}

	jsonValue, _ := json.Marshal(newNote)

	req, _ := http.NewRequest("POST", "/notes", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")

	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var response struct {
		Message string      `json:"message"`
		Note    models.Note `json:"note"`
	}
	json.Unmarshal(w.Body.Bytes(), &response)

	assert.Equal(t, "Note created successfully", response.Message)
	assert.Nil(t, response.Note.ContactID)
}

func TestUpdateNote(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.PUT("/notes/:id", withValidated(func() any { return &models.NoteInput{} }), UpdateNote)
	router.GET("/notes/:id", GetNote)

	// Seed a contact to satisfy validation and ownership checks.
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Linked",
		Lastname:  "Contact",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Create a note
	note := models.Note{
		UserID:    user.ID,
		Content:   "Original note content.",
		Date:      time.Now(),
		ContactID: &contact.ID,
	}
	require.NoError(t, db.Create(&note).Error)

	// Update the note
	updatedNote := models.NoteInput{
		Content:   "Updated note content.",
		Date:      time.Now().Add(time.Hour),
		ContactID: &contact.ID,
	}
	jsonValue, _ := json.Marshal(updatedNote)

	req, _ := http.NewRequest("PUT", "/notes/"+strconv.Itoa(int(note.ID)), bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, "Note updated successfully", responseBody["message"])

	// Fetch the note back to verify changes
	fetchReq, _ := http.NewRequest("GET", "/notes/"+strconv.Itoa(int(note.ID)), nil)
	fetchW := httptest.NewRecorder()
	router.ServeHTTP(fetchW, fetchReq)

	var fetchedNote models.Note
	json.Unmarshal(fetchW.Body.Bytes(), &fetchedNote)

	assert.Equal(t, updatedNote.Content, fetchedNote.Content)
}

func TestDeleteNote(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.DELETE("/notes/:id", DeleteNote)

	// Create a note
	note := models.Note{
		UserID:  user.ID,
		Content: "Note to be deleted.",
	}
	require.NoError(t, db.Create(&note).Error)

	// Make the request to delete the note
	req, _ := http.NewRequest("DELETE", "/notes/"+strconv.Itoa(int(note.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]string
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, "Note deleted", responseBody["message"])
}

// T2: UpdateNote clears contact_id (unassigned). GORM's Save must write nil.
func TestUpdateNoteClearsContactID(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.PUT("/notes/:id", withValidated(func() any { return &models.NoteInput{} }), UpdateNote)

	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Original",
		Lastname:  "Holder",
	}
	require.NoError(t, db.Create(&contact).Error)

	note := models.Note{
		UserID:    user.ID,
		Content:   "Assigned note.",
		Date:      time.Now(),
		ContactID: &contact.ID,
	}
	require.NoError(t, db.Create(&note).Error)

	// Update with contact_id omitted (nil)
	updatedNote := models.NoteInput{
		Content: "Now unassigned.",
		Date:    time.Now(),
	}
	jsonValue, _ := json.Marshal(updatedNote)
	req, _ := http.NewRequest("PUT", "/notes/"+strconv.Itoa(int(note.ID)), bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Note
	require.NoError(t, db.First(&reloaded, note.ID).Error)
	assert.Nil(t, reloaded.ContactID, "contact_id must be nil after clear")
}

// T3: UpdateNote changes contact_id to a different contact.
func TestUpdateNoteChangesContactID(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.PUT("/notes/:id", withValidated(func() any { return &models.NoteInput{} }), UpdateNote)

	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)

	note := models.Note{
		UserID:    user.ID,
		Content:   "Assignable note.",
		Date:      time.Now(),
		ContactID: &alice.ID,
	}
	require.NoError(t, db.Create(&note).Error)

	updated := models.NoteInput{
		Content:   note.Content,
		Date:      note.Date,
		ContactID: &bob.ID,
	}
	jsonValue, _ := json.Marshal(updated)
	req, _ := http.NewRequest("PUT", "/notes/"+strconv.Itoa(int(note.ID)), bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Note
	require.NoError(t, db.First(&reloaded, note.ID).Error)
	assert.NotNil(t, reloaded.ContactID)
	assert.Equal(t, bob.ID, *reloaded.ContactID)
}

// T4: CreateUnassignedNote with a contact_id (note created already filed).
func TestCreateUnassignedNoteWithContactID(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.POST("/notes", withValidated(func() any { return &models.NoteInput{} }), CreateUnassignedNote)

	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Filing",
	}
	require.NoError(t, db.Create(&contact).Error)

	input := models.NoteInput{
		Content:   "Born assigned.",
		Date:      time.Now(),
		ContactID: &contact.ID,
	}
	jsonValue, _ := json.Marshal(input)
	req, _ := http.NewRequest("POST", "/notes", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var response struct {
		Note models.Note `json:"note"`
	}
	json.Unmarshal(w.Body.Bytes(), &response)
	assert.NotNil(t, response.Note.ContactID)
	assert.Equal(t, contact.ID, *response.Note.ContactID)
}

// T5: UpdateNote rejects contact_id referencing another user's contact (IDOR).
func TestUpdateNoteRejectsCrossUserContactID(t *testing.T) {
	db, router := setupRouter(t)

	var owner models.User
	var other models.User
	require.NoError(t, db.First(&owner).Error)
	require.NoError(t, db.Create(&other).Error)

	router.PUT("/notes/:id", withValidated(func() any { return &models.NoteInput{} }), UpdateNote)

	othersContact := models.Contact{UserID: other.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)

	note := models.Note{
		UserID:  owner.ID,
		Content: "My note.",
		Date:    time.Now(),
	}
	require.NoError(t, db.Create(&note).Error)

	updated := models.NoteInput{
		Content:   note.Content,
		Date:      note.Date,
		ContactID: &othersContact.ID,
	}
	jsonValue, _ := json.Marshal(updated)
	req, _ := http.NewRequest("PUT", "/notes/"+strconv.Itoa(int(note.ID)), bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	mzErrorCode(t, w, http.StatusNotFound, "NOT_FOUND")
	var after models.Note
	require.NoError(t, db.First(&after, note.ID).Error)
	assert.Nil(t, after.ContactID, "the note must not be attached to another user's contact")
}

// N4's inbox chip is a queue depth, so GET /notes (unassigned) returns a
// `total`. It reports the whole filtered result set, NOT the page — the
// frontend previously rendered `notes.length`, so a user with more than one
// page of unfiled notes saw an under-count that grew as they paged.
//
// This is a deliberate exception to T17's removal of counts: that decision was
// about a contact's note history, which accumulates without bound. The unfiled
// set is a queue the user drains, and counting it is the point of an inbox.
func TestGetUnassignedNotes_TotalCountsWholeSetNotPage(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notes", GetUnassignedNotes)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	const unfiled = 7
	for i := 0; i < unfiled; i++ {
		require.NoError(t, db.Create(&models.Note{
			UserID: user.ID, Content: fmt.Sprintf("unfiled %d", i),
		}).Error)
	}

	// A page smaller than the result set: `total` must still report all of it.
	req, _ := http.NewRequest("GET", "/notes?limit=3", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var resp struct {
		Notes      []models.Note `json:"notes"`
		Total      int64         `json:"total"`
		NextCursor string        `json:"next_cursor"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))

	assert.Len(t, resp.Notes, 3, "the page is limited")
	assert.NotEmpty(t, resp.NextCursor, "more pages remain")
	assert.Equal(t, int64(unfiled), resp.Total,
		"total must count the whole unfiled set, not the returned page")
}

// A note that gains a contact leaves the inbox, and the total must follow it
// down — otherwise the queue depth never decreases as the user files.
func TestGetUnassignedNotes_TotalExcludesFiledNotes(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notes", GetUnassignedNotes)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "Filed"}
	require.NoError(t, db.Create(&contact).Error)

	unfiled := models.Note{UserID: user.ID, Content: "still unfiled"}
	require.NoError(t, db.Create(&unfiled).Error)
	filed := models.Note{UserID: user.ID, Content: "already filed", ContactID: &contact.ID}
	require.NoError(t, db.Create(&filed).Error)

	req, _ := http.NewRequest("GET", "/notes", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var resp struct {
		Notes []models.Note `json:"notes"`
		Total int64         `json:"total"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))

	assert.Equal(t, int64(1), resp.Total, "a filed note must not count toward the inbox depth")
	require.Len(t, resp.Notes, 1)
	assert.Equal(t, "still unfiled", resp.Notes[0].Content)
}

// The count is computed on the filtered query, so it stays consistent with the
// list rendered next to it rather than contradicting a visible search filter.
func TestGetUnassignedNotes_TotalRespectsSearchFilter(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notes", GetUnassignedNotes)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "buy oranges"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "buy apples"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "call the plumber"}).Error)

	req, _ := http.NewRequest("GET", "/notes?search=buy", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var resp struct {
		Total int64 `json:"total"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Equal(t, int64(2), resp.Total, "total must reflect the active search filter")
}

// Another user's unfiled notes must never inflate this user's queue depth.
func TestGetUnassignedNotes_TotalScopedToOwner(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notes", GetUnassignedNotes)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	other := models.User{Username: "other-notes", Email: "other-notes@example.com", Password: "x"}
	require.NoError(t, db.Create(&other).Error)

	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "mine"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: other.ID, Content: "theirs"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: other.ID, Content: "theirs too"}).Error)

	req, _ := http.NewRequest("GET", "/notes", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var resp struct {
		Total int64 `json:"total"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Equal(t, int64(1), resp.Total)
}

// Issue #2180: the Notes page lists ALL of the user's notes, like Activities.
// GET /notes keeps its unfiled-only default (existing clients and the sync
// mirror depend on it); ?scope=all widens it and ?include=contacts attaches the
// contact name for display.
type notesListResp struct {
	Notes []struct {
		ID        uint   `json:"ID"`
		Content   string `json:"content"`
		ContactID *uint  `json:"contact_id"`
		Contact   struct {
			ID        uint   `json:"ID"`
			Firstname string `json:"firstname"`
			Lastname  string `json:"lastname"`
		} `json:"contact"`
	} `json:"notes"`
	Total      int64  `json:"total"`
	NextCursor string `json:"next_cursor"`
}

func getNotesList(t *testing.T, router http.Handler, query string) notesListResp {
	t.Helper()
	req, _ := http.NewRequest("GET", "/notes"+query, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var resp notesListResp
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	return resp
}

func TestGetNotes_ScopeAllListsFiledAndUnfiledWithContact(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notes", GetUnassignedNotes)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "unfiled one"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "filed one", ContactID: &contact.ID}).Error)

	resp := getNotesList(t, router, "?scope=all&include=contacts")
	require.Len(t, resp.Notes, 2)
	assert.Equal(t, int64(2), resp.Total, "total follows the scope")
	byContent := map[string]int{}
	for i, n := range resp.Notes {
		byContent[n.Content] = i
	}
	filed := resp.Notes[byContent["filed one"]]
	require.NotNil(t, filed.ContactID)
	assert.Equal(t, contact.ID, filed.Contact.ID)
	assert.Equal(t, "Ada", filed.Contact.Firstname)
	assert.Equal(t, "Lovelace", filed.Contact.Lastname)
	unfiled := resp.Notes[byContent["unfiled one"]]
	assert.Nil(t, unfiled.ContactID)
	assert.Zero(t, unfiled.Contact.ID)
}

func TestGetNotes_ScopeAllWithoutIncludeOmitsContactDetail(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notes", GetUnassignedNotes)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "filed", ContactID: &contact.ID}).Error)

	resp := getNotesList(t, router, "?scope=all")
	require.Len(t, resp.Notes, 1)
	assert.Zero(t, resp.Notes[0].Contact.ID)
	assert.Empty(t, resp.Notes[0].Contact.Firstname)
}

func TestGetNotes_DefaultAndUnknownScopeStayUnfiledOnly(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notes", GetUnassignedNotes)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "unfiled"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "filed", ContactID: &contact.ID}).Error)

	for _, q := range []string{"", "?scope=unfiled", "?scope=bogus", "?include=contacts"} {
		resp := getNotesList(t, router, q)
		require.Len(t, resp.Notes, 1, "query %q", q)
		assert.Equal(t, "unfiled", resp.Notes[0].Content)
		assert.Equal(t, int64(1), resp.Total)
	}
}

func TestGetNotes_ScopeAllNeverIncludesOtherUsersNotesOrContacts(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notes", GetUnassignedNotes)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	other := models.User{Username: "other-notes-2180", Email: "other-notes-2180@example.com", Password: "x"}
	require.NoError(t, db.Create(&other).Error)

	mine := models.Contact{UserID: user.ID, Firstname: "Mine"}
	theirs := models.Contact{UserID: other.ID, Firstname: "TheirSecretName"}
	require.NoError(t, db.Create(&mine).Error)
	require.NoError(t, db.Create(&theirs).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "mine filed", ContactID: &mine.ID}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: other.ID, Content: "theirs filed", ContactID: &theirs.ID}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: other.ID, Content: "theirs unfiled"}).Error)
	// Corrupt row: my note pointing at the other user's contact must not leak the name.
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "mine dangling", ContactID: &theirs.ID}).Error)

	req, _ := http.NewRequest("GET", "/notes?scope=all&include=contacts", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	assert.NotContains(t, w.Body.String(), "theirs")
	assert.NotContains(t, w.Body.String(), "TheirSecretName")
	var resp notesListResp
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Equal(t, int64(2), resp.Total)
	assert.Len(t, resp.Notes, 2)
}

func TestGetNotes_ScopeAllHonorsSearchDatesPaginationAndSkipsDeleted(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notes", GetUnassignedNotes)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	day := func(d int) time.Time { return time.Date(2026, 3, d, 0, 0, 0, 0, time.UTC) }
	for i := 1; i <= 4; i++ {
		c := &contact.ID
		if i%2 == 0 {
			c = nil
		}
		require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: fmt.Sprintf("alpha %d", i), Date: day(i), ContactID: c}).Error)
	}
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "beta", Date: day(2), ContactID: &contact.ID}).Error)
	gone := models.Note{UserID: user.ID, Content: "alpha deleted", Date: day(2), ContactID: &contact.ID}
	require.NoError(t, db.Create(&gone).Error)
	require.NoError(t, db.Delete(&gone).Error)

	assert.Equal(t, int64(5), getNotesList(t, router, "?scope=all").Total, "soft-deleted notes are not listed")
	assert.Equal(t, int64(4), getNotesList(t, router, "?scope=all&search=alpha").Total)
	assert.Equal(t, int64(2), getNotesList(t, router, "?scope=all&search=alpha&fromDate=2026-03-02&toDate=2026-03-03").Total)
	page := getNotesList(t, router, "?scope=all&limit=2")
	assert.Len(t, page.Notes, 2)
	assert.NotEmpty(t, page.NextCursor)
	assert.Equal(t, int64(5), page.Total, "total counts the whole set, not the page")
}

func TestGetNotes_SinceFeedIgnoresScopeAll(t *testing.T) {
	db, router := setupRouterWithRetention(t, 30)
	router.GET("/notes", GetUnassignedNotes)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "unfiled"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "filed", ContactID: &contact.ID}).Error)

	resp := getNotesList(t, router, "?since="+EncodeCursor(time.Now().Add(-time.Hour), 0)+"&scope=all")
	require.Len(t, resp.Notes, 1, "the sync mirror stays unassigned-only")
	assert.Equal(t, "unfiled", resp.Notes[0].Content)
}

// #2005: the web app renders a Markdown subset, but the server must keep the
// source byte-for-byte (no sanitizing, stripping or HTML conversion) so edit,
// search, CSV export and CardDAV NOTE all carry the source.
func TestCreateNotePreservesMarkdownSource(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.POST("/notes", withValidated(func() any { return &models.NoteInput{} }), CreateUnassignedNote)

	source := "# Heading\n\n- **bold** [link](https://example.com)\n- <img src=x onerror=alert(1)>\n\n```\ncode\n```\n[x](javascript:alert(1))"
	body, _ := json.Marshal(models.NoteInput{Content: source, Date: time.Now()})
	req, _ := http.NewRequest("POST", "/notes", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var stored models.Note
	require.NoError(t, db.Where("user_id = ?", user.ID).Last(&stored).Error)
	assert.Equal(t, source, stored.Content)
}

// Issue #2292: the web Share dialog needs a note's stable uuid to name it in a
// standing share (ADR 0042 decision 4: entity_id is the portable identity, not
// the integer PK). It is read-only on the wire; NoteInput never binds it.
func TestNoteResponsesExposeUUID(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/notes/:id", GetNote)
	router.GET("/notes", GetUnassignedNotes)

	note := models.Note{UserID: user.ID, Content: "Shareable note"}
	require.NoError(t, db.Create(&note).Error)
	require.NotEmpty(t, note.UUID)

	w := httptest.NewRecorder()
	req, _ := http.NewRequest("GET", "/notes/"+strconv.Itoa(int(note.ID)), nil)
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	var single map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &single))
	assert.Equal(t, note.UUID, single["uuid"])

	w = httptest.NewRecorder()
	req, _ = http.NewRequest("GET", "/notes", nil)
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	var list map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &list))
	items := list["notes"].([]any)
	require.Len(t, items, 1)
	assert.Equal(t, note.UUID, items[0].(map[string]any)["uuid"])
}
