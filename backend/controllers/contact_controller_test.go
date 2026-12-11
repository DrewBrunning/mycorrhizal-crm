package controllers

import (
	"bytes"
	"encoding/json"
	"fmt"
	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func intPtr(v int) *int { return &v }

func TestGetContacts(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	// Create some contacts, then force EVERY row to share the same
	// updated_at timestamp — the exact condition where a bare `updated_at`
	// cursor would drop or duplicate rows at page boundaries. Only the id
	// tiebreak keeps the (updated_at, id) order total.
	contacts := []models.Contact{
		{UserID: user.ID, Firstname: "Alice", Lastname: "Johnson"},
		{UserID: user.ID, Firstname: "Bob", Lastname: "Smith"},
		{UserID: user.ID, Firstname: "Carol", Lastname: "Williams"},
		{UserID: user.ID, Firstname: "David", Lastname: "Brown"},
		{UserID: user.ID, Firstname: "Eve", Lastname: "Davis"},
	}
	fixed := time.Date(2026, 1, 1, 0, 0, 0, 0, time.Local)
	for i, contact := range contacts {
		require.NoError(t, db.Create(&contact).Error)
		require.NoError(t, db.Model(&contact).UpdateColumn("updated_at", fixed).Error)
		contacts[i] = contact
	}

	// T17: cursor pagination. Page through with limit=2 following next_cursor
	// until it runs out, and assert every one of the 5 contacts is returned
	// exactly once — no drops, no duplicates — despite every row sharing the
	// same updated_at (the id tiebreak is what makes the order total).
	fetch := func(query string) ([]any, string) {
		req, _ := http.NewRequest("GET", "/contacts?limit=2&"+query, nil)
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		assert.Equal(t, http.StatusOK, w.Code)

		var responseBody map[string]any
		require.NoError(t, json.Unmarshal(w.Body.Bytes(), &responseBody))

		// New envelope: no total/page; next_cursor + limit + sync.
		assert.NotContains(t, responseBody, "total")
		assert.NotContains(t, responseBody, "page")
		assert.Equal(t, float64(2), responseBody["limit"])
		sync := responseBody["sync"].(map[string]any)
		assert.Equal(t, "incremental", sync["mode"])

		items := responseBody["contacts"].([]any)
		next, _ := responseBody["next_cursor"].(string)
		return items, next
	}

	var seen []float64
	next := ""
	page := 0
	for {
		items, n := fetch("cursor=" + next)
		for _, raw := range items {
			seen = append(seen, raw.(map[string]any)["id"].(float64))
		}
		if n == "" {
			break
		}
		next = n
		page++
		if page > 10 {
			t.Fatal("cursor pagination did not terminate")
		}
	}

	assert.Len(t, seen, 5, "all contacts should be returned across pages")
	assert.ElementsMatch(t, []float64{1, 2, 3, 4, 5}, seen, "no dropped or duplicated contacts")
}

// TestGetContacts_RejectsOversizedSearchTerm pins issue #415's search-term
// bound on the contacts list path: applyContactSearch wraps the term in
// %...% LIKE clauses and an FTS5 MATCH, so a term longer than
// services.MaxSearchTermLen must be rejected with a 400 before any query
// work, and a term at the exact boundary must pass.
func TestGetContacts_RejectsOversizedSearchTerm(t *testing.T) {
	db, router := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	router.GET("/contacts", GetContacts)

	long := strings.Repeat("a", services.MaxSearchTermLen+1)
	req, _ := http.NewRequest("GET", "/contacts?search="+long, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	alAssertError(t, w, http.StatusBadRequest, "INVALID_INPUT", "search")

	exact := strings.Repeat("a", services.MaxSearchTermLen)
	req2, _ := http.NewRequest("GET", "/contacts?search="+exact, nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	require.Equal(t, http.StatusOK, w2.Code, w2.Body.String())
	var page map[string]any
	require.NoError(t, json.Unmarshal(w2.Body.Bytes(), &page))
	assert.Contains(t, page, "contacts", "the at-limit search must return a normal contact page")
}

// TestGetContacts_SummaryHasNicknameNoCircles is T108's regression test
// (T108):
// contactSummaryColumns (the fixed Select() list GetContacts actually runs)
// never included "nickname", so every ContactSummary shipped an empty
// nickname despite the DTO and NewContactSummary both carrying it correctly
// -- a bug no test decoding into models.ContactSummary could have caught,
// since NewContactSummary's own unit test builds a Contact by hand and never
// goes through the controller's query at all (see
// contact_summary_test.go's TestNewContactSummary_IncludesNickname). This
// asserts against the raw JSON map instead of a decoded struct for the same
// reason /CLAUDE.md frontend trap #8 requires it for a Go response DTO: a
// decoded struct can't distinguish "key present with the zero value" from
// "key absent" -- both matter here, nickname for the former, circles (
// removed from the DTO entirely, not populated) for the latter.
func TestGetContacts_SummaryHasNicknameNoCircles(t *testing.T) {
	db, router := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace", Nickname: "Countess"}
	require.NoError(t, db.Create(&contact).Error)

	req, _ := http.NewRequest("GET", "/contacts", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var responseBody map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &responseBody))
	items := responseBody["contacts"].([]any)
	require.Len(t, items, 1)
	item := items[0].(map[string]any)

	assert.Equal(t, "Countess", item["nickname"], "the list query must actually select the nickname column")
	assert.NotContains(t, item, "circles", "circles must be gone from the DTO entirely, not present-and-empty")
	// Issue #591: revision is a required list field, so the list query's
	// contactSummaryColumns must actually select it (the same
	// "test the query layer, not just NewContactSummary" lesson this test
	// exists for) — a missing column would silently serialize it as 0.
	assert.Equal(t, float64(1), item["revision"], "the list query must actually select the revision column")
}

// TestGetContacts_FiltersByVCardUID pins down
// the RelationshipEdge
// frontend needs to resolve a batch of Contact.VCardUID values (edge
// SourceID/TargetID, which carry no nested contact data) back into
// displayable Contacts. Proves the ?vcard_uid= filter matches multiple
// requested UIDs, ignores an unrequested one, and stays scoped to the
// requesting user.
func TestGetContacts_FiltersByVCardUID(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/contacts", GetContacts)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "vuid-other", Password: "x", Email: "vuid-other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)

	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	carol := models.Contact{UserID: user.ID, Firstname: "Carol"}
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)
	require.NoError(t, db.Create(&carol).Error)
	require.NoError(t, db.Create(&othersContact).Error)

	req, _ := http.NewRequest("GET", "/contacts?vcard_uid="+alice.VCardUID+"&vcard_uid="+bob.VCardUID+"&vcard_uid="+othersContact.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code)
	var resp struct {
		Contacts []models.ContactSummary `json:"contacts"`
		Total    int64                   `json:"total"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))

	// Carol (not requested) and othersContact (requested but not this
	// user's) must both be absent; only Alice and Bob match.
	require.Len(t, resp.Contacts, 2)
	assert.EqualValues(t, 2, resp.Total)
	gotUIDs := map[string]bool{}
	for _, c := range resp.Contacts {
		gotUIDs[c.UID] = true
	}
	assert.True(t, gotUIDs[alice.VCardUID])
	assert.True(t, gotUIDs[bob.VCardUID])
}

// TestGetContacts_VCardUIDFilter_RealMigratedSchema is the real-DB check for
// written when the test above was AutoMigrate-backed, this runs against a
// database.InitDB-migrated file DB, confirming the `vcard_uid`/`archived`
// columns the new filter queries actually exist with those exact names in
// the real migration SQL (this fork's own recurring bug class).
func TestGetContacts_VCardUIDFilter_RealMigratedSchema(t *testing.T) {
	db := dbtest.New(t)

	user := models.User{Username: "realdb-vuid", Password: "password123!A", Email: "realdb-vuid@example.com"}
	require.NoError(t, db.Create(&user).Error)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&alice).Error)

	gin.SetMode(gin.ReleaseMode)
	router := gin.Default()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", user.ID)
		c.Next()
	})
	router.GET("/contacts", GetContacts)

	req, _ := http.NewRequest("GET", "/contacts?vcard_uid="+alice.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var resp struct {
		Contacts []models.ContactSummary `json:"contacts"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.Contacts, 1)
	assert.Equal(t, alice.VCardUID, resp.Contacts[0].UID)
}

func TestGetContacts_VCardUIDFilterExcludesArchivedByDefault(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/contacts", GetContacts)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	archived := models.Contact{UserID: user.ID, Firstname: "Gone", Archived: true}
	require.NoError(t, db.Create(&archived).Error)

	req, _ := http.NewRequest("GET", "/contacts?vcard_uid="+archived.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	var resp struct {
		Contacts []models.ContactSummary `json:"contacts"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Empty(t, resp.Contacts)

	// include_archived=true must surface it -- an edge can point at an
	// archived contact and the caller may still want to resolve the name.
	req2, _ := http.NewRequest("GET", "/contacts?vcard_uid="+archived.VCardUID+"&include_archived=true", nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	require.Equal(t, http.StatusOK, w2.Code)
	var resp2 struct {
		Contacts []models.ContactSummary `json:"contacts"`
	}
	require.NoError(t, json.Unmarshal(w2.Body.Bytes(), &resp2))
	require.Len(t, resp2.Contacts, 1)
	assert.Equal(t, archived.VCardUID, resp2.Contacts[0].UID)
}

// TestGetContactsSearchMultiValue verifies search matches values in the emails/phones
// JSON arrays (including secondary entries), not just the denormalized primary scalar.
func TestGetContactsSearchMultiValue(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	c := models.Contact{
		UserID:    user.ID,
		Firstname: "Grace",
		Lastname:  "Hopper",
		Emails: []models.ContactEmail{
			{Type: "home", Value: "grace@home.example"},
			{Type: "work", Value: "grace@navy.example"},
		},
		Phones: []models.ContactPhone{{Type: "cell", Value: "+15551112222"}},
	}
	require.NoError(t, db.Create(&c).Error)
	// A second contact that must NOT match the searches below.
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Alan", Lastname: "Turing"}).Error)

	search := func(term string) int {
		req, _ := http.NewRequest("GET", "/contacts?search="+term, nil)
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		assert.Equal(t, http.StatusOK, w.Code)
		var body map[string]any
		json.Unmarshal(w.Body.Bytes(), &body)
		return len(body["contacts"].([]any))
	}

	assert.Equal(t, 1, search("navy"), "secondary work email should be searchable")
	assert.Equal(t, 1, search("grace@home"), "primary email should be searchable")
	assert.Equal(t, 1, search("5551112"), "phone array value should be searchable")
	assert.Equal(t, 1, search("Hopper"), "name should still be searchable")
	assert.Equal(t, 0, search("nomatch"), "unrelated term should match nothing")
}

// TestGetContactsSearchMatchesAddresses pins T38's other half: the legacy
// LIKE-based contacts search (applyContactSearch) must match address text the
// same way it matches names/emails/phones, via the denormalized
// addresses_flat column. The tokens are absent from every other field so the
// match can only come from the address.
func TestGetContactsSearchMatchesAddresses(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	require.NoError(t, db.Create(&models.Contact{
		UserID: user.ID, Firstname: "Grace", Lastname: "Hopper",
		Addresses: []models.ContactAddress{
			{Type: "home", Street: "Basil Grove", City: "Austin", Region: "TX"},
			{Type: "work", Street: "12 Sorrel Court"},
		},
	}).Error)
	// A second contact that must NOT match the searches below.
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Alan", Lastname: "Turing"}).Error)

	search := func(term string) int {
		req, _ := http.NewRequest("GET", "/contacts?search="+term, nil)
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		assert.Equal(t, http.StatusOK, w.Code)
		var body map[string]any
		json.Unmarshal(w.Body.Bytes(), &body)
		return len(body["contacts"].([]any))
	}

	assert.Equal(t, 1, search("Basil"), "street should be searchable")
	assert.Equal(t, 1, search("Austin"), "city should be searchable")
	assert.Equal(t, 1, search("Sorrel"), "a second address's street should be searchable")
	assert.Equal(t, 0, search("nomatch"), "unrelated term should match nothing")
}

// TestGetContactsSearchDoesNotLeakAcrossUsers pins the ownership-scoping rule
// for the legacy contacts-list search (the same highest-risk rule the FTS path
// pins with TestSearch_CrossUserReturnsNothing): applyContactSearch's OR-clause
// must compose with the user_id scope under AND, never OR, so a search term
// can never surface a contact owned by another user. (GORM parenthesizes the
// Where clause, but this test guards against any regression that would let the
// unparenthesized OR escape the user scope.)
func TestGetContactsSearchDoesNotLeakAcrossUsers(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	// A second user owns a contact with a distinctive lastname.
	other := models.User{Username: "search-other", Password: "password123", Email: "search-other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	require.NoError(t, db.Create(&models.Contact{
		UserID: other.ID, Firstname: "Sneaky", Lastname: "ZzyzxCrossUser",
	}).Error)

	// The first user searches for that distinctive lastname.
	req, _ := http.NewRequest("GET", "/contacts?search=ZzyzxCrossUser", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)

	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	contacts := body["contacts"].([]any)
	assert.Empty(t, contacts, "a contact owned by another user must never be returned via the contacts search")
}

// TestGetContactsSearchMatchesPhonesNormalized pins T69's other half: the
// legacy LIKE-based contacts search (applyContactSearch) must match a phone
// regardless of punctuation/grouping/country-code differences between the
// query and the stored value, via the denormalized phones_normalized column.
// The phone tokens are absent from every name/email/address field so the
// match can only come from the phone.
func TestGetContactsSearchMatchesPhonesNormalized(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	require.NoError(t, db.Create(&models.Contact{
		UserID: user.ID, Firstname: "Grace", Lastname: "Hopper",
		Phones: []models.ContactPhone{{Type: "cell", Value: "(800) 555-1234"}},
	}).Error)
	// A second contact with an 11-digit (country-code) number and a distinct
	// non-primary number.
	require.NoError(t, db.Create(&models.Contact{
		UserID: user.ID, Firstname: "Alan", Lastname: "Turing",
		Phones: []models.ContactPhone{
			{Type: "cell", Value: "+18005551234"},
			{Type: "work", Value: "800-555-2222"},
		},
	}).Error)
	// A third contact that must NOT match any of the searches below.
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Zoe", Lastname: "None"}).Error)

	search := func(term string) int {
		req, _ := http.NewRequest("GET", "/contacts?search="+term, nil)
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		assert.Equal(t, http.StatusOK, w.Code)
		var body map[string]any
		json.Unmarshal(w.Body.Bytes(), &body)
		return len(body["contacts"].([]any))
	}

	// Unpunctuated 10-digit query finds both stored forms.
	assert.Equal(t, 2, search("8005551234"), "the 10-digit query must find the punctuated and country-code stored numbers")
	// Punctuated query finds both too.
	assert.Equal(t, 2, search("(800) 555-1234"), "the punctuated query must find both stored forms")
	// The full international form matches the same number in either format.
	assert.Equal(t, 2, search("18005551234"), "the full 11-digit query must match both stored forms")
	// A non-primary number is findable.
	assert.Equal(t, 1, search("8005552222"), "a non-primary phone must be findable through the contacts search")
	// A different number matches nothing.
	assert.Equal(t, 0, search("8005559999"), "unrelated number should match nothing")
}

func TestGetContact(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id", GetContact)

	// Create a contact
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Jane",
		Lastname:  "Doe",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Make the request to get the contact by ID
	req, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	// GET /contacts/:id now returns the full neutral ContactRecordResponse
	// (Card/CRM/Passthrough nested), not a flat models.Contact.
	var responseBody models.ContactRecordResponse
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, contact.ID, responseBody.ID)
	if assert.NotNil(t, responseBody.Card.Name) {
		var gotFirst string
		for _, comp := range responseBody.Card.Name.Components {
			if comp.Kind == "given" {
				gotFirst = comp.Value
			}
		}
		assert.Equal(t, contact.Firstname, gotFirst)
	}
}

// TestGetContactsFieldsParamIgnored asserts fields= is gone: passing
// it no longer restricts or alters the response shape, which is always the
// fixed ContactSummary regardless of what (if anything) fields= requests.
func TestGetContactsFieldsParamIgnored(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	contact := models.Contact{
		UserID:          user.ID,
		Firstname:       "Jane",
		Lastname:        "Doe",
		Email:           "jane@example.com",
		Phone:           "1234567890",
		Address:         "123 Main St",
		WorkInformation: "Software Engineer at TechCorp",
	}
	require.NoError(t, db.Create(&contact).Error)

	// fields=firstname,email would once have restricted the response to just
	// those columns; it must now have no effect at all.
	req, _ := http.NewRequest("GET", "/contacts?fields=firstname,email", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	contacts := responseBody["contacts"].([]any)
	assert.Len(t, contacts, 1)

	contactData := contacts[0].(map[string]any)
	assert.Equal(t, "Jane", contactData["firstname"])
	assert.Equal(t, "jane@example.com", contactData["primary_email"])
	// lastname was NOT in fields=, but the slim ContactSummary shape is
	// returned unconditionally now, so it's still present.
	assert.Equal(t, "Doe", contactData["lastname"])
}

func TestGetContactWithRelationships(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	// Create a contact
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Jane",
		Lastname:  "Doe",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Create a note for the contact
	note := models.Note{
		UserID:    user.ID,
		ContactID: &contact.ID,
		Content:   "Test note content",
	}
	require.NoError(t, db.Create(&note).Error)

	// Create a reminder for the contact
	byMail := false
	reminder := models.Reminder{
		UserID:     user.ID,
		ContactID:  &contact.ID,
		Message:    "Follow up with Jane",
		RemindAt:   time.Date(2025, 12, 31, 10, 0, 0, 0, time.UTC),
		Recurrence: "once",
		ByMail:     &byMail,
	}
	require.NoError(t, db.Create(&reminder).Error)

	// Request contacts with notes included
	req, _ := http.NewRequest("GET", "/contacts?includes=notes", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	contacts := responseBody["contacts"].([]any)
	assert.Len(t, contacts, 1)

	contactData := contacts[0].(map[string]any)
	notes := contactData["notes"].([]any)
	assert.Len(t, notes, 1)
	assert.Equal(t, "Test note content", notes[0].(map[string]any)["content"])

	// Request contacts with reminders included
	req, _ = http.NewRequest("GET", "/contacts?includes=reminders", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	json.Unmarshal(w.Body.Bytes(), &responseBody)

	contacts = responseBody["contacts"].([]any)
	contactData = contacts[0].(map[string]any)
	reminders := contactData["reminders"].([]any)
	assert.Len(t, reminders, 1)
	assert.Equal(t, "Follow up with Jane", reminders[0].(map[string]any)["message"])

	// Request contacts with multiple relationships included
	req, _ = http.NewRequest("GET", "/contacts?includes=notes,reminders", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	json.Unmarshal(w.Body.Bytes(), &responseBody)

	contacts = responseBody["contacts"].([]any)
	contactData = contacts[0].(map[string]any)
	notes = contactData["notes"].([]any)
	reminders = contactData["reminders"].([]any)
	assert.Len(t, notes, 1)
	assert.Len(t, reminders, 1)
}

// TestGetContactsArchiveAndCircleFiltering asserts the binding
// preservation of the archive-filtering and circle-filtering mechanics
// against the new ContactSummary item shape.
func TestGetContactsArchiveAndCircleFiltering(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	active := models.Contact{UserID: user.ID, Firstname: "Active", Lastname: "One"}
	archived := models.Contact{UserID: user.ID, Firstname: "Archived", Lastname: "One", Archived: true}
	require.NoError(t, db.Create(&active).Error)
	require.NoError(t, db.Create(&archived).Error)

	// Create a Circle + membership so the circle filter works against
	// the new circle_members join (T3).
	friendsCircle := models.Circle{UserID: user.ID, Name: "friends"}
	require.NoError(t, db.Create(&friendsCircle).Error)
	require.NoError(t, db.Create(&models.CircleMember{
		CircleID:       friendsCircle.ID,
		UserID:         user.ID,
		MemberVCardUID: active.VCardUID,
	}).Error)

	// Default: archived excluded.
	req, _ := http.NewRequest("GET", "/contacts", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	json.Unmarshal(w.Body.Bytes(), &body)
	assert.Len(t, body["contacts"].([]any), 1)

	// include_archived=true: both returned.
	req, _ = http.NewRequest("GET", "/contacts?include_archived=true", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)
	json.Unmarshal(w.Body.Bytes(), &body)
	assert.Len(t, body["contacts"].([]any), 2)

	// archived=true (without include_archived): only the archived one.
	req, _ = http.NewRequest("GET", "/contacts?archived=true", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)
	json.Unmarshal(w.Body.Bytes(), &body)
	contacts := body["contacts"].([]any)
	assert.Len(t, contacts, 1)
	assert.Equal(t, "Archived", contacts[0].(map[string]any)["firstname"])

	// circle= filters by circle membership.
	req, _ = http.NewRequest("GET", "/contacts?circle=friends", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)
	json.Unmarshal(w.Body.Bytes(), &body)
	contacts = body["contacts"].([]any)
	assert.Len(t, contacts, 1)
	assert.Equal(t, "Active", contacts[0].(map[string]any)["firstname"])
}

func TestGetContactsWithSearchCriteria(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts", GetContacts)

	// Create multiple contacts
	contacts := []models.Contact{
		{UserID: user.ID, Firstname: "Alice", Lastname: "Johnson", Nickname: "Ali"},
		{UserID: user.ID, Firstname: "Bob", Lastname: "Smith", Nickname: "Bobby"},
		{UserID: user.ID, Firstname: "Carol", Lastname: "Williams", Nickname: ""},
	}

	for _, c := range contacts {
		require.NoError(t, db.Create(&c).Error)
	}

	// Search by firstname
	req, _ := http.NewRequest("GET", "/contacts?search=Alice", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	returnedContacts := responseBody["contacts"].([]any)
	assert.Len(t, returnedContacts, 1)
	assert.Equal(t, "Alice", returnedContacts[0].(map[string]any)["firstname"])

	// Search by lastname
	req, _ = http.NewRequest("GET", "/contacts?search=Smith", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	json.Unmarshal(w.Body.Bytes(), &responseBody)

	returnedContacts = responseBody["contacts"].([]any)
	assert.Len(t, returnedContacts, 1)
	assert.Equal(t, "Bob", returnedContacts[0].(map[string]any)["firstname"])

	// Search by nickname
	req, _ = http.NewRequest("GET", "/contacts?search=Bobby", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	json.Unmarshal(w.Body.Bytes(), &responseBody)

	returnedContacts = responseBody["contacts"].([]any)
	assert.Len(t, returnedContacts, 1)
	assert.Equal(t, "Bob", returnedContacts[0].(map[string]any)["firstname"])

	// Search with no results
	req, _ = http.NewRequest("GET", "/contacts?search=NonExistent", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	json.Unmarshal(w.Body.Bytes(), &responseBody)

	returnedContacts = responseBody["contacts"].([]any)
	assert.Len(t, returnedContacts, 0)
}

func TestCreateContact(t *testing.T) {
	_, router := setupRouter(t)

	router.POST("/contacts", withValidated(func() any { return &models.ContactRecordInput{} }), CreateContact)

	// Create a contact with basic fields, using the new nested Card shape.
	newContact := models.ContactRecordInput{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{
				{Kind: "given", Value: "Alice"},
				{Kind: "surname", Value: "Johnson"},
			}},
			Emails: []contactmodel.Email{{Address: "alice@example.com"}},
			Phones: []contactmodel.Phone{{Number: "1234567890"}},
		},
	}

	jsonValue, _ := json.Marshal(newContact)

	req, _ := http.NewRequest("POST", "/contacts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")

	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, "Contact created successfully", responseBody["message"])
}

func TestCreateContactWithAllFields(t *testing.T) {
	_, router := setupRouter(t)

	router.POST("/contacts", withValidated(func() any { return &models.ContactRecordInput{} }), CreateContact)

	// Create a contact with all fields filled out, via the nested Card/CRM
	// shape (Gender rides alongside, per ContactRecordInput's doc comment).
	fullContact := models.ContactRecordInput{
		Gender: "male",
		Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{
				{Kind: "given", Value: "Robert"},
				{Kind: "surname", Value: "Anderson"},
			}},
			Nicknames: []contactmodel.Nickname{{Name: "Bob"}},
			Emails:    []contactmodel.Email{{Address: "robert.anderson@example.com"}},
			Phones:    []contactmodel.Phone{{Number: "+1-555-123-4567"}},
			Anniversaries: []contactmodel.Anniversary{
				{Kind: "birth", Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{
					Year: intPtr(1985), Month: intPtr(3), Day: intPtr(15),
				}}},
			},
			Addresses: []contactmodel.Address{{Full: "456 Oak Avenue, Springfield, IL 62701"}},
		},
		CRM: contactmodel.CRMEnvelope{
			HowWeMet:           "Met at a tech conference in 2020",
			WorkInformation:    "Senior Software Engineer at TechCorp Inc.",
			ContactInformation: "Prefers email, available weekdays 9-5",
			Circles:            []string{"Friends", "Work", "Tech Community"},
		},
	}

	jsonValue, _ := json.Marshal(fullContact)

	req, _ := http.NewRequest("POST", "/contacts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")

	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, "Contact created successfully", responseBody["message"])

	// Verify all fields are returned correctly in the nested
	// ContactRecordResponse shape.
	contact := responseBody["contact"].(map[string]any)
	assert.Equal(t, "male", contact["gender"])
	// Issue #591: a freshly-created contact starts at revision 1, served
	// read-only on the detail response (a client reads it to build a
	// conditional write for #456).
	assert.Equal(t, float64(1), contact["revision"], "a new contact must be served at revision 1")
	// The detail etag is derived from the revision (e-{id}-{revision}).
	assert.Equal(t, fmt.Sprintf("e-%v-1", contact["id"]), contact["etag"])
	// Issue #693: the created contact must be served with its identity on
	// BOTH the top-level uid and the card's uid mirror — the Android app
	// resolves relationships/cadence/network from card.uid, and a card whose
	// uid is empty there is the bug that ticket reported.
	createdUID, _ := contact["uid"].(string)
	assert.NotEmpty(t, createdUID, "the created contact must carry a top-level uid")
	createdCard, _ := contact["card"].(map[string]any)
	cardUID, _ := createdCard["uid"].(string)
	assert.Equal(t, createdUID, cardUID, "card.uid must mirror the top-level uid on the create response")

	crm := contact["crm"].(map[string]any)
	assert.Equal(t, "Met at a tech conference in 2020", crm["how_we_met"])
	assert.Equal(t, "Senior Software Engineer at TechCorp Inc.", crm["work_information"])
	assert.Equal(t, "Prefers email, available weekdays 9-5", crm["contact_information"])
	circles := crm["circles"].([]any)
	assert.Len(t, circles, 3)

	card := contact["card"].(map[string]any)
	nicknames := card["nicknames"].([]any)
	assert.Equal(t, "Bob", nicknames[0].(map[string]any)["name"])
	emails := card["emails"].([]any)
	assert.Equal(t, "robert.anderson@example.com", emails[0].(map[string]any)["address"])
}

// TestCreateContactBirthdayPartialDates replaces the old flat-scalar
// birthday-format test: the new nested input carries a birthday as a
// structured Card.Anniversaries[kind=birth].Date.Partial (year/month/day),
// not a raw formatted string, so this exercises the equivalent
// full-date/year-less/absent variations against that shape instead.
func TestCreateContactBirthdayPartialDates(t *testing.T) {
	_, router := setupRouter(t)

	router.POST("/contacts", withValidated(func() any { return &models.ContactRecordInput{} }), CreateContact)

	tests := []struct {
		name  string
		date  *contactmodel.PartialDate
		count int // expected len(card.anniversaries)
	}{
		{"Fully known birthday", &contactmodel.PartialDate{Year: intPtr(1990), Month: intPtr(12), Day: intPtr(25)}, 1},
		{"Birthday without year", &contactmodel.PartialDate{Month: intPtr(12), Day: intPtr(25)}, 1},
		{"Unknown birthday", nil, 0},
	}

	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			input := models.ContactRecordInput{
				Card: contactmodel.Card{
					Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Test"}}},
				},
			}
			if tt.date != nil {
				input.Card.Anniversaries = []contactmodel.Anniversary{
					{Kind: "birth", Date: contactmodel.AnniversaryDate{Partial: tt.date}},
				}
			}

			jsonValue, _ := json.Marshal(input)

			req, _ := http.NewRequest("POST", "/contacts", bytes.NewBuffer(jsonValue))
			req.Header.Set("Content-Type", "application/json")

			w := httptest.NewRecorder()
			router.ServeHTTP(w, req)

			assert.Equal(t, http.StatusCreated, w.Code)

			var responseBody map[string]any
			json.Unmarshal(w.Body.Bytes(), &responseBody)
			assert.Equal(t, "Contact created successfully", responseBody["message"])

			contactResp := responseBody["contact"].(map[string]any)
			card := contactResp["card"].(map[string]any)
			anniversaries, _ := card["anniversaries"].([]any)
			assert.Len(t, anniversaries, tt.count)
		})
	}
}

func TestUpdateContact(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.PUT("/contacts/:id", withValidated(func() any { return &models.ContactRecordInput{} }), UpdateContact)

	// Create a contact
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Alice",
		Lastname:  "Johnson",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Update the contact via the new nested shape
	updatedContact := models.ContactRecordInput{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{
				{Kind: "given", Value: "Alice Updated"},
				{Kind: "surname", Value: "Johnson Updated"},
			}},
		},
	}
	jsonValue, _ := json.Marshal(updatedContact)

	req, _ := http.NewRequest("PUT", "/contacts/"+strconv.Itoa(int(contact.ID)), bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody models.ContactRecordResponse
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	var gotFirst string
	if responseBody.Card.Name != nil {
		for _, comp := range responseBody.Card.Name.Components {
			if comp.Kind == "given" {
				gotFirst = comp.Value
			}
		}
	}
	assert.Equal(t, "Alice Updated", gotFirst)
}

// TestUpdateContact_RejectsVCardUIDChange pins issue #2054: Contact.VCardUID is
// the permanent RFC 6350 UID every UID-keyed graph row references, so a REST
// PUT may echo it unchanged or omit it, but may not replace it. The rejected
// write must not save any field or orphan the existing relationships.
func TestUpdateContact_RejectsVCardUIDChange(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.PUT("/contacts/:id", withValidated(func() any { return &models.ContactRecordInput{} }), UpdateContact)

	contact := models.Contact{UserID: user.ID, Firstname: "Alice", Lastname: "Johnson"}
	require.NoError(t, db.Create(&contact).Error)
	originalUID := contact.VCardUID
	require.NotEmpty(t, originalUID)

	other := models.Contact{UserID: user.ID, Firstname: "Bob", Lastname: "Smith"}
	require.NoError(t, db.Create(&other).Error)
	require.NoError(t, db.Create(&models.RelationshipEdge{
		UserID: user.ID, SourceID: originalUID, TargetID: other.VCardUID, Type: "related_to",
	}).Error)
	circle := models.Circle{UserID: user.ID, Name: "Friends"}
	require.NoError(t, db.Create(&circle).Error)
	require.NoError(t, db.Create(&models.CircleMember{
		CircleID: circle.ID, UserID: user.ID, MemberVCardUID: originalUID,
	}).Error)

	put := func(uid, firstname string) *httptest.ResponseRecorder {
		t.Helper()
		body, err := json.Marshal(models.ContactRecordInput{
			Card: contactmodel.Card{
				UID:  uid,
				Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: firstname}}},
			},
		})
		require.NoError(t, err)
		req, _ := http.NewRequest("PUT", "/contacts/"+strconv.Itoa(int(contact.ID)), bytes.NewBuffer(body))
		req.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		return w
	}

	// Echoing the stored UID is not a change and must still update.
	w := put(originalUID, "Alice Updated")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	// A different UID is a typed conflict rejected before the save.
	w = put("attacker-chosen-uid", "Mallory")
	alAssertError(t, w, http.StatusConflict, "CONFLICT", "card.uid")

	var stored models.Contact
	require.NoError(t, db.First(&stored, contact.ID).Error)
	assert.Equal(t, originalUID, stored.VCardUID, "the stored UID must not change")
	assert.Equal(t, "Alice Updated", stored.Firstname, "the rejected PUT must not save any field")

	var edges int64
	require.NoError(t, db.Model(&models.RelationshipEdge{}).
		Where("user_id = ? AND source_id = ?", user.ID, originalUID).Count(&edges).Error)
	assert.Equal(t, int64(1), edges, "relationship edges must remain keyed to the old UID")
	var members int64
	require.NoError(t, db.Model(&models.CircleMember{}).
		Where("user_id = ? AND member_vcard_uid = ?", user.ID, originalUID).Count(&members).Error)
	assert.Equal(t, int64(1), members, "circle membership must remain keyed to the old UID")
}

// TestUpdateContact_ClearsLocalOnlyCRMFieldsWhenExplicitlyEmpty is the REST
// counterpart to the CardDAV/subscription preservation fix (issue #2055): an
// explicit empty CRM value on the normal REST update path is a real clear, not
// an absent field to preserve.
func TestUpdateContact_ClearsLocalOnlyCRMFieldsWhenExplicitlyEmpty(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.PUT("/contacts/:id", withValidated(func() any { return &models.ContactRecordInput{} }), UpdateContact)

	contact := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&contact, &contactmodel.Record{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Alice"}}},
		},
		Envelope: contactmodel.CRMEnvelope{
			Kind:               "animal",
			Circles:            []string{"Friends"},
			HowWeMet:           "At a conference",
			WorkInformation:    "Analytical Engines Ltd",
			ContactInformation: "Prefers email",
		},
	}, "")
	require.NoError(t, db.Create(&contact).Error)

	body, err := json.Marshal(models.ContactRecordInput{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Alice"}}},
		},
	})
	require.NoError(t, err)
	req, _ := http.NewRequest("PUT", "/contacts/"+strconv.Itoa(int(contact.ID)), bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var stored models.Contact
	require.NoError(t, db.First(&stored, contact.ID).Error)
	assert.Empty(t, stored.Circles)
	assert.Empty(t, stored.HowWeMet)
	assert.Empty(t, stored.WorkInformation)
	assert.Empty(t, stored.ContactInformation)
	assert.Empty(t, stored.CRM.Kind)
}

func TestDeleteContact(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.DELETE("/contacts/:id", DeleteContact)

	// Create a contact
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "Alice",
		Lastname:  "Johnson",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Make the request to delete the contact
	req, _ := http.NewRequest("DELETE", "/contacts/"+strconv.Itoa(int(contact.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]string
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, "Contact deleted", responseBody["message"])
}

// TestDeleteContact_CleansUpReferencingRows is the regression test: deleting a contact
// must remove every row that references it via Contact.VCardUID (or, for
// ContactSyncLink, Contact.ID), but must NOT delete the shared
// Household/Circle/Tag/FieldDefinition containers other contacts may still
// belong to.
func TestDeleteContact_CleansUpReferencingRows(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "Orphan", Lastname: "Check"}
	require.NoError(t, db.Create(&contact).Error)

	require.NoError(t, db.Create(&models.RelationshipEdge{UserID: user.ID, SourceID: contact.VCardUID, TargetID: contact.VCardUID, Type: "related_to"}).Error)
	require.NoError(t, db.Create(&models.LifeEvent{UserID: user.ID, EntityID: contact.VCardUID, Type: "custom"}).Error)

	household := models.Household{UserID: user.ID, Name: "h", Type: "other"}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID, Role: "adult"}).Error)

	circle := models.Circle{UserID: user.ID, Name: "c"}
	require.NoError(t, db.Create(&circle).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: circle.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	tag := models.Tag{UserID: user.ID, Name: "t"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: contact.VCardUID}).Error)

	fieldDef := models.FieldDefinition{UserID: user.ID, Label: "f", Key: "f", Target: "contact", Type: "text"}
	require.NoError(t, db.Create(&fieldDef).Error)
	require.NoError(t, db.Create(&models.FieldValue{FieldDefinitionID: fieldDef.ID, UserID: user.ID, EntityID: contact.VCardUID, Value: json.RawMessage(`"v"`)}).Error)

	sub := models.ContactSubscription{UserID: user.ID, Name: "sub", URL: "https://example.com/dav"}
	require.NoError(t, db.Create(&sub).Error)
	require.NoError(t, db.Create(&models.ContactSyncLink{SubscriptionID: sub.ID, UserID: user.ID, ContactID: contact.ID, Href: "/dav/1.vcf"}).Error)

	require.NoError(t, db.Create(&models.ReminderCompletion{UserID: user.ID, ContactID: contact.ID, Message: "done", CompletedAt: time.Now()}).Error)

	require.NoError(t, db.Create(&models.Gift{UserID: user.ID, EntityID: contact.VCardUID, Description: "A gift idea"}).Error)

	require.NoError(t, db.Create(&models.ExternalIdentity{UserID: user.ID, EntityID: contact.VCardUID, System: "immich", ExternalID: "p-1"}).Error)
	require.NoError(t, db.Create(&models.ExternalActivity{UserID: user.ID, EntityID: contact.VCardUID, SourceSystem: "immich", ExternalID: "a-1", Type: "photo-appearance", OccurredAt: time.Now()}).Error)

	require.NoError(t, db.Create(&models.ReachOutSuggestion{
		UserID: user.ID, ContactVCardUID: contact.VCardUID, Kind: models.ReachOutKindOrganization,
		OldValue: "OldCo", NewValue: "NewCo", AuditEventID: 1, Status: models.ReachOutStatusPending,
	}).Error)

	router.DELETE("/contacts/:id", DeleteContact)

	req, _ := http.NewRequest("DELETE", "/contacts/"+strconv.Itoa(int(contact.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assertCount := func(name string, model any, want int64, where string, args ...any) {
		t.Helper()
		var count int64
		require.NoError(t, db.Model(model).Where(where, args...).Count(&count).Error)
		assert.Equal(t, want, count, "%s row count mismatch after DeleteContact", name)
	}

	assertCount("RelationshipEdge", &models.RelationshipEdge{}, 0, "user_id = ?", user.ID)
	assertCount("LifeEvent", &models.LifeEvent{}, 0, "user_id = ?", user.ID)
	assertCount("HouseholdMember", &models.HouseholdMember{}, 0, "user_id = ?", user.ID)
	assertCount("CircleMember", &models.CircleMember{}, 0, "user_id = ?", user.ID)
	assertCount("ContactTag", &models.ContactTag{}, 0, "user_id = ?", user.ID)
	assertCount("FieldValue", &models.FieldValue{}, 0, "user_id = ?", user.ID)
	assertCount("Gift", &models.Gift{}, 0, "user_id = ?", user.ID)
	assertCount("ExternalIdentity", &models.ExternalIdentity{}, 0, "user_id = ?", user.ID)
	assertCount("ExternalActivity", &models.ExternalActivity{}, 0, "user_id = ?", user.ID)
	// The sync link is deliberately retained as the tombstone (ADR 0037 decision 7).
	assertCount("ContactSyncLink", &models.ContactSyncLink{}, 1, "user_id = ?", user.ID)
	assertCount("ReminderCompletion", &models.ReminderCompletion{}, 0, "user_id = ?", user.ID)
	assertCount("ReachOutSuggestion", &models.ReachOutSuggestion{}, 0, "user_id = ?", user.ID)

	// The shared containers themselves must survive
	assertCount("Household", &models.Household{}, 1, "id = ?", household.ID)
	assertCount("Circle", &models.Circle{}, 1, "id = ?", circle.ID)
	assertCount("Tag", &models.Tag{}, 1, "id = ?", tag.ID)
	assertCount("FieldDefinition", &models.FieldDefinition{}, 1, "id = ?", fieldDef.ID)
}

func TestGetCircles(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/circles", GetCircles)

	// T4: GetCircles now reads from the real circles table, not the flat
	// Contact.Circles JSON column. Create Circle entities instead.
	require.NoError(t, db.Create(&models.Circle{UserID: user.ID, Name: "Friends"}).Error)
	require.NoError(t, db.Create(&models.Circle{UserID: user.ID, Name: "Family"}).Error)
	require.NoError(t, db.Create(&models.Circle{UserID: user.ID, Name: "Work"}).Error)

	// Make the request to get circles
	req, _ := http.NewRequest("GET", "/contacts/circles", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody []string
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, int(3), len(responseBody))
	assert.ElementsMatch(t, []string{"Friends", "Family", "Work"}, responseBody)
}

// Issue #2936: with no legacy circle strings the legacy listing must be the
// JSON array "[]", never "null" (a nil slice), or typed clients fail to decode.
func TestGetCircles_LegacyEmptyIsEmptyArray(t *testing.T) {
	_, router := setupRouter(t)
	router.GET("/contacts/circles", GetCircles)

	req, _ := http.NewRequest("GET", "/contacts/circles?legacy=true", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	assert.JSONEq(t, "[]", w.Body.String())
	assert.Equal(t, "[]", strings.TrimSpace(w.Body.String()))
}

func TestDeleteContactCleansUpPhotos(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.DELETE("/contacts/:id", DeleteContact)

	// Create a temporary directory for test photos
	tempDir, err := os.MkdirTemp("", "photo_test")
	assert.NoError(t, err)
	defer os.RemoveAll(tempDir)

	// Set the PROFILE_PHOTO_DIR environment variable
	originalDir := os.Getenv("PROFILE_PHOTO_DIR")
	os.Setenv("PROFILE_PHOTO_DIR", tempDir)
	defer os.Setenv("PROFILE_PHOTO_DIR", originalDir)

	// Create test photo files
	photoName := "test_photo.jpg"
	thumbnailName := "test_thumbnail.jpg"
	photoPath := filepath.Join(tempDir, photoName)
	thumbnailPath := filepath.Join(tempDir, thumbnailName)

	err = os.WriteFile(photoPath, []byte("fake photo data"), 0644)
	assert.NoError(t, err)
	err = os.WriteFile(thumbnailPath, []byte("fake thumbnail data"), 0644)
	assert.NoError(t, err)

	// Verify files exist
	_, err = os.Stat(photoPath)
	assert.NoError(t, err, "Photo file should exist before deletion")
	_, err = os.Stat(thumbnailPath)
	assert.NoError(t, err, "Thumbnail file should exist before deletion")

	// Create a contact with photo references
	contact := models.Contact{
		UserID:         user.ID,
		Firstname:      "Alice",
		Lastname:       "Johnson",
		Photo:          photoName,
		PhotoThumbnail: thumbnailName,
	}
	require.NoError(t, db.Create(&contact).Error)

	// Make the request to delete the contact
	req, _ := http.NewRequest("DELETE", "/contacts/"+strconv.Itoa(int(contact.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var respBody map[string]string
	json.Unmarshal(w.Body.Bytes(), &respBody)
	assert.Equal(t, "Contact deleted", respBody["message"])

	// The contact is restorable from the trash (ADR 0037), so its photo files
	// stay on disk until it is purged.
	_, err = os.Stat(photoPath)
	assert.NoError(t, err, "Photo file is kept until the contact is purged")
	_, err = os.Stat(thumbnailPath)
	assert.NoError(t, err, "Thumbnail file is kept until the contact is purged")

	files, perr := services.PurgeContact(db, contact.UserID, contact.ID)
	require.NoError(t, perr)
	services.RemovePurgedFiles(config.Config{ProfilePhotoDir: tempDir}, files)
	_, err = os.Stat(photoPath)
	assert.True(t, os.IsNotExist(err), "Photo file should be deleted on purge")
}

func TestDeleteContactWithNoPhotos(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.DELETE("/contacts/:id", DeleteContact)

	// Create a contact without photos
	contact := models.Contact{
		UserID:         user.ID,
		Firstname:      "Bob",
		Lastname:       "Smith",
		Photo:          "",
		PhotoThumbnail: "",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Make the request to delete the contact (should not error even without photos)
	req, _ := http.NewRequest("DELETE", "/contacts/"+strconv.Itoa(int(contact.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var respBody map[string]string
	json.Unmarshal(w.Body.Bytes(), &respBody)
	assert.Equal(t, "Contact deleted", respBody["message"])
}

// M3/T26: re-import with same vcard_uid after soft-delete must succeed.
// The partial unique index idx_contacts_vcard_uid_user only applies WHERE
// deleted_at IS NULL, so a soft-deleted contact no longer occupies the
// vcard_uid slot.
func TestRecreateContactAfterDeleteUsesSameVCardUID(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.POST("/contacts", withValidated(func() any { return &models.ContactRecordInput{} }), CreateContact)
	router.DELETE("/contacts/:id", DeleteContact)

	first := models.Contact{UserID: user.ID, Firstname: "First"}
	require.NoError(t, db.Create(&first).Error)
	vcard := first.VCardUID

	req, _ := http.NewRequest("DELETE", "/contacts/"+strconv.Itoa(int(first.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)

	// Re-create with the deleted contact's UID. The partial unique index only
	// covers live rows (deleted_at IS NULL), so this must succeed and must
	// actually persist the requested UID (issue #2060: the old version never
	// sent the UID, so it never exercised partial-index reuse).
	secondJSON := fmt.Sprintf(`{"card":{"uid":%q,"name":{"components":[{"kind":"given","value":"Second"}]}}}`, vcard)
	req2, _ := http.NewRequest("POST", "/contacts", bytes.NewBufferString(secondJSON))
	req2.Header.Set("Content-Type", "application/json")
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)

	assert.Equal(t, http.StatusCreated, w2.Code, "re-creating a contact after soft-delete must not collide on vcard_uid (T26)")

	// Verify the new contact reused the requested UID.
	var resp struct {
		Contact struct {
			UID string `json:"uid"`
		} `json:"contact"`
	}
	require.NoError(t, json.Unmarshal(w2.Body.Bytes(), &resp))
	assert.Equal(t, vcard, resp.Contact.UID, "the re-created contact must reuse the requested UID")

	var total int64
	require.NoError(t, db.Unscoped().Model(&models.Contact{}).Where("user_id = ?", user.ID).Count(&total).Error)
	assert.Equal(t, int64(2), total, "the soft-deleted original and the re-created contact both remain")
}

// GET /contacts/:id must return reminders in a deterministic order. The
// real-release upgrade harness compares the pre- and post-upgrade read-back
// positionally, and two reach-out reminders created milliseconds apart used to
// come back in rowid order on one side and a different order on the other.
// Order by remind_at with id as the tiebreak, matching the contact-detail
// endpoint and giving equal reminders a stable order.
func TestGetContact_RemindersOrderedByRemindAtThenID(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "Ordered"}
	require.NoError(t, db.Create(&contact).Error)

	// Without an explicit ORDER BY the preload's row order depends on which
	// index the planner picks; the real-release upgrade leg saw the two reads
	// choose different plans. Drop the reminder indexes so the plan falls back
	// to a table scan and the rowid order (later, tie, earlier) proves the
	// response must not rely on the planner for its order.
	for _, index := range []string{
		"idx_reminders_remind_at", "idx_reminders_contact_id",
		"idx_reminders_user_id", "idx_reminders_deleted_at",
	} {
		require.NoError(t, db.Exec("DROP INDEX "+index).Error)
	}

	later := time.Date(2026, 3, 2, 10, 0, 0, 0, time.UTC)
	earlier := later.Add(-time.Hour)
	reminders := []models.Reminder{
		{UserID: user.ID, ContactID: &contact.ID, Message: "later", RemindAt: later, Recurrence: "once"},
		{UserID: user.ID, ContactID: &contact.ID, Message: "earlier", RemindAt: earlier, Recurrence: "once"},
		{UserID: user.ID, ContactID: &contact.ID, Message: "tie", RemindAt: earlier, Recurrence: "once"},
	}
	for i := range reminders {
		require.NoError(t, db.Create(&reminders[i]).Error)
	}

	router.GET("/contacts/:id", GetContact)
	req, _ := http.NewRequest("GET", fmt.Sprintf("/contacts/%d", contact.ID), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var body struct {
		Reminders []struct {
			Message string `json:"message"`
		} `json:"reminders"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	require.Len(t, body.Reminders, 3)
	assert.Equal(t, []string{"earlier", "tie", "later"},
		[]string{body.Reminders[0].Message, body.Reminders[1].Message, body.Reminders[2].Message},
		"reminders are ordered by remind_at then id")
}
