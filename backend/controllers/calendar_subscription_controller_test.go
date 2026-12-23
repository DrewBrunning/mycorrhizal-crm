package controllers

import (
	"bytes"
	"encoding/json"
	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

const subscriptionCrossOwnerJWTSecret = "test-jwt-secret-key-with-32-chars!!"

// seedSubscriptionCrossOwner creates the "other user" for the real-row
// cross-owner subscription tests (issue #3482).
func seedSubscriptionCrossOwner(t *testing.T, db *gorm.DB, username string) models.User {
	t.Helper()
	user := models.User{Username: username, Password: "pass", Email: username + "@example.com"}
	require.NoError(t, db.Create(&user).Error)
	return user
}

// seedOwnedCalendarSubscriptionWithPassword seeds a real CalendarSubscription
// carrying an encrypted credential, so a handler that skipped the owner check
// would visibly mutate the URL/name/password rather than fail earlier.
func seedOwnedCalendarSubscriptionWithPassword(t *testing.T, db *gorm.DB, userID uint) models.CalendarSubscription {
	t.Helper()
	encrypted, err := services.EncryptCredential(subscriptionCrossOwnerJWTSecret, "owner-secret")
	require.NoError(t, err)
	sub := models.CalendarSubscription{
		UserID:            userID,
		Name:              "Owner calendar",
		URL:               "https://example.com/calendars/owner/",
		Username:          "owner",
		PasswordEncrypted: encrypted,
		SyncEnabled:       true,
		PastDays:          5,
		FutureDays:        10,
	}
	require.NoError(t, db.Create(&sub).Error)
	return sub
}

func assertCalendarSubscriptionUnchanged(t *testing.T, db *gorm.DB, original models.CalendarSubscription) {
	t.Helper()
	var stored models.CalendarSubscription
	require.NoError(t, db.Unscoped().First(&stored, original.ID).Error,
		"another user's calendar subscription must survive the refused write")
	assert.False(t, stored.DeletedAt.Valid, "the row must not be soft-deleted")
	assert.Equal(t, original.UserID, stored.UserID)
	assert.Equal(t, original.Name, stored.Name, "name must be unchanged")
	assert.Equal(t, original.URL, stored.URL, "URL must be unchanged")
	assert.Equal(t, original.Username, stored.Username, "username must be unchanged")
	assert.Equal(t, original.PasswordEncrypted, stored.PasswordEncrypted, "encrypted password must be unchanged")

	var links int64
	require.NoError(t, db.Model(&models.CalendarEventLink{}).Where("subscription_id = ?", original.ID).Count(&links).Error)
	assert.EqualValues(t, 1, links, "linked event rows must be unchanged")
}

// TestUpdateCalendarSubscription_NotFoundForOtherUser drives a valid update
// body as user A against user B's real subscription. The owner scope must
// refuse it with 404 before any field is written (issue #3482).
func TestUpdateCalendarSubscription_NotFoundForOtherUser(t *testing.T) {
	db, _ := setupRouter(t)
	var intruder models.User
	require.NoError(t, db.First(&intruder).Error)
	owner := seedSubscriptionCrossOwner(t, db, "calendar-owner")

	sub := seedOwnedCalendarSubscriptionWithPassword(t, db, owner.ID)
	require.NoError(t, db.Create(&models.CalendarEventLink{
		SubscriptionID: sub.ID, UserID: owner.ID, UID: "evt-1", ActivityID: 1, ContentHash: "h",
	}).Error)

	cfg := config.Config{JWTSecretKey: subscriptionCrossOwnerJWTSecret}
	router := routerForContactSync(db, intruder.ID, cfg)
	router.PUT("/calendars/:id", withValidated(func() any { return &models.CalendarSubscriptionInput{} }), UpdateCalendarSubscription)

	update := models.CalendarSubscriptionInput{
		Name:     "Hijacked",
		URL:      "https://attacker.example.net/calendars/hijacked/",
		Username: "attacker",
		Password: "attacker-secret",
	}
	body, err := json.Marshal(update)
	require.NoError(t, err)
	req, err := http.NewRequest(http.MethodPut, "/calendars/"+strconv.Itoa(int(sub.ID)), bytes.NewBuffer(body))
	require.NoError(t, err)
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertAppErrorResponse(t, w, http.StatusNotFound, apperrors.ErrCodeNotFound, "")
	assertCalendarSubscriptionUnchanged(t, db, sub)
}

// TestDeleteCalendarSubscription_NotFoundForOtherUser proves a cross-owner
// DELETE is refused before the soft delete and the event-link cleanup run.
func TestDeleteCalendarSubscription_NotFoundForOtherUser(t *testing.T) {
	db, _ := setupRouter(t)
	var intruder models.User
	require.NoError(t, db.First(&intruder).Error)
	owner := seedSubscriptionCrossOwner(t, db, "calendar-delete-owner")

	sub := seedOwnedCalendarSubscriptionWithPassword(t, db, owner.ID)
	require.NoError(t, db.Create(&models.CalendarEventLink{
		SubscriptionID: sub.ID, UserID: owner.ID, UID: "evt-1", ActivityID: 1, ContentHash: "h",
	}).Error)

	router := routerForUser(db, intruder.ID)
	router.DELETE("/calendars/:id", DeleteCalendarSubscription)

	req, err := http.NewRequest(http.MethodDelete, "/calendars/"+strconv.Itoa(int(sub.ID)), nil)
	require.NoError(t, err)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertAppErrorResponse(t, w, http.StatusNotFound, apperrors.ErrCodeNotFound, "")
	assertCalendarSubscriptionUnchanged(t, db, sub)
}
