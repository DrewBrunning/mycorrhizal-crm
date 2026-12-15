package services

import (
	"context"
	"testing"
	"time"

	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// seedDeviceAuth inserts one flow whose ExpiresAt is `expiredFor` before now
// (negative = still live). The codes are unique per row so the unique indexes
// hold.
func seedDeviceAuth(t *testing.T, db *gorm.DB, name, status string, userID *uint, now time.Time, expiredFor time.Duration) uint {
	t.Helper()
	row := models.DeviceAuthorization{
		DeviceCodeHash: "dev-" + name, UserCodeHash: "usr-" + name,
		ClientID: "client", ClientName: name, Scopes: "contacts:read",
		Status: status, UserID: userID, ExpiresAt: now.Add(-expiredFor),
		IntervalSeconds: models.DeviceAuthDefaultIntervalSeconds,
	}
	require.NoError(t, db.Create(&row).Error)
	return row.ID
}

func deviceAuthNames(t *testing.T, db *gorm.DB) []string {
	t.Helper()
	var names []string
	require.NoError(t, db.Model(&models.DeviceAuthorization{}).Order("id").Pluck("client_name", &names).Error)
	return names
}

// Exactly the rows expired for longer than DeviceAuthRetention are
// hard-deleted, whatever their status or owner; everything newer stays.
func TestPurgeExpiredDeviceAuthorizations(t *testing.T) {
	db := dbtest.New(t)
	now := time.Date(2026, 12, 14, 12, 0, 0, 0, time.UTC)
	defer SetClock(clock.NewFake(now))()
	alice := models.User{Username: "alice", Password: "password123!A", Email: "alice@example.com"}
	bob := models.User{Username: "bob", Password: "password123!A", Email: "bob@example.com"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)

	ret := models.DeviceAuthRetention
	seedDeviceAuth(t, db, "pending-live", models.DeviceAuthStatusPending, nil, now, -time.Minute)
	seedDeviceAuth(t, db, "pending-anon-old", models.DeviceAuthStatusPending, nil, now, ret+time.Second)
	seedDeviceAuth(t, db, "just-expired", models.DeviceAuthStatusPending, nil, now, time.Second)
	seedDeviceAuth(t, db, "within-retention", models.DeviceAuthStatusApproved, &alice.ID, now, ret-time.Minute)
	seedDeviceAuth(t, db, "consumed-old", models.DeviceAuthStatusConsumed, &alice.ID, now, ret+time.Hour)
	seedDeviceAuth(t, db, "denied-old", models.DeviceAuthStatusDenied, &bob.ID, now, 3*ret)
	seedDeviceAuth(t, db, "consumed-recent", models.DeviceAuthStatusConsumed, &bob.ID, now, time.Hour)

	n, err := PurgeExpiredDeviceAuthorizations(context.Background(), db)
	require.NoError(t, err)
	assert.EqualValues(t, 3, n)
	assert.Equal(t, []string{"pending-live", "just-expired", "within-retention", "consumed-recent"}, deviceAuthNames(t, db))
}

func TestPurgeExpiredDeviceAuthorizations_DBErrorPropagates(t *testing.T) {
	db := dbtest.New(t)
	dbtest.HideTable(t, db, "device_authorizations")
	_, err := PurgeExpiredDeviceAuthorizations(context.Background(), db)
	require.Error(t, err)
}

func TestPurgeExpiredDeviceAuthorizationsScheduled_JobLock(t *testing.T) {
	db := dbtest.New(t)
	now := time.Date(2026, 12, 14, 12, 0, 0, 0, time.UTC)
	defer SetClock(clock.NewFake(now))()
	seedDeviceAuth(t, db, "old", models.DeviceAuthStatusPending, nil, now, 2*models.DeviceAuthRetention)

	require.NoError(t, db.Create(&models.JobExecution{JobName: models.JobNameDeviceAuthPurge, LastRunAt: time.Now()}).Error)
	require.NoError(t, PurgeExpiredDeviceAuthorizationsScheduled(db))
	assert.Len(t, deviceAuthNames(t, db), 1, "a rate-limited run must not purge")

	require.NoError(t, db.Where("job_name = ?", models.JobNameDeviceAuthPurge).Unscoped().Delete(&models.JobExecution{}).Error)
	require.NoError(t, PurgeExpiredDeviceAuthorizationsScheduled(db))
	assert.Empty(t, deviceAuthNames(t, db))
}
