package controllers

import (
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"
	"time"

	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4073: DeleteReminder now runs its re-check, delivery cleanup, delete
// and reach-out dismissal in one transaction. These fault-injection tests pin
// that the two best-effort cleanup steps log and continue (the delete still
// succeeds), while a failed reminder delete rolls back with a 500.

func newReminderDeleteFixture(t *testing.T) (*gorm.DB, *gin.Engine, models.Reminder) {
	t.Helper()
	db, router := setupRouter(t)
	router.DELETE("/reminders/:id", DeleteReminder)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Amy", Lastname: "Lee"}
	require.NoError(t, db.Create(&contact).Error)
	reminder := models.Reminder{
		UserID: user.ID, Message: "Cleanup me", ByMail: boolPtr(false),
		RemindAt: time.Now().Add(24 * time.Hour), Recurrence: "once",
		ReoccurFromCompletion: boolPtr(true), ContactID: &contact.ID,
	}
	require.NoError(t, db.Create(&reminder).Error)
	return db, router, reminder
}

func deleteReminderRequest(router *gin.Engine, id uint) *httptest.ResponseRecorder {
	req, _ := http.NewRequest(http.MethodDelete, "/reminders/"+strconv.Itoa(int(id)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

func TestDeleteReminder_ContinuesWhenDeliveryCleanupFails(t *testing.T) {
	logtest.AllowWarnings(t, "the injected notification-delivery failure is logged and the delete continues")
	db, router, reminder := newReminderDeleteFixture(t)

	failDBTableOn(t, db, "notification_deliveries", "delete")
	w := deleteReminderRequest(router, reminder.ID)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assert.ErrorIs(t, db.First(&models.Reminder{}, reminder.ID).Error, gorm.ErrRecordNotFound)
}

func TestDeleteReminder_ContinuesWhenReachOutDismissalFails(t *testing.T) {
	logtest.AllowWarnings(t, "the injected reach-out dismissal failure is logged and the delete continues")
	db, router, reminder := newReminderDeleteFixture(t)

	failDBTableOn(t, db, "reach_out_suggestions", "update")
	w := deleteReminderRequest(router, reminder.ID)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assert.ErrorIs(t, db.First(&models.Reminder{}, reminder.ID).Error, gorm.ErrRecordNotFound)
}

func TestDeleteReminder_DeleteFailureReturns500(t *testing.T) {
	logtest.AllowWarnings(t, "the injected reminder delete failure returns a database error")
	db, router, reminder := newReminderDeleteFixture(t)

	failDBTableOn(t, db, "reminders", "delete")
	w := deleteReminderRequest(router, reminder.ID)
	require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

	var still models.Reminder
	require.NoError(t, db.First(&still, reminder.ID).Error)
	assert.Equal(t, "Cleanup me", still.Message)
}
