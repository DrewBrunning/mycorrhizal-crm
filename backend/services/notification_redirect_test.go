package services

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// redirectSink is a redirect target that records every request it receives
// (including credential headers) and answers 200. A redirect bug shows up as
// hits on this server rather than as a failed delivery.
type redirectSink struct {
	mu     sync.Mutex
	header []http.Header
	srv    *httptest.Server
}

func newRedirectSink(t *testing.T) *redirectSink {
	t.Helper()
	s := &redirectSink{}
	s.srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		s.mu.Lock()
		s.header = append(s.header, r.Header.Clone())
		s.mu.Unlock()
		w.WriteHeader(http.StatusOK)
	}))
	t.Cleanup(s.srv.Close)
	return s
}

func (s *redirectSink) count() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.header)
}

func (s *redirectSink) headerAt(i int, name string) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	if i < 0 || i >= len(s.header) {
		return ""
	}
	return s.header[i].Get(name)
}

func newNotificationRedirector(t *testing.T, target string) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, target+r.URL.RequestURI(), http.StatusFound)
	}))
	t.Cleanup(srv.Close)
	return srv
}

// TestReviewGotifyRedirectDoesNotLeakToken pins issue #4079: a Gotify server
// answering with a redirect must not replay the stored X-Gotify-Key header to
// the redirect target, and the delivery must fail so the user can check the URL.
func TestReviewGotifyRedirectDoesNotLeakToken(t *testing.T) {
	const secret = "test-jwt-secret-that-is-long-enough"
	sink := newRedirectSink(t)
	source := newNotificationRedirector(t, sink.srv.URL)

	enc, err := EncryptCredential(secret, "super-secret-gotify-token")
	require.NoError(t, err)
	nc := &models.NotificationConfig{GotifyURL: source.URL, GotifyTokenEncrypted: enc}

	err = sendGotifyMessage(context.Background(), config.Config{JWTSecretKey: secret}, nc, "title", "body")

	assert.Equal(t, 0, sink.count(), "the redirect target must never receive the request")
	assert.Empty(t, sink.headerAt(0, "X-Gotify-Key"), "the stored Gotify token must never reach the redirect target")
	if assert.Error(t, err, "a redirect must be recorded as a failed notification") {
		assert.Contains(t, err.Error(), "redirect")
		assert.Contains(t, err.Error(), "server URL", "a 3xx message must tell the user to check the configured URL")
	}
}

// TestNtfyRedirectDoesNotForwardCredential pins the ntfy half of issue #4079:
// Go strips Authorization only across hostnames, so the guard must stop a
// redirect to a different host AND a different port on the same host.
func TestNtfyRedirectDoesNotForwardCredential(t *testing.T) {
	const secret = "test-jwt-secret-that-is-long-enough"

	for _, tc := range []struct {
		name    string
		rewrite func(target string) string
	}{
		{
			name:    "different host",
			rewrite: func(target string) string { return strings.Replace(target, "127.0.0.1", "localhost", 1) },
		},
		{
			name:    "same host different port",
			rewrite: func(target string) string { return target },
		},
	} {
		t.Run(tc.name, func(t *testing.T) {
			sink := newRedirectSink(t)
			source := newNotificationRedirector(t, tc.rewrite(sink.srv.URL))

			enc, err := EncryptCredential(secret, "tk_super_secret")
			require.NoError(t, err)
			nc := &models.NotificationConfig{
				NtfyURL:            source.URL,
				NtfyTopic:          "alerts",
				NtfyTokenEncrypted: enc,
			}

			err = sendNtfyMessage(context.Background(), config.Config{JWTSecretKey: secret}, nc, "title", "body")

			assert.Equal(t, 0, sink.count(), "the redirect target must never receive the ntfy request")
			assert.Empty(t, sink.headerAt(0, "Authorization"), "the ntfy credential must never reach the redirect target")
			if assert.Error(t, err, "a redirect must be recorded as a failed notification") {
				assert.Contains(t, err.Error(), "redirect")
				assert.Contains(t, err.Error(), "server URL")
			}
		})
	}
}

// TestNotificationRedirectRecordsFailedDeliveryAndRemainsDue pins the
// delivery-record outcome of issue #4079: a redirect writes a failed
// notification_deliveries row and leaves the reminder due (no 'sent' row) so
// the next scheduled run retries it.
func TestNotificationRedirectRecordsFailedDeliveryAndRemainsDue(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: notification failed; Error sending notifications")
	db := setupNotificationTestDB(t)

	sink := newRedirectSink(t)
	source := newNotificationRedirector(t, sink.srv.URL)
	user := newNotificationUser(t, db, false, true, false, "", source.URL)
	reminder := newDueReminder(t, db, user, "Call Jane")

	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, u models.User, reminders []models.Reminder, cfg config.Config, db *gorm.DB) error {
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{ReminderTime: "12:00", JWTSecretKey: "test-jwt-secret-that-is-long-enough"}
	sendRemindersExpectErrT(t, db, cfg)

	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Where("reminder_id = ? AND channel = ?", reminder.ID, models.ChannelGotify).Find(&deliveries).Error)
	require.Len(t, deliveries, 1, "one gotify delivery attempt must be recorded")
	assert.Equal(t, "failed", deliveries[0].Status)
	require.NotNil(t, deliveries[0].Error)
	assert.Contains(t, *deliveries[0].Error, "redirect")
	assert.Nil(t, deliveries[0].SentAt)
	assert.Equal(t, 0, sink.count(), "the redirect target must never be contacted")

	var sent int64
	require.NoError(t, db.Model(&models.NotificationDelivery{}).
		Where("reminder_id = ? AND channel = ? AND status = ?", reminder.ID, models.ChannelGotify, "sent").
		Count(&sent).Error)
	assert.Zero(t, sent, "a failed redirect delivery must leave the reminder due")

	// The next run tries again because no 'sent' row exists.
	sendRemindersExpectErrT(t, db, cfg)
	var attempts int64
	require.NoError(t, db.Model(&models.NotificationDelivery{}).
		Where("reminder_id = ? AND channel = ?", reminder.ID, models.ChannelGotify).
		Count(&attempts).Error)
	assert.Equal(t, int64(2), attempts, "the failed reminder must be retried on the next run")
}
