package services

// Edges of sessions, device grants and credential parsing, written to raise
// the services-auth mutation floor (issue #4596).

import (
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/fireandforget"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

type sessionWorld struct {
	db   *gorm.DB
	cfg  *config.Config
	user models.User
}

func newSessionWorld(t *testing.T) *sessionWorld {
	t.Helper()
	w := &sessionWorld{db: dbtest.New(t), cfg: &config.Config{JWTSecretKey: "test-secret-key-32-chars-minimum!", JWTExpiryHours: 24}}
	w.user = models.User{Username: "sess", Email: "sess@example.com", Password: "x"}
	require.NoError(t, w.db.Create(&w.user).Error)
	return w
}

func (w *sessionWorld) grant(t *testing.T) models.DeviceGrant {
	t.Helper()
	g, _, err := CreateDeviceGrant(w.db, w.user.ID, "phone")
	require.NoError(t, err)
	return *g
}

// session signs in, linked to grant when non-nil, and returns the new row.
func (w *sessionWorld) session(t *testing.T, grant *models.DeviceGrant) models.Session {
	t.Helper()
	var err error
	if grant == nil {
		_, err = IssueSession(w.db, w.user, w.cfg, "ua", "192.0.2.1")
	} else {
		_, err = IssueDeviceGrantSession(w.db, w.user, grant.ID, w.cfg, "ua", "192.0.2.1")
	}
	require.NoError(t, err)
	var ids []string
	require.NoError(t, w.db.Model(&models.Session{}).Order("rowid DESC").Limit(1).Pluck("id", &ids).Error)
	var s models.Session
	require.NoError(t, w.db.First(&s, "id = ?", ids[0]).Error)
	return s
}

func (w *sessionWorld) grantRevoked(t *testing.T, id uint) bool {
	t.Helper()
	var g models.DeviceGrant
	require.NoError(t, w.db.First(&g, id).Error)
	return g.RevokedAt != nil
}

func TestIssueDeviceGrantSession_LinksAndStampsTheGrant(t *testing.T) {
	w := newSessionWorld(t)
	g := w.grant(t)
	s := w.session(t, &g)

	require.NotNil(t, s.DeviceGrantID)
	assert.Equal(t, g.ID, *s.DeviceGrantID)
	require.NoError(t, w.db.First(&g, g.ID).Error)
	assert.NotNil(t, g.LastUsedAt)
}

func TestSetSessionDeviceGrant(t *testing.T) {
	w := newSessionWorld(t)
	g := w.grant(t)
	s := w.session(t, nil)

	require.NoError(t, SetSessionDeviceGrant(w.db, w.user.ID, s.ID, g.ID))
	require.ErrorIs(t, SetSessionDeviceGrant(w.db, w.user.ID, "no-such-session", g.ID), gorm.ErrRecordNotFound)
}

func TestRevokeSessionAndDeviceGrant_KeepsTheCallersOwnGrant(t *testing.T) {
	w := newSessionWorld(t)
	mine, theirs := w.grant(t), w.grant(t)
	current := w.session(t, &mine)
	sameDevice := w.session(t, &mine)
	other := w.session(t, &theirs)
	unlinked := w.session(t, nil)

	revoked, err := RevokeSessionAndDeviceGrant(w.db, sameDevice, current.ID)
	require.NoError(t, err)
	assert.Empty(t, revoked)
	assert.False(t, w.grantRevoked(t, mine.ID))

	revoked, err = RevokeSessionAndDeviceGrant(w.db, unlinked, current.ID)
	require.NoError(t, err)
	assert.Empty(t, revoked)

	revoked, err = RevokeSessionAndDeviceGrant(w.db, other, current.ID)
	require.NoError(t, err)
	assert.Equal(t, []uint{theirs.ID}, revoked)
	assert.True(t, w.grantRevoked(t, theirs.ID))

	// A caller with no linked grant of its own still revokes the target's.
	revoked, err = RevokeSessionAndDeviceGrant(w.db, current, unlinked.ID)
	require.NoError(t, err)
	assert.Equal(t, []uint{mine.ID}, revoked)

	// Already revoked: nothing is reported a second time.
	revoked, err = RevokeSessionAndDeviceGrant(w.db, other, unlinked.ID)
	require.NoError(t, err)
	assert.Empty(t, revoked)
}

func TestRecoveryCodeNormalisation_KeepsTheEdgesOfEachRange(t *testing.T) {
	assert.Equal(t, "AZ09AZ", normalizeRecoveryCode("az-09 AZ!@[`{/:"))
}

func TestDeriveUsername_KeepsTheEdgesOfEachRange(t *testing.T) {
	assert.Equal(t, "az09_x", deriveUsername(&OIDCClaims{Email: "AZ09.x@example.com"}))
	assert.Equal(t, "az09_x", deriveUsername(&OIDCClaims{Name: "AZ09 x"}))
}

func TestAuthTTLs(t *testing.T) {
	assert.Equal(t, 5*time.Minute, webAuthnCeremonyTTL)
	assert.Equal(t, JobCatchupWindow(6*time.Hour), sessionPurgeMinInterval)
}

func TestTouchFeed_RewritesOnceTheIntervalHasPassed(t *testing.T) {
	logtest.Guard(t)
	w := newSessionWorld(t)
	now := time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)
	defer SetClock(clock.NewFake(now))()
	last := now.Add(-feedTouchInterval)
	feed := models.Feed{ID: "f1", UserID: w.user.ID, Kind: models.FeedKindContact, TokenHash: "h", LastAccessedAt: &last}
	require.NoError(t, w.db.Create(&feed).Error)

	TouchFeed(w.db, &feed)
	fireandforget.Wait()

	require.NoError(t, w.db.First(&feed, "id = ?", feed.ID).Error)
	assert.True(t, feed.LastAccessedAt.Equal(now), "got %s", feed.LastAccessedAt)
}
