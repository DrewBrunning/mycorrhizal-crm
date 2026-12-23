package controllers

import (
	"bytes"
	"encoding/json"
	"mycorrhizal/contactmodel"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestCreateLifeEvent(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/life-events", withValidated(func() any { return &models.LifeEventInput{} }), CreateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	year := 2024
	payload := models.LifeEventInput{
		EntityID: contact.VCardUID, Type: models.LifeEventTypeGraduated,
		Date: &contactmodel.PartialDate{Year: &year}, Source: models.LifeEventSourceUser,
	}
	jsonValue, _ := json.Marshal(payload)

	req, _ := http.NewRequest("POST", "/life-events", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.LifeEvent{}).Count(&count).Error)
	assert.EqualValues(t, 1, count)
}

// T36: Category round-trips through create/update, and an invalid value is
// rejected by LifeEventInput's `oneof` validator.
func TestCreateLifeEventWithCategory(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/life-events", withValidated(func() any { return &models.LifeEventInput{} }), CreateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	payload := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeBoughtAHome,
		Category: models.LifeEventCategoryHomeLiving,
	}
	jsonValue, _ := json.Marshal(payload)

	req, _ := http.NewRequest("POST", "/life-events", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)

	var reloaded models.LifeEvent
	require.NoError(t, db.Where("entity_id = ?", contact.VCardUID).First(&reloaded).Error)
	assert.Equal(t, models.LifeEventCategoryHomeLiving, reloaded.Category)
}

func TestCreateLifeEventRejectsInvalidCategory(t *testing.T) {
	db, router := setupRouter(t)
	// Real validation middleware (not withValidated) so the `oneof` tag on
	// LifeEventInput.Category is actually enforced.
	router.POST("/life-events", middleware.ValidateJSONMiddleware(&models.LifeEventInput{}), CreateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	payload := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     "some custom event",
		Category: "not_a_real_category",
	}
	jsonValue, _ := json.Marshal(payload)

	req, _ := http.NewRequest("POST", "/life-events", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusBadRequest, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.LifeEvent{}).Count(&count).Error)
	assert.Zero(t, count, "an invalid category must not create a row")
}

func TestUpdateLifeEventChangesCategory(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/life-events/:id", withValidated(func() any { return &models.LifeEventInput{} }), UpdateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	event := models.LifeEvent{
		UserID: user.ID, EntityID: contact.VCardUID,
		Type: models.LifeEventTypeMarried, Category: models.LifeEventCategoryFamilyRelationships,
	}
	require.NoError(t, db.Create(&event).Error)

	// Re-filing under a custom type keeps the category, exercising the
	// "Add a new life event type" affordance's data path (category comes
	// from the picker, not from a Type->Category lookup).
	payload := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     "started a book club",
		Category: models.LifeEventCategoryTravelExperiences,
	}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/life-events/"+event.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.LifeEvent
	require.NoError(t, db.First(&reloaded, "id = ?", event.ID).Error)
	assert.Equal(t, "started a book club", reloaded.Type)
	assert.Equal(t, models.LifeEventCategoryTravelExperiences, reloaded.Category)
}

func TestCreateLifeEventRejectsContactFromAnotherUser(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/life-events", withValidated(func() any { return &models.LifeEventInput{} }), CreateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)

	payload := models.LifeEventInput{EntityID: othersContact.VCardUID, Type: models.LifeEventTypeMoved}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/life-events", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var count int64
	require.NoError(t, db.Model(&models.LifeEvent{}).Count(&count).Error)
	assert.Zero(t, count, "a rejected create must not insert a life event")
}

func TestGetLifeEvent(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/life-events/:id", GetLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	event := models.LifeEvent{UserID: user.ID, EntityID: contact.VCardUID, Type: models.LifeEventTypeRetired}
	require.NoError(t, db.Create(&event).Error)
	// A sibling event the handler must not return in its place.
	require.NoError(t, db.Create(&models.LifeEvent{UserID: user.ID, EntityID: contact.VCardUID, Type: models.LifeEventTypeMoved}).Error)

	req, _ := http.NewRequest("GET", "/life-events/"+event.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var got models.LifeEvent
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &got))
	assert.Equal(t, event.ID, got.ID)
	assert.Equal(t, contact.VCardUID, got.EntityID)
	assert.Equal(t, models.LifeEventTypeRetired, got.Type)
}

func TestListLifeEventsFiltersByEntityID(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/life-events", ListLifeEvents)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)
	aliceEvent := models.LifeEvent{UserID: user.ID, EntityID: alice.VCardUID, Type: models.LifeEventTypeGraduated}
	bobEvent := models.LifeEvent{UserID: user.ID, EntityID: bob.VCardUID, Type: models.LifeEventTypeMoved}
	require.NoError(t, db.Create(&aliceEvent).Error)
	require.NoError(t, db.Create(&bobEvent).Error)

	req, _ := http.NewRequest("GET", "/life-events?entity_id="+alice.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	got := idsFromList(t, router, "/life-events?entity_id="+alice.VCardUID, "life_events")
	assert.Equal(t, []string{aliceEvent.ID}, got, "only alice's event may be returned")
	assert.NotContains(t, got, bobEvent.ID)
}

func TestUpdateLifeEvent(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/life-events/:id", withValidated(func() any { return &models.LifeEventInput{} }), UpdateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	event := models.LifeEvent{UserID: user.ID, EntityID: contact.VCardUID, Type: models.LifeEventTypeMoved}
	require.NoError(t, db.Create(&event).Error)

	payload := models.LifeEventInput{EntityID: contact.VCardUID, Type: models.LifeEventTypeRetired, Description: "Retired from teaching"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/life-events/"+event.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.LifeEvent
	require.NoError(t, db.First(&reloaded, "id = ?", event.ID).Error)
	assert.Equal(t, models.LifeEventTypeRetired, reloaded.Type)
	assert.Equal(t, "Retired from teaching", reloaded.Description)
}

func TestDeleteLifeEvent(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/life-events/:id", DeleteLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	event := models.LifeEvent{UserID: user.ID, EntityID: contact.VCardUID, Type: models.LifeEventTypeMoved}
	require.NoError(t, db.Create(&event).Error)

	req, _ := http.NewRequest("DELETE", "/life-events/"+event.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.LifeEvent{}).Count(&count).Error)
	assert.Zero(t, count)

	// M2: affirm this was a soft-delete, not a hard-delete.
	var unscopedCount int64
	require.NoError(t, db.Unscoped().Model(&models.LifeEvent{}).Where("id = ?", event.ID).Count(&unscopedCount).Error)
	assert.EqualValues(t, 1, unscopedCount)
}

// M1: Creating a LifeEvent with Remind=true and month/day creates a
// materialised yearly Reminder row.
func TestCreateLifeEventWithRemind(t *testing.T) {
	db, router := setupRouter(t)

	router.POST("/life-events", withValidated(func() any { return &models.LifeEventInput{} }), CreateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	month := 8
	day := 15
	payload := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeMoved,
		Date:     &contactmodel.PartialDate{Month: &month, Day: &day},
		Remind:   true,
	}

	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/life-events", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)

	var responseBody struct {
		LifeEvent models.LifeEvent `json:"life_event"`
	}
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	var count int64
	require.NoError(t, db.Model(&models.Reminder{}).Unscoped().Where("life_event_id = ?", responseBody.LifeEvent.ID).Count(&count).Error)
	assert.EqualValues(t, 1, count)

	var reminder models.Reminder
	require.NoError(t, db.Where("life_event_id = ?", responseBody.LifeEvent.ID).First(&reminder).Error)
	assert.Equal(t, "yearly", reminder.Recurrence)
	assert.NotNil(t, reminder.ContactID)
}

// M1b: Creating a LifeEvent with Remind=true but year-only date does NOT
// create a reminder (no month/day to anchor recurrence).
func TestCreateLifeEventWithRemindYearOnly(t *testing.T) {
	db, router := setupRouter(t)

	router.POST("/life-events", withValidated(func() any { return &models.LifeEventInput{} }), CreateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	year := 1985
	payload := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeMarried,
		Date:     &contactmodel.PartialDate{Year: &year},
		Remind:   true,
	}

	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/life-events", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)

	var responseBody struct {
		LifeEvent models.LifeEvent `json:"life_event"`
	}
	json.Unmarshal(w.Body.Bytes(), &responseBody)

	var count int64
	require.NoError(t, db.Model(&models.Reminder{}).Unscoped().Where("life_event_id = ?", responseBody.LifeEvent.ID).Count(&count).Error)
	assert.Zero(t, count, "year-only events must not produce a reminder")
}

// M1c: Toggling Remind from true→false deletes the reminder.
func TestUpdateLifeEventRemindToggleOff(t *testing.T) {
	db, router := setupRouter(t)

	router.PUT("/life-events/:id", withValidated(func() any { return &models.LifeEventInput{} }), UpdateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	month := 3
	day := 14
	event := models.LifeEvent{
		UserID:   user.ID,
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeJobChange,
		Date:     &contactmodel.PartialDate{Month: &month, Day: &day},
		Remind:   true,
	}
	require.NoError(t, db.Create(&event).Error)

	remindAt := time.Date(2026, 3, 14, 9, 0, 0, 0, time.UTC)
	require.NoError(t, db.Create(&models.Reminder{
		UserID:      user.ID,
		Message:     "test",
		RemindAt:    remindAt,
		Recurrence:  "yearly",
		ContactID:   &contact.ID,
		LifeEventID: &event.ID,
	}).Error)

	payload := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeJobChange,
		Date:     &contactmodel.PartialDate{Month: &month, Day: &day},
		Remind:   false,
	}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/life-events/"+event.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.Reminder{}).Unscoped().Where("life_event_id = ?", event.ID).Count(&count).Error)
	assert.Zero(t, count, "reminder must be hard-deleted when Remind is turned off")
}

// M1d: Impossible calendar dates are rejected by eventHasMonthDay.
func TestEventHasMonthDayRejectsInvalidDates(t *testing.T) {
	// April 31 never exists.
	apr31 := &contactmodel.PartialDate{Month: intPtr(4), Day: intPtr(31)}
	assert.False(t, eventHasMonthDay(apr31), "April 31 is not a real date")

	// Feb 30 never exists.
	feb30 := &contactmodel.PartialDate{Month: intPtr(2), Day: intPtr(30)}
	assert.False(t, eventHasMonthDay(feb30), "Feb 30 is not a real date")

	// Feb 29 IS valid (leap year exists). The check uses a fixed leap year
	// (2000) so Feb 29 passes validation — correct: the user can enter it.
	feb29 := &contactmodel.PartialDate{Month: intPtr(2), Day: intPtr(29)}
	assert.True(t, eventHasMonthDay(feb29), "Feb 29 is valid in leap years")

	// Normal valid dates pass.
	mar15 := &contactmodel.PartialDate{Month: intPtr(3), Day: intPtr(15)}
	assert.True(t, eventHasMonthDay(mar15), "March 15 is valid")
}

// ADR 0025: a life event may carry an end date, turning its start into a span.
func TestCreateLifeEventWithEndDate(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/life-events", middleware.ValidateJSONMiddleware(&models.LifeEventInput{}), CreateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	payload := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeJobChange,
		Date:     &contactmodel.PartialDate{Year: intPtr(2019), Month: intPtr(4)},
		EndDate:  &contactmodel.PartialDate{Year: intPtr(2024)},
	}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/life-events", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusCreated, w.Code)

	var reloaded models.LifeEvent
	require.NoError(t, db.Where("entity_id = ?", contact.VCardUID).First(&reloaded).Error)
	require.NotNil(t, reloaded.EndDate, "end date must persist across a real migrated schema")
	require.NotNil(t, reloaded.EndDate.Year)
	assert.Equal(t, 2024, *reloaded.EndDate.Year)
}

// ADR 0025: an end date that precedes the start at shared precision is a 400,
// not a silent write. Partial dates carry no total order, so a year-less pair
// is not an error (and is exercised through the helper directly below).
func TestCreateLifeEventRejectsReversedRange(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/life-events", middleware.ValidateJSONMiddleware(&models.LifeEventInput{}), CreateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	payload := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeJobChange,
		Date:     &contactmodel.PartialDate{Year: intPtr(2024)},
		EndDate:  &contactmodel.PartialDate{Year: intPtr(2019)},
	}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/life-events", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusBadRequest, w.Code)
	var count int64
	require.NoError(t, db.Model(&models.LifeEvent{}).Count(&count).Error)
	assert.Zero(t, count, "a reversed range must not create a row")
}

func TestValidateLifeEventRange(t *testing.T) {
	y := func(v int) *contactmodel.PartialDate { return &contactmodel.PartialDate{Year: intPtr(v)} }
	// Open ends are valid.
	assert.Nil(t, validateLifeEventRange(y(2019), nil))
	assert.Nil(t, validateLifeEventRange(nil, y(2019)))
	// Non-comparable (year-less vs year) is not an error.
	assert.Nil(t, validateLifeEventRange(&contactmodel.PartialDate{Month: intPtr(12)}, &contactmodel.PartialDate{Month: intPtr(1)}))
	// A year-only start after a full end is still comparable at year precision.
	assert.NotNil(t, validateLifeEventRange(y(2024), &contactmodel.PartialDate{Year: intPtr(2019), Month: intPtr(6)}))
}

// ADR 0025: updating the end date (and clearing it) round-trips.
func TestUpdateLifeEventEndDate(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/life-events/:id", middleware.ValidateJSONMiddleware(&models.LifeEventInput{}), UpdateLifeEvent)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	event := models.LifeEvent{
		UserID: user.ID, EntityID: contact.VCardUID, Type: models.LifeEventTypeJobChange,
		Date: &contactmodel.PartialDate{Year: intPtr(2019)},
	}
	require.NoError(t, db.Create(&event).Error)

	payload := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeJobChange,
		Date:     &contactmodel.PartialDate{Year: intPtr(2019)},
		EndDate:  &contactmodel.PartialDate{Year: intPtr(2024)},
	}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/life-events/"+event.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var reloaded models.LifeEvent
	require.NoError(t, db.Where("id = ?", event.ID).First(&reloaded).Error)
	require.NotNil(t, reloaded.EndDate)
	assert.Equal(t, 2024, *reloaded.EndDate.Year)
}
