package services

import (
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// fcmTestConfig points the FCM sender at fake Google endpoints and returns a
// config carrying a service-account file; fcm answers every send with
// fcmStatus.
func fcmTestConfig(t *testing.T, fcmStatus int) (config.Config, *fakeChannelServer) {
	t.Helper()
	sa := newFCMServiceAccount(t)
	tokenServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"access_token":"fake"}`))
	}))
	t.Cleanup(tokenServer.Close)
	fake := newFakeChannelServer(t, map[string]int{"/": fcmStatus})
	origTok, origSend := fcmTokenEndpoint, fcmSendEndpoint
	fcmTokenEndpoint, fcmSendEndpoint = tokenServer.URL, fake.URL()
	t.Cleanup(func() { fcmTokenEndpoint, fcmSendEndpoint = origTok, origSend })

	data, err := json.Marshal(map[string]string{"project_id": sa.ProjectID, "client_email": sa.ClientEmail, "private_key": sa.PrivateKey})
	require.NoError(t, err)
	path := filepath.Join(t.TempDir(), "sa.json")
	require.NoError(t, os.WriteFile(path, data, 0o600))
	return config.Config{FCMServiceAccountFile: path}, fake
}

func TestChannelHealth_FCMDeviceOutcomes(t *testing.T) {
	db := healthTestDB(t)
	cfg, fake := fcmTestConfig(t, 200)
	cfg.NotificationAutoDisable = true
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "tok", Client: "fcm", DeviceLabel: "Pixel"})
	require.NoError(t, err)
	tg := ChannelTarget{TargetKindFCM, dev.ID}

	r := newDueReminder(t, db, user, "m")
	require.NoError(t, pushNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{r}))
	assert.NotNil(t, stateRow(t, db, user.ID, models.ChannelPush, tg).LastSuccessAt)

	// A failing FCM counts against the device and, at the threshold, disables it.
	fake.mu.Lock()
	fake.statuses["/"] = 500
	fake.mu.Unlock()
	for i := 0; i < NotificationAutoDisableThreshold; i++ {
		_ = pushNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{newDueReminder(t, db, user, "m")})
	}
	st := stateRow(t, db, user.ID, models.ChannelPush, tg)
	require.NotNil(t, st.DisabledAt)
	hits := fake.count()
	require.NoError(t, pushNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{newDueReminder(t, db, user, "m")}))
	assert.Equal(t, hits, fake.count(), "a disabled device is skipped")

	// Re-enabling against a recovered FCM clears and tests the device.
	fake.mu.Lock()
	fake.statuses["/"] = 200
	fake.mu.Unlock()
	testErr, err := ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelPush, ChannelTarget{TargetKindFCM, dev.ID})
	require.NoError(t, err)
	require.NoError(t, testErr)
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelPush, tg).DisabledAt)

	// A dead token (FCM 404) is reported by the test and the device is dropped by delivery.
	fake.mu.Lock()
	fake.statuses["/"] = 404
	fake.mu.Unlock()
	testErr, err = ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelPush, ChannelTarget{TargetKindFCM, dev.ID})
	require.NoError(t, err)
	require.Error(t, testErr)
}

func TestChannelHealth_FCMStaleDeviceDropsItsHealthRow(t *testing.T) {
	db := healthTestDB(t)
	cfg, _ := fcmTestConfig(t, 404)
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "tok", Client: "fcm"})
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "push", TargetKind: "fcm", TargetID: dev.ID, ConsecutiveFailures: 1}).Error)
	require.NoError(t, pushNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{newDueReminder(t, db, user, "m")}))
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindFCM, dev.ID}))

	// The Settings test button path drops stale rows' health too.
	dev2, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "tok2", Client: "fcm"})
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "push", TargetKind: "fcm", TargetID: dev2.ID, ConsecutiveFailures: 1}).Error)
	require.NoError(t, deliverPushToUser(context.Background(), db, cfg, user, "t", "m"))
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindFCM, dev2.ID}))
}

func TestChannelHealth_TestButtonStaleWebSubscriptionDropsItsHealthRow(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, map[string]int{"/gone": 410})
	user := newNotificationUser(t, db, false, false, true, "", "")
	sub := models.PushSubscription{UserID: user.ID, Endpoint: fake.URL() + "/gone", P256dh: webPushP256dh(), Auth: webPushAuth()}
	require.NoError(t, db.Create(&sub).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "push", TargetKind: "web", TargetID: sub.ID, ConsecutiveFailures: 1}).Error)
	require.NoError(t, deliverPushToUser(context.Background(), db, config.Config{}, user, "t", "m"))
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID}))
}

func TestChannelHealth_EmailOnlyChannelAccountsForPushDevices(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, false, false, true, "", "")
	cfg := config.Config{NotificationAutoDisable: true, UseResend: true, ResendAPIKey: "k", ResendFromEmail: "a@b.c"}
	web := models.PushSubscription{UserID: user.ID, Endpoint: fake.URL() + "/p", P256dh: webPushP256dh(), Auth: webPushAuth()}
	require.NoError(t, db.Create(&web).Error)
	dev := models.DeviceRegistration{UserID: user.ID, Token: "t", Client: "fcm"}
	require.NoError(t, db.Create(&dev).Error)
	now := Now()

	// A usable push web device means email is not the only channel.
	assert.True(t, otherChannelUsable(db, cfg, user, models.ChannelEmail))
	// Every device disabled: push no longer counts, email is the only channel again.
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "push", TargetKind: "web", TargetID: web.ID, DisabledAt: &now}).Error)
	assert.True(t, pushHasUsableDevice(db, cfg, user.ID), "the fcm device is still usable")
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "push", TargetKind: "fcm", TargetID: dev.ID, DisabledAt: &now}).Error)
	assert.False(t, pushHasUsableDevice(db, cfg, user.ID))
	assert.False(t, otherChannelUsable(db, cfg, user, models.ChannelEmail))

	// An unreadable device list errs on the side of "usable".
	dbtest.HideTable(t, db, "device_registrations")
	assert.True(t, pushHasUsableDevice(db, cfg, user.ID))
}

func TestChannelHealth_DBFaultsNeverBreakDelivery(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, true, false, false, "https://127.0.0.1:1", "")
	cfg := config.Config{NotificationAutoDisable: true}
	dbtest.HideTable(t, db, "notification_channel_health")

	// Reads and writes of the health row fail quietly; delivery decisions stay permissive.
	assert.False(t, isChannelDisabled(db, cfg, user.ID, models.ChannelNtfy, ChannelTarget{}))
	recordChannelOutcome(context.Background(), db, cfg, user, models.ChannelNtfy, ChannelTarget{}, nil)
	deleteChannelState(db, user.ID, ChannelTarget{TargetKindWeb, 1})
	require.Error(t, DeleteNotificationChannelStates(db, user.ID))
	_, err := GetUserNotificationHealth(db, cfg, user)
	require.Error(t, err)
	_, err = ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelNtfy, ChannelTarget{})
	require.Error(t, err)
	_, err = ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelEmail, ChannelTarget{})
	require.Error(t, err)
	_, err = ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelPush, ChannelTarget{})
	require.Error(t, err)
}

func TestChannelHealth_SaveFailureIsLoggedNotFatal(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, true, false, false, "https://127.0.0.1:1", "")
	require.NoError(t, db.Exec(`CREATE TRIGGER nch_block BEFORE INSERT ON notification_channel_health BEGIN SELECT RAISE(ABORT, 'blocked'); END`).Error)
	recordChannelOutcome(context.Background(), db, config.Config{}, user, models.ChannelNtfy, ChannelTarget{}, nil)
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{}))
}

func TestChannelHealth_ViewReadFaults(t *testing.T) {
	for _, table := range []string{"notification_configs", "push_subscriptions", "device_registrations"} {
		t.Run(table, func(t *testing.T) {
			db := healthTestDB(t)
			user := newNotificationUser(t, db, false, false, true, "https://ntfy.example", "")
			require.NoError(t, db.Create(&models.PushSubscription{UserID: user.ID, Endpoint: "https://e", P256dh: webPushP256dh(), Auth: webPushAuth()}).Error)
			dbtest.HideTable(t, db, table)
			_, err := GetUserNotificationHealth(db, config.Config{}, user)
			require.Error(t, err)
		})
	}
}

func TestReenable_PushFaults(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	sub := models.PushSubscription{UserID: user.ID, Endpoint: "https://127.0.0.1:1/x", P256dh: webPushP256dh(), Auth: webPushAuth()}
	require.NoError(t, db.Create(&sub).Error)
	dev := models.DeviceRegistration{UserID: user.ID, Token: "t", Client: "fcm"}
	require.NoError(t, db.Create(&dev).Error)

	// No VAPID keys can be loaded: the web-device re-enable surfaces a real error.
	dbtest.HideTable(t, db, "server_settings")
	_, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID})
	require.Error(t, err)

	// Unreadable device tables surface from the lookup, for each kind and for whole-channel.
	dbtest.HideTable(t, db, "push_subscriptions")
	_, err = ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID})
	require.Error(t, err)
	_, err = ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{})
	require.Error(t, err)
	dbtest.HideTable(t, db, "device_registrations")
	_, err = ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{TargetKindFCM, dev.ID})
	require.Error(t, err)
}

func TestReenable_PushWholeChannelDeviceListFaults(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	dbtest.HideTable(t, db, "device_registrations")
	_, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{})
	require.Error(t, err)
}

func TestReenable_PushWholeChannelFCMAndWeb(t *testing.T) {
	db := healthTestDB(t)
	cfg, fake := fcmTestConfig(t, 200)
	web := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, false, false, true, "", "")
	require.NoError(t, db.Create(&models.PushSubscription{UserID: user.ID, Endpoint: web.URL() + "/p", P256dh: webPushP256dh(), Auth: webPushAuth()}).Error)
	_, err := CreateDeviceRegistration(db, user.ID, models.DeviceRegistrationInput{Token: "tok", Client: "fcm"})
	require.NoError(t, err)
	testErr, err := ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelPush, ChannelTarget{})
	require.NoError(t, err)
	require.NoError(t, testErr)
	assert.Equal(t, 1, fake.count())
	assert.Equal(t, 1, web.count())

	// If the first device fails, the failure is the reported test result.
	fake.mu.Lock()
	fake.statuses["/"] = 500
	fake.mu.Unlock()
	testErr, err = ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelPush, ChannelTarget{})
	require.NoError(t, err)
	require.Error(t, testErr)
}

func TestLaterOf(t *testing.T) {
	a, b := time.Unix(100, 0), time.Unix(200, 0)
	assert.Equal(t, &b, laterOf(&a, &b))
	assert.Equal(t, &b, laterOf(&b, &a))
	assert.Equal(t, &a, laterOf(&a, nil))
	assert.Equal(t, &b, laterOf(nil, &b))
	assert.Nil(t, laterOf(nil, nil))
}

func TestPurgeExpiredNotificationDeliveriesScheduled_ReleaseFailureIsReturned(t *testing.T) {
	db := dbtest.New(t)
	// Dropping job_executions before the deferred release makes releaseJobLock fail.
	cfg := config.Config{NotificationDeliveryRetentionDays: 90}
	require.NoError(t, db.Exec("DELETE FROM job_executions").Error)
	require.NoError(t, db.Exec(`CREATE TRIGGER je_block BEFORE UPDATE ON job_executions BEGIN SELECT RAISE(ABORT, 'blocked'); END`).Error)
	err := PurgeExpiredNotificationDeliveriesScheduled(db, cfg)
	require.Error(t, err)
}

// Web Push subscription keys for tests are generated at run time (a real P-256
// point and a 16-byte auth secret, the shapes RFC 8291 requires) rather than
// written as literals, so no key-shaped string sits in the source.
var (
	webPushKeysOnce sync.Once
	webPushKeyP256  string
	webPushKeyAuth  string
)

func webPushKeys() (p256dh, auth string) {
	webPushKeysOnce.Do(func() {
		priv, err := ecdh.P256().GenerateKey(rand.Reader)
		if err != nil {
			panic(err)
		}
		a := make([]byte, 16)
		if _, err := rand.Read(a); err != nil {
			panic(err)
		}
		webPushKeyP256 = base64.RawURLEncoding.EncodeToString(priv.PublicKey().Bytes())
		webPushKeyAuth = base64.RawURLEncoding.EncodeToString(a)
	})
	return webPushKeyP256, webPushKeyAuth
}

func webPushP256dh() string { p, _ := webPushKeys(); return p }
func webPushAuth() string   { _, a := webPushKeys(); return a }
