package services

import (
	"context"
	"net/http"
	"strings"
	"testing"

	"mycorrhizal/internal/logtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3451, calendar twin of contact_sync_redirect_test.go.

func newRedirectedCalendarTarget(t *testing.T) (*mockCalendarServer, *davRequestLog) {
	t.Helper()
	mock := newMockCalendarServer(vcalendarWith(importedVEvent("Original")), `"etag-remote-1"`)
	t.Cleanup(mock.Close)
	log := &davRequestLog{}
	mock.server.Config.Handler = log.wrap(mock.server.Config.Handler)
	return mock, log
}

func TestCalendarSync_MethodChangingRedirectIsTypedAndNeverFollowed(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test legitimately logs: subscription sync failed")
	for _, status := range []int{http.StatusMovedPermanently, http.StatusFound, http.StatusSeeOther} {
		t.Run(http.StatusText(status), func(t *testing.T) {
			db := setupCalendarSyncTestDB(t)
			cfg := calendarTestConfig()
			user := createCalendarTestUser(t, db)
			mock, log := newRedirectedCalendarTarget(t)

			redirector := newRedirectServer(t, status, mock.server.URL)
			sub := newTestSubscription(t, db, cfg, user.ID, redirector.URL+"/calendars/test/", "", "")

			_, err := NewCalendarSyncService(false).SyncSubscription(context.Background(), db, cfg, sub)
			var redirect *ErrDAVRedirect
			require.ErrorAs(t, err, &redirect)
			assert.Equal(t, mock.server.URL+"/calendars/test/", redirect.Location)
			assert.Empty(t, log.snapshot(), "the target must not be contacted, and the sync must not fall back to a plain GET")

			require.NoError(t, db.First(sub, sub.ID).Error)
			assert.Equal(t, "redirected", sub.TerminalReason)
			assert.JSONEq(t, `{"url":"`+mock.server.URL+`/calendars/test/"}`, sub.TerminalReasonParams)
		})
	}
}

func TestCalendarSync_MethodPreservingRedirectIsFollowed(t *testing.T) {
	for _, status := range []int{http.StatusTemporaryRedirect, http.StatusPermanentRedirect} {
		t.Run(http.StatusText(status), func(t *testing.T) {
			db := setupCalendarSyncTestDB(t)
			cfg := calendarTestConfig()
			user := createCalendarTestUser(t, db)
			mock, log := newRedirectedCalendarTarget(t)

			redirector := newRedirectServer(t, status, mock.server.URL)
			sub := newTestSubscription(t, db, cfg, user.ID, redirector.URL+"/calendars/test/", "", "")

			stats, err := NewCalendarSyncService(false).SyncSubscription(context.Background(), db, cfg, sub)
			require.NoError(t, err)
			assert.Equal(t, 1, stats.Created)
			seen := log.snapshot()
			require.NotEmpty(t, seen)
			assert.Equal(t, "REPORT", seen[0].method, "the calendar-query REPORT itself must reach the target")
		})
	}
}

func TestCalendarSync_CrossHostRedirectNeverReceivesCredentials(t *testing.T) {
	db := setupCalendarSyncTestDB(t)
	cfg := calendarTestConfig()
	user := createCalendarTestUser(t, db)
	mock, log := newRedirectedCalendarTarget(t)

	redirector := newRedirectServer(t, http.StatusTemporaryRedirect, strings.TrimSuffix(localhostAlias(t, mock.server.URL+"/"), "/"))
	sub := newTestSubscription(t, db, cfg, user.ID, redirector.URL+"/calendars/test/", "alice", "s3cret")

	_, err := NewCalendarSyncService(false).SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	seen := log.snapshot()
	require.NotEmpty(t, seen)
	for _, r := range seen {
		assert.Empty(t, r.auth, "credentials must never be sent to a different host")
	}
}
