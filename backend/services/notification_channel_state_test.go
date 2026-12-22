package services

import (
	"context"
	"errors"
	"fmt"
	"net/url"
	"sync"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// healthTestDB is the notification test DB for tests that deliberately drive
// failing deliveries, which log warnings by design.
func healthTestDB(t *testing.T) *gorm.DB {
	t.Helper()
	logtest.AllowWarnings(t, "these tests drive failing deliveries and auto-disable, which log: notification failed; notification channel disabled")
	return setupNotificationTestDB(t)
}

func TestClassifyDeliveryError(t *testing.T) {
	cases := []struct {
		name   string
		err    error
		reason string
		status int
	}{
		{"nil", nil, "", 0},
		{"401", fmt.Errorf("unexpected status 401 from notification endpoint"), FailureReasonAuthRejected, 401},
		{"403", fmt.Errorf("unexpected status 403 from FCM: secret body"), FailureReasonAuthRejected, 403},
		{"404", fmt.Errorf("unexpected status 404 from notification endpoint"), FailureReasonEndpointNotFound, 404},
		{"410", fmt.Errorf("unexpected status 410 from push service"), FailureReasonEndpointNotFound, 410},
		{"429", fmt.Errorf("unexpected status 429 from notification endpoint"), FailureReasonRateLimited, 429},
		{"503", fmt.Errorf("unexpected status 503 from notification endpoint"), FailureReasonProviderUnavailable, 503},
		{"400", fmt.Errorf("unexpected status 400 from notification endpoint"), FailureReasonRequestRejected, 400},
		{"private address", fmt.Errorf("wrap: %w", ErrNotificationPrivateAddress), FailureReasonBlockedAddress, 0},
		{"unresolvable", ErrWebhookUnreachable, FailureReasonBlockedAddress, 0},
		{"webhook private", ErrWebhookPrivateAddress, FailureReasonBlockedAddress, 0},
		{"fcm account", fmt.Errorf("%w: x", ErrFCMInvalidServiceAccount), FailureReasonNotConfigured, 0},
		{"timeout", context.DeadlineExceeded, FailureReasonUnreachable, 0},
		{"url error", &url.Error{Op: "Post", URL: "https://secret.example/topic", Err: errors.New("connection refused")}, FailureReasonUnreachable, 0},
		{"not configured", errors.New("ntfy is not configured"), FailureReasonNotConfigured, 0},
		{"other", errors.New("boom"), FailureReasonUnknown, 0},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			reason, status := classifyDeliveryError(tc.err)
			assert.Equal(t, tc.reason, reason)
			assert.Equal(t, tc.status, status)
		})
	}
}

func ntfyRun(t *testing.T, db *gorm.DB, cfg config.Config, user models.User) {
	t.Helper()
	r := newDueReminder(t, db, user, "m")
	require.NoError(t, db.Exec("DELETE FROM notification_deliveries WHERE reminder_id = ?", r.ID).Error)
	_ = ntfyNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{r})
}

func stateRow(t *testing.T, db *gorm.DB, userID uint, ch models.NotificationChannel, tg ChannelTarget) *models.NotificationChannelState {
	t.Helper()
	st, err := loadChannelState(db, userID, ch, tg)
	require.NoError(t, err)
	return st
}

func TestChannelHealth_FailuresCountAndSuccessResets(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, map[string]int{"/": 401})
	user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	cfg := config.Config{}

	for i := 1; i <= 2; i++ {
		ntfyRun(t, db, cfg, user)
	}
	st := stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{})
	require.NotNil(t, st)
	assert.Equal(t, 2, st.ConsecutiveFailures)
	assert.Equal(t, FailureReasonAuthRejected, st.LastFailureReason)
	assert.Equal(t, 401, st.LastFailureStatus)
	assert.Nil(t, st.LastSuccessAt)
	assert.Equal(t, ChannelStateOK, channelStateOf(cfg, st), "a couple of failures is a blip, not a failing channel")

	ntfyRun(t, db, cfg, user)
	st = stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{})
	assert.Equal(t, ChannelStateFailing, channelStateOf(cfg, st))

	// The endpoint recovers: success resets the count and stamps last success.
	fake.mu.Lock()
	fake.statuses["/"] = 200
	fake.mu.Unlock()
	ntfyRun(t, db, cfg, user)
	st = stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{})
	assert.Zero(t, st.ConsecutiveFailures)
	require.NotNil(t, st.LastSuccessAt)
	assert.NotNil(t, st.LastFailureAt, "the last failure stays on record")
	assert.Equal(t, ChannelStateOK, channelStateOf(cfg, st))
}

func TestChannelHealth_OneRunCountsOnceHoweverManyReminders(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, map[string]int{"/": 500})
	user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	var rs []models.Reminder
	for i := 0; i < 5; i++ {
		rs = append(rs, newDueReminder(t, db, user, "m"))
	}
	_ = ntfyNotificationSender{}.Send(context.Background(), db, config.Config{}, user, rs)
	st := stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{})
	require.NotNil(t, st)
	assert.Equal(t, 1, st.ConsecutiveFailures)
}

func TestChannelHealth_AutoDisableBehindFlag(t *testing.T) {
	for _, flag := range []bool{false, true} {
		t.Run(fmt.Sprintf("flag=%v", flag), func(t *testing.T) {
			db := healthTestDB(t)
			fake := newFakeChannelServer(t, map[string]int{"/": 503})
			user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
			cfg := config.Config{NotificationAutoDisable: flag}

			for i := 0; i < NotificationAutoDisableThreshold-1; i++ {
				ntfyRun(t, db, cfg, user)
			}
			assert.True(t, ntfyNotificationSender{}.Enabled(db, cfg, user), "below the threshold the channel is still used")
			ntfyRun(t, db, cfg, user)

			st := stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{})
			require.NotNil(t, st)
			assert.Equal(t, NotificationAutoDisableThreshold, st.ConsecutiveFailures)
			if flag {
				require.NotNil(t, st.DisabledAt)
				assert.Equal(t, ChannelStateDisabled, channelStateOf(cfg, st))
				assert.False(t, ntfyNotificationSender{}.Enabled(db, cfg, user), "a disabled channel stops being used")
				hits := fake.count()
				ntfyRun(t, db, cfg, user) // Send itself is only reached via Enabled in SendReminders
				assert.Greater(t, fake.count(), hits)
				// Turning the flag off resumes the channel.
				assert.True(t, ntfyNotificationSender{}.Enabled(db, config.Config{}, user))
			} else {
				assert.Nil(t, st.DisabledAt, "with the flag off nothing is ever disabled")
				assert.Equal(t, ChannelStateFailing, channelStateOf(cfg, st))
				assert.True(t, ntfyNotificationSender{}.Enabled(db, cfg, user))
			}
		})
	}
}

func TestChannelHealth_SendRemindersSkipsDisabledChannel(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	newDueReminder(t, db, user, "m")
	now := Now()
	require.NoError(t, db.Create(&models.NotificationChannelState{
		UserID: user.ID, Channel: "ntfy", ConsecutiveFailures: 10, DisabledAt: &now, LastFailureReason: FailureReasonUnreachable,
	}).Error)

	orig := sendReminderEmailFn
	sendReminderEmailFn = func(context.Context, models.User, []models.Reminder, config.Config, *gorm.DB) error { return nil }
	defer func() { sendReminderEmailFn = orig }()

	sendRemindersT(t, db, config.Config{NotificationAutoDisable: true, ReminderTime: "12:00"})
	assert.Zero(t, fake.count(), "a disabled channel must not be dispatched")
	sendRemindersT(t, db, config.Config{ReminderTime: "12:00"})
	assert.Equal(t, 1, fake.count(), "with the flag off the channel is used again")
}

func TestChannelHealth_ConcurrentFirstFailuresBothCount(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, false, "", "")
	// A fresh target: no health row exists yet, so both calls take the
	// "no row -> insert" path. With a load/modify/Save and no transaction the
	// second insert loses to idx_notification_channel_health_target (issue #3416).
	tg := ChannelTarget{TargetKindWeb, 42}
	boom := errors.New("unexpected status 503 from notification endpoint")

	// Deterministically interleave the two read-modify-write attempts: neither
	// goroutine may save until both have read the (empty) health row. Without a
	// transaction or upsert both then INSERT and the second loses to the unique
	// target index.
	bothRead := make(chan struct{})
	var readMu sync.Mutex
	reads := 0
	db.Callback().Query().After("gorm:query").Register("test:wait_both_health_reads", func(tx *gorm.DB) {
		if tx.Statement.Schema == nil || tx.Statement.Schema.Table != "notification_channel_health" {
			return
		}
		readMu.Lock()
		reads++
		if reads == 2 {
			close(bothRead)
		}
		readMu.Unlock()
		select {
		case <-bothRead:
		case <-time.After(5 * time.Second):
		}
	})
	t.Cleanup(func() { db.Callback().Query().Remove("test:wait_both_health_reads") })

	start := make(chan struct{})
	var wg, ready sync.WaitGroup
	ready.Add(2)
	for i := 0; i < 2; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			ready.Done()
			<-start
			recordChannelOutcome(context.Background(), db, config.Config{}, user, models.ChannelPush, tg, boom)
		}()
	}
	ready.Wait()
	close(start)
	wg.Wait()
	db.Callback().Query().Remove("test:wait_both_health_reads")

	var rows []models.NotificationChannelState
	require.NoError(t, db.Where("user_id = ? AND channel = ? AND device_kind = ? AND device_id = ?",
		user.ID, string(models.ChannelPush), tg.Kind, tg.ID).Find(&rows).Error)
	require.Len(t, rows, 1, "the unique target index allows exactly one row")
	assert.Equal(t, 2, rows[0].ConsecutiveFailures, "both failures must be counted")
	assert.Equal(t, FailureReasonProviderUnavailable, rows[0].LastFailureReason)
	assert.Equal(t, 503, rows[0].LastFailureStatus)
	require.NotNil(t, rows[0].LastFailureAt)
}

func TestChannelHealth_EmailNeverDisabledWhenOnlyChannel(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, false, "", "")
	cfg := config.Config{NotificationAutoDisable: true, UseResend: true, ResendAPIKey: "k", ResendFromEmail: "a@b.c"}
	boom := errors.New("unexpected status 500 from resend")

	for i := 0; i < NotificationAutoDisableThreshold+2; i++ {
		recordChannelOutcome(context.Background(), db, cfg, user, models.ChannelEmail, ChannelTarget{}, boom)
	}
	st := stateRow(t, db, user.ID, models.ChannelEmail, ChannelTarget{})
	assert.Nil(t, st.DisabledAt, "the only channel is kept and warned about instead")
	h, err := GetUserNotificationHealth(db, cfg, user)
	require.NoError(t, err)
	require.Len(t, h.Channels, 1)
	assert.Equal(t, "email", h.Channels[0].Channel)
	assert.Equal(t, ChannelStateFailing, h.Channels[0].State)
	assert.True(t, h.Channels[0].OnlyEnabledChannel)
}

func TestChannelHealth_EmailDisabledWhenAnotherChannelIsUsable(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	cfg := config.Config{NotificationAutoDisable: true, UseResend: true, ResendAPIKey: "k", ResendFromEmail: "a@b.c"}
	boom := errors.New("unexpected status 500 from resend")
	for i := 0; i < NotificationAutoDisableThreshold; i++ {
		recordChannelOutcome(context.Background(), db, cfg, user, models.ChannelEmail, ChannelTarget{}, boom)
	}
	st := stateRow(t, db, user.ID, models.ChannelEmail, ChannelTarget{})
	require.NotNil(t, st.DisabledAt)
	assert.False(t, emailNotificationSender{}.Enabled(db, cfg, user))

	// Once ntfy is also disabled, email is the only thing left: re-enabling it
	// is possible, and a fresh failure streak is again never disabled.
	h, err := GetUserNotificationHealth(db, cfg, user)
	require.NoError(t, err)
	byCh := map[string]UserChannelHealth{}
	for _, c := range h.Channels {
		byCh[c.Channel] = c
	}
	assert.Equal(t, ChannelStateDisabled, byCh["email"].State)
	assert.False(t, byCh["email"].OnlyEnabledChannel)
	assert.NotNil(t, byCh["email"].DisabledAt)
	assert.Equal(t, FailureReasonProviderUnavailable, byCh["email"].Reason)
	assert.EqualValues(t, 500, byCh["email"].ReasonParams["status"])
}

func TestChannelHealth_PushPerDevice(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, map[string]int{"/bad": 500})
	user := newNotificationUser(t, db, false, false, true, "", "")
	good := models.PushSubscription{UserID: user.ID, DeviceLabel: "Laptop", Endpoint: fake.URL() + "/good",
		P256dh: webPushP256dh(), Auth: webPushAuth()}
	bad := good
	bad.DeviceLabel, bad.Endpoint = "Old tablet", fake.URL()+"/bad"
	require.NoError(t, db.Create(&good).Error)
	require.NoError(t, db.Create(&bad).Error)
	cfg := config.Config{NotificationAutoDisable: true}

	for i := 0; i < NotificationAutoDisableThreshold; i++ {
		r := newDueReminder(t, db, user, "m")
		_ = pushNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{r})
	}
	goodSt := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindWeb, good.ID})
	badSt := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindWeb, bad.ID})
	require.NotNil(t, goodSt)
	assert.Zero(t, goodSt.ConsecutiveFailures)
	require.NotNil(t, badSt)
	require.NotNil(t, badSt.DisabledAt, "only the failing device is disabled")

	hits := fake.count()
	r := newDueReminder(t, db, user, "m")
	require.NoError(t, pushNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{r}))
	assert.Equal(t, hits+1, fake.count(), "the disabled device is skipped, the healthy one still receives")

	h, err := GetUserNotificationHealth(db, cfg, user)
	require.NoError(t, err)
	require.Len(t, h.Channels, 1)
	push := h.Channels[0]
	assert.Equal(t, ChannelStateFailing, push.State, "one healthy device keeps the channel from being fully disabled")
	require.Len(t, push.Devices, 2)
	assert.Equal(t, "Laptop", push.Devices[0].Label)
	assert.Equal(t, ChannelStateOK, push.Devices[0].State)
	assert.Equal(t, ChannelStateDisabled, push.Devices[1].State)

	// Removing the device drops its health row with it.
	require.NoError(t, DeletePushSubscription(db, user.ID, bad.ID))
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindWeb, bad.ID}))
}

func TestChannelHealth_PushAllDevicesDisabled(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	sub := models.PushSubscription{UserID: user.ID, Endpoint: "https://127.0.0.1:1/x", P256dh: webPushP256dh(), Auth: webPushAuth()}
	require.NoError(t, db.Create(&sub).Error)
	cfg := config.Config{NotificationAutoDisable: true}
	now := Now()
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "push", TargetKind: "web", TargetID: sub.ID,
		ConsecutiveFailures: 10, DisabledAt: &now, LastFailureAt: &now, LastFailureReason: FailureReasonUnreachable}).Error)
	h, err := GetUserNotificationHealth(db, cfg, user)
	require.NoError(t, err)
	assert.Equal(t, ChannelStateDisabled, h.Channels[0].State)
	assert.Equal(t, FailureReasonUnreachable, h.Channels[0].Reason)
	assert.NotNil(t, h.Channels[0].DisabledAt)

	// Flag off: the same row reads as failing, not disabled.
	h, err = GetUserNotificationHealth(db, config.Config{}, user)
	require.NoError(t, err)
	assert.Equal(t, ChannelStateFailing, h.Channels[0].State)
	assert.Nil(t, h.Channels[0].DisabledAt)
	assert.False(t, h.AutoDisableEnabled)
	assert.Equal(t, EmailBounceHandlingUnavailable, h.EmailBounceHandling)
}

func TestChannelHealth_StaleDeviceHealthRowRemoved(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, map[string]int{"/push": 410})
	user := newNotificationUser(t, db, false, false, true, "", "")
	sub := models.PushSubscription{UserID: user.ID, Endpoint: fake.URL() + "/push",
		P256dh: webPushP256dh(), Auth: webPushAuth()}
	require.NoError(t, db.Create(&sub).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "push", TargetKind: "web", TargetID: sub.ID, ConsecutiveFailures: 1}).Error)
	r := newDueReminder(t, db, user, "m")
	require.NoError(t, pushNotificationSender{}.Send(context.Background(), db, config.Config{}, user, []models.Reminder{r}))
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID}))
}

func TestChannelHealth_EmailSuccessOnlyWhenSomethingWasSent(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, false, "", "")
	cfg := config.Config{UseResend: true, ResendAPIKey: "k", ResendFromEmail: "a@b.c"}
	orig := sendReminderEmailFn
	defer func() { sendReminderEmailFn = orig }()

	var sendErr error
	sendReminderEmailFn = func(context.Context, models.User, []models.Reminder, config.Config, *gorm.DB) error { return sendErr }

	r := newDueReminder(t, db, user, "m") // ByMail true
	require.NoError(t, emailNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{r}))
	st := stateRow(t, db, user.ID, models.ChannelEmail, ChannelTarget{})
	require.NotNil(t, st)
	assert.NotNil(t, st.LastSuccessAt)

	sendErr = errors.New("unexpected status 422 from resend")
	r2 := newDueReminder(t, db, user, "m2")
	require.Error(t, emailNotificationSender{}.Send(context.Background(), db, cfg, user, []models.Reminder{r2}))
	st = stateRow(t, db, user.ID, models.ChannelEmail, ChannelTarget{})
	assert.Equal(t, 1, st.ConsecutiveFailures)
	assert.Equal(t, FailureReasonRequestRejected, st.LastFailureReason)

	// A digest with no eligible reminder neither resets nor counts.
	sendErr = nil
	require.NoError(t, emailNotificationSender{}.Send(context.Background(), db, cfg, user, nil))
	st = stateRow(t, db, user.ID, models.ChannelEmail, ChannelTarget{})
	assert.Equal(t, 1, st.ConsecutiveFailures)
}

func TestChannelHealth_CrossUserIsolation(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, map[string]int{"/": 500})
	alice := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	bob := models.User{Username: "bob-health", Password: "password123", Email: "bob@example.com", Language: "en"}
	require.NoError(t, db.Create(&bob).Error)
	require.NoError(t, db.Create(&models.NotificationConfig{UserID: bob.ID, NtfyURL: fake.URL(), NtfyTopic: "bob"}).Error)

	for i := 0; i < 4; i++ {
		ntfyRun(t, db, config.Config{}, alice)
	}
	hb, err := GetUserNotificationHealth(db, config.Config{}, bob)
	require.NoError(t, err)
	require.Len(t, hb.Channels, 1)
	assert.Equal(t, "ntfy", hb.Channels[0].Channel)
	assert.Zero(t, hb.Channels[0].ConsecutiveFailures, "alice's failures are invisible to bob")
	assert.Nil(t, stateRow(t, db, bob.ID, models.ChannelNtfy, ChannelTarget{}))
	ha, err := GetUserNotificationHealth(db, config.Config{}, alice)
	require.NoError(t, err)
	assert.Equal(t, 4, ha.Channels[0].ConsecutiveFailures)
}

func TestChannelHealth_ViewListsOnlySetUpChannelsAndNoSecrets(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, false, "", "")
	h, err := GetUserNotificationHealth(db, config.Config{}, user)
	require.NoError(t, err)
	assert.NotNil(t, h.Channels, "the collection is never null")
	assert.Empty(t, h.Channels)
	assert.Equal(t, NotificationFailingThreshold, h.FailingThreshold)
	assert.Equal(t, NotificationAutoDisableThreshold, h.DisableThreshold)

	require.NoError(t, db.Create(&models.NotificationConfig{UserID: user.ID, NtfyURL: "https://ntfy.example", NtfyTopic: "secret-topic"}).Error)
	h, err = GetUserNotificationHealth(db, config.Config{}, user)
	require.NoError(t, err)
	require.Len(t, h.Channels, 1)
	assert.False(t, h.Channels[0].Enabled, "configured but the toggle is off")
	assert.Equal(t, ChannelStateOK, h.Channels[0].State)
}

func TestReenable_NtfyClearsStateAndSendsTest(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	now := Now()
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "ntfy", ConsecutiveFailures: 10, DisabledAt: &now, LastFailureReason: "unreachable"}).Error)
	cfg := config.Config{NotificationAutoDisable: true}

	testErr, err := ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelNtfy, ChannelTarget{})
	require.NoError(t, err)
	require.NoError(t, testErr)
	assert.Equal(t, 1, fake.count(), "a test notification was sent")
	st := stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{})
	require.NotNil(t, st)
	assert.Zero(t, st.ConsecutiveFailures)
	assert.Nil(t, st.DisabledAt)
	assert.NotNil(t, st.LastSuccessAt)
	assert.True(t, ntfyNotificationSender{}.Enabled(db, cfg, user))
}

func TestReenable_FailingTestStartsFreshCount(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, map[string]int{"/": 401})
	user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	now := Now()
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "ntfy", ConsecutiveFailures: 10, DisabledAt: &now}).Error)

	testErr, err := ReenableNotificationChannel(context.Background(), db, config.Config{NotificationAutoDisable: true}, user, models.ChannelNtfy, ChannelTarget{})
	require.NoError(t, err)
	require.Error(t, testErr)
	st := stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{})
	assert.Equal(t, 1, st.ConsecutiveFailures)
	assert.Nil(t, st.DisabledAt)
	assert.Equal(t, FailureReasonAuthRejected, st.LastFailureReason)
}

func TestReenable_Gotify(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, false, true, false, "", fake.URL())
	cfg := config.Config{JWTSecretKey: "test-jwt-secret-that-is-long-enough"}
	testErr, err := ReenableNotificationChannel(context.Background(), db, cfg, user, models.ChannelGotify, ChannelTarget{})
	require.NoError(t, err)
	require.NoError(t, testErr)
	assert.Equal(t, 1, fake.count())
}

func TestReenable_Email(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, false, "", "")

	// Not configured on the server: the test fails visibly instead of passing silently.
	testErr, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelEmail, ChannelTarget{})
	require.NoError(t, err)
	require.Error(t, testErr)
	st := stateRow(t, db, user.ID, models.ChannelEmail, ChannelTarget{})
	assert.Equal(t, FailureReasonNotConfigured, st.LastFailureReason)
}

func TestReenable_PushDevice(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, false, false, true, "", "")
	sub := models.PushSubscription{UserID: user.ID, Endpoint: fake.URL() + "/p",
		P256dh: webPushP256dh(), Auth: webPushAuth()}
	require.NoError(t, db.Create(&sub).Error)
	now := Now()
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: user.ID, Channel: "push", TargetKind: "web", TargetID: sub.ID, ConsecutiveFailures: 10, DisabledAt: &now}).Error)

	testErr, err := ReenableNotificationChannel(context.Background(), db, config.Config{NotificationAutoDisable: true}, user, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID})
	require.NoError(t, err)
	require.NoError(t, testErr)
	assert.Equal(t, 1, fake.count())
	st := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID})
	assert.Nil(t, st.DisabledAt)
	assert.Zero(t, st.ConsecutiveFailures)

	// Whole-channel re-enable clears and tests every device.
	require.NoError(t, db.Model(st).Updates(map[string]any{"consecutive_failures": 5}).Error)
	testErr, err = ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{})
	require.NoError(t, err)
	require.NoError(t, testErr)
	assert.Equal(t, 2, fake.count())
	assert.Zero(t, stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID}).ConsecutiveFailures)
}

func TestReenable_PushNoDevices(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	testErr, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{})
	require.NoError(t, err)
	require.EqualError(t, testErr, "no push devices registered")
}

func TestReenable_PushStaleDeviceReportsFailure(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, map[string]int{"/p": 410})
	user := newNotificationUser(t, db, false, false, true, "", "")
	sub := models.PushSubscription{UserID: user.ID, Endpoint: fake.URL() + "/p",
		P256dh: webPushP256dh(), Auth: webPushAuth()}
	require.NoError(t, db.Create(&sub).Error)
	testErr, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID})
	require.NoError(t, err)
	require.Error(t, testErr)
	st := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID})
	assert.Equal(t, FailureReasonEndpointNotFound, st.LastFailureReason)
}

func TestReenable_FCMDevice(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, true, "", "")
	dev := models.DeviceRegistration{UserID: user.ID, Token: "tok", Client: "fcm", DeviceLabel: "Pixel"}
	require.NoError(t, db.Create(&dev).Error)
	// No FCM service account on this server: the test fails visibly.
	testErr, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.ChannelPush, ChannelTarget{TargetKindFCM, dev.ID})
	require.NoError(t, err)
	require.Error(t, testErr)
	st := stateRow(t, db, user.ID, models.ChannelPush, ChannelTarget{TargetKindFCM, dev.ID})
	assert.Equal(t, FailureReasonNotConfigured, st.LastFailureReason)
	h, err := GetUserNotificationHealth(db, config.Config{}, user)
	require.NoError(t, err)
	require.Len(t, h.Channels[0].Devices, 1)
	assert.Equal(t, "fcm", h.Channels[0].Devices[0].Kind)
	assert.Equal(t, "Pixel", h.Channels[0].Devices[0].Label)
}

func TestReenable_ForeignOrMissingDeviceRejected(t *testing.T) {
	db := healthTestDB(t)
	owner := newNotificationUser(t, db, false, false, true, "", "")
	sub := models.PushSubscription{UserID: owner.ID, Endpoint: "https://127.0.0.1:1/x", P256dh: webPushP256dh(), Auth: webPushAuth()}
	require.NoError(t, db.Create(&sub).Error)
	dev := models.DeviceRegistration{UserID: owner.ID, Token: "tok", Client: "fcm"}
	require.NoError(t, db.Create(&dev).Error)
	other := models.User{Username: "other-health", Password: "password123", Email: "o@example.com", Language: "en"}
	require.NoError(t, db.Create(&other).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: owner.ID, Channel: "push", TargetKind: "web", TargetID: sub.ID, ConsecutiveFailures: 4}).Error)

	for _, tg := range []ChannelTarget{{TargetKindWeb, sub.ID}, {TargetKindFCM, dev.ID}, {TargetKindWeb, 9999}, {TargetKindFCM, 9999}} {
		_, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, other, models.ChannelPush, tg)
		assert.ErrorIs(t, err, ErrChannelTargetNotFound, "%+v", tg)
	}
	assert.Equal(t, 4, stateRow(t, db, owner.ID, models.ChannelPush, ChannelTarget{TargetKindWeb, sub.ID}).ConsecutiveFailures, "the owner's state is untouched")
}

func TestReenable_UnsupportedChannel(t *testing.T) {
	db := healthTestDB(t)
	user := newNotificationUser(t, db, false, false, false, "", "")
	_, err := ReenableNotificationChannel(context.Background(), db, config.Config{}, user, models.NotificationChannel("sms"), ChannelTarget{})
	require.Error(t, err)
}

func TestDeleteNotificationChannelStates(t *testing.T) {
	db := healthTestDB(t)
	a := newNotificationUser(t, db, false, false, false, "", "")
	b := models.User{Username: "b-health", Password: "password123", Email: "b@example.com", Language: "en"}
	require.NoError(t, db.Create(&b).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: a.ID, Channel: "ntfy"}).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: b.ID, Channel: "ntfy"}).Error)
	require.NoError(t, DeleteNotificationChannelStates(db, a.ID))
	assert.Nil(t, stateRow(t, db, a.ID, models.ChannelNtfy, ChannelTarget{}))
	assert.NotNil(t, stateRow(t, db, b.ID, models.ChannelNtfy, ChannelTarget{}))
}

func TestCreateDeviceRegistration_ReassignDropsPreviousOwnersHealth(t *testing.T) {
	db := healthTestDB(t)
	a := newNotificationUser(t, db, false, false, true, "", "")
	b := models.User{Username: "b2-health", Password: "password123", Email: "b2@example.com", Language: "en"}
	require.NoError(t, db.Create(&b).Error)
	dev, err := CreateDeviceRegistration(db, a.ID, models.DeviceRegistrationInput{Token: "t1", Client: "fcm"})
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: a.ID, Channel: "push", TargetKind: "fcm", TargetID: dev.ID, ConsecutiveFailures: 7}).Error)
	_, err = CreateDeviceRegistration(db, b.ID, models.DeviceRegistrationInput{Token: "t1", Client: "fcm"})
	require.NoError(t, err)
	assert.Nil(t, stateRow(t, db, a.ID, models.ChannelPush, ChannelTarget{TargetKindFCM, dev.ID}))
}

func TestHealthRowHoldsNoSecrets(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, map[string]int{"/": 500})
	user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	ntfyRun(t, db, config.Config{}, user)
	var raw []map[string]any
	require.NoError(t, db.Raw("SELECT * FROM notification_channel_health").Scan(&raw).Error)
	require.Len(t, raw, 1)
	for k, v := range raw[0] {
		assert.NotContains(t, fmt.Sprint(v), fake.URL(), "column %s", k)
		assert.NotContains(t, fmt.Sprint(v), "my-topic", "column %s", k)
	}
}

// --- Issue #3411: saving a fixed config clears auto-disable -----------------

const healthTestJWTSecret = "test-jwt-secret-that-is-long-enough"

func disableChannelForTest(t *testing.T, db *gorm.DB, userID uint, ch models.NotificationChannel) {
	t.Helper()
	now := Now()
	require.NoError(t, db.Create(&models.NotificationChannelState{
		UserID: userID, Channel: string(ch), ConsecutiveFailures: NotificationAutoDisableThreshold, DisabledAt: &now,
	}).Error)
}

// saveInput builds a config input that repeats the stored config unchanged
// (the web form re-sends the URLs and topic on every save; the tokens are
// write-only, so an empty token means "keep").
func saveInput(ntfyURL, topic, gotifyURL string) models.NotificationConfigInput {
	return models.NotificationConfigInput{NtfyURL: ntfyURL, NtfyTopic: topic, GotifyURL: gotifyURL}
}

func TestSaveNotificationConfig_ChangedNtfyDestinationClearsAutoDisable(t *testing.T) {
	cfg := config.Config{NotificationAutoDisable: true}
	for _, tc := range []struct {
		name   string
		mutate func(in *models.NotificationConfigInput)
	}{
		{"topic", func(in *models.NotificationConfigInput) { in.NtfyTopic = "new-topic" }},
		{"url", func(in *models.NotificationConfigInput) { in.NtfyURL = "https://ntfy.example.org" }},
		{"new token", func(in *models.NotificationConfigInput) { in.NtfyToken = "tk_new" }},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db := healthTestDB(t)
			fake := newFakeChannelServer(t, nil)
			user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
			disableChannelForTest(t, db, user.ID, models.ChannelNtfy)
			require.False(t, ntfyNotificationSender{}.Enabled(db, cfg, user), "precondition: auto-disabled")

			in := saveInput(fake.URL(), "my-topic", "")
			tc.mutate(&in)
			_, err := SaveNotificationConfig(db, healthTestJWTSecret, user.ID, in)
			require.NoError(t, err)

			assert.Nil(t, stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{}), "the health row is deleted: no data yet for a new destination")
			assert.True(t, ntfyNotificationSender{}.Enabled(db, cfg, user), "the next run attempts a send again")
		})
	}
}

func TestSaveNotificationConfig_ClearingTheNtfyTokenClearsAutoDisable(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	enc, err := EncryptCredential(healthTestJWTSecret, "old-token")
	require.NoError(t, err)
	require.NoError(t, db.Model(&models.NotificationConfig{}).Where("user_id = ?", user.ID).Update("ntfy_token_encrypted", enc).Error)
	disableChannelForTest(t, db, user.ID, models.ChannelNtfy)

	in := saveInput(fake.URL(), "my-topic", "")
	in.ClearNtfyToken = true
	_, err = SaveNotificationConfig(db, healthTestJWTSecret, user.ID, in)
	require.NoError(t, err)
	assert.Nil(t, stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{}))
}

func TestSaveNotificationConfig_UnchangedNtfyKeepsAutoDisable(t *testing.T) {
	cfg := config.Config{NotificationAutoDisable: true}
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	disableChannelForTest(t, db, user.ID, models.ChannelNtfy)

	_, err := SaveNotificationConfig(db, healthTestJWTSecret, user.ID, saveInput(fake.URL(), "my-topic", ""))
	require.NoError(t, err)

	st := stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{})
	require.NotNil(t, st, "re-saving the same destination is not a fix")
	assert.NotNil(t, st.DisabledAt)
	assert.False(t, ntfyNotificationSender{}.Enabled(db, cfg, user))
}

func TestSaveNotificationConfig_ChangedGotifyClearsAutoDisable(t *testing.T) {
	cfg := config.Config{NotificationAutoDisable: true}
	for _, tc := range []struct {
		name   string
		mutate func(in *models.NotificationConfigInput)
	}{
		// Same origin, new path: a cross-origin move that keeps the stored token is refused
		// outright (GHSA-vc54-fx27-hrjw), so it never reaches the clear-auto-disable path.
		{"url", func(in *models.NotificationConfigInput) { in.GotifyURL += "/moved" }},
		{"token", func(in *models.NotificationConfigInput) { in.GotifyToken = "new-gotify-token" }},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db := healthTestDB(t)
			fake := newFakeChannelServer(t, nil)
			user := newNotificationUser(t, db, false, true, false, "", fake.URL())
			disableChannelForTest(t, db, user.ID, models.ChannelGotify)
			require.False(t, gotifyNotificationSender{}.Enabled(db, cfg, user), "precondition: auto-disabled")

			in := saveInput("", "", fake.URL())
			tc.mutate(&in)
			_, err := SaveNotificationConfig(db, healthTestJWTSecret, user.ID, in)
			require.NoError(t, err)

			assert.Nil(t, stateRow(t, db, user.ID, models.ChannelGotify, ChannelTarget{}))
			assert.True(t, gotifyNotificationSender{}.Enabled(db, cfg, user))
		})
	}
}

func TestSaveNotificationConfig_UnchangedGotifyKeepsAutoDisable(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, false, true, false, "", fake.URL())
	disableChannelForTest(t, db, user.ID, models.ChannelGotify)

	_, err := SaveNotificationConfig(db, healthTestJWTSecret, user.ID, saveInput("", "", fake.URL()))
	require.NoError(t, err)
	assert.NotNil(t, stateRow(t, db, user.ID, models.ChannelGotify, ChannelTarget{}))
}

func TestSaveNotificationConfig_ToggleOnlyKeepsHealthRows(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	user := newNotificationUser(t, db, true, true, false, fake.URL(), fake.URL())
	disableChannelForTest(t, db, user.ID, models.ChannelNtfy)
	disableChannelForTest(t, db, user.ID, models.ChannelGotify)

	off := false
	in := saveInput(fake.URL(), "my-topic", fake.URL())
	in.NotifyNtfy, in.NotifyGotify = &off, &off
	_, err := SaveNotificationConfig(db, healthTestJWTSecret, user.ID, in)
	require.NoError(t, err)

	assert.NotNil(t, stateRow(t, db, user.ID, models.ChannelNtfy, ChannelTarget{}), "a toggle alone must not clear health")
	assert.NotNil(t, stateRow(t, db, user.ID, models.ChannelGotify, ChannelTarget{}))
}

func TestSaveNotificationConfig_OtherUsersHealthUntouched(t *testing.T) {
	db := healthTestDB(t)
	fake := newFakeChannelServer(t, nil)
	owner := newNotificationUser(t, db, true, false, false, fake.URL(), "")
	other := models.User{Username: "other-health", Password: "password123", Email: "other-health@example.com", Language: "en"}
	require.NoError(t, db.Create(&other).Error)
	disableChannelForTest(t, db, owner.ID, models.ChannelNtfy)
	disableChannelForTest(t, db, other.ID, models.ChannelNtfy)

	in := saveInput(fake.URL(), "changed", "")
	_, err := SaveNotificationConfig(db, healthTestJWTSecret, owner.ID, in)
	require.NoError(t, err)

	assert.Nil(t, stateRow(t, db, owner.ID, models.ChannelNtfy, ChannelTarget{}))
	assert.NotNil(t, stateRow(t, db, other.ID, models.ChannelNtfy, ChannelTarget{}), "another user's health row is never touched")
}

// A health-row delete that fails must fail the save loudly rather than leave a
// fixed channel silently disabled while the form says "saved".
func TestSaveNotificationConfig_HealthDeleteFailureIsReturned(t *testing.T) {
	for _, tc := range []struct {
		name string
		in   func(url string) models.NotificationConfigInput
	}{
		{"ntfy", func(url string) models.NotificationConfigInput { return saveInput(url, "other-topic", "") }},
		{"gotify", func(url string) models.NotificationConfigInput { return saveInput(url, "my-topic", url+"/changed") }},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db := healthTestDB(t)
			fake := newFakeChannelServer(t, nil)
			user := newNotificationUser(t, db, true, true, false, fake.URL(), fake.URL())
			dbtest.HideTable(t, db, "notification_channel_health")
			_, err := SaveNotificationConfig(db, healthTestJWTSecret, user.ID, tc.in(fake.URL()))
			require.Error(t, err)
		})
	}
}
