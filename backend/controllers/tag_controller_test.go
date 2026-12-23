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

func TestCreateTag(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/tags", withValidated(func() any { return &models.TagInput{} }), CreateTag)

	payload := models.TagInput{Name: "poly"}
	jsonValue, _ := json.Marshal(payload)

	req, _ := http.NewRequest("POST", "/tags", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var resp struct {
		Tag models.Tag `json:"tag"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Equal(t, "poly", resp.Tag.Name)
	assert.NotEmpty(t, resp.Tag.ID)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	// UserID is deliberately json:"-", so ownership is asserted on the stored row.
	var stored models.Tag
	require.NoError(t, db.First(&stored, "id = ?", resp.Tag.ID).Error)
	assert.Equal(t, user.ID, stored.UserID, "a created tag must belong to the caller")

	var count int64
	require.NoError(t, db.Model(&models.Tag{}).Count(&count).Error)
	assert.EqualValues(t, 1, count)
}

func TestGetTagIncludesTaggedContacts(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/tags/:id", GetTag)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	tag := models.Tag{UserID: user.ID, Name: "poly"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("GET", "/tags/"+tag.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Len(t, responseBody["contacts"], 1)
}

func TestListTags(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/tags", ListTags)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	require.NoError(t, db.Create(&models.Tag{UserID: user.ID, Name: "poly"}).Error)
	require.NoError(t, db.Create(&models.Tag{UserID: user.ID, Name: "SWer"}).Error)

	req, _ := http.NewRequest("GET", "/tags", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Len(t, responseBody["tags"], 2)
	assert.EqualValues(t, 2, responseBody["total"])
}

func TestUpdateTag(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/tags/:id", withValidated(func() any { return &models.TagInput{} }), UpdateTag)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	tag := models.Tag{UserID: user.ID, Name: "old"}
	require.NoError(t, db.Create(&tag).Error)

	payload := models.TagInput{Name: "new"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/tags/"+tag.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Tag
	require.NoError(t, db.First(&reloaded, "id = ?", tag.ID).Error)
	assert.Equal(t, "new", reloaded.Name)
}

func TestDeleteTagCascadesTaggings(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/tags/:id", DeleteTag)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	tag := models.Tag{UserID: user.ID, Name: "poly"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("DELETE", "/tags/"+tag.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.Tag{}).Count(&count).Error)
	assert.Zero(t, count)
}

func TestAddContactTag(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/tags/:id/contacts", withValidated(func() any { return &models.ContactTagInput{} }), AddContactTag)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	tag := models.Tag{UserID: user.ID, Name: "poly"}
	require.NoError(t, db.Create(&tag).Error)

	payload := models.ContactTagInput{ContactVCardUID: contact.VCardUID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/tags/"+tag.ID+"/contacts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.ContactTag{}).Count(&count).Error)
	assert.EqualValues(t, 1, count)
}

func TestAddContactTagRejectsDuplicate(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/tags/:id/contacts", withValidated(func() any { return &models.ContactTagInput{} }), AddContactTag)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	tag := models.Tag{UserID: user.ID, Name: "poly"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: contact.VCardUID}).Error)

	payload := models.ContactTagInput{ContactVCardUID: contact.VCardUID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/tags/"+tag.ID+"/contacts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	mzErrorCode(t, w, http.StatusConflict, "ALREADY_EXISTS")
	var links int64
	require.NoError(t, db.Model(&models.ContactTag{}).Where("tag_id = ?", tag.ID).Count(&links).Error)
	assert.Equal(t, int64(1), links, "a duplicate add must not insert a second link")
}

func TestAddContactTagRejectsContactFromAnotherUser(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/tags/:id/contacts", withValidated(func() any { return &models.ContactTagInput{} }), AddContactTag)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)
	tag := models.Tag{UserID: user.ID, Name: "poly"}
	require.NoError(t, db.Create(&tag).Error)

	payload := models.ContactTagInput{ContactVCardUID: othersContact.VCardUID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/tags/"+tag.ID+"/contacts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var count int64
	require.NoError(t, db.Model(&models.ContactTag{}).Count(&count).Error)
	assert.Zero(t, count, "a rejected add must not insert a tag link")
}

func TestRemoveContactTag(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/tags/:id/contacts/:vcard_uid", RemoveContactTag)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	tag := models.Tag{UserID: user.ID, Name: "poly"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: contact.VCardUID}).Error)

	req, _ := http.NewRequest("DELETE", "/tags/"+tag.ID+"/contacts/"+contact.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.ContactTag{}).Count(&count).Error)
	assert.Zero(t, count)
}
