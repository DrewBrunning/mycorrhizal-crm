package controllers

import (
	"bytes"
	"encoding/json"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestCreateCircle(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/circles", withValidated(func() any { return &models.CircleInput{} }), CreateCircle)

	payload := models.CircleInput{Name: "College friends"}
	jsonValue, _ := json.Marshal(payload)

	req, _ := http.NewRequest("POST", "/circles", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.Circle{}).Count(&count).Error)
	assert.EqualValues(t, 1, count)
}

func TestGetCircleIncludesMembers(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/circles/:id", GetCircle)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	circle := models.Circle{UserID: user.ID, Name: "College friends"}
	require.NoError(t, db.Create(&circle).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: circle.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("GET", "/circles/"+circle.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Len(t, responseBody["members"], 1)
}

func TestGetCircleNotFoundForUnknownID(t *testing.T) {
	_, router := setupRouter(t)
	router.GET("/circles/:id", GetCircle)

	req, _ := http.NewRequest("GET", "/circles/does-not-exist", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
}

func TestListCircles(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/circles", ListCircles)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	require.NoError(t, db.Create(&models.Circle{UserID: user.ID, Name: "College friends"}).Error)
	require.NoError(t, db.Create(&models.Circle{UserID: user.ID, Name: "Cam Girl friends"}).Error)

	req, _ := http.NewRequest("GET", "/circles", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Len(t, responseBody["circles"], 2)
	assert.EqualValues(t, 2, responseBody["total"])
}

func TestUpdateCircle(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/circles/:id", withValidated(func() any { return &models.CircleInput{} }), UpdateCircle)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	circle := models.Circle{UserID: user.ID, Name: "Old name"}
	require.NoError(t, db.Create(&circle).Error)

	payload := models.CircleInput{Name: "New name"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/circles/"+circle.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Circle
	require.NoError(t, db.First(&reloaded, "id = ?", circle.ID).Error)
	assert.Equal(t, "New name", reloaded.Name)
}

func TestDeleteCircleCascadesMembers(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/circles/:id", DeleteCircle)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	circle := models.Circle{UserID: user.ID, Name: "College friends"}
	require.NoError(t, db.Create(&circle).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: circle.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("DELETE", "/circles/"+circle.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.Circle{}).Count(&count).Error)
	assert.Zero(t, count)
}

func TestAddCircleMember(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/circles/:id/members", withValidated(func() any { return &models.CircleMemberInput{} }), AddCircleMember)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	circle := models.Circle{UserID: user.ID, Name: "College friends"}
	require.NoError(t, db.Create(&circle).Error)

	payload := models.CircleMemberInput{MemberVCardUID: contact.VCardUID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/circles/"+circle.ID+"/members", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.CircleMember{}).Count(&count).Error)
	assert.EqualValues(t, 1, count)
}

func TestAddCircleMemberRejectsDuplicate(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/circles/:id/members", withValidated(func() any { return &models.CircleMemberInput{} }), AddCircleMember)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	circle := models.Circle{UserID: user.ID, Name: "College friends"}
	require.NoError(t, db.Create(&circle).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: circle.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	payload := models.CircleMemberInput{MemberVCardUID: contact.VCardUID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/circles/"+circle.ID+"/members", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusConflict, "ALREADY_EXISTS", "")
	var n int64
	require.NoError(t, db.Model(&models.CircleMember{}).Count(&n).Error)
	assert.EqualValues(t, 1, n, "a duplicate add must not create a second membership row")
}

func TestAddCircleMemberRejectsContactFromAnotherUser(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/circles/:id/members", withValidated(func() any { return &models.CircleMemberInput{} }), AddCircleMember)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)
	circle := models.Circle{UserID: user.ID, Name: "College friends"}
	require.NoError(t, db.Create(&circle).Error)

	payload := models.CircleMemberInput{MemberVCardUID: othersContact.VCardUID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/circles/"+circle.ID+"/members", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var count int64
	require.NoError(t, db.Model(&models.CircleMember{}).Count(&count).Error)
	assert.Zero(t, count, "a rejected add must not insert a circle member")
}

func TestRemoveCircleMember(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/circles/:id/members/:vcard_uid", RemoveCircleMember)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	circle := models.Circle{UserID: user.ID, Name: "College friends"}
	require.NoError(t, db.Create(&circle).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: circle.ID, UserID: user.ID, MemberVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("DELETE", "/circles/"+circle.ID+"/members/"+contact.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.CircleMember{}).Count(&count).Error)
	assert.Zero(t, count)
}

func TestRemoveCircleMemberNotFound(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/circles/:id/members/:vcard_uid", RemoveCircleMember)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	circle := models.Circle{UserID: user.ID, Name: "College friends"}
	require.NoError(t, db.Create(&circle).Error)
	other := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&other).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: circle.ID, UserID: user.ID, MemberVCardUID: other.VCardUID}).Error)

	req, _ := http.NewRequest("DELETE", "/circles/"+circle.ID+"/members/nonexistent-uid", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var n int64
	require.NoError(t, db.Model(&models.CircleMember{}).Count(&n).Error)
	assert.EqualValues(t, 1, n, "removing an unknown member must not remove another membership")
}
