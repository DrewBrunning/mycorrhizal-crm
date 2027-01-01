package controllers

import (
	"bytes"
	"encoding/json"
	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"strconv"

	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// setupRouter returns a fresh copy of the real migrated schema (dbtest.New --
// CLAUDE.md backend trap #1: never an AutoMigrate schema, which derives its
// columns from the same struct tags the code under test uses and so cannot see
// tag-vs-migration drift) with one seeded user, and a router that
// authenticates every request as that user.
func setupRouter(t testing.TB) (*gorm.DB, *gin.Engine) {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	isolateAccountLimiter(t)
	isolateMycorrhizalImportSessions(t)

	// Issue #1474: a happy-path controller test fails on any unexpected
	// warn/error server log line. Error-path tests opt out with
	// logtest.Capture-returning helpers: call guard.AllowWarnings(t, reason).
	logtest.Guard(t)

	db := dbtest.New(t)

	user := models.User{Username: "tester", Password: "password123", Email: "tester@example.com"}
	require.NoError(t, db.Create(&user).Error, "seed user")

	router := gin.Default()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", user.ID)
		c.Set("cfg", config.Config{ProfilePhotoDir: os.Getenv("PROFILE_PHOTO_DIR")})
		c.Next()
	})

	return db, router
}

func withValidated(factory func() any) gin.HandlerFunc {
	return func(c *gin.Context) {
		payload := factory()
		if payload != nil {
			if err := c.ShouldBindJSON(payload); err != nil {
				c.AbortWithStatusJSON(http.StatusBadRequest, gin.H{"error": err.Error()})
				return
			}
			c.Set("validated", payload)
		}
		c.Next()
	}
}

// TestCreateActivity_AssociationFailureRollsBackActivity pins that the activity
// row and its contact associations commit atomically: when linking the contacts
// fails the request is a 500 DATABASE_ERROR and no contact-less activity is left
// behind for a retry to duplicate.
func TestCreateActivity_AssociationFailureRollsBackActivity(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs: Error creating relationship between activity and contacts")
	db, router := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	router.POST("/activities", withValidated(func() any { return &models.ActivityInput{} }), CreateActivity)

	contact := models.Contact{UserID: user.ID, Firstname: "John", Lastname: "Doe"}
	require.NoError(t, db.Create(&contact).Error)
	dbtest.HideTable(t, db, "activity_contacts")

	body, _ := json.Marshal(models.ActivityInput{Title: "Atomic", Date: time.Now(), ContactIDs: []uint{contact.ID}})
	req, _ := http.NewRequest("POST", "/activities", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "DATABASE_ERROR")
	var n int64
	require.NoError(t, db.Unscoped().Model(&models.Activity{}).Where("title = ?", "Atomic").Count(&n).Error)
	assert.Zero(t, n, "the activity insert must roll back with the failed association")
}

func TestCreateActivity(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.POST("/activities", withValidated(func() any { return &models.ActivityInput{} }), CreateActivity)

	contacts := []models.Contact{
		{
			UserID:    user.ID,
			Firstname: "John",
			Lastname:  "Doe",
		},
		{
			UserID:    user.ID,
			Firstname: "Jane",
			Lastname:  "Smith",
		},
	}

	require.NoError(t, db.Create(&contacts[0]).Error)
	require.NoError(t, db.Create(&contacts[1]).Error)

	activityPayload := models.ActivityInput{
		Title:       "Great activity",
		Description: "A fun get-together.",
		Location:    "Somewhere out there",
		Date:        time.Now().AddDate(0, 0, 1),
		ContactIDs:  []uint{contacts[0].ID, contacts[1].ID},
	}
	jsonValue, _ := json.Marshal(activityPayload)

	req, _ := http.NewRequest("POST", "/activities", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")

	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, "Activity created successfully", responseBody["message"])
}

func TestGetActivitiesForContact(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id/activities", GetActivitiesForContact)

	// Create a contact
	contact := models.Contact{
		UserID:    user.ID,
		Firstname: "John",
		Lastname:  "Doe",
	}
	require.NoError(t, db.Create(&contact).Error)

	// Create some activities
	activity1 := models.Activity{
		UserID:      user.ID,
		Title:       "Activity One",
		Description: "First activity",
		Location:    "Location One",
		Date:        time.Now().AddDate(0, 0, 1),
	}
	activity2 := models.Activity{
		UserID:      user.ID,
		Title:       "Activity Two",
		Description: "Second activity",
		Location:    "Location Two",
		Date:        time.Now().AddDate(0, 0, 2),
	}
	require.NoError(t, db.Create(&activity1).Error)
	require.NoError(t, db.Create(&activity2).Error)

	// Associate the contact with the activities
	db.Model(&activity1).Association("Contacts").Append(&contact)
	db.Model(&activity2).Association("Contacts").Append(&contact)

	// A second contact whose activities must NOT leak into this contact's list.
	otherContact := models.Contact{UserID: user.ID, Firstname: "Other"}
	require.NoError(t, db.Create(&otherContact).Error)
	otherActivity := models.Activity{
		UserID: user.ID,
		Title:  "Not Yours",
		Date:   time.Now().AddDate(0, 0, 3),
	}
	require.NoError(t, db.Create(&otherActivity).Error)
	db.Model(&otherActivity).Association("Contacts").Append(&otherContact)

	// Make the request to get activities for the contact
	req, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/activities", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Len(t, responseBody["activities"], 2) // Should return both activities for the contact
	assert.NotContains(t, responseBody, "total")
	assert.EqualValues(t, 25, responseBody["limit"])
	// M19: cursor envelope present; two rows fit in the default page so no cursor.
	assert.Equal(t, "", responseBody["next_cursor"])

	// The activity also carries its participant contacts so the client can
	// render the chips without a second lookup.
	activities := responseBody["activities"].([]any)
	first := activities[0].(map[string]any)
	participants := first["contacts"].([]any)
	assert.Len(t, participants, 1)
}

var activityDateFilterNow = time.Date(2026, time.June, 15, 12, 0, 0, 0, time.UTC)

func TestGetActivitiesForContactSearchAndDateFilter(t *testing.T) {
	db, router := setupRouterWithClock(t, activityDateFilterNow)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id/activities", GetActivitiesForContact)

	contact := models.Contact{UserID: user.ID, Firstname: "John", Lastname: "Doe"}
	require.NoError(t, db.Create(&contact).Error)

	mkActivity := func(title, desc string, daysAhead int) models.Activity {
		a := models.Activity{UserID: user.ID, Title: title, Description: desc, Date: activityDateFilterNow.AddDate(0, 0, daysAhead)}
		require.NoError(t, db.Create(&a).Error)
		require.NoError(t, db.Model(&a).Association("Contacts").Append(&contact))
		return a
	}
	mkActivity("Coffee with Dana", "Talked about the trip", 1)
	mkActivity("Phone call", "Quick check-in", 3)
	mkActivity("Gift shipped", "Birthday present", 10)

	// Search narrows across title and description (case-insensitive).
	req, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/activities?search=TRIP", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	json.Unmarshal(w.Body.Bytes(), &body)
	assert.Len(t, body["activities"].([]any), 1)

	// fromDate/toDate filter on the activity date, inclusive both ends.
	from := activityDateFilterNow.AddDate(0, 0, 2).Format("2006-01-02")
	to := activityDateFilterNow.AddDate(0, 0, 11).Format("2006-01-02")
	req2, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/activities?fromDate="+from+"&toDate="+to, nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	assert.Equal(t, http.StatusOK, w2.Code)
	json.Unmarshal(w2.Body.Bytes(), &body)
	assert.Len(t, body["activities"].([]any), 2, "the 3- and 10-day-out activities fall inside the window")
}

func TestGetActivitiesForContactPagination(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id/activities", GetActivitiesForContact)

	contact := models.Contact{UserID: user.ID, Firstname: "John", Lastname: "Doe"}
	require.NoError(t, db.Create(&contact).Error)

	base := time.Now().Add(-time.Hour)
	for i, title := range []string{"One", "Two", "Three"} {
		a := models.Activity{UserID: user.ID, Title: title, Date: time.Now()}
		require.NoError(t, db.Create(&a).Error)
		require.NoError(t, db.Model(&a).Update("updated_at", base.Add(time.Duration(i)*time.Minute)).Error)
		require.NoError(t, db.Model(&a).Association("Contacts").Append(&contact))
	}

	req, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/activities?limit=2", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)

	var page1 struct {
		Activities []models.Activity `json:"activities"`
		NextCursor string            `json:"next_cursor"`
	}
	json.Unmarshal(w.Body.Bytes(), &page1)
	require.Len(t, page1.Activities, 2)
	require.NotEmpty(t, page1.NextCursor, "a full page must carry a next_cursor")

	req2, _ := http.NewRequest("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/activities?limit=2&cursor="+page1.NextCursor, nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	assert.Equal(t, http.StatusOK, w2.Code)

	var page2 struct {
		Activities []models.Activity `json:"activities"`
		NextCursor string            `json:"next_cursor"`
	}
	json.Unmarshal(w2.Body.Bytes(), &page2)
	require.Len(t, page2.Activities, 1)
	assert.Empty(t, page2.NextCursor, "no more rows after the last page")

	seen := map[uint]bool{}
	for _, a := range append(page1.Activities, page2.Activities...) {
		seen[a.ID] = true
	}
	require.Len(t, seen, 3, "every activity appears exactly once across the walk")
}

func TestGetActivitiesForContactNotFound(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/contacts/:id/activities", GetActivitiesForContact)

	req, _ := http.NewRequest("GET", "/contacts/999999/activities", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
}

func TestGetActivities(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/activities", GetActivities)

	// Create some activities
	activity1 := models.Activity{
		UserID:      user.ID,
		Title:       "Activity One",
		Description: "First activity",
		Location:    "Location One",
		Date:        time.Now().AddDate(0, 0, 1),
	}
	activity2 := models.Activity{
		UserID:      user.ID,
		Title:       "Activity Two",
		Description: "Second activity",
		Location:    "Location Two",
		Date:        time.Now().AddDate(0, 0, 2),
	}
	require.NoError(t, db.Create(&activity1).Error)
	require.NoError(t, db.Create(&activity2).Error)

	// Make the request to get all activities
	req, _ := http.NewRequest("GET", "/activities", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Len(t, responseBody["activities"], 2)
	// T17: the cursor envelope has no total/page.
	assert.NotContains(t, responseBody, "total")
	assert.NotContains(t, responseBody, "page")
	assert.EqualValues(t, 25, responseBody["limit"])
	assert.Equal(t, "incremental", responseBody["sync"].(map[string]any)["mode"])
}

// TestGetActivitiesSearch_NulByteDoesNotMatchEverything is the activities-list
// sibling of issue #1460: GET /activities?search= turns the term into a
// "%"+term+"%" LIKE pattern over title/description/location, so an
// unsanitized NUL truncated it to a match-everything "%". NormalizeSearchTerm
// strips it before the pattern is built.
func TestGetActivitiesSearch_NulByteDoesNotMatchEverything(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/activities", GetActivities)

	require.NoError(t, db.Create(&models.Activity{UserID: user.ID, Title: "Dinner with Alice", Date: time.Now()}).Error)
	require.NoError(t, db.Create(&models.Activity{UserID: user.ID, Title: "Lunch with Bob", Date: time.Now()}).Error)

	// A NUL-wrapped token that matches nothing must match nothing, not every
	// activity (the pre-fix truncation-to-% behavior).
	req, _ := http.NewRequest("GET", "/activities?search="+url.QueryEscape("\x00zzz\x00"), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Empty(t, body["activities"], "a NUL must not truncate the term into a match-everything wildcard")

	// The NUL-wrapped real token still matches.
	req2, _ := http.NewRequest("GET", "/activities?search="+url.QueryEscape("\x00alice\x00"), nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	require.Equal(t, http.StatusOK, w2.Code, w2.Body.String())
	var body2 map[string]any
	require.NoError(t, json.Unmarshal(w2.Body.Bytes(), &body2))
	require.Len(t, body2["activities"], 1)
}

func TestGetActivitiesSearchByContact(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/activities", GetActivities)

	contact := models.Contact{UserID: user.ID, Firstname: "Search", Lastname: "Target"}
	require.NoError(t, db.Create(&contact).Error)

	activityWithContact := models.Activity{
		UserID:      user.ID,
		Title:       "Targeted Activity",
		Description: "Includes contact",
		Date:        time.Now().AddDate(0, 0, 1),
	}
	activityWithoutContact := models.Activity{
		UserID:      user.ID,
		Title:       "Other Activity",
		Description: "No matching contact",
		Date:        time.Now().AddDate(0, 0, 2),
	}
	require.NoError(t, db.Create(&activityWithContact).Error)
	require.NoError(t, db.Create(&activityWithoutContact).Error)
	db.Model(&activityWithContact).Association("Contacts").Append(&contact)

	req, _ := http.NewRequest("GET", "/activities?search=target", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	activitiesRaw, ok := responseBody["activities"].([]any)
	if !ok {
		t.Fatalf("expected activities array in response")
	}
	assert.Len(t, activitiesRaw, 1)
	assert.NotContains(t, responseBody, "total")
}

func TestGetActivity(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.GET("/activities/:id", GetActivity)

	// Create an activity
	activity := models.Activity{
		UserID:      user.ID,
		Title:       "Activity One",
		Description: "First activity",
		Location:    "Location One",
		Date:        time.Now().AddDate(0, 0, 1),
	}
	require.NoError(t, db.Create(&activity).Error)

	// Make the request to get the activity by ID
	req, _ := http.NewRequest("GET", "/activities/"+strconv.Itoa(int(activity.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody models.Activity
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, activity.Title, responseBody.Title)
}

func TestUpdateActivity(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.PUT("/activities/:id", withValidated(func() any { return &models.ActivityInput{} }), UpdateActivity)

	// Create an activity
	activity := models.Activity{
		UserID:      user.ID,
		Title:       "Activity One",
		Description: "First activity",
		Location:    "Location One",
		Date:        time.Now().AddDate(0, 0, 1),
	}
	require.NoError(t, db.Create(&activity).Error)

	// Update activity details
	activityUpdate := models.ActivityInput{
		Title:       "Updated Activity",
		Description: "Updated description",
		Location:    "Updated location",
		Date:        time.Now(),
		ContactIDs:  []uint{},
	}
	jsonValue, _ := json.Marshal(activityUpdate)

	// Make the request to update the activity
	req, _ := http.NewRequest("PUT", "/activities/"+strconv.Itoa(int(activity.ID)), bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody models.Activity
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, activityUpdate.Title, responseBody.Title)
}

// gap fix: Type/ExternalRef (added to Activity ) previously
// round-tripped on read but could never be set via the API — Create/Update
// never copied them from ActivityInput onto the model.
func TestCreateActivitySetsTypeAndExternalRef(t *testing.T) {
	_, router := setupRouter(t)
	router.POST("/activities", withValidated(func() any { return &models.ActivityInput{} }), CreateActivity)

	payload := models.ActivityInput{
		Title: "Coffee", Date: time.Now().AddDate(0, 0, 1),
		Type: ptrStr(models.InteractionTypeMeal), ExternalRef: ptrStr("caldav:abc123"),
	}
	jsonValue, _ := json.Marshal(payload)

	req, _ := http.NewRequest("POST", "/activities", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	activity := responseBody["activity"].(map[string]any)
	assert.Equal(t, models.InteractionTypeMeal, activity["type"])
	assert.Equal(t, "caldav:abc123", activity["external_ref"])
}

func TestUpdateActivitySetsTypeAndExternalRef(t *testing.T) {
	db, router := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	router.PUT("/activities/:id", withValidated(func() any { return &models.ActivityInput{} }), UpdateActivity)

	activity := models.Activity{UserID: user.ID, Title: "Coffee", Date: time.Now().AddDate(0, 0, 1)}
	require.NoError(t, db.Create(&activity).Error)

	payload := models.ActivityInput{
		Title: "Coffee", Date: time.Now(),
		Type: ptrStr(models.InteractionTypeVisit), ExternalRef: ptrStr("caldav:xyz789"),
	}
	jsonValue, _ := json.Marshal(payload)

	req, _ := http.NewRequest("PUT", "/activities/"+strconv.Itoa(int(activity.ID)), bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Activity
	require.NoError(t, db.First(&reloaded, activity.ID).Error)
	assert.Equal(t, models.InteractionTypeVisit, reloaded.Type)
	assert.Equal(t, "caldav:xyz789", reloaded.ExternalRef)
}

func TestDeleteActivity(t *testing.T) {
	db, router := setupRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	router.DELETE("/activities/:id", DeleteActivity)

	// Create an activity
	activity := models.Activity{
		UserID:      user.ID,
		Title:       "Activity One",
		Description: "First activity",
		Location:    "Location One",
		Date:        time.Now().AddDate(0, 0, 1),
	}
	require.NoError(t, db.Create(&activity).Error)

	// Make the request to delete the activity
	req, _ := http.NewRequest("DELETE", "/activities/"+strconv.Itoa(int(activity.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]string
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, "Activity deleted", responseBody["message"])

	// Verify activity has been deleted
	var deletedActivity models.Activity
	result := db.First(&deletedActivity, activity.ID)
	assert.True(t, result.Error != nil) // This should return an error as it has been deleted
}

func ptrStr(s string) *string { return &s }

// A web edit never sends external_ref; it must not wipe the stored key (that
// key is the GeoPulse dedupe anchor). An explicit "" is the only way to clear.
func TestUpdateActivity_ExternalRefOmittedKeepsStored_EmptyClears(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/activities", withValidated(func() any { return &models.ActivityInput{} }), CreateActivity)
	router.PUT("/activities/:id", withValidated(func() any { return &models.ActivityInput{} }), UpdateActivity)

	do := func(method, path, body string) *httptest.ResponseRecorder {
		req, _ := http.NewRequest(method, path, bytes.NewBufferString(body))
		req.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		return w
	}

	const ref = "geopulse:stay:42"
	w := do("POST", "/activities", `{"title":"Stay","date":"2026-08-20T18:00:00Z","external_ref":"`+ref+`"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var created map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &created))
	id := strconv.Itoa(int(created["activity"].(map[string]any)["ID"].(float64)))

	// PUT without the key (what the web edit form sends): ref preserved.
	w = do("PUT", "/activities/"+id, `{"title":"Edited","date":"2026-08-20T18:00:00Z"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var reloaded models.Activity
	require.NoError(t, db.First(&reloaded, id).Error)
	assert.Equal(t, "Edited", reloaded.Title)
	assert.Equal(t, ref, reloaded.ExternalRef)

	// Explicit null also keeps.
	w = do("PUT", "/activities/"+id, `{"title":"Edited2","date":"2026-08-20T18:00:00Z","external_ref":null}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	require.NoError(t, db.First(&reloaded, id).Error)
	assert.Equal(t, ref, reloaded.ExternalRef)

	// Re-confirming the stay returns the existing activity, no duplicate.
	w = do("POST", "/activities", `{"title":"Stay again","date":"2026-08-20T18:00:00Z","external_ref":"`+ref+`"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "Activity already exists")
	var n int64
	require.NoError(t, db.Model(&models.Activity{}).Where("external_ref = ?", ref).Count(&n).Error)
	assert.EqualValues(t, 1, n)

	// Explicit "" clears.
	w = do("PUT", "/activities/"+id, `{"title":"Edited3","date":"2026-08-20T18:00:00Z","external_ref":""}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	require.NoError(t, db.First(&reloaded, id).Error)
	assert.Equal(t, "", reloaded.ExternalRef)
}

func TestUpdateActivity_TypeOmittedKeepsStored_EmptyClears(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/activities", withValidated(func() any { return &models.ActivityInput{} }), CreateActivity)
	router.PUT("/activities/:id", withValidated(func() any { return &models.ActivityInput{} }), UpdateActivity)

	do := func(method, path, body string) *httptest.ResponseRecorder {
		req, _ := http.NewRequest(method, path, bytes.NewBufferString(body))
		req.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		return w
	}

	w := do("POST", "/activities", `{"title":"Lunch","date":"2026-08-20T18:00:00Z","type":"`+models.InteractionTypeMeal+`"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var created map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &created))
	id := strconv.Itoa(int(created["activity"].(map[string]any)["ID"].(float64)))

	w = do("PUT", "/activities/"+id, `{"title":"Lunch edited","date":"2026-08-20T18:00:00Z"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var reloaded models.Activity
	require.NoError(t, db.First(&reloaded, id).Error)
	assert.Equal(t, "Lunch edited", reloaded.Title)
	assert.Equal(t, models.InteractionTypeMeal, reloaded.Type)

	w = do("PUT", "/activities/"+id, `{"title":"Lunch","date":"2026-08-20T18:00:00Z","type":null}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	require.NoError(t, db.First(&reloaded, id).Error)
	assert.Equal(t, models.InteractionTypeMeal, reloaded.Type)

	w = do("PUT", "/activities/"+id, `{"title":"Lunch","date":"2026-08-20T18:00:00Z","type":""}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	require.NoError(t, db.First(&reloaded, id).Error)
	assert.Equal(t, "", reloaded.Type)
}
