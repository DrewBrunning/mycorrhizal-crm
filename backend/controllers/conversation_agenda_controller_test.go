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

func TestCreateConversationAgenda(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/conversation-agenda", withValidated(func() any { return &models.ConversationAgendaInput{} }), CreateConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	payload := models.ConversationAgendaInput{
		EntityID: contact.VCardUID, Content: "Ask about her mother's surgery",
	}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/conversation-agenda", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.ConversationAgenda{}).Count(&count).Error)
	assert.EqualValues(t, 1, count)
}

func TestCreateConversationAgendaRejectsContactFromAnotherUser(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/conversation-agenda", withValidated(func() any { return &models.ConversationAgendaInput{} }), CreateConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)

	payload := models.ConversationAgendaInput{EntityID: othersContact.VCardUID, Content: "Ask about something"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("POST", "/conversation-agenda", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusNotFound, w.Code)
}

func TestGetConversationAgenda(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/conversation-agenda/:id", GetConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	item := models.ConversationAgenda{UserID: user.ID, EntityID: contact.VCardUID, Content: "Ask about the trip"}
	require.NoError(t, db.Create(&item).Error)
	// A sibling item the handler must not return in its place.
	require.NoError(t, db.Create(&models.ConversationAgenda{UserID: user.ID, EntityID: contact.VCardUID, Content: "Ask about the dog"}).Error)

	req, _ := http.NewRequest("GET", "/conversation-agenda/"+item.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var got models.ConversationAgenda
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &got))
	assert.Equal(t, item.ID, got.ID)
	assert.Equal(t, contact.VCardUID, got.EntityID)
	assert.Equal(t, "Ask about the trip", got.Content)
}

func TestGetConversationAgendaScopedToUser(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/conversation-agenda/:id", GetConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	// Distinctive marker text the victim's row would carry into a leaked 200.
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "VictimAgendaContact3476"}
	require.NoError(t, db.Create(&othersContact).Error)
	othersItem := models.ConversationAgenda{UserID: otherUser.ID, EntityID: othersContact.VCardUID, Content: "victim-agenda-marker-3476"}
	require.NoError(t, db.Create(&othersItem).Error)

	req, _ := http.NewRequest("GET", "/conversation-agenda/"+othersItem.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
	assert.NotContains(t, w.Body.String(), "victim-agenda-marker-3476", "another user's agenda item must not be readable")
	assert.NotContains(t, w.Body.String(), othersContact.VCardUID, "a leaked 200 must not carry the victim's contact uid")
	assert.NotContains(t, w.Body.String(), "VictimAgendaContact3476", "a leaked 200 must not carry the victim's name")
}

func TestListConversationAgendaFiltersByEntityID(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/conversation-agenda", ListConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)
	require.NoError(t, db.Create(&models.ConversationAgenda{UserID: user.ID, EntityID: alice.VCardUID, Content: "Ask Alice about her garden"}).Error)
	require.NoError(t, db.Create(&models.ConversationAgenda{UserID: user.ID, EntityID: bob.VCardUID, Content: "Ask Bob about his new job"}).Error)

	req, _ := http.NewRequest("GET", "/conversation-agenda?entity_id="+alice.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var responseBody map[string]any
	json.Unmarshal(w.Body.Bytes(), &responseBody)
	assert.Len(t, responseBody["conversation_agenda"], 1)
}

func TestListConversationAgendaScopedToUser(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/conversation-agenda", ListConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	ownedContact := models.Contact{UserID: user.ID, Firstname: "Mine"}
	require.NoError(t, db.Create(&ownedContact).Error)
	require.NoError(t, db.Create(&models.ConversationAgenda{UserID: user.ID, EntityID: ownedContact.VCardUID, Content: "Mine"}).Error)

	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)
	require.NoError(t, db.Create(&models.ConversationAgenda{UserID: otherUser.ID, EntityID: othersContact.VCardUID, Content: "Secret"}).Error)

	req, _ := http.NewRequest("GET", "/conversation-agenda", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code)
	var responseBody map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &responseBody))
	items, ok := responseBody["conversation_agenda"].([]any)
	require.True(t, ok, "conversation_agenda must be an array: %s", w.Body.String())
	require.Len(t, items, 1, "exactly the caller's own agenda item must be returned")
	item, ok := items[0].(map[string]any)
	require.True(t, ok)
	assert.Equal(t, "Mine", item["content"], "another user's agenda items must not leak into the list")
}

func TestUpdateConversationAgendaPreservesDiscussedState(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/conversation-agenda/:id", withValidated(func() any { return &models.ConversationAgendaInput{} }), UpdateConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	item := models.ConversationAgenda{UserID: user.ID, EntityID: contact.VCardUID, Content: "Ask about the old topic"}
	require.NoError(t, db.Create(&item).Error)

	now := time.Now()
	item.DiscussedAt = &now
	require.NoError(t, db.Save(&item).Error)

	payload := models.ConversationAgendaInput{EntityID: contact.VCardUID, Content: "Ask about the new topic"}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PUT", "/conversation-agenda/"+item.ID, bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.ConversationAgenda
	require.NoError(t, db.First(&reloaded, "id = ?", item.ID).Error)
	assert.Equal(t, "Ask about the new topic", reloaded.Content)
	require.NotNil(t, reloaded.DiscussedAt, "editing content must not silently re-open a discussed item")
	assert.Equal(t, now.Unix(), reloaded.DiscussedAt.Unix())
}

func TestDeleteConversationAgendaSoftDeletes(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/conversation-agenda/:id", DeleteConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	item := models.ConversationAgenda{UserID: user.ID, EntityID: contact.VCardUID, Content: "Ask about the trip"}
	require.NoError(t, db.Create(&item).Error)

	req, _ := http.NewRequest("DELETE", "/conversation-agenda/"+item.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.ConversationAgenda{}).Count(&count).Error)
	assert.Zero(t, count)

	var unscopedCount int64
	require.NoError(t, db.Unscoped().Model(&models.ConversationAgenda{}).Where("id = ?", item.ID).Count(&unscopedCount).Error)
	assert.EqualValues(t, 1, unscopedCount, "must be a soft delete, not a hard delete")
}

func TestDiscussConversationAgendaWithoutActivity(t *testing.T) {
	db, router := setupRouter(t)
	router.PATCH("/conversation-agenda/:id/discuss", withValidated(func() any { return &models.ConversationAgendaDiscussInput{} }), DiscussConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	item := models.ConversationAgenda{UserID: user.ID, EntityID: contact.VCardUID, Content: "Ask about the garden"}
	require.NoError(t, db.Create(&item).Error)

	payload := models.ConversationAgendaDiscussInput{}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PATCH", "/conversation-agenda/"+item.ID+"/discuss", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.ConversationAgenda
	require.NoError(t, db.First(&reloaded, "id = ?", item.ID).Error)
	require.NotNil(t, reloaded.DiscussedAt, "marking discussed must set discussed_at")
	assert.Nil(t, reloaded.ActivityID, "no activity supplied means no activity linked")
}

func TestDiscussConversationAgendaWithActivity(t *testing.T) {
	db, router := setupRouter(t)
	router.PATCH("/conversation-agenda/:id/discuss", withValidated(func() any { return &models.ConversationAgendaDiscussInput{} }), DiscussConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	item := models.ConversationAgenda{UserID: user.ID, EntityID: contact.VCardUID, Content: "Ask about the house"}
	require.NoError(t, db.Create(&item).Error)
	activity := models.Activity{UserID: user.ID, Title: "Coffee catch-up", Contacts: []models.Contact{contact}}
	require.NoError(t, db.Create(&activity).Error)

	payload := models.ConversationAgendaDiscussInput{ActivityID: &activity.ID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PATCH", "/conversation-agenda/"+item.ID+"/discuss", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var reloaded models.ConversationAgenda
	require.NoError(t, db.First(&reloaded, "id = ?", item.ID).Error)
	require.NotNil(t, reloaded.DiscussedAt)
	require.NotNil(t, reloaded.ActivityID)
	assert.Equal(t, activity.ID, *reloaded.ActivityID)
}

func TestDiscussConversationAgendaRejectsForeignActivity(t *testing.T) {
	db, router := setupRouter(t)
	router.PATCH("/conversation-agenda/:id/discuss", withValidated(func() any { return &models.ConversationAgendaDiscussInput{} }), DiscussConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	item := models.ConversationAgenda{UserID: user.ID, EntityID: contact.VCardUID, Content: "Ask about the house"}
	require.NoError(t, db.Create(&item).Error)

	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherActivity := models.Activity{UserID: otherUser.ID, Title: "Someone else's activity"}
	require.NoError(t, db.Create(&otherActivity).Error)

	payload := models.ConversationAgendaDiscussInput{ActivityID: &otherActivity.ID}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PATCH", "/conversation-agenda/"+item.ID+"/discuss", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusNotFound, w.Code, "linking another user's activity must be rejected")

	var reloaded models.ConversationAgenda
	require.NoError(t, db.First(&reloaded, "id = ?", item.ID).Error)
	assert.Nil(t, reloaded.DiscussedAt, "a rejected discuss must not mark the item discussed")
}

func TestDiscussConversationAgendaScopedToUser(t *testing.T) {
	db, router := setupRouter(t)
	router.PATCH("/conversation-agenda/:id/discuss", withValidated(func() any { return &models.ConversationAgendaDiscussInput{} }), DiscussConversationAgenda)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)
	othersItem := models.ConversationAgenda{UserID: otherUser.ID, EntityID: othersContact.VCardUID, Content: "Secret"}
	require.NoError(t, db.Create(&othersItem).Error)

	var before models.ConversationAgenda
	require.NoError(t, db.First(&before, "id = ?", othersItem.ID).Error)

	payload := models.ConversationAgendaDiscussInput{}
	jsonValue, _ := json.Marshal(payload)
	req, _ := http.NewRequest("PATCH", "/conversation-agenda/"+othersItem.ID+"/discuss", bytes.NewBuffer(jsonValue))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")

	var after models.ConversationAgenda
	require.NoError(t, db.Unscoped().First(&after, "id = ?", before.ID).Error)
	assert.Equal(t, before, after, "a rejected cross-user discuss must not change the agenda item")
	assert.Nil(t, after.DiscussedAt, "another user's agenda item must not be marked discussed")
	assert.Equal(t, otherUser.ID, after.UserID)
}
