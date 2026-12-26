package controllers

import (
	"mycorrhizal/contactmodel"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"net/http"
	"strconv"
	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// issue 4064: the reminder create/update routes bind this request type.
func reminderWriteBinding() any { return &models.ReminderInput{} }

func registerReminderWriteRoutes(router *gin.Engine) {
	router.POST("/contacts/:id/reminders", middleware.ValidateJSONMiddleware(reminderWriteBinding()), CreateReminder)
	router.PUT("/reminders/:id", middleware.ValidateJSONMiddleware(reminderWriteBinding()), UpdateReminder)
}

func seedOtherUser(t *testing.T, db *gorm.DB, username string) models.User {
	t.Helper()
	other := models.User{Username: username, Email: username + "@example.com", Password: "x"}
	require.NoError(t, db.Create(&other).Error)
	return other
}

func TestCreateReminderIgnoresServerManagedFields(t *testing.T) {
	db, router := setupRouter(t)
	registerReminderWriteRoutes(router)

	var owner models.User
	require.NoError(t, db.First(&owner).Error)
	contact := models.Contact{UserID: owner.ID, Firstname: "Mine"}
	require.NoError(t, db.Create(&contact).Error)
	bodyContact := models.Contact{UserID: owner.ID, Firstname: "Body contact"}
	require.NoError(t, db.Create(&bodyContact).Error)
	other := seedOtherUser(t, db, "server-managed-other")
	obligation := models.OccasionObligation{UserID: other.ID, EntityID: contact.VCardUID, Kind: models.OccasionObligationKindCard, Label: "Foreign obligation"}
	require.NoError(t, db.Create(&obligation).Error)
	event := models.LifeEvent{UserID: other.ID, EntityID: contact.VCardUID, Type: models.LifeEventTypeMoved}
	require.NoError(t, db.Create(&event).Error)

	body := map[string]any{
		"message":                "Server fields must be ignored",
		"remind_at":              "2030-01-02T05:06:07Z",
		"recurrence":             "once",
		"contact_id":             bodyContact.ID,
		"occasion_obligation_id": obligation.ID,
		"life_event_id":          event.ID,
		"completed":              true,
		"email_sent":             true,
		"last_sent":              "2001-02-03T04:05:06Z",
		"revision":               42,
		"ID":                     987654,
		"CreatedAt":              "2001-01-01T00:00:00Z",
		"UpdatedAt":              "2002-01-01T00:00:00Z",
		"DeletedAt":              "2003-01-01T00:00:00Z",
	}
	w := sendJSON(router, http.MethodPost, "/contacts/"+strconv.Itoa(int(contact.ID))+"/reminders", body)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var stored models.Reminder
	require.NoError(t, db.Unscoped().Where("user_id = ? AND contact_id = ?", owner.ID, contact.ID).Last(&stored).Error)
	require.NotNil(t, stored.ContactID)
	assert.Equal(t, contact.ID, *stored.ContactID, "the path contact must win over body contact_id on create")
	assert.Nil(t, stored.OccasionObligationID, "occasion_obligation_id must not be client-writable")
	assert.Nil(t, stored.LifeEventID, "life_event_id must not be client-writable")
	assert.False(t, stored.Completed, "completed must not be client-writable")
	assert.False(t, stored.EmailSent, "email_sent must not be client-writable")
	assert.Nil(t, stored.LastSent, "last_sent must not be client-writable")
	assert.Equal(t, int64(1), stored.Revision, "revision must start at 1")
	assert.NotEqual(t, uint(987654), stored.ID, "ID must be server-assigned")
	assert.False(t, stored.DeletedAt.Valid, "DeletedAt must not be client-writable")
	assert.WithinDuration(t, time.Now(), stored.CreatedAt, time.Minute)
	assert.WithinDuration(t, time.Now(), stored.UpdatedAt, time.Minute)
	assert.Equal(t, time.Date(2030, 1, 2, 0, 0, 0, 0, time.UTC), stored.RemindAt.UTC())
}

func TestReviewReminderCreateIgnoresServerManagedLinks(t *testing.T) {
	db, router := setupRouter(t)
	registerReminderWriteRoutes(router)

	var owner models.User
	require.NoError(t, db.First(&owner).Error)
	contact := models.Contact{UserID: owner.ID, Firstname: "Mine"}
	require.NoError(t, db.Create(&contact).Error)
	other := seedOtherUser(t, db, "links-other")
	obligation := models.OccasionObligation{UserID: other.ID, EntityID: contact.VCardUID, Kind: models.OccasionObligationKindCard, Label: "Other's"}
	require.NoError(t, db.Create(&obligation).Error)
	event := models.LifeEvent{UserID: other.ID, EntityID: contact.VCardUID, Type: models.LifeEventTypeMoved}
	require.NoError(t, db.Create(&event).Error)

	body := map[string]any{
		"message":                "Lifecycle links",
		"remind_at":              "2030-01-02T00:00:00Z",
		"recurrence":             "once",
		"contact_id":             contact.ID,
		"occasion_obligation_id": obligation.ID,
		"life_event_id":          event.ID,
	}
	w := sendJSON(router, http.MethodPost, "/contacts/"+strconv.Itoa(int(contact.ID))+"/reminders", body)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var created models.Reminder
	require.NoError(t, db.Where("user_id = ? AND contact_id = ?", owner.ID, contact.ID).Last(&created).Error)
	assert.Nil(t, created.OccasionObligationID, "server-managed occasion_obligation_id must not be client-writable")
	assert.Nil(t, created.LifeEventID, "server-managed life_event_id must not be client-writable")
}

func TestCreateReminderIgnoresNestedContact(t *testing.T) {
	for _, tc := range []struct {
		name   string
		withID bool
	}{
		{name: "foreign ID", withID: true},
		{name: "no ID", withID: false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db, router := setupRouter(t)
			registerReminderWriteRoutes(router)

			var owner models.User
			require.NoError(t, db.First(&owner).Error)
			own := models.Contact{UserID: owner.ID, Firstname: "Mine"}
			require.NoError(t, db.Create(&own).Error)
			other := seedOtherUser(t, db, "nested-create-other")
			foreign := models.Contact{UserID: other.ID, Firstname: "Foreign", Lastname: "Keep"}
			require.NoError(t, db.Create(&foreign).Error)

			var beforeCount int64
			require.NoError(t, db.Model(&models.Contact{}).Count(&beforeCount).Error)

			nested := map[string]any{"firstname": "Injected", "lastname": "Contact"}
			if tc.withID {
				nested["ID"] = foreign.ID
			}
			body := map[string]any{
				"message":    "Nested contact",
				"remind_at":  "2030-01-02T00:00:00Z",
				"recurrence": "once",
				"contact_id": own.ID,
				"contact":    nested,
			}
			w := sendJSON(router, http.MethodPost, "/contacts/"+strconv.Itoa(int(own.ID))+"/reminders", body)
			require.Equal(t, http.StatusOK, w.Code, w.Body.String())

			var stored models.Reminder
			require.NoError(t, db.Unscoped().Where("user_id = ?", owner.ID).Last(&stored).Error)
			require.NotNil(t, stored.ContactID)
			assert.Equal(t, own.ID, *stored.ContactID)

			var afterCount int64
			require.NoError(t, db.Model(&models.Contact{}).Count(&afterCount).Error)
			assert.Equal(t, beforeCount, afterCount, "contacts table must be unchanged")

			var foreignAfter models.Contact
			require.NoError(t, db.First(&foreignAfter, foreign.ID).Error)
			assert.Equal(t, other.ID, foreignAfter.UserID, "foreign contact ownership must be unchanged")
			assert.Equal(t, "Foreign", foreignAfter.Firstname)
			assert.Equal(t, "Keep", foreignAfter.Lastname)

			var zeroRows int64
			require.NoError(t, db.Model(&models.Contact{}).Where("user_id = 0").Count(&zeroRows).Error)
			assert.Zero(t, zeroRows, "no ownerless contact row may be created")
		})
	}
}

func TestUpdateReminderIgnoresNestedContact(t *testing.T) {
	for _, tc := range []struct {
		name   string
		withID bool
	}{
		{name: "foreign ID", withID: true},
		{name: "no ID", withID: false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db, router := setupRouter(t)
			registerReminderWriteRoutes(router)

			var owner models.User
			require.NoError(t, db.First(&owner).Error)
			own := models.Contact{UserID: owner.ID, Firstname: "Mine"}
			require.NoError(t, db.Create(&own).Error)
			other := seedOtherUser(t, db, "nested-update-other")
			foreign := models.Contact{UserID: other.ID, Firstname: "Foreign", Lastname: "Keep"}
			require.NoError(t, db.Create(&foreign).Error)

			reminder := models.Reminder{
				UserID:     owner.ID,
				Message:    "Existing reminder",
				RemindAt:   time.Date(2030, 1, 2, 0, 0, 0, 0, time.UTC),
				Recurrence: "once",
				ContactID:  &own.ID,
			}
			require.NoError(t, db.Create(&reminder).Error)

			var beforeCount int64
			require.NoError(t, db.Model(&models.Contact{}).Count(&beforeCount).Error)

			nested := map[string]any{"firstname": "Injected", "lastname": "Contact"}
			if tc.withID {
				nested["ID"] = foreign.ID
			}
			body := map[string]any{
				"message":    "Updated reminder",
				"remind_at":  "2030-01-02T00:00:00Z",
				"recurrence": "weekly",
				"contact_id": own.ID,
				"contact":    nested,
			}
			w := sendJSON(router, http.MethodPut, "/reminders/"+strconv.Itoa(int(reminder.ID)), body)
			require.Equal(t, http.StatusOK, w.Code, w.Body.String())

			var stored models.Reminder
			require.NoError(t, db.First(&stored, reminder.ID).Error)
			require.NotNil(t, stored.ContactID)
			assert.Equal(t, own.ID, *stored.ContactID)

			var afterCount int64
			require.NoError(t, db.Model(&models.Contact{}).Count(&afterCount).Error)
			assert.Equal(t, beforeCount, afterCount, "contacts table must be unchanged")

			var foreignAfter models.Contact
			require.NoError(t, db.First(&foreignAfter, foreign.ID).Error)
			assert.Equal(t, other.ID, foreignAfter.UserID, "foreign contact ownership must be unchanged")
			assert.Equal(t, "Foreign", foreignAfter.Firstname)
			assert.Equal(t, "Keep", foreignAfter.Lastname)

			var zeroRows int64
			require.NoError(t, db.Model(&models.Contact{}).Where("user_id = 0").Count(&zeroRows).Error)
			assert.Zero(t, zeroRows, "no ownerless contact row may be created")
		})
	}
}

func TestReminderWritableFieldsRoundTripThroughValidationMiddleware(t *testing.T) {
	db, router := setupRouter(t)
	registerReminderWriteRoutes(router)

	var owner models.User
	require.NoError(t, db.First(&owner).Error)
	first := models.Contact{UserID: owner.ID, Firstname: "First"}
	require.NoError(t, db.Create(&first).Error)
	second := models.Contact{UserID: owner.ID, Firstname: "Second"}
	require.NoError(t, db.Create(&second).Error)

	createBody := map[string]any{
		"message":                 "Round trip create",
		"by_mail":                 true,
		"remind_at":               "2031-04-05T13:45:00Z",
		"recurrence":              "weekly",
		"reoccur_from_completion": false,
		"contact_id":              first.ID,
	}
	w := sendJSON(router, http.MethodPost, "/contacts/"+strconv.Itoa(int(first.ID))+"/reminders", createBody)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var created models.Reminder
	require.NoError(t, db.Where("user_id = ? AND message = ?", owner.ID, "Round trip create").First(&created).Error)
	assert.Equal(t, "Round trip create", created.Message)
	require.NotNil(t, created.ByMail)
	assert.True(t, *created.ByMail)
	assert.Equal(t, time.Date(2031, 4, 5, 0, 0, 0, 0, time.UTC), created.RemindAt.UTC())
	assert.Equal(t, "weekly", created.Recurrence)
	require.NotNil(t, created.ReoccurFromCompletion)
	assert.False(t, *created.ReoccurFromCompletion)
	require.NotNil(t, created.ContactID)
	assert.Equal(t, first.ID, *created.ContactID)

	updateBody := map[string]any{
		"message":                 "Round trip update",
		"by_mail":                 false,
		"remind_at":               "2032-06-07T08:09:00Z",
		"recurrence":              "monthly",
		"reoccur_from_completion": true,
		"contact_id":              second.ID,
	}
	w = sendJSON(router, http.MethodPut, "/reminders/"+strconv.Itoa(int(created.ID)), updateBody)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var updated models.Reminder
	require.NoError(t, db.First(&updated, created.ID).Error)
	assert.Equal(t, "Round trip update", updated.Message)
	require.NotNil(t, updated.ByMail)
	assert.False(t, *updated.ByMail)
	assert.Equal(t, time.Date(2032, 6, 7, 0, 0, 0, 0, time.UTC), updated.RemindAt.UTC())
	assert.Equal(t, "monthly", updated.Recurrence)
	require.NotNil(t, updated.ReoccurFromCompletion)
	assert.True(t, *updated.ReoccurFromCompletion)
	require.NotNil(t, updated.ContactID)
	assert.Equal(t, second.ID, *updated.ContactID)
}

type foreignLinkedReminder struct {
	owner    models.User
	reminder models.Reminder
}

func seedForeignLinkedReminder(t *testing.T, db *gorm.DB, link func(*models.Reminder)) foreignLinkedReminder {
	t.Helper()
	owner := seedOtherUser(t, db, "foreign-reminder-owner")
	contact := models.Contact{UserID: owner.ID, Firstname: "A's contact"}
	require.NoError(t, db.Create(&contact).Error)
	reminder := models.Reminder{
		UserID:     owner.ID,
		Message:    "A's linked reminder",
		RemindAt:   time.Date(2030, 1, 2, 0, 0, 0, 0, time.UTC),
		Recurrence: "yearly",
		ContactID:  &contact.ID,
	}
	link(&reminder)
	require.NoError(t, db.Create(&reminder).Error)
	require.NoError(t, db.Create(&models.NotificationDelivery{
		ReminderID: reminder.ID,
		Channel:    string(models.ChannelNtfy),
		Status:     "sent",
	}).Error)
	return foreignLinkedReminder{owner: owner, reminder: reminder}
}

func assertForeignReminderSurvives(t *testing.T, db *gorm.DB, id uint) {
	t.Helper()
	var got models.Reminder
	require.NoError(t, db.Unscoped().First(&got, id).Error, "another user's linked reminder must survive")
	assert.Equal(t, "A's linked reminder", got.Message)
	var deliveries int64
	require.NoError(t, db.Model(&models.NotificationDelivery{}).Where("reminder_id = ?", id).Count(&deliveries).Error)
	assert.EqualValues(t, 1, deliveries, "another user's notification deliveries must survive")
}

func TestLifeEventReminderSyncScopedToOwner(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/life-events/:id", withValidated(func() any { return &models.LifeEventInput{} }), UpdateLifeEvent)

	var owner models.User
	require.NoError(t, db.First(&owner).Error)
	contact := models.Contact{UserID: owner.ID, Firstname: "Owner contact"}
	require.NoError(t, db.Create(&contact).Error)
	month, day := 8, 15
	event := models.LifeEvent{
		UserID:   owner.ID,
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeMoved,
		Date:     &contactmodel.PartialDate{Month: &month, Day: &day},
		Remind:   true,
	}
	require.NoError(t, db.Create(&event).Error)

	fixture := seedForeignLinkedReminder(t, db, func(r *models.Reminder) { r.LifeEventID = &event.ID })

	body := models.LifeEventInput{
		EntityID: contact.VCardUID,
		Type:     models.LifeEventTypeMoved,
		Date:     &contactmodel.PartialDate{Month: &month, Day: &day},
		Remind:   false,
	}
	w := sendJSON(router, http.MethodPut, "/life-events/"+event.ID, body)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assertForeignReminderSurvives(t, db, fixture.reminder.ID)
}

func TestDeleteLifeEventReminderScopedToOwner(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/life-events/:id", DeleteLifeEvent)

	var owner models.User
	require.NoError(t, db.First(&owner).Error)
	contact := models.Contact{UserID: owner.ID, Firstname: "Owner contact"}
	require.NoError(t, db.Create(&contact).Error)
	event := models.LifeEvent{UserID: owner.ID, EntityID: contact.VCardUID, Type: models.LifeEventTypeMoved}
	require.NoError(t, db.Create(&event).Error)

	fixture := seedForeignLinkedReminder(t, db, func(r *models.Reminder) { r.LifeEventID = &event.ID })

	w := sendJSON(router, http.MethodDelete, "/life-events/"+event.ID, nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assertForeignReminderSurvives(t, db, fixture.reminder.ID)
}

func TestOccasionObligationReminderSyncScopedToOwner(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/occasion-obligations/:id", withValidated(func() any { return &models.OccasionObligationInput{} }), UpdateOccasionObligation)

	var owner models.User
	require.NoError(t, db.First(&owner).Error)
	contact := models.Contact{UserID: owner.ID, Firstname: "Owner contact"}
	require.NoError(t, db.Create(&contact).Error)
	obligation := models.OccasionObligation{
		UserID:      owner.ID,
		EntityID:    contact.VCardUID,
		Kind:        models.OccasionObligationKindCard,
		Label:       "Owner card",
		AnchorMonth: intPtr(12),
		AnchorDay:   intPtr(25),
		Active:      true,
		Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&obligation).Error)

	fixture := seedForeignLinkedReminder(t, db, func(r *models.Reminder) { r.OccasionObligationID = &obligation.ID })

	body := models.OccasionObligationInput{
		EntityID:    contact.VCardUID,
		Kind:        models.OccasionObligationKindCard,
		Label:       "Owner card updated",
		AnchorMonth: intPtr(11),
		AnchorDay:   intPtr(1),
	}
	w := sendJSON(router, http.MethodPut, "/occasion-obligations/"+obligation.ID, body)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assertForeignReminderSurvives(t, db, fixture.reminder.ID)
}

func TestDeleteOccasionObligationReminderScopedToOwner(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/occasion-obligations/:id", DeleteOccasionObligation)

	var owner models.User
	require.NoError(t, db.First(&owner).Error)
	contact := models.Contact{UserID: owner.ID, Firstname: "Owner contact"}
	require.NoError(t, db.Create(&contact).Error)
	obligation := models.OccasionObligation{
		UserID:      owner.ID,
		EntityID:    contact.VCardUID,
		Kind:        models.OccasionObligationKindCard,
		Label:       "Owner card",
		Active:      true,
		Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&obligation).Error)

	fixture := seedForeignLinkedReminder(t, db, func(r *models.Reminder) { r.OccasionObligationID = &obligation.ID })

	w := sendJSON(router, http.MethodDelete, "/occasion-obligations/"+obligation.ID, nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assertForeignReminderSurvives(t, db, fixture.reminder.ID)
}
