package services

import (
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// An interactive sign-in opens the post-login window for the session it
// creates, and only that one.
func TestIssueInteractiveSession_OpensTheWindowForItsSession(t *testing.T) {
	db, uid := newSessionDB(t)
	var user models.User
	require.NoError(t, db.First(&user, uid).Error)

	token, err := IssueInteractiveSession(db, user, sessionCfg(), "ua", "203.0.113.7")
	require.NoError(t, err)
	require.NotEmpty(t, token)

	var s models.Session
	require.NoError(t, db.Where("user_id = ?", uid).First(&s).Error)
	assert.True(t, DefaultFreshLogins.Take(s.ID, FreshLoginEnrolment), "the new session's window is open")
	assert.False(t, DefaultFreshLogins.Take(s.ID, FreshLoginEnrolment), "and single use")
}

// When the session row cannot be written, no token is issued (and so no
// window can be opened for it).
func TestIssueInteractiveSession_SessionWriteFailureIssuesNothing(t *testing.T) {
	db, uid := newSessionDB(t)
	var user models.User
	require.NoError(t, db.First(&user, uid).Error)
	sqlDB, err := db.DB()
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	token, err := IssueInteractiveSession(db, user, sessionCfg(), "ua", "203.0.113.7")
	require.Error(t, err)
	assert.Empty(t, token)
}
