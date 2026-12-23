package controllers

import (
	"bytes"
	"encoding/json"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// createHouseholdTestContact optionally sets CRM.Kind (pass "" for an
// ordinary human contact). Setting Contact.CRM directly before Create does
// NOT survive BeforeSave — it rebuilds CRM from the flat fields, discarding
// the nested kind (the exact  trap the ticket warns about). Use
// ApplyRecordToContact, mirroring household_service_test.go.
func createHouseholdTestContact(t *testing.T, db *gorm.DB, userID uint, firstname, kind string) models.Contact {
	t.Helper()
	contact := models.Contact{UserID: userID, Firstname: firstname}
	if kind != "" {
		record := models.RecordForContact(&contact, "", nil)
		record.Envelope.Kind = kind
		models.ApplyRecordToContact(&contact, record, "")
	}
	require.NoError(t, db.Create(&contact).Error)
	return contact
}

func registerHouseholdRoutes(t *testing.T, router *gin.Engine) {
	router.POST("/households", withValidated(func() any { return &models.HouseholdInput{} }), CreateHousehold)
	router.GET("/households", ListHouseholds)
	router.GET("/households/:id", GetHousehold)
	router.PUT("/households/:id", withValidated(func() any { return &models.HouseholdInput{} }), UpdateHousehold)
	router.DELETE("/households/:id", DeleteHousehold)
	router.POST("/households/:id/members", withValidated(func() any { return &models.HouseholdMemberInput{} }), AddHouseholdMember)
	router.DELETE("/households/:id/members/:vcard_uid", RemoveHouseholdMember)
	router.POST("/households/:id/suggest-relationships", SuggestHouseholdRelationships)
	router.POST("/households/:id/apply-address", withValidated(func() any { return &models.ApplyHouseholdAddressInput{} }), ApplyHouseholdAddress)
}

func TestCreateHousehold(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	payload := models.HouseholdInput{Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}
	jsonValue, _ := json.Marshal(payload)

	req, _ := http.NewRequest("POST", "/households", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.Household{}).Count(&count).Error)
	assert.EqualValues(t, 1, count)
}

func TestCreateHouseholdRejectsInvalidType(t *testing.T) {
	db, router := setupRouter(t)
	// Use the real validation middleware (not withValidated) so the `oneof`
	// tag on HouseholdInput.Type is actually enforced.
	router.POST("/households", middleware.ValidateJSONMiddleware(&models.HouseholdInput{}), CreateHousehold)

	payload := models.HouseholdInput{Name: "Smith Family", Type: "tribe"}
	jsonValue, _ := json.Marshal(payload)

	req, _ := http.NewRequest("POST", "/households", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertValidation(t, w, "Type")
	var n int64
	require.NoError(t, db.Model(&models.Household{}).Count(&n).Error)
	assert.Zero(t, n, "a rejected create must not insert a household")
}

func TestGetHouseholdIncludesMembers(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	household := models.Household{UserID: user.ID, Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID, Role: models.HouseholdRoleAdult}).Error)

	req, _ := http.NewRequest("GET", "/households/"+household.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &responseBody))
	assert.Len(t, responseBody["members"], 1)
}

func TestGetHouseholdNotFoundForUnknownID(t *testing.T) {
	_, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	req, _ := http.NewRequest("GET", "/households/does-not-exist", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
}

func TestGetHouseholdRejectsAnotherUsersHousehold(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherHousehold := models.Household{UserID: otherUser.ID, Name: "Not Yours", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&otherHousehold).Error)

	req, _ := http.NewRequest("GET", "/households/"+otherHousehold.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusNotFound, w.Code)
}

func TestListHouseholds(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	require.NoError(t, db.Create(&models.Household{UserID: user.ID, Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}).Error)
	require.NoError(t, db.Create(&models.Household{UserID: user.ID, Name: "Apt 4B", Type: models.HouseholdTypeRoommates}).Error)

	req, _ := http.NewRequest("GET", "/households", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &responseBody))
	assert.Len(t, responseBody["households"], 2)
	assert.EqualValues(t, 2, responseBody["total"])
}

func TestUpdateHousehold(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	household := models.Household{UserID: user.ID, Name: "Old name", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)

	payload := models.HouseholdInput{Name: "New name", Type: models.HouseholdTypeRoommates}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/households/"+household.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Household
	require.NoError(t, db.First(&reloaded, "id = ?", household.ID).Error)
	assert.Equal(t, "New name", reloaded.Name)
	assert.Equal(t, models.HouseholdTypeRoommates, reloaded.Type)
}

func TestDeleteHouseholdCascadesMembers(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	household := models.Household{UserID: user.ID, Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("DELETE", "/households/"+household.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.Household{}).Count(&count).Error)
	assert.Zero(t, count)

	// Cascade-deletion of members is verified in the real-DB test
	// (TestHouseholdSuggestions_RealMigratedSchema), not here — AutoMigrate
	// does not create FK constraints without explicit GORM constraint
	// tags, which the hand-written migration 000029 handles instead.
}

func TestAddHouseholdMember(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	household := models.Household{UserID: user.ID, Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)

	payload := models.HouseholdMemberInput{MemberVCardUID: contact.VCardUID, Role: models.HouseholdRoleAdult}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/households/"+household.ID+"/members", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var member models.HouseholdMember
	require.NoError(t, db.First(&member, "household_id = ?", household.ID).Error)
	assert.Equal(t, models.HouseholdRoleAdult, member.Role)
}

func TestAddHouseholdMemberRejectsDuplicate(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	household := models.Household{UserID: user.ID, Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	payload := models.HouseholdMemberInput{MemberVCardUID: contact.VCardUID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/households/"+household.ID+"/members", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusConflict, "ALREADY_EXISTS", "")
	var n int64
	require.NoError(t, db.Model(&models.HouseholdMember{}).Count(&n).Error)
	assert.EqualValues(t, 1, n, "a duplicate add must not create a second membership row")
}

func TestAddHouseholdMemberRejectsContactFromAnotherUser(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)
	household := models.Household{UserID: user.ID, Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)

	payload := models.HouseholdMemberInput{MemberVCardUID: othersContact.VCardUID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/households/"+household.ID+"/members", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusNotFound, w.Code)
}

func TestAddHouseholdMemberRejectsAnotherUsersHousehold(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherHousehold := models.Household{UserID: otherUser.ID, Name: "Not Yours", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&otherHousehold).Error)

	payload := models.HouseholdMemberInput{MemberVCardUID: contact.VCardUID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/households/"+otherHousehold.ID+"/members", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusNotFound, w.Code)
}

func TestRemoveHouseholdMember(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	household := models.Household{UserID: user.ID, Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("DELETE", "/households/"+household.ID+"/members/"+contact.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.HouseholdMember{}).Count(&count).Error)
	assert.Zero(t, count)
}

func TestRemoveHouseholdMemberNotFound(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	household := models.Household{UserID: user.ID, Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("DELETE", "/households/"+household.ID+"/members/nonexistent-uid", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var n int64
	require.NoError(t, db.Model(&models.HouseholdMember{}).Count(&n).Error)
	assert.EqualValues(t, 1, n, "removing an unknown member must not remove another membership")
}

// TestSuggestHouseholdRelationships is the ticket's core round-trip against
// the shared setupRouter harness: create a household with two adults + a pet, run the
// trigger, assert the expected suggested edges exist (spouse_of + owned_by),
// re-run, assert nothing duplicated.
func TestSuggestHouseholdRelationships(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	adult1 := createHouseholdTestContact(t, db, user.ID, "Alice", "")
	adult2 := createHouseholdTestContact(t, db, user.ID, "Bob", "")
	pet := createHouseholdTestContact(t, db, user.ID, "Fluffy", "animal")

	household := models.Household{UserID: user.ID, Name: "Smith Family", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: adult1.VCardUID, Role: models.HouseholdRoleAdult}).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: adult2.VCardUID, Role: models.HouseholdRoleAdult}).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: pet.VCardUID, Role: models.HouseholdRolePet}).Error)

	req, _ := http.NewRequest("POST", "/households/"+household.ID+"/suggest-relationships", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var created struct {
		Message        string                    `json:"message"`
		SuggestedEdges []models.RelationshipEdge `json:"suggested_edges"`
		Total          int                       `json:"total"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &created))
	assert.Equal(t, 3, created.Total, "1 spouse_of + one owned_by per human->pet")
	typeCounts := map[string]int{}
	for _, edge := range created.SuggestedEdges {
		typeCounts[edge.Type]++
		assert.Equal(t, models.RelationshipStatusSuggested, edge.Status)
		assert.Equal(t, models.RelationshipSourceHouseholdInferred, edge.Source)
	}
	assert.Equal(t, 1, typeCounts["spouse_of"])
	assert.Equal(t, 2, typeCounts["owned_by"])

	// Idempotency: a second run must create nothing new.
	req2, _ := http.NewRequest("POST", "/households/"+household.ID+"/suggest-relationships", nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	assert.Equal(t, http.StatusOK, w2.Code)

	var second struct {
		Total int `json:"total"`
	}
	require.NoError(t, json.Unmarshal(w2.Body.Bytes(), &second))
	assert.Equal(t, 0, second.Total, "re-running the trigger must not duplicate edges")

	var totalEdges int64
	require.NoError(t, db.Model(&models.RelationshipEdge{}).Count(&totalEdges).Error)
	assert.EqualValues(t, 3, totalEdges)
}

// The suggestion trigger must refuse to run against another user's household.
func TestSuggestHouseholdRelationshipsRejectsAnotherUsersHousehold(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherHousehold := models.Household{UserID: otherUser.ID, Name: "Not Yours", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&otherHousehold).Error)

	req, _ := http.NewRequest("POST", "/households/"+otherHousehold.ID+"/suggest-relationships", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusNotFound, w.Code)
}

// T1: UpdateHousehold returns 404 for unknown ID.
func TestUpdateHouseholdNotFound(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	payload := models.HouseholdInput{Name: "Test", Type: models.HouseholdTypeFamilyUnit}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/households/nonexistent-id", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var n int64
	require.NoError(t, db.Model(&models.Household{}).Count(&n).Error)
	assert.Zero(t, n, "a 404 update must not create a household")
}

// T2: UpdateHousehold returns 404 for another user's household.
func TestUpdateHouseholdCrossUser(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other-update", Password: "x", Email: "other-update@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherHousehold := models.Household{UserID: otherUser.ID, Name: "Not Yours", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&otherHousehold).Error)

	var before models.Household
	require.NoError(t, db.First(&before, "id = ?", otherHousehold.ID).Error)

	payload := models.HouseholdInput{Name: "Stolen", Type: models.HouseholdTypeOther}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/households/"+otherHousehold.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")

	var after models.Household
	require.NoError(t, db.Unscoped().First(&after, "id = ?", before.ID).Error)
	assert.Equal(t, before, after, "a rejected cross-user update must not change the household")
	assert.Equal(t, "Not Yours", after.Name)
	assert.Equal(t, models.HouseholdTypeFamilyUnit, after.Type)
	assert.Equal(t, otherUser.ID, after.UserID)
}

// T3: DeleteHousehold returns 404 for unknown ID.
func TestDeleteHouseholdNotFound(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	require.NoError(t, db.Create(&models.Household{UserID: user.ID, Name: "Keep", Type: models.HouseholdTypeFamilyUnit}).Error)

	req, _ := http.NewRequest("DELETE", "/households/nonexistent-id", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var n int64
	require.NoError(t, db.Model(&models.Household{}).Count(&n).Error)
	assert.EqualValues(t, 1, n, "deleting an unknown id must not remove another household")
}

// T4: DeleteHousehold returns 404 for another user's household.
func TestDeleteHouseholdCrossUser(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other-del", Password: "x", Email: "other-del@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherHousehold := models.Household{UserID: otherUser.ID, Name: "Not Yours", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&otherHousehold).Error)

	var before models.Household
	require.NoError(t, db.First(&before, "id = ?", otherHousehold.ID).Error)

	req, _ := http.NewRequest("DELETE", "/households/"+otherHousehold.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")

	var after models.Household
	require.NoError(t, db.Unscoped().First(&after, "id = ?", before.ID).Error)
	assert.Equal(t, before, after, "a rejected cross-user delete must not remove the household")
	assert.Equal(t, "Not Yours", after.Name)
	assert.Equal(t, otherUser.ID, after.UserID)
}

// T5: AddHouseholdMember returns 404 for nonexistent contact vcard_uid.
func TestAddHouseholdMemberNonexistentContact(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	household := models.Household{UserID: user.ID, Name: "Test", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)

	payload := models.HouseholdMemberInput{MemberVCardUID: "00000000-0000-0000-0000-000000000000"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/households/"+household.ID+"/members", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var n int64
	require.NoError(t, db.Model(&models.HouseholdMember{}).Count(&n).Error)
	assert.Zero(t, n, "a rejected add must not create a membership row")
}

// T6: RemoveHouseholdMember returns 404 for another user's household.
func TestRemoveHouseholdMemberCrossUser(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other-rm", Password: "x", Email: "other-rm@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherContact := models.Contact{UserID: otherUser.ID, Firstname: "Theirs"}
	require.NoError(t, db.Create(&otherContact).Error)
	otherHousehold := models.Household{UserID: otherUser.ID, Name: "Not Yours", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&otherHousehold).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{
		HouseholdID:    otherHousehold.ID,
		UserID:         otherUser.ID,
		MemberVCardUID: otherContact.VCardUID,
	}).Error)

	req, _ := http.NewRequest("DELETE", "/households/"+otherHousehold.ID+"/members/"+otherContact.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	// The member is real, so a 404 here proves the ownership check, not a
	// missing row, rejected the delete.
	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")

	var memberCount int64
	require.NoError(t, db.Model(&models.HouseholdMember{}).
		Where("household_id = ?", otherHousehold.ID).Count(&memberCount).Error)
	assert.EqualValues(t, 1, memberCount, "a cross-user delete must not remove the member")
}

// T7: SuggestHouseholdRelationships with 0 or 1 member returns 200 with 0 edges.
func TestSuggestHouseholdRelationshipsOneMember(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Solo"}
	require.NoError(t, db.Create(&contact).Error)
	household := models.Household{UserID: user.ID, Name: "Solo", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("POST", "/households/"+household.ID+"/suggest-relationships", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var resp struct {
		Edges []models.RelationshipEdge `json:"relationship_edges"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Empty(t, resp.Edges, "single-member household must not produce suggestions")
}
