package controllers

import (
	"bytes"
	"encoding/json"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestCreateGiftDefaultsToIdea(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/gifts", withValidated(func() any { return &models.GiftInput{} }), CreateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	payload := models.GiftInput{EntityID: contact.VCardUID, Description: "She mentioned she liked X"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/gifts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)

	var responseBody struct {
		Gift models.Gift `json:"gift"`
	}
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Equal(t, models.GiftStatusIdea, responseBody.Gift.Status, "a new gift must default to idea")

	var count int64
	require.NoError(t, db.Model(&models.Gift{}).Count(&count).Error)
	assert.EqualValues(t, 1, count)
}

func TestCreateGiftWithExplicitStatusAndValue(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/gifts", withValidated(func() any { return &models.GiftInput{} }), CreateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	now := time.Now()
	payload := models.GiftInput{
		EntityID: contact.VCardUID, Status: models.GiftStatusGiven,
		Occasion: "birthday", Description: "The espresso machine",
		Date: &now, ValueCents: 12000, Currency: "EUR",
	}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/gifts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)

	var gift models.Gift
	require.NoError(t, db.First(&gift, "entity_id = ?", contact.VCardUID).Error)
	assert.Equal(t, models.GiftStatusGiven, gift.Status)
	assert.Equal(t, "birthday", gift.Occasion)
	assert.EqualValues(t, 12000, gift.ValueCents)
	assert.Equal(t, "EUR", gift.Currency)
	require.NotNil(t, gift.Date)
}

func TestCreateGiftRejectsContactFromAnotherUser(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/gifts", withValidated(func() any { return &models.GiftInput{} }), CreateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)

	payload := models.GiftInput{EntityID: othersContact.VCardUID, Description: "Idea"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/gifts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusNotFound, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.Gift{}).Count(&count).Error)
	assert.Zero(t, count, "a rejected create must not leave a row")
}

func TestCreateGiftRequiresCurrencyWithValue(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/gifts", withValidated(func() any { return &models.GiftInput{} }), CreateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	// Value without currency.
	payload := models.GiftInput{EntityID: contact.VCardUID, Description: "Watch", ValueCents: 5000}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/gifts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusBadRequest, w.Code, "a value without an explicit currency must be rejected")

	// Currency without a value is meaningless too.
	payload2 := models.GiftInput{EntityID: contact.VCardUID, Description: "Watch", Currency: "USD"}
	jsonValue2, _ := json.Marshal(payload2)
	req2, _ := http.NewRequest("POST", "/gifts", bytes.NewBuffer(jsonValue2))
	req2.Header.Set("Content-Type", "application/json")
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)

	assert.Equal(t, http.StatusBadRequest, w2.Code, "a currency without a value must be rejected")

	var count int64
	require.NoError(t, db.Model(&models.Gift{}).Count(&count).Error)
	assert.Zero(t, count)
}

func TestCreateGiftRejectsForeignLifeEvent(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/gifts", withValidated(func() any { return &models.GiftInput{} }), CreateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersEvent := models.LifeEvent{UserID: otherUser.ID, EntityID: contact.VCardUID, Type: "married"}
	require.NoError(t, db.Create(&othersEvent).Error)

	payload := models.GiftInput{EntityID: contact.VCardUID, Description: "Anniversary gift", LifeEventID: othersEvent.ID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/gifts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var count int64
	require.NoError(t, db.Model(&models.Gift{}).Count(&count).Error)
	assert.Zero(t, count, "a rejected create must not insert a gift")
}

func TestCreateGiftRejectsForeignActivity(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/gifts", withValidated(func() any { return &models.GiftInput{} }), CreateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherActivity := models.Activity{UserID: otherUser.ID, Title: "Someone else's activity", Date: time.Now()}
	require.NoError(t, db.Create(&otherActivity).Error)

	payload := models.GiftInput{EntityID: contact.VCardUID, Description: "Gift from the meetup", ActivityID: &otherActivity.ID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/gifts", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	var count int64
	require.NoError(t, db.Model(&models.Gift{}).Count(&count).Error)
	assert.Zero(t, count, "a rejected create must not insert a gift")
}

func TestGetGift(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/gifts/:id", GetGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	gift := models.Gift{UserID: user.ID, EntityID: contact.VCardUID, Description: "A candle"}
	require.NoError(t, db.Create(&gift).Error)
	// A sibling gift the handler must not return in its place.
	require.NoError(t, db.Create(&models.Gift{UserID: user.ID, EntityID: contact.VCardUID, Description: "A scarf"}).Error)

	req, _ := http.NewRequest("GET", "/gifts/"+gift.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var got models.Gift
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &got))
	assert.Equal(t, gift.ID, got.ID)
	assert.Equal(t, contact.VCardUID, got.EntityID)
	assert.Equal(t, "A candle", got.Description)
}

func TestGetGiftScopedToUser(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/gifts/:id", GetGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	// Distinctive marker text the victim's row would carry into a leaked 200.
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "VictimGiftContact3476"}
	require.NoError(t, db.Create(&othersContact).Error)
	othersGift := models.Gift{UserID: otherUser.ID, EntityID: othersContact.VCardUID, Description: "victim-gift-marker-3476"}
	require.NoError(t, db.Create(&othersGift).Error)

	req, _ := http.NewRequest("GET", "/gifts/"+othersGift.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	assert.NotContains(t, w.Body.String(), "victim-gift-marker-3476", "another user's gift must not be readable")
	assert.NotContains(t, w.Body.String(), othersContact.VCardUID, "a leaked 200 must not carry the victim's contact uid")
	assert.NotContains(t, w.Body.String(), "VictimGiftContact3476", "a leaked 200 must not carry the victim's name")
}

func TestListGiftsFiltersByEntityID(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/gifts", ListGifts)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)
	aliceGift := models.Gift{UserID: user.ID, EntityID: alice.VCardUID, Description: "Idea for Alice"}
	bobGift := models.Gift{UserID: user.ID, EntityID: bob.VCardUID, Description: "Idea for Bob"}
	require.NoError(t, db.Create(&aliceGift).Error)
	require.NoError(t, db.Create(&bobGift).Error)

	req, _ := http.NewRequest("GET", "/gifts?entity_id="+alice.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	assert.Equal(t, []string{aliceGift.ID}, idsFromList(t, router, "/gifts?entity_id="+alice.VCardUID, "gifts"),
		"only alice's gift may be returned, not just one row")
	assert.NotContains(t, idsFromList(t, router, "/gifts?entity_id="+alice.VCardUID, "gifts"), bobGift.ID)
}

func TestListGiftsScopedToUser(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/gifts", ListGifts)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	ownedContact := models.Contact{UserID: user.ID, Firstname: "Mine"}
	require.NoError(t, db.Create(&ownedContact).Error)
	require.NoError(t, db.Create(&models.Gift{UserID: user.ID, EntityID: ownedContact.VCardUID, Description: "Mine"}).Error)

	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)
	require.NoError(t, db.Create(&models.Gift{UserID: otherUser.ID, EntityID: othersContact.VCardUID, Description: "Secret"}).Error)

	req, _ := http.NewRequest("GET", "/gifts", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code)
	var responseBody map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &responseBody))
	gifts, ok := responseBody["gifts"].([]any)
	require.True(t, ok, "gifts must be an array: %s", w.Body.String())
	require.Len(t, gifts, 1, "exactly the caller's own gift must be returned")
	gift, ok := gifts[0].(map[string]any)
	require.True(t, ok)
	assert.Equal(t, "Mine", gift["description"], "another user's gifts must not leak into the list")
}

func TestUpdateGift(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/gifts/:id", withValidated(func() any { return &models.GiftInput{} }), UpdateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	gift := models.Gift{UserID: user.ID, EntityID: contact.VCardUID, Description: "Old idea"}
	require.NoError(t, db.Create(&gift).Error)

	payload := models.GiftInput{EntityID: contact.VCardUID, Status: models.GiftStatusPurchased, Description: "Now bought"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/gifts/"+gift.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Gift
	require.NoError(t, db.First(&reloaded, "id = ?", gift.ID).Error)
	assert.Equal(t, "Now bought", reloaded.Description)
	assert.Equal(t, models.GiftStatusPurchased, reloaded.Status)
}

func TestUpdateGiftScopedToUser(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/gifts/:id", withValidated(func() any { return &models.GiftInput{} }), UpdateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	// The intruder's own contact so the payload passes the per-contact
	// ownership check — only the gift's own user_id scoping can reject it.
	ownContact := models.Contact{UserID: user.ID, Firstname: "Mine"}
	require.NoError(t, db.Create(&ownContact).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)
	othersGift := models.Gift{UserID: otherUser.ID, EntityID: othersContact.VCardUID, Description: "Secret"}
	require.NoError(t, db.Create(&othersGift).Error)

	var before models.Gift
	require.NoError(t, db.First(&before, "id = ?", othersGift.ID).Error)

	payload := models.GiftInput{EntityID: ownContact.VCardUID, Description: "Updated secret"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/gifts/"+othersGift.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")

	var after models.Gift
	require.NoError(t, db.Unscoped().First(&after, "id = ?", before.ID).Error)
	assert.Equal(t, before, after, "a rejected cross-user update must not change the gift")
	assert.Equal(t, "Secret", after.Description)
	assert.Equal(t, othersContact.VCardUID, after.EntityID)
	assert.Equal(t, otherUser.ID, after.UserID)
}

func TestUpdateGiftRejectsForeignLifeEvent(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/gifts/:id", withValidated(func() any { return &models.GiftInput{} }), UpdateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	gift := models.Gift{UserID: user.ID, EntityID: contact.VCardUID, Description: "Old idea"}
	require.NoError(t, db.Create(&gift).Error)

	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersEvent := models.LifeEvent{UserID: otherUser.ID, EntityID: contact.VCardUID, Type: "married"}
	require.NoError(t, db.Create(&othersEvent).Error)

	payload := models.GiftInput{EntityID: contact.VCardUID, Description: "Now linked", LifeEventID: othersEvent.ID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/gifts/"+gift.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
}

func TestUpdateGiftRejectsForeignActivity(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/gifts/:id", withValidated(func() any { return &models.GiftInput{} }), UpdateGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	gift := models.Gift{UserID: user.ID, EntityID: contact.VCardUID, Description: "Old idea"}
	require.NoError(t, db.Create(&gift).Error)

	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherActivity := models.Activity{UserID: otherUser.ID, Title: "Someone else's activity", Date: time.Now()}
	require.NoError(t, db.Create(&otherActivity).Error)

	payload := models.GiftInput{EntityID: contact.VCardUID, Description: "Now linked", ActivityID: &otherActivity.ID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/gifts/"+gift.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
}

func TestDeleteGiftSoftDeletes(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/gifts/:id", DeleteGift)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	gift := models.Gift{UserID: user.ID, EntityID: contact.VCardUID, Description: "Old idea"}
	require.NoError(t, db.Create(&gift).Error)

	req, _ := http.NewRequest("DELETE", "/gifts/"+gift.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.Gift{}).Count(&count).Error)
	assert.Zero(t, count)

	var unscopedCount int64
	require.NoError(t, db.Unscoped().Model(&models.Gift{}).Where("id = ?", gift.ID).Count(&unscopedCount).Error)
	assert.EqualValues(t, 1, unscopedCount, "must be a soft delete, not a hard delete")
}
