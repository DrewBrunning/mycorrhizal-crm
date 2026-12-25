package services

import (
	"errors"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4021: when the current session's grant cannot be read, neither
// revocation may guess which grant to keep: the whole step rolls back.
func TestSessionRevocation_UnreadableCurrentSessionRevokesNothing(t *testing.T) {
	db := dbtest.New(t)
	user := models.User{Username: "a", Email: "a@example.com", Password: "x"}
	require.NoError(t, db.Create(&user).Error)
	grant, _, err := CreateDeviceGrant(db, user.ID, "phone")
	require.NoError(t, err)
	now := time.Now()
	target := models.Session{ID: "phone", UserID: user.ID, CreatedAt: now, LastSeenAt: now,
		ExpiresAt: now.Add(time.Hour), DeviceGrantID: &grant.ID}
	require.NoError(t, db.Create(&target).Error)

	injected := errors.New("injected")
	require.NoError(t, db.Callback().Query().Before("gorm:query").Register("fail_sessions", func(tx *gorm.DB) {
		if _, ok := tx.Statement.Model.(*models.Session); ok || tx.Statement.Table == "sessions" {
			_ = tx.AddError(injected)
		}
	}))

	_, err = RevokeSessionAndDeviceGrant(db, target, "current")
	assert.ErrorIs(t, err, injected)
	_, _, err = RevokeOtherSessionsAndDeviceGrants(db, user.ID, "current")
	assert.ErrorIs(t, err, injected)

	require.NoError(t, db.Callback().Query().Remove("fail_sessions"))
	var session models.Session
	require.NoError(t, db.First(&session, "id = ?", "phone").Error)
	assert.Nil(t, session.RevokedAt)
	var stored models.DeviceGrant
	require.NoError(t, db.First(&stored, grant.ID).Error)
	assert.Nil(t, stored.RevokedAt)
}
