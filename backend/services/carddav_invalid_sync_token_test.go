package services

import (
	"context"
	"errors"
	"io"
	"net/http"
	"strings"
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3448: RFC 6578 §3.2 lets a server reject a sync-token it no longer
// honours with a DAV:valid-sync-token precondition error (SabreDAV/Nextcloud
// answer 403). That is "start over", not "your credentials are bad".

func TestCardDAVLifecycle_InvalidSyncTokenFallsBackToFullRefetch(t *testing.T) {
	for _, status := range []int{http.StatusForbidden, http.StatusConflict} {
		t.Run(http.StatusText(status), func(t *testing.T) {
			db, cfg, user := setupCardDAVLifecycle(t)
			fake := newFakeCardDAVServer(t, "/addressbooks/test/contacts/")
			defer fake.Close()
			fake.invalidTokenStatus = status

			fake.seedCard("/addressbooks/test/contacts/alice.vcf", lifecycleCard(t, "alice-uid", "Alice", "Wonderland", "alice@example.com"))
			sub := newFakeSubscription(t, db, cfg, user.ID, fake.bookURL())
			require.NoError(t, db.Model(sub).Update("sync_token", "stale").Error)
			sub.SyncToken = "stale"

			stats, err := NewContactSyncService(false).SyncSubscription(context.Background(), db, cfg, sub)
			require.NoError(t, err, "an invalid sync-token must trigger a refetch, not fail the run")
			assert.Equal(t, 1, stats.Created)

			require.NoError(t, db.First(sub, sub.ID).Error)
			assert.Empty(t, sub.TerminalReason, "an expired sync-token is not an auth failure")
			assert.Nil(t, sub.TerminalFailureAt)
			assert.Equal(t, models.ContactSyncStatusSuccess, sub.LastSyncStatus)
			assert.NotEqual(t, "stale", sub.SyncToken)
			assert.Equal(t, fake.currentToken(), sub.SyncToken, "a fresh server token must be stored")
			assert.Equal(t, 1, fake.counts.Query, "recovery is one full addressbook-query refetch")

			// The next run is a normal incremental one with the new token.
			stats = syncFake(t, db, cfg, sub)
			assert.Equal(t, ContactSyncStats{}, stats)
			assert.Equal(t, 1, fake.counts.Query, "no further full refetch once the token is healthy")
		})
	}
}

func TestCardDAVLifecycle_InvalidSyncTokenRefetchArchivesRemoteDeletes(t *testing.T) {
	db, cfg, user := setupCardDAVLifecycle(t)
	fake := newFakeCardDAVServer(t, "/addressbooks/test/contacts/")
	defer fake.Close()
	fake.invalidTokenStatus = http.StatusForbidden

	fake.seedCard("/addressbooks/test/contacts/alice.vcf", lifecycleCard(t, "alice-uid", "Alice", "Wonderland", "alice@example.com"))
	fake.seedCard("/addressbooks/test/contacts/bob.vcf", lifecycleCard(t, "bob-uid", "Bob", "Builder", "bob@example.com"))
	sub := newFakeSubscription(t, db, cfg, user.ID, fake.bookURL())
	syncFake(t, db, cfg, sub)

	// The server loses its change history; the stored token is now unknown and
	// bob was deleted in the gap. Only a membership diff can notice that.
	fake.deleteCard("/addressbooks/test/contacts/bob.vcf")
	require.NoError(t, db.Model(sub).Update("sync_token", "fake-sync-token-999999").Error)
	require.NoError(t, db.First(sub, sub.ID).Error)

	stats := syncFake(t, db, cfg, sub)
	assert.Equal(t, 1, stats.Archived)
}

func TestCardDAVLifecycle_PlainForbiddenStaysAuthExpiry(t *testing.T) {
	db, cfg, user := setupCardDAVLifecycle(t)
	fake := newFakeCardDAVServer(t, "/addressbooks/test/contacts/")
	defer fake.Close()
	fake.forbidAll = true

	sub := newFakeSubscription(t, db, cfg, user.ID, fake.bookURL())
	_, err := NewContactSyncService(false).SyncSubscription(context.Background(), db, cfg, sub)
	require.ErrorIs(t, err, ErrContactSyncUnauthorized)

	require.NoError(t, db.First(sub, sub.ID).Error)
	assert.Equal(t, "auth-expiry", sub.TerminalReason)
}

func TestCardDAVLifecycle_InvalidSyncTokenKeepsTokenWhenRefetchFails(t *testing.T) {
	db, cfg, user := setupCardDAVLifecycle(t)
	fake := newFakeCardDAVServer(t, "/addressbooks/test/contacts/")
	defer fake.Close()
	fake.invalidTokenStatus = http.StatusForbidden
	fake.failQuery = true

	sub := newFakeSubscription(t, db, cfg, user.ID, fake.bookURL())
	require.NoError(t, db.Model(sub).Update("sync_token", "stale").Error)
	sub.SyncToken = "stale"

	_, err := NewContactSyncService(false).SyncSubscription(context.Background(), db, cfg, sub)
	require.ErrorIs(t, err, ErrContactSyncUnreachable)
	require.NoError(t, db.First(sub, sub.ID).Error)
	assert.Empty(t, sub.TerminalReason, "a failed recovery refetch is transient, not auth-expiry")
}

type failingBody struct{}

func (failingBody) Read([]byte) (int, error) { return 0, errors.New("connection reset") }
func (failingBody) Close() error             { return nil }

func TestIsInvalidSyncTokenResponse(t *testing.T) {
	mk := func(body io.ReadCloser) *http.Response { return &http.Response{Body: body} }
	assert.True(t, isInvalidSyncTokenResponse(mk(io.NopCloser(strings.NewReader(`<d:error xmlns:d="DAV:"><d:valid-sync-token/></d:error>`)))))
	assert.False(t, isInvalidSyncTokenResponse(mk(io.NopCloser(strings.NewReader(`<d:error xmlns:d="DAV:"><d:need-privileges/></d:error>`)))))
	assert.False(t, isInvalidSyncTokenResponse(mk(failingBody{})), "an unreadable body is treated as a plain auth failure")
}
