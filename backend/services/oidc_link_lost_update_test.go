package services

import (
	"strings"
	"sync/atomic"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4375: linking an OIDC identity by e-mail must not write back a users
// row it read before a concurrent request changed it.
func TestFindOrProvisionUser_EmailLinkKeepsAConcurrentPasswordReset(t *testing.T) {
	db := realUserDB(t)
	u := models.User{Username: "plain", Password: "old-hash", Email: "plain@example.com"}
	require.NoError(t, db.Create(&u).Error)

	// Commit the competing write right after the e-mail lookup (the first
	// users query is the oidc_subject one, which finds nothing).
	var fired atomic.Bool
	require.NoError(t, db.Callback().Query().After("gorm:query").Register("test:user_race", func(tx *gorm.DB) {
		if _, ok := tx.Statement.Dest.(*models.User); !ok || !strings.Contains(tx.Statement.SQL.String(), "email = ?") || !fired.CompareAndSwap(false, true) {
			return
		}
		if err := tx.Session(&gorm.Session{NewDB: true}).Exec(
			"UPDATE users SET password = 'new-hash', token_version = token_version + 1 WHERE id = ?", u.ID).Error; err != nil {
			t.Errorf("concurrent write: %v", err)
		}
	}))
	t.Cleanup(func() { _ = db.Callback().Query().Remove("test:user_race") })

	user, err := FindOrProvisionUser(db, &OIDCClaims{
		Subject: "sub-1", Provider: "https://idp.example.com", Email: "plain@example.com", EmailVerified: true,
	}, &config.Config{})
	require.NoError(t, err)
	require.True(t, fired.Load())
	require.NotNil(t, user.OIDCSubject)
	assert.Equal(t, "sub-1", *user.OIDCSubject)

	var after models.User
	require.NoError(t, db.First(&after, u.ID).Error)
	require.NotNil(t, after.OIDCSubject)
	require.NotNil(t, after.OIDCProvider)
	assert.Equal(t, "sub-1", *after.OIDCSubject)
	assert.Equal(t, "https://idp.example.com", *after.OIDCProvider)
	assert.Equal(t, "new-hash", after.Password, "the old password works again")
	assert.Equal(t, u.TokenVersion+1, after.TokenVersion, "revoked sessions' token version is valid again")
}
