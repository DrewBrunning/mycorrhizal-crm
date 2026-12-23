package realserver

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"mycorrhizal/i18n"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// ntfyMessage is the subset of ntfy's published-message JSON the contract
// depends on (https://docs.ntfy.sh/subscribe/api/#json-message-format).
type ntfyMessage struct {
	Event   string `json:"event"`
	Topic   string `json:"topic"`
	Title   string `json:"title"`
	Message string `json:"message"`
}

// TestNtfy_DeliveredMessageIsReadableFromServer sends a notification through
// our real delivery code (services.TestNotificationChannel -> sendNtfyMessage)
// to a real ntfy server and reads it back from ntfy's own poll API. The fake
// ntfy in services tests only proves we send what we *think* ntfy wants; this
// proves ntfy accepts it and presents the title/message we meant.
func TestNtfy_DeliveredMessageIsReadableFromServer(t *testing.T) {
	base := serverURL(t, envNtfyURL)
	waitReady(t, base+"/v1/health", 60*time.Second)

	db, user := newUser(t)
	topic := fmt.Sprintf("mycorrhizal-contract-%d", time.Now().UnixNano())
	yes := true
	_, err := services.SaveNotificationConfig(db, testCfg().JWTSecretKey, user.ID, models.NotificationConfigInput{
		NtfyURL: base, NtfyTopic: topic, NotifyNtfy: &yes,
	})
	require.NoError(t, err)

	require.NoError(t, services.TestNotificationChannel(context.Background(), db, testCfg(), user, models.ChannelNtfy))

	resp, err := http.Get(base + "/" + topic + "/json?poll=1&since=all") //nolint:gosec,noctx // fixed local test server
	require.NoError(t, err)
	defer func() { _ = resp.Body.Close() }()
	require.Equal(t, http.StatusOK, resp.StatusCode)

	var got []ntfyMessage
	sc := bufio.NewScanner(resp.Body)
	for sc.Scan() {
		var m ntfyMessage
		require.NoError(t, json.Unmarshal(sc.Bytes(), &m), "ntfy poll line %q", sc.Text())
		if m.Event == "message" {
			got = append(got, m)
		}
	}
	require.Len(t, got, 1, "exactly one message must be delivered to the topic")
	assert.Equal(t, topic, got[0].Topic)
	assert.Equal(t, i18n.T(i18n.DefaultLanguage, "notifications.testTitle"), got[0].Title)
	assert.Equal(t, i18n.T(i18n.DefaultLanguage, "notifications.testBody"), got[0].Message)
}

// TestNtfy_RejectedRequestIsAnError proves the failure half of the contract
// against the real server: ntfy answers a request it cannot accept with a
// non-2xx, and our sender must turn that into an error rather than reporting
// success. A topic name ntfy reserves is the cheapest deterministic rejection.
func TestNtfy_RejectedRequestIsAnError(t *testing.T) {
	base := serverURL(t, envNtfyURL)
	waitReady(t, base+"/v1/health", 60*time.Second)

	db, user := newUser(t)
	_, err := services.SaveNotificationConfig(db, testCfg().JWTSecretKey, user.ID, models.NotificationConfigInput{
		NtfyURL: base, NtfyTopic: "docs",
	})
	require.NoError(t, err)

	err = services.TestNotificationChannel(context.Background(), db, testCfg(), user, models.ChannelNtfy)
	require.Error(t, err, "a non-2xx from ntfy must surface as an error")
	assert.Contains(t, err.Error(), "unexpected status")
}

type gotifyMessage struct {
	ID       int    `json:"id"`
	AppID    int    `json:"appid"`
	Title    string `json:"title"`
	Message  string `json:"message"`
	Priority int    `json:"priority"`
}

type gotifyApp struct {
	ID    int    `json:"id"`
	Token string `json:"token"`
}

func gotifyCreateApp(t *testing.T, base, user, pass string) gotifyApp {
	t.Helper()
	body := strings.NewReader(fmt.Sprintf(`{"name":"mycorrhizal-contract-%d"}`, time.Now().UnixNano()))
	req, err := http.NewRequest(http.MethodPost, base+"/application", body) //nolint:noctx // fixed local test server
	require.NoError(t, err)
	req.Header.Set("Content-Type", "application/json")
	req.SetBasicAuth(user, pass)
	resp, err := http.DefaultClient.Do(req)
	require.NoError(t, err)
	defer func() { _ = resp.Body.Close() }()
	raw, _ := io.ReadAll(resp.Body)
	require.Equal(t, http.StatusOK, resp.StatusCode, string(raw))
	var app gotifyApp
	require.NoError(t, json.Unmarshal(raw, &app))
	require.NotEmpty(t, app.Token)
	return app
}

// TestGotify_DeliveredMessageIsReadableFromServer sends through our Gotify
// path (X-Gotify-Key header + JSON body) to a real Gotify server and reads the
// message back from that application's message list.
func TestGotify_DeliveredMessageIsReadableFromServer(t *testing.T) {
	base := serverURL(t, envGotifyURL)
	adminUser, adminPass := requireEnv(t, envGotifyUser), requireEnv(t, envGotifyPass)
	waitReady(t, base+"/health", 60*time.Second)
	app := gotifyCreateApp(t, base, adminUser, adminPass)

	db, user := newUser(t)
	yes := true
	_, err := services.SaveNotificationConfig(db, testCfg().JWTSecretKey, user.ID, models.NotificationConfigInput{
		GotifyURL: base, GotifyToken: app.Token, NotifyGotify: &yes,
	})
	require.NoError(t, err)

	require.NoError(t, services.TestNotificationChannel(context.Background(), db, testCfg(), user, models.ChannelGotify))

	var page struct {
		Messages []gotifyMessage `json:"messages"`
	}
	getJSON(t, fmt.Sprintf("%s/application/%d/message", base, app.ID), adminUser, adminPass, &page)
	require.Len(t, page.Messages, 1, "exactly one message must be delivered to the application")
	m := page.Messages[0]
	assert.Equal(t, app.ID, m.AppID)
	assert.Equal(t, i18n.T(i18n.DefaultLanguage, "notifications.testTitle"), m.Title)
	assert.Equal(t, i18n.T(i18n.DefaultLanguage, "notifications.testBody"), m.Message)
	assert.Equal(t, 5, m.Priority)
}

// TestGotify_WrongTokenIsRejected proves the auth half: Gotify answers a bad
// X-Gotify-Key with 401 and our sender must surface it, not swallow it.
func TestGotify_WrongTokenIsRejected(t *testing.T) {
	base := serverURL(t, envGotifyURL)
	waitReady(t, base+"/health", 60*time.Second)

	db, user := newUser(t)
	_, err := services.SaveNotificationConfig(db, testCfg().JWTSecretKey, user.ID, models.NotificationConfigInput{
		GotifyURL: base, GotifyToken: "not-a-real-token",
	})
	require.NoError(t, err)

	err = services.TestNotificationChannel(context.Background(), db, testCfg(), user, models.ChannelGotify)
	require.Error(t, err)
	assert.Contains(t, err.Error(), "401")
}

// ---------------------------------------------------------------------------
// Delivery health classification (issue #3415)
//
// classifyDeliveryError (services/notification_channel_state.go) only knows
// what the sender's error text carries: a "status NNN" for an HTTP rejection,
// or a net/url error for a connection failure. The unit tests build those
// errors by hand; these tests drive the real sender through the real
// SendReminders path and read the recorded health row, so a real server whose
// rejection shape we misread fails here (the class of bug issue #3157's review
// found on its first run).
// ---------------------------------------------------------------------------

// configureChannels saves the notification config and returns the reloaded
// user, because SaveNotificationConfig applies the notify_* toggles with a
// query-side update that the in-memory user does not see.
func configureChannels(t *testing.T, db *gorm.DB, userID uint, input models.NotificationConfigInput) models.User {
	t.Helper()
	_, err := services.SaveNotificationConfig(db, testCfg().JWTSecretKey, userID, input)
	require.NoError(t, err)
	var user models.User
	require.NoError(t, db.First(&user, userID).Error)
	return user
}

// seedDueReminder creates one reminder that the very next SendReminders run
// will pick up, so the delivery goes through the real per-channel sender.
func seedDueReminder(t *testing.T, db *gorm.DB, user models.User) {
	t.Helper()
	contact := models.Contact{UserID: user.ID, Firstname: "Jane", Lastname: "Doe"}
	require.NoError(t, db.Create(&contact).Error)
	r := models.Reminder{
		UserID:     user.ID,
		ContactID:  &contact.ID,
		Message:    "contract delivery-health test",
		RemindAt:   time.Now().Add(-time.Hour),
		Recurrence: "once",
	}
	require.NoError(t, db.Create(&r).Error)
	// SendReminders fans reminder.triggered webhooks out asynchronously; drain
	// them before dbtest closes the database.
	t.Cleanup(services.WaitForWebhookGoroutines)
}

// deliverReminders runs the real reminder dispatch path (SendReminders ->
// ntfy/Gotify sender -> recordChannelOutcome). A failing send is the point of
// most callers, so the aggregate error is deliberately ignored; the health row
// is the assertion.
func deliverReminders(t *testing.T, db *gorm.DB) {
	t.Helper()
	_, _ = services.SendReminders(db, testCfg())
}

// channelHealth returns the per-user health view for one channel.
func channelHealth(t *testing.T, db *gorm.DB, user models.User, ch models.NotificationChannel) services.UserChannelHealth {
	t.Helper()
	health, err := services.GetUserNotificationHealth(db, testCfg(), user)
	require.NoError(t, err)
	for _, h := range health.Channels {
		if h.Channel == string(ch) {
			return h
		}
	}
	t.Fatalf("health view has no %q channel: %+v", ch, health.Channels)
	return services.UserChannelHealth{}
}

// closedLoopbackURL returns an http URL on the loopback interface with no
// listener: the same host network the compose stack publishes on, but a port
// the client can only get "connection refused" from.
func closedLoopbackURL(t *testing.T) string {
	t.Helper()
	l, err := net.Listen("tcp", "127.0.0.1:0")
	require.NoError(t, err)
	addr := l.Addr().String()
	require.NoError(t, l.Close())
	return "http://" + addr
}

// TestGotify_WrongTokenIsClassifiedAuthRejected drives a real Gotify 401
// through a reminder delivery and pins the health reason/status the Settings
// view shows.
func TestGotify_WrongTokenIsClassifiedAuthRejected(t *testing.T) {
	base := serverURL(t, envGotifyURL)
	waitReady(t, base+"/health", 60*time.Second)

	db, u := newUser(t)
	yes := true
	user := configureChannels(t, db, u.ID, models.NotificationConfigInput{
		GotifyURL: base, GotifyToken: "not-a-real-token", NotifyGotify: &yes,
	})

	seedDueReminder(t, db, user)
	deliverReminders(t, db)

	h := channelHealth(t, db, user, models.ChannelGotify)
	assert.Equal(t, 1, h.ConsecutiveFailures)
	assert.Equal(t, services.FailureReasonAuthRejected, h.Reason)
	assert.Equal(t, 401, h.ReasonParams["status"])
	assert.Nil(t, h.LastSuccessAt)
}

// TestNtfy_RejectedRequestIsClassified drives a real ntfy rejection (publishing
// to the server's reserved "docs" topic) through a reminder delivery. The
// classifier maps 401/403 to auth_rejected and any other 4xx to
// request_rejected; ntfy v2.11 answers this one 400, so that is pinned.
func TestNtfy_RejectedRequestIsClassified(t *testing.T) {
	base := serverURL(t, envNtfyURL)
	waitReady(t, base+"/v1/health", 60*time.Second)

	db, u := newUser(t)
	yes := true
	user := configureChannels(t, db, u.ID, models.NotificationConfigInput{
		NtfyURL: base, NtfyTopic: "docs", NotifyNtfy: &yes,
	})

	seedDueReminder(t, db, user)
	deliverReminders(t, db)

	h := channelHealth(t, db, user, models.ChannelNtfy)
	assert.Equal(t, 1, h.ConsecutiveFailures)
	assert.Equal(t, 400, h.ReasonParams["status"], "pin the status the real ntfy returns for a reserved topic")
	assert.Equal(t, services.FailureReasonRequestRejected, h.Reason,
		"400 is not an auth rejection and must classify as request_rejected")
}

// TestNtfy_UnreachableIsClassifiedUnreachable points ntfy at a closed port on
// the compose host. The sender returns a net error with no HTTP status, which
// the classifier must record as unreachable -- not unknown.
func TestNtfy_UnreachableIsClassifiedUnreachable(t *testing.T) {
	// Require the stack, like the other real-server legs: this test lives in
	// the same CI run and only makes sense alongside it.
	serverURL(t, envNtfyURL)

	db, u := newUser(t)
	yes := true
	user := configureChannels(t, db, u.ID, models.NotificationConfigInput{
		NtfyURL: closedLoopbackURL(t), NtfyTopic: "unreachable-probe", NotifyNtfy: &yes,
	})

	seedDueReminder(t, db, user)
	deliverReminders(t, db)

	h := channelHealth(t, db, user, models.ChannelNtfy)
	assert.Equal(t, 1, h.ConsecutiveFailures)
	assert.Equal(t, services.FailureReasonUnreachable, h.Reason)
	assert.NotContains(t, h.ReasonParams, "status", "a connection failure has no HTTP status")
	assert.Nil(t, h.LastSuccessAt)
}

// TestGotify_EndpointNotFoundIsClassifiedEndpointNotFound configures a valid
// token but a URL path Gotify does not serve, so the real 404 must classify as
// endpoint_not_found rather than an auth or generic request failure.
func TestGotify_EndpointNotFoundIsClassifiedEndpointNotFound(t *testing.T) {
	base := serverURL(t, envGotifyURL)
	adminUser, adminPass := requireEnv(t, envGotifyUser), requireEnv(t, envGotifyPass)
	waitReady(t, base+"/health", 60*time.Second)
	app := gotifyCreateApp(t, base, adminUser, adminPass)

	db, u := newUser(t)
	yes := true
	user := configureChannels(t, db, u.ID, models.NotificationConfigInput{
		GotifyURL: base + "/no-such-endpoint", GotifyToken: app.Token, NotifyGotify: &yes,
	})

	seedDueReminder(t, db, user)
	deliverReminders(t, db)

	h := channelHealth(t, db, user, models.ChannelGotify)
	assert.Equal(t, 1, h.ConsecutiveFailures)
	assert.Equal(t, services.FailureReasonEndpointNotFound, h.Reason)
	assert.Equal(t, 404, h.ReasonParams["status"])
	assert.Nil(t, h.LastSuccessAt)
}

// TestGotify_SuccessResetsHealth records one real failure, then a real
// success, and checks the health row resets its consecutive count and stamps
// last_success_at (issue #3415).
func TestGotify_SuccessResetsHealth(t *testing.T) {
	base := serverURL(t, envGotifyURL)
	adminUser, adminPass := requireEnv(t, envGotifyUser), requireEnv(t, envGotifyPass)
	waitReady(t, base+"/health", 60*time.Second)
	app := gotifyCreateApp(t, base, adminUser, adminPass)

	db, u := newUser(t)
	yes := true
	user := configureChannels(t, db, u.ID, models.NotificationConfigInput{
		GotifyURL: base, GotifyToken: "not-a-real-token", NotifyGotify: &yes,
	})
	seedDueReminder(t, db, user)
	deliverReminders(t, db)

	h := channelHealth(t, db, user, models.ChannelGotify)
	require.Equal(t, 1, h.ConsecutiveFailures, "the first run must fail before the reset is meaningful")
	require.Equal(t, services.FailureReasonAuthRejected, h.Reason)
	require.Nil(t, h.LastSuccessAt)

	user = configureChannels(t, db, user.ID, models.NotificationConfigInput{
		GotifyURL: base, GotifyToken: app.Token, NotifyGotify: &yes,
	})
	deliverReminders(t, db)

	h = channelHealth(t, db, user, models.ChannelGotify)
	assert.Zero(t, h.ConsecutiveFailures, "a successful run resets the consecutive-failure count")
	require.NotNil(t, h.LastSuccessAt)
	assert.Equal(t, services.ChannelStateOK, h.State)
	assert.Empty(t, h.Reason, "the active reason clears once delivery succeeds")
}
