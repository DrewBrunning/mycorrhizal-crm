package services

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"sync"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/faults"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

type fakeRelayRequest struct {
	method      string
	contentType string
	auth        string
	body        []byte
}

// fakeAPNSRelay is a scriptable stand-in for an operator-run APNs relay,
// following the fakeChannelServer pattern from the FCM tests. It records every
// request (including method/headers) and answers with the configured status.
type fakeAPNSRelay struct {
	server *httptest.Server

	mu       sync.Mutex
	requests []fakeRelayRequest
	status   int
}

func newFakeAPNSRelay(t *testing.T, status int) *fakeAPNSRelay {
	t.Helper()
	if status == 0 {
		status = http.StatusOK
	}
	f := &fakeAPNSRelay{status: status}
	f.server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body) //nolint:errcheck
		f.mu.Lock()
		f.requests = append(f.requests, fakeRelayRequest{
			method:      r.Method,
			contentType: r.Header.Get("Content-Type"),
			auth:        r.Header.Get("Authorization"),
			body:        body,
		})
		code := f.status
		f.mu.Unlock()
		w.WriteHeader(code)
	}))
	t.Cleanup(f.server.Close)
	return f
}

func (f *fakeAPNSRelay) URL() string { return f.server.URL }

func (f *fakeAPNSRelay) setStatus(status int) {
	f.mu.Lock()
	f.status = status
	f.mu.Unlock()
}

func (f *fakeAPNSRelay) count() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.requests)
}

func (f *fakeAPNSRelay) last() fakeRelayRequest {
	f.mu.Lock()
	defer f.mu.Unlock()
	if len(f.requests) == 0 {
		return fakeRelayRequest{}
	}
	return f.requests[len(f.requests)-1]
}

func decodeRelayPayload(t *testing.T, body []byte) map[string]any {
	t.Helper()
	var payload map[string]any
	require.NoError(t, json.Unmarshal(body, &payload))
	return payload
}

func TestSendAPNSMessage_HappyPath(t *testing.T) {
	relay := newFakeAPNSRelay(t, http.StatusOK)
	cfg := config.Config{APNSRelayURL: relay.URL(), APNSRelayToken: "relay-secret"}
	data := map[string]string{
		"type":        "reminder",
		"reminder_id": "7",
		"due_at":      "2026-08-18T19:14:28Z",
		"deep_link":   "mycorrhizal://contacts/3",
	}

	stale, err := sendAPNSMessage(context.Background(), cfg, "device-token", "Title", "Body", data)
	require.NoError(t, err)
	assert.False(t, stale)
	require.Equal(t, 1, relay.count())

	req := relay.last()
	assert.Equal(t, http.MethodPost, req.method)
	assert.Equal(t, "application/json", req.contentType)
	assert.Equal(t, "Bearer relay-secret", req.auth)

	payload := decodeRelayPayload(t, req.body)
	assert.Equal(t, "device-token", payload["token"])
	assert.Equal(t, "Title", payload["title"])
	assert.Equal(t, "Body", payload["body"])
	sentData, ok := payload["data"].(map[string]any)
	require.True(t, ok, "the relay payload carries the reminder data object")
	assert.Equal(t, "reminder", sentData["type"])
	assert.Equal(t, "7", sentData["reminder_id"])
	assert.Equal(t, "2026-08-18T19:14:28Z", sentData["due_at"])
	assert.Equal(t, "mycorrhizal://contacts/3", sentData["deep_link"])
}

func TestSendAPNSMessage_NoTokenOmitsAuthorization(t *testing.T) {
	relay := newFakeAPNSRelay(t, http.StatusOK)
	cfg := config.Config{APNSRelayURL: relay.URL()}

	stale, err := sendAPNSMessage(context.Background(), cfg, "device-token", "T", "B", nil)
	require.NoError(t, err)
	assert.False(t, stale)
	require.Equal(t, 1, relay.count())
	req := relay.last()
	assert.Empty(t, req.auth, "an unset APNS_RELAY_TOKEN must not send an Authorization header")
	payload := decodeRelayPayload(t, req.body)
	_, hasData := payload["data"]
	assert.False(t, hasData, "an empty data payload is omitted (test notifications carry no reminder data)")
}

func TestSendAPNSMessage_StaleToken(t *testing.T) {
	relay := newFakeAPNSRelay(t, http.StatusGone)
	stale, err := sendAPNSMessage(context.Background(),
		config.Config{APNSRelayURL: relay.URL()}, "dead-token", "T", "B", nil)
	require.NoError(t, err)
	assert.True(t, stale, "a 410 from the relay means the device token is stale")
}

func TestSendAPNSMessage_Failures(t *testing.T) {
	t.Run("404 is an error, not stale", func(t *testing.T) {
		relay := newFakeAPNSRelay(t, http.StatusNotFound)
		stale, err := sendAPNSMessage(context.Background(),
			config.Config{APNSRelayURL: relay.URL()}, "tok", "T", "B", nil)
		require.Error(t, err)
		assert.False(t, stale)
		assert.Contains(t, err.Error(), "unexpected status 404 from APNs relay")
	})

	t.Run("non-2xx is an error, not stale", func(t *testing.T) {
		relay := newFakeAPNSRelay(t, http.StatusInternalServerError)
		stale, err := sendAPNSMessage(context.Background(),
			config.Config{APNSRelayURL: relay.URL()}, "tok", "T", "B", nil)
		require.Error(t, err)
		assert.False(t, stale)
		assert.Contains(t, err.Error(), "unexpected status 500 from APNs relay")
	})

	t.Run("transport failure", func(t *testing.T) {
		stale, err := sendAPNSMessage(context.Background(),
			config.Config{APNSRelayURL: "https://127.0.0.1:1/apns"}, "tok", "T", "B", nil)
		require.Error(t, err)
		assert.False(t, stale)
	})

	t.Run("private relay address is blocked by policy", func(t *testing.T) {
		relay := newFakeAPNSRelay(t, http.StatusOK)
		cfg := config.Config{APNSRelayURL: relay.URL(), WebhookBlockPrivateURLs: true}
		stale, err := sendAPNSMessage(context.Background(), cfg, "tok", "T", "B", nil)
		require.ErrorIs(t, err, ErrNotificationPrivateAddress)
		assert.False(t, stale)
		assert.Zero(t, relay.count(), "the guarded relay call must never reach a loopback listener")
	})
}

func TestSendReminders_APNSRelayDelivers(t *testing.T) {
	db := setupNotificationTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusOK)
	user := newNotificationUser(t, db, false, false, true, "", "")
	reminder := newDueReminder(t, db, user, "Call via APNs")
	device, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "apns-device-token", Client: "apns", DeviceLabel: "iPhone",
	})
	require.NoError(t, err)

	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, _ models.User, _ []models.Reminder, _ config.Config, _ *gorm.DB) error {
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{ReminderTime: "12:00", APNSRelayURL: relay.URL(), APNSRelayToken: "relay-token"}
	sendRemindersT(t, db, cfg)

	require.Equal(t, 1, relay.count(), "the APNs relay must receive one POST per due reminder")
	req := relay.last()
	assert.Equal(t, http.MethodPost, req.method)
	assert.Equal(t, "application/json", req.contentType)
	assert.Equal(t, "Bearer relay-token", req.auth)

	payload := decodeRelayPayload(t, req.body)
	assert.Equal(t, "apns-device-token", payload["token"])
	assert.NotEmpty(t, payload["title"])
	assert.Equal(t, "Jane Doe: Call via APNs", payload["body"])
	data, ok := payload["data"].(map[string]any)
	require.True(t, ok)
	assert.Equal(t, "reminder", data["type"])
	assert.Equal(t, strconv.FormatUint(uint64(reminder.ID), 10), data["reminder_id"])
	assert.Equal(t, reminder.RemindAt.UTC().Truncate(time.Second).Format(time.RFC3339), data["due_at"])
	assert.Equal(t, contactDeepLink(*reminder.ContactID), data["deep_link"])

	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Where("reminder_id = ?", reminder.ID).Find(&deliveries).Error)
	require.Len(t, deliveries, 1)
	assert.Equal(t, "push", deliveries[0].Channel)
	assert.Equal(t, "sent", deliveries[0].Status)

	var remaining int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", device.ID).Count(&remaining).Error)
	assert.Equal(t, int64(1), remaining, "a successful send keeps the registration")

	// A second run must not re-send: the sent delivery row makes it no longer due.
	sendRemindersT(t, db, cfg)
	assert.Equal(t, 1, relay.count(), "the sent delivery must prevent a second relay POST")
}

func TestSendReminders_APNSRelayStaleTokenDropsDevice(t *testing.T) {
	db := setupNotificationTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusGone)
	user := newNotificationUser(t, db, false, false, true, "", "")
	newDueReminder(t, db, user, "Dead device")
	device, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "dead-apns-token", Client: "apns",
	})
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.NotificationChannelState{
		UserID: user.ID, Channel: "push", TargetKind: TargetKindAPNS, TargetID: device.ID, ConsecutiveFailures: 1,
	}).Error)

	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, _ models.User, _ []models.Reminder, _ config.Config, _ *gorm.DB) error {
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	sendRemindersT(t, db, config.Config{ReminderTime: "12:00", APNSRelayURL: relay.URL()})

	require.Equal(t, 1, relay.count())
	var remaining int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", device.ID).Count(&remaining).Error)
	assert.Zero(t, remaining, "a 410 from the relay must drop the stale registration")
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, device.ID}))

	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Find(&deliveries).Error)
	assert.Empty(t, deliveries, "a stale-token send must not be recorded as sent — it stays due")
}

func TestSendReminders_APNSRelayNotFoundKeepsDevice(t *testing.T) {
	logtest.AllowWarnings(t, "the failing APNs relay path logs notification failure warnings")
	db := setupNotificationTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusNotFound)
	user := newNotificationUser(t, db, false, false, true, "", "")
	reminder := newDueReminder(t, db, user, "Relay route missing")
	device, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "apns-token", Client: "apns", DeviceLabel: "iPhone",
	})
	require.NoError(t, err)

	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, _ models.User, _ []models.Reminder, _ config.Config, _ *gorm.DB) error {
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{ReminderTime: "12:00", APNSRelayURL: relay.URL()}
	sendRemindersExpectErrT(t, db, cfg)

	require.Equal(t, 1, relay.count())
	var remaining int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", device.ID).Count(&remaining).Error)
	assert.Equal(t, int64(1), remaining, "a 404 from the relay must keep the registration")

	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Where("reminder_id = ?", reminder.ID).Order("id").Find(&deliveries).Error)
	require.Len(t, deliveries, 1)
	assert.Equal(t, "failed", deliveries[0].Status)
	require.NotNil(t, deliveries[0].Error)
	assert.Contains(t, *deliveries[0].Error, "unexpected status 404 from APNs relay")

	st := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, device.ID})
	require.NotNil(t, st)
	assert.Equal(t, 1, st.ConsecutiveFailures)
	assert.Equal(t, FailureReasonEndpointNotFound, st.LastFailureReason)
	assert.Equal(t, 404, st.LastFailureStatus)

	// The failed delivery left the reminder due: correcting the relay URL
	// delivers it to the same registration.
	relay.setStatus(http.StatusOK)
	sendRemindersT(t, db, cfg)
	require.Equal(t, 2, relay.count(), "the still-due reminder retries once the relay recovers")
	assert.Equal(t, "apns-token", decodeRelayPayload(t, relay.last().body)["token"])

	require.NoError(t, db.Where("reminder_id = ?", reminder.ID).Order("id").Find(&deliveries).Error)
	require.Len(t, deliveries, 2)
	assert.Equal(t, "failed", deliveries[0].Status)
	assert.Equal(t, "sent", deliveries[1].Status)
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", device.ID).Count(&remaining).Error)
	assert.Equal(t, int64(1), remaining, "the corrected relay uses the same registration")
}

func TestSendReminders_APNSRelayFailureRecordsAndRetries(t *testing.T) {
	logtest.AllowWarnings(t, "the failing APNs relay path logs notification failure warnings")
	db := setupNotificationTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusInternalServerError)
	user := newNotificationUser(t, db, false, false, true, "", "")
	reminder := newDueReminder(t, db, user, "Relay error")
	device, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "apns-token", Client: "apns",
	})
	require.NoError(t, err)

	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, _ models.User, _ []models.Reminder, _ config.Config, _ *gorm.DB) error {
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{ReminderTime: "12:00", APNSRelayURL: relay.URL()}
	sendRemindersExpectErrT(t, db, cfg)

	require.Equal(t, 1, relay.count())
	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Where("reminder_id = ?", reminder.ID).Find(&deliveries).Error)
	require.Len(t, deliveries, 1)
	assert.Equal(t, "failed", deliveries[0].Status)
	require.NotNil(t, deliveries[0].Error)
	assert.Contains(t, *deliveries[0].Error, "unexpected status 500 from APNs relay")

	var remaining int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", device.ID).Count(&remaining).Error)
	assert.Equal(t, int64(1), remaining, "a transient relay failure keeps the registration")

	st := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, device.ID})
	require.NotNil(t, st)
	assert.Equal(t, 1, st.ConsecutiveFailures)
	assert.Equal(t, FailureReasonProviderUnavailable, st.LastFailureReason)
	assert.Equal(t, 500, st.LastFailureStatus)

	// The failed send leaves the reminder due, so the next run retries and succeeds.
	relay.setStatus(http.StatusOK)
	sendRemindersT(t, db, cfg)
	require.Equal(t, 2, relay.count(), "a failed delivery must leave the reminder due for retry")

	require.NoError(t, db.Where("reminder_id = ?", reminder.ID).Find(&deliveries).Error)
	sent := 0
	for _, d := range deliveries {
		if d.Status == "sent" {
			sent++
		}
	}
	assert.Equal(t, 1, sent, "the retry records a sent delivery")
	st = stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, device.ID})
	require.NotNil(t, st)
	assert.Zero(t, st.ConsecutiveFailures, "a success resets the failure run")
	assert.NotNil(t, st.LastSuccessAt)

	sendRemindersT(t, db, cfg)
	assert.Equal(t, 2, relay.count(), "once sent, the reminder is no longer retried")
}

func TestSendReminders_APNSRelayUnsetLeavesDeviceUndeliverableAndReminderDue(t *testing.T) {
	db := setupNotificationTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusOK)
	user := newNotificationUser(t, db, false, false, true, "", "")
	reminder := newDueReminder(t, db, user, "No relay yet")
	device, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "apns-token", Client: "apns",
	})
	require.NoError(t, err)

	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, _ models.User, _ []models.Reminder, _ config.Config, _ *gorm.DB) error {
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{ReminderTime: "12:00"}
	sendRemindersT(t, db, cfg)

	assert.Zero(t, relay.count())
	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Find(&deliveries).Error)
	assert.Empty(t, deliveries, "an apns device with no relay stays due and produces no delivery row")

	var remaining int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", device.ID).Count(&remaining).Error)
	assert.Equal(t, int64(1), remaining, "the registration is kept until a relay is configured")

	rows, err := ComputeNotificationChannelHealth(context.Background(), db, cfg)
	require.NoError(t, err)
	var push NotificationChannelHealth
	for _, h := range rows {
		if h.Channel == string(models.ChannelPush) {
			push = h
		}
	}
	assert.False(t, push.APNSConfigured)
	assert.Zero(t, push.DeviceCount)
	assert.Equal(t, int64(1), push.UndeliverableDeviceCount)
	assert.Equal(t, NotificationHealthNoDevices, push.Status)
	assert.False(t, pushNotificationSender{}.Enabled(db, cfg, user))

	// Configuring the relay later picks up the still-due reminder and device.
	withRelay := config.Config{ReminderTime: "12:00", APNSRelayURL: relay.URL()}
	assert.True(t, pushNotificationSender{}.Enabled(db, withRelay, user))
	sendRemindersT(t, db, withRelay)
	require.Equal(t, 1, relay.count(), "the reminder stayed due until the relay was configured")
	require.NoError(t, db.Where("reminder_id = ?", reminder.ID).Find(&deliveries).Error)
	require.Len(t, deliveries, 1)
	assert.Equal(t, "sent", deliveries[0].Status)
}

func TestSendReminders_APNSRelaySSRFGuard(t *testing.T) {
	logtest.AllowWarnings(t, "the SSRF-blocked APNs relay path logs notification failure warnings")
	db := setupNotificationTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusOK)
	user := newNotificationUser(t, db, false, false, true, "", "")
	reminder := newDueReminder(t, db, user, "SSRF relay")
	_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "apns-token", Client: "apns",
	})
	require.NoError(t, err)

	originalSender := sendReminderEmailFn
	sendReminderEmailFn = func(_ context.Context, _ models.User, _ []models.Reminder, _ config.Config, _ *gorm.DB) error {
		return nil
	}
	defer func() { sendReminderEmailFn = originalSender }()

	cfg := config.Config{ReminderTime: "12:00", APNSRelayURL: relay.URL(), WebhookBlockPrivateURLs: true}
	sendRemindersExpectErrT(t, db, cfg)

	assert.Zero(t, relay.count(), "the guarded relay client must never reach a loopback relay")
	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Where("reminder_id = ?", reminder.ID).Find(&deliveries).Error)
	require.Len(t, deliveries, 1)
	assert.Equal(t, "failed", deliveries[0].Status)
	require.NotNil(t, deliveries[0].Error)
	assert.Contains(t, *deliveries[0].Error, "private or loopback")
}

func TestTestNotificationChannel_ProbesAPNSDevice(t *testing.T) {
	db := setupNotificationTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusOK)
	user := newNotificationUser(t, db, false, false, true, "", "")
	_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "apns-token", Client: "apns", DeviceLabel: "iPhone",
	})
	require.NoError(t, err)

	cfg := config.Config{ReminderTime: "12:00", APNSRelayURL: relay.URL(), APNSRelayToken: "relay-token"}
	require.NoError(t, TestNotificationChannel(context.Background(), db, cfg, user, models.ChannelPush))

	require.Equal(t, 1, relay.count(), "the test button must reach the APNs relay for a registered device")
	req := relay.last()
	assert.Equal(t, "Bearer relay-token", req.auth)
	payload := decodeRelayPayload(t, req.body)
	assert.Equal(t, "apns-token", payload["token"])
	assert.NotEmpty(t, payload["title"])
	assert.NotEmpty(t, payload["body"])
	_, hasData := payload["data"]
	assert.False(t, hasData, "a test notification carries no reminder data")

	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Find(&deliveries).Error)
	assert.Empty(t, deliveries, "a test notification writes no reminder delivery rows")
}

func TestTestNotificationChannel_APNSDeviceWithoutRelayConfig(t *testing.T) {
	db := setupNotificationTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "apns-token", Client: "apns",
	})
	require.NoError(t, err)

	err = TestNotificationChannel(context.Background(), db, config.Config{ReminderTime: "12:00"}, user, models.ChannelPush)
	require.Error(t, err)
	assert.Contains(t, err.Error(), "not configured")
}

func TestDeliverPushToUser_APNSStaleTokenDropsDeviceAndState(t *testing.T) {
	db := setupNotificationTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusGone)
	user := newNotificationUser(t, db, false, false, true, "", "")
	device, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "stale-apns", Client: "apns",
	})
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.NotificationChannelState{
		UserID: user.ID, Channel: "push", TargetKind: TargetKindAPNS, TargetID: device.ID, ConsecutiveFailures: 1,
	}).Error)

	require.NoError(t, deliverPushToUser(context.Background(), db, config.Config{APNSRelayURL: relay.URL()}, user, "t", "m"))

	require.Equal(t, 1, relay.count())
	var remaining int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", device.ID).Count(&remaining).Error)
	assert.Zero(t, remaining)
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, device.ID}))
}

func TestReenable_APNSDevice(t *testing.T) {
	db := healthTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusOK)
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev := models.DeviceRegistration{UserID: user.ID, Token: "apns-tok", Client: "apns", DeviceLabel: "iPhone"}
	require.NoError(t, db.Create(&dev).Error)
	cfg := config.Config{NotificationAutoDisable: true, APNSRelayURL: relay.URL(), APNSRelayToken: "relay-token"}
	now := Now()
	require.NoError(t, db.Create(&models.NotificationChannelState{
		UserID: user.ID, Channel: "push", TargetKind: TargetKindAPNS, TargetID: dev.ID,
		ConsecutiveFailures: 10, DisabledAt: &now,
	}).Error)

	testErr, err := ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID})
	require.NoError(t, err)
	require.NoError(t, testErr)
	require.Equal(t, 1, relay.count())
	payload := decodeRelayPayload(t, relay.last().body)
	assert.Equal(t, "apns-tok", payload["token"])
	_, hasData := payload["data"]
	assert.False(t, hasData)

	st := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID})
	require.NotNil(t, st)
	assert.Nil(t, st.DisabledAt)
	assert.Zero(t, st.ConsecutiveFailures)
	assert.NotNil(t, st.LastSuccessAt)
}

func TestReenable_APNSDeviceWithoutRelay(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev := models.DeviceRegistration{UserID: user.ID, Token: "apns-tok", Client: "apns", DeviceLabel: "iPhone"}
	require.NoError(t, db.Create(&dev).Error)

	testErr, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID})
	require.NoError(t, err)
	require.Error(t, testErr)

	st := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID})
	require.NotNil(t, st)
	assert.Equal(t, FailureReasonNotConfigured, st.LastFailureReason)

	h, err := GetUserNotificationHealth(db, config.Config{}, user)
	require.NoError(t, err)
	require.Len(t, h.Channels, 1)
	require.Len(t, h.Channels[0].Devices, 1)
	assert.Equal(t, TargetKindAPNS, h.Channels[0].Devices[0].Kind)
	assert.Equal(t, "iPhone", h.Channels[0].Devices[0].Label)
}

func TestReenable_APNSForeignDeviceRejected(t *testing.T) {
	db := healthTestDB(t)
	owner := newNotificationUser(t, db, false, false, true, "", "")
	dev := models.DeviceRegistration{UserID: owner.ID, Token: "tok", Client: "apns"}
	require.NoError(t, db.Create(&dev).Error)
	other := models.User{Username: "other-apns-health", Password: "password123", Email: "oa@example.com", Language: "en"}
	require.NoError(t, db.Create(&other).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{
		UserID: owner.ID, Channel: "push", TargetKind: TargetKindAPNS, TargetID: dev.ID, ConsecutiveFailures: 4,
	}).Error)

	_, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, other, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID})
	assert.ErrorIs(t, err, ErrChannelTargetNotFound)
	assert.Equal(t, 4, stateRow(t, db, owner.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID}).ConsecutiveFailures)
}

func TestChannelHealth_APNSDeviceOutcomes(t *testing.T) {
	db := healthTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusOK)
	cfg := config.Config{NotificationAutoDisable: true, APNSRelayURL: relay.URL()}
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{
		Token: "tok", Client: "apns", DeviceLabel: "iPhone",
	})
	require.NoError(t, err)
	tg := ChannelTarget{TargetKindAPNS, dev.ID}

	r := newDueReminder(t, db, user, "m")
	require.NoError(t, pushNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{r}))
	assert.NotNil(t, stateRow(t, db, user.ID, models.ChannelPush, tg).LastSuccessAt)

	relay.setStatus(http.StatusInternalServerError)
	for i := 0; i < NotificationAutoDisableThreshold; i++ {
		_ = pushNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{newDueReminder(t, db, user, "m")})
	}
	st := stateRow(t, db, user.ID, models.ChannelPush, tg)
	require.NotNil(t, st.DisabledAt)
	hits := relay.count()
	require.NoError(t, pushNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{newDueReminder(t, db, user, "m")}))
	assert.Equal(t, hits, relay.count(), "a disabled APNs device is skipped")
}

func TestDeleteDeviceRegistration_APNSDropsHealthRow(t *testing.T) {
	db := setupNotificationTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.NotificationChannelState{
		UserID: user.ID, Channel: "push", TargetKind: TargetKindAPNS, TargetID: dev.ID, ConsecutiveFailures: 2,
	}).Error)

	require.NoError(t, DeleteDeviceRegistration(db, user.ID, dev.ID))
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID}))
}

func TestCreateDeviceRegistration_ReassignDropsPreviousOwnersAPNSHealth(t *testing.T) {
	db := setupNotificationTestDB(t)
	a := newNotificationUser(t, db, false, false, true, "", "")
	b := models.User{Username: "apns-reassign-b", Password: "password123", Email: "apns-b@example.com", Language: "en"}
	require.NoError(t, db.Create(&b).Error)
	dev, err := CreateDeviceRegistration(db, a.ID, models.DeviceRegistrationInput{Token: "apns-shared", Client: "apns"})
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.NotificationChannelState{
		UserID: a.ID, Channel: "push", TargetKind: TargetKindAPNS, TargetID: dev.ID, ConsecutiveFailures: 3,
	}).Error)

	_, err = CreateDeviceRegistration(db, b.ID, models.DeviceRegistrationInput{Token: "apns-shared", Client: "apns"})
	require.NoError(t, err)
	assert.Nil(t, stateRow(t, db, a.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID}))
}

func TestSendAPNSMessage_FaultHook(t *testing.T) {
	faults.ArmError(faultNotificationDelivery, errors.New("injected relay fault"))
	t.Cleanup(func() { faults.Disarm(faultNotificationDelivery) })

	stale, err := sendAPNSMessage(context.Background(),
		config.Config{APNSRelayURL: "https://relay.example.com/apns"}, "tok", "T", "B", nil)
	require.EqualError(t, err, "injected relay fault")
	assert.False(t, stale)
}

func TestSendAPNSMessage_InvalidRequestURL(t *testing.T) {
	stale, err := sendAPNSMessage(context.Background(),
		config.Config{APNSRelayURL: "https://relay.example.com/%zz"}, "tok", "T", "B", nil)
	require.Error(t, err)
	assert.False(t, stale)
}

func TestPushSender_APNSWithoutRelayIsSkippedDirectly(t *testing.T) {
	db := setupNotificationTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
	require.NoError(t, err)
	r := newDueReminder(t, db, user, "No relay")

	require.NoError(t, pushNotificationSender{}.Send(context.Background(), db, config.Config{}, user, []models.Reminder{r}))

	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Find(&deliveries).Error)
	assert.Empty(t, deliveries)
}

func TestPushSender_APNSStaleDeleteFailureLogsWarning(t *testing.T) {
	logtest.AllowWarnings(t, "a blocked stale-device delete logs a warning")
	db := setupNotificationTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusGone)
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
	require.NoError(t, err)
	r := newDueReminder(t, db, user, "Stale device")
	require.NoError(t, db.Exec(`CREATE TRIGGER block_device_delete BEFORE DELETE ON device_registrations BEGIN SELECT RAISE(ABORT, 'blocked'); END`).Error)

	require.NoError(t, pushNotificationSender{}.Send(context.Background(), db, config.Config{APNSRelayURL: relay.URL()}, user, []models.Reminder{r}))

	var remaining int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", dev.ID).Count(&remaining).Error)
	assert.Equal(t, int64(1), remaining)
}

func TestPushSender_EnabledMisconfiguredAndFaulted(t *testing.T) {
	t.Run("misconfigured FCM service account disables FCM-only user", func(t *testing.T) {
		logtest.AllowWarnings(t, "a set-but-unreadable FCM service-account file logs a warning")
		db := setupNotificationTestDB(t)
		user := newNotificationUser(t, db, false, false, true, "", "")
		_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "fcm-tok", Client: "fcm"})
		require.NoError(t, err)
		cfg := config.Config{FCMServiceAccountFile: "/nonexistent/fcm-sa.json"}
		assert.False(t, pushNotificationSender{}.Enabled(db, cfg, user))
	})

	t.Run("device count query failure disables push", func(t *testing.T) {
		logtest.AllowWarnings(t, "a missing device table in the enablement Count logs a warning")
		db := setupNotificationTestDB(t)
		user := newNotificationUser(t, db, false, false, true, "", "")
		dbtest.HideTable(t, db, "device_registrations")
		assert.False(t, pushNotificationSender{}.Enabled(db, config.Config{}, user))
	})
}

func TestReenable_APNSDeviceFaults(t *testing.T) {
	t.Run("lookup failure surfaces", func(t *testing.T) {
		logtest.AllowWarnings(t, "the lookup failure is logged")
		db := healthTestDB(t)
		user := newNotificationUser(t, db, false, false, true, "", "")
		dbtest.HideTable(t, db, "device_registrations")
		_, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{TargetKindAPNS, 1})
		require.Error(t, err)
	})

	t.Run("state delete failure surfaces", func(t *testing.T) {
		logtest.AllowWarnings(t, "the state delete failure is logged")
		db := healthTestDB(t)
		user := newNotificationUser(t, db, false, false, true, "", "")
		dev, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
		require.NoError(t, err)
		dbtest.HideTable(t, db, "notification_channel_health")
		_, err = ReenableNotificationChannel(context.Background(), db, config.Config{APNSRelayURL: "https://relay.example.com/apns"}, user, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID})
		require.Error(t, err)
	})
}

func TestReenable_APNSStaleTokenReportsFailure(t *testing.T) {
	db := healthTestDB(t)
	relay := newFakeAPNSRelay(t, http.StatusGone)
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev := models.DeviceRegistration{UserID: user.ID, Token: "apns-tok", Client: "apns"}
	require.NoError(t, db.Create(&dev).Error)

	testErr, err := ReenableNotificationChannel(context.Background(), db,
		config.Config{APNSRelayURL: relay.URL()}, user, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID})
	require.NoError(t, err)
	require.Error(t, testErr)
	assert.Contains(t, testErr.Error(), "status 410")
	st := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindAPNS, dev.ID})
	require.NotNil(t, st)
	assert.Equal(t, FailureReasonEndpointNotFound, st.LastFailureReason)
	assert.Equal(t, 410, st.LastFailureStatus)
}

func TestPushHasUsableDevice_APNSRequiresRelay(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
	require.NoError(t, err)

	assert.False(t, pushHasUsableDevice(db, config.Config{}, user.ID), "an APNs device with no relay cannot receive")
	assert.True(t, pushHasUsableDevice(db, config.Config{APNSRelayURL: "https://relay.example.com/apns"}, user.ID))
}

func TestDeleteDeviceRegistration_DeleteFailureSurfaces(t *testing.T) {
	db := setupNotificationTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
	require.NoError(t, err)
	require.NoError(t, db.Exec(`CREATE TRIGGER block_delete_reg BEFORE DELETE ON device_registrations BEGIN SELECT RAISE(ABORT, 'blocked'); END`).Error)

	require.Error(t, DeleteDeviceRegistration(db, user.ID, dev.ID))
}

func TestDeliverPushToUser_APNSFailureAndMixedUnconfigured(t *testing.T) {
	t.Run("relay send failure is returned", func(t *testing.T) {
		db := setupNotificationTestDB(t)
		relay := newFakeAPNSRelay(t, http.StatusInternalServerError)
		user := newNotificationUser(t, db, false, false, true, "", "")
		_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
		require.NoError(t, err)
		err = deliverPushToUser(context.Background(), db, config.Config{APNSRelayURL: relay.URL()}, user, "t", "m")
		require.Error(t, err)
		assert.Contains(t, err.Error(), "unexpected status 500 from APNs relay")
	})

	t.Run("relay 404 reports failure and keeps the registration", func(t *testing.T) {
		db := setupNotificationTestDB(t)
		relay := newFakeAPNSRelay(t, http.StatusNotFound)
		user := newNotificationUser(t, db, false, false, true, "", "")
		device, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
		require.NoError(t, err)
		err = deliverPushToUser(context.Background(), db, config.Config{APNSRelayURL: relay.URL()}, user, "t", "m")
		require.Error(t, err)
		assert.Contains(t, err.Error(), "unexpected status 404 from APNs relay")
		var remaining int64
		require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", device.ID).Count(&remaining).Error)
		assert.Equal(t, int64(1), remaining, "a test notification must not delete the registration on 404")
	})

	t.Run("mixed unconfigured devices name both settings", func(t *testing.T) {
		db := setupNotificationTestDB(t)
		user := newNotificationUser(t, db, false, false, true, "", "")
		_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "fcm-tok", Client: "fcm"})
		require.NoError(t, err)
		_, err = CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
		require.NoError(t, err)
		err = deliverPushToUser(context.Background(), db, config.Config{}, user, "t", "m")
		require.Error(t, err)
		assert.Contains(t, err.Error(), "FCM_SERVICE_ACCOUNT_FILE and APNS_RELAY_URL")
	})

	t.Run("misconfigured FCM file warns and stays unconfigured", func(t *testing.T) {
		logtest.AllowWarnings(t, "a set-but-unreadable FCM service-account file logs a warning")
		db := setupNotificationTestDB(t)
		user := newNotificationUser(t, db, false, false, true, "", "")
		_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "fcm-tok", Client: "fcm"})
		require.NoError(t, err)
		err = deliverPushToUser(context.Background(), db, config.Config{FCMServiceAccountFile: "/nonexistent/fcm-sa.json"}, user, "t", "m")
		require.Error(t, err)
		assert.Contains(t, err.Error(), "FCM_SERVICE_ACCOUNT_FILE")
	})

	t.Run("stale relay delete failure logs warning", func(t *testing.T) {
		logtest.AllowWarnings(t, "a blocked stale-device delete logs a warning")
		db := setupNotificationTestDB(t)
		relay := newFakeAPNSRelay(t, http.StatusGone)
		user := newNotificationUser(t, db, false, false, true, "", "")
		dev, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "apns-tok", Client: "apns"})
		require.NoError(t, err)
		require.NoError(t, db.Exec(`CREATE TRIGGER block_device_delete BEFORE DELETE ON device_registrations BEGIN SELECT RAISE(ABORT, 'blocked'); END`).Error)
		require.NoError(t, deliverPushToUser(context.Background(), db, config.Config{APNSRelayURL: relay.URL()}, user, "t", "m"))
		var remaining int64
		require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("id = ?", dev.ID).Count(&remaining).Error)
		assert.Equal(t, int64(1), remaining)
	})
}
