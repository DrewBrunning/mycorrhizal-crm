package services

import (
	"context"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func seedPurgeReminder(t *testing.T, db *gorm.DB, owner models.User, contact models.Contact, completed bool) models.Reminder {
	t.Helper()
	cid := contact.ID
	r := models.Reminder{UserID: owner.ID, Message: "m", RemindAt: time.Now(), Recurrence: "once", Completed: completed, ContactID: &cid}
	require.NoError(t, db.Create(&r).Error)
	return r
}

func seedPurgeDelivery(t *testing.T, db *gorm.DB, reminderID uint, status string, age time.Duration) uint {
	t.Helper()
	d := models.NotificationDelivery{ReminderID: reminderID, Channel: "ntfy", Status: status}
	require.NoError(t, db.Create(&d).Error)
	require.NoError(t, db.Exec("UPDATE notification_deliveries SET created_at = ? WHERE id = ?", time.Now().Add(-age), d.ID).Error)
	return d.ID
}

// The retention window removes old failed rows and old sent rows of finished
// reminders, but must never remove the sent row that stops an open reminder
// from being delivered again.
func TestPurgeExpiredNotificationDeliveries(t *testing.T) {
	db := dbtest.New(t)
	require.NoError(t, db.Exec("DELETE FROM notification_deliveries").Error)
	cfg := config.Config{NotificationDeliveryRetentionDays: 90}
	old := 100 * 24 * time.Hour

	u, c := createTestUserAndContact(t, db, "", "")
	open := seedPurgeReminder(t, db, u, c, false)
	done := seedPurgeReminder(t, db, u, c, true)
	gone := seedPurgeReminder(t, db, u, c, false)
	require.NoError(t, db.Delete(&gone).Error)

	keepOpenSent := seedPurgeDelivery(t, db, open.ID, "sent", old)
	dropOpenFailed := seedPurgeDelivery(t, db, open.ID, "failed", old)
	keepRecentFailed := seedPurgeDelivery(t, db, open.ID, "failed", 24*time.Hour)
	dropDoneSent := seedPurgeDelivery(t, db, done.ID, "sent", old)
	dropGoneSent := seedPurgeDelivery(t, db, gone.ID, "sent", old)
	keepRecentDoneSent := seedPurgeDelivery(t, db, done.ID, "sent", 24*time.Hour)

	require.NoError(t, PurgeExpiredNotificationDeliveries(context.Background(), db, cfg))

	var ids []uint
	require.NoError(t, db.Model(&models.NotificationDelivery{}).Pluck("id", &ids).Error)
	assert.ElementsMatch(t, []uint{keepOpenSent, keepRecentFailed, keepRecentDoneSent}, ids)
	for _, gone := range []uint{dropOpenFailed, dropDoneSent, dropGoneSent} {
		assert.NotContains(t, ids, gone)
	}
}

func TestPurgeExpiredNotificationDeliveries_DisabledAtZero(t *testing.T) {
	db := dbtest.New(t)
	require.NoError(t, db.Exec("DELETE FROM notification_deliveries").Error)
	u, c := createTestUserAndContact(t, db, "", "")
	r := seedPurgeReminder(t, db, u, c, true)
	seedPurgeDelivery(t, db, r.ID, "failed", 400*24*time.Hour)
	require.NoError(t, PurgeExpiredNotificationDeliveries(context.Background(), db, config.Config{NotificationDeliveryRetentionDays: 0}))
	var n int64
	require.NoError(t, db.Model(&models.NotificationDelivery{}).Count(&n).Error)
	assert.EqualValues(t, 1, n, "retention 0 disables the purge, it must not delete everything")
}

func TestPurgeExpiredNotificationDeliveries_DBErrorPropagates(t *testing.T) {
	db := dbtest.New(t)
	dbtest.HideTable(t, db, "notification_deliveries")
	err := PurgeExpiredNotificationDeliveries(context.Background(), db, config.Config{NotificationDeliveryRetentionDays: 90})
	require.Error(t, err)
}

func TestPurgeExpiredNotificationDeliveriesScheduled_JobLock(t *testing.T) {
	db := dbtest.New(t)
	require.NoError(t, db.Exec("DELETE FROM notification_deliveries").Error)
	cfg := config.Config{NotificationDeliveryRetentionDays: 90}
	u, c := createTestUserAndContact(t, db, "", "")
	r := seedPurgeReminder(t, db, u, c, true)
	seedPurgeDelivery(t, db, r.ID, "failed", 400*24*time.Hour)

	require.NoError(t, db.Create(&models.JobExecution{JobName: models.JobNameNotificationDeliveryPurge, LastRunAt: time.Now()}).Error)
	require.NoError(t, PurgeExpiredNotificationDeliveriesScheduled(db, cfg))
	var n int64
	require.NoError(t, db.Model(&models.NotificationDelivery{}).Count(&n).Error)
	assert.EqualValues(t, 1, n, "a rate-limited run must not purge")

	require.NoError(t, db.Where("job_name = ?", models.JobNameNotificationDeliveryPurge).Unscoped().Delete(&models.JobExecution{}).Error)
	require.NoError(t, PurgeExpiredNotificationDeliveriesScheduled(db, cfg))
	require.NoError(t, db.Model(&models.NotificationDelivery{}).Count(&n).Error)
	assert.Zero(t, n)
}
