package controllers

import (
	"bytes"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func healthRouterUser(t *testing.T, db *gorm.DB, router *gin.Engine) uint {
	t.Helper()
	var u models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&u).Error)
	router.GET("/notifications/health", GetUserNotificationHealth)
	router.POST("/notifications/health/reenable", ReenableNotificationChannel)
	return u.ID
}

func doHealthJSON(router *gin.Engine, method, path, body string) *httptest.ResponseRecorder {
	req, _ := http.NewRequest(method, path, bytes.NewBufferString(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

func TestUserNotificationHealth_EmptyIsNonNullCollections(t *testing.T) {
	db, router := setupRouter(t)
	healthRouterUser(t, db, router)
	w := doHealthJSON(router, "GET", "/notifications/health", "")
	require.Equal(t, http.StatusOK, w.Code)
	var raw map[string]json.RawMessage
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))
	assert.JSONEq(t, `[]`, string(raw["channels"]), "a required collection must serialise as [], never null")
	assert.JSONEq(t, `false`, string(raw["auto_disable_enabled"]), "auto-disable ships off")
	assert.JSONEq(t, `"unavailable"`, string(raw["email_bounce_handling"]))
	assert.JSONEq(t, `3`, string(raw["failing_threshold"]))
	assert.JSONEq(t, `10`, string(raw["disable_threshold"]))
}

func TestUserNotificationHealth_ReportsOwnChannelsOnly(t *testing.T) {
	db, router := setupRouter(t)
	uid := healthRouterUser(t, db, router)
	other := models.User{Username: "other-h", Password: "password123", Email: "o@example.com"}
	require.NoError(t, db.Create(&other).Error)
	require.NoError(t, db.Create(&models.NotificationConfig{UserID: uid, NtfyURL: "https://ntfy.example", NtfyTopic: "private-topic"}).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: uid, Channel: "ntfy", ConsecutiveFailures: 4, LastFailureReason: "auth_rejected", LastFailureStatus: 401}).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: other.ID, Channel: "gotify", ConsecutiveFailures: 9, LastFailureReason: "unreachable"}).Error)
	sub := models.PushSubscription{UserID: other.ID, Endpoint: "https://push.example/secret-endpoint", P256dh: webPushP256dh(), Auth: webPushAuth(), DeviceLabel: "Their phone"}
	require.NoError(t, db.Create(&sub).Error)

	w := doHealthJSON(router, "GET", "/notifications/health", "")
	require.Equal(t, http.StatusOK, w.Code)
	body := w.Body.String()
	var resp struct {
		Channels []struct {
			Channel             string         `json:"channel"`
			State               string         `json:"state"`
			ConsecutiveFailures int            `json:"consecutive_failures"`
			Reason              string         `json:"reason"`
			ReasonParams        map[string]any `json:"reason_params"`
			Devices             []any          `json:"devices"`
		} `json:"channels"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.Channels, 1, "the other user's gotify and push rows are invisible")
	c := resp.Channels[0]
	assert.Equal(t, "ntfy", c.Channel)
	assert.Equal(t, "failing", c.State)
	assert.Equal(t, 4, c.ConsecutiveFailures)
	assert.Equal(t, "auth_rejected", c.Reason)
	assert.EqualValues(t, 401, c.ReasonParams["status"])
	assert.NotNil(t, c.Devices)

	for _, secret := range []string{"private-topic", "ntfy.example", "secret-endpoint", "Their phone"} {
		assert.NotContains(t, body, secret, "the health payload carries no topic, URL, endpoint or foreign label")
	}
}

func TestUserNotificationHealth_ReenableValidation(t *testing.T) {
	db, router := setupRouter(t)
	healthRouterUser(t, db, router)
	for name, body := range map[string]string{
		"not json":            `nope`,
		"unknown channel":     `{"channel":"sms"}`,
		"missing channel":     `{}`,
		"kind without id":     `{"channel":"push","target_kind":"web"}`,
		"id without kind":     `{"channel":"push","target_id":3}`,
		"target on non-push":  `{"channel":"ntfy","target_kind":"web","target_id":1}`,
		"unknown target kind": `{"channel":"push","target_kind":"windows","target_id":1}`,
	} {
		t.Run(name, func(t *testing.T) {
			w := doHealthJSON(router, "POST", "/notifications/health/reenable", body)
			assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		})
	}
}

func TestUserNotificationHealth_ReenableSendsTestAndClears(t *testing.T) {
	db, router := setupRouter(t)
	uid := healthRouterUser(t, db, router)
	fake := newFakeNtfyServer(t)
	require.NoError(t, db.Model(&models.User{}).Where("id = ?", uid).Update("notify_ntfy", true).Error)
	require.NoError(t, db.Create(&models.NotificationConfig{UserID: uid, NtfyURL: fake.URL(), NtfyTopic: "t"}).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: uid, Channel: "ntfy", ConsecutiveFailures: 11}).Error)

	w := doHealthJSON(router, "POST", "/notifications/health/reenable", `{"channel":"ntfy"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var resp struct {
		OK     bool `json:"ok"`
		Health struct {
			Channels []struct {
				State               string `json:"state"`
				ConsecutiveFailures int    `json:"consecutive_failures"`
			} `json:"channels"`
		} `json:"health"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.True(t, resp.OK)
	assert.True(t, fake.wasHit(), "a test notification was sent")
	require.Len(t, resp.Health.Channels, 1)
	assert.Equal(t, "ok", resp.Health.Channels[0].State)
	assert.Zero(t, resp.Health.Channels[0].ConsecutiveFailures)
}

func TestUserNotificationHealth_ReenableFailedTestIsOKFalse(t *testing.T) {
	logtest.AllowWarnings(t, "the re-enable test is pointed at a channel that is not configured")
	db, router := setupRouter(t)
	healthRouterUser(t, db, router)
	w := doHealthJSON(router, "POST", "/notifications/health/reenable", `{"channel":"email"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var resp struct {
		OK           bool           `json:"ok"`
		Reason       string         `json:"reason"`
		ReasonParams map[string]any `json:"reason_params"`
		Error        *string        `json:"error"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.False(t, resp.OK)
	assert.Equal(t, "not_configured", resp.Reason)
	assert.Empty(t, resp.ReasonParams)
	assert.Nil(t, resp.Error, "the re-enable response carries a reason class, not a raw error string")
}

func TestUserNotificationHealth_ReenableReportsReasonAndKeepsRawErrorInLog(t *testing.T) {
	for _, tc := range []struct {
		name         string
		guarded      bool
		wantReason   string
		logMustMatch string
	}{
		{"unguarded dial failure is unreachable", false, "unreachable", "ntfy.invalid.example"},
		{"guarded unresolvable target is blocked_address", true, "blocked_address", "private or loopback address"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			logtest.AllowWarnings(t, "the re-enable test logs the raw failed test notification")
			db, baseRouter := setupRouter(t)
			uid := healthRouterUser(t, db, baseRouter)
			buf := captureTestLogger(t)

			require.NoError(t, db.Model(&models.User{}).Where("id = ?", uid).Update("notify_ntfy", true).Error)
			require.NoError(t, db.Create(&models.NotificationConfig{
				UserID: uid, NtfyURL: "https://ntfy.invalid.example/", NtfyTopic: "x",
			}).Error)

			cfg := config.Config{WebhookBlockPrivateURLs: tc.guarded}
			r := gin.New()
			r.Use(func(c *gin.Context) {
				c.Set("db", db)
				c.Set("userID", uid)
				c.Set("cfg", cfg)
				c.Next()
			})
			r.POST("/notifications/health/reenable", ReenableNotificationChannel)

			w := doHealthJSON(r, "POST", "/notifications/health/reenable", `{"channel":"ntfy"}`)
			require.Equal(t, http.StatusOK, w.Code, w.Body.String())
			var resp struct {
				OK           bool           `json:"ok"`
				Reason       string         `json:"reason"`
				ReasonParams map[string]any `json:"reason_params"`
				Error        *string        `json:"error"`
			}
			require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
			assert.False(t, resp.OK)
			assert.Equal(t, tc.wantReason, resp.Reason)
			assert.Nil(t, resp.Error)
			for _, leaked := range []string{"ntfy.invalid.example", "dial tcp", "no such host", "127.0.0.53"} {
				assert.NotContains(t, w.Body.String(), leaked,
					"the raw Go transport/resolver error must stay in the server log")
			}
			assert.Contains(t, buf.String(), tc.logMustMatch,
				"the raw failure diagnostic must still be logged server-side")
		})
	}
}

func TestUserNotificationHealth_ReenableForeignDeviceIs404(t *testing.T) {
	db, router := setupRouter(t)
	healthRouterUser(t, db, router)
	other := models.User{Username: "other-h2", Password: "password123", Email: "o2@example.com"}
	require.NoError(t, db.Create(&other).Error)
	sub := models.PushSubscription{UserID: other.ID, Endpoint: "https://push.example/x", P256dh: webPushP256dh(), Auth: webPushAuth()}
	require.NoError(t, db.Create(&sub).Error)
	dev := models.DeviceRegistration{UserID: other.ID, Token: "t", Client: "fcm"}
	require.NoError(t, db.Create(&dev).Error)
	apnsDev := models.DeviceRegistration{UserID: other.ID, Token: "a", Client: "apns"}
	require.NoError(t, db.Create(&apnsDev).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: other.ID, Channel: "push", TargetKind: "web", TargetID: sub.ID, ConsecutiveFailures: 6}).Error)

	for _, body := range []string{
		`{"channel":"push","target_kind":"web","target_id":` + itoa(sub.ID) + `}`,
		`{"channel":"push","target_kind":"fcm","target_id":` + itoa(dev.ID) + `}`,
		`{"channel":"push","target_kind":"apns","target_id":` + itoa(apnsDev.ID) + `}`,
		`{"channel":"push","target_kind":"web","target_id":9999}`,
	} {
		w := doHealthJSON(router, "POST", "/notifications/health/reenable", body)
		assert.Equal(t, http.StatusNotFound, w.Code, w.Body.String())
	}
	var st models.NotificationChannelState
	require.NoError(t, db.Where("user_id = ?", other.ID).First(&st).Error)
	assert.Equal(t, 6, st.ConsecutiveFailures, "the owner's state is untouched")
}

func TestUserNotificationHealth_AutoDisableFlagSurfaced(t *testing.T) {
	db, router := setupRouter(t)
	uid := healthRouterUser(t, db, router)
	_ = uid
	_ = db
	cfg := config.Config{NotificationAutoDisable: true}
	r2 := gin.New()
	r2.Use(func(c *gin.Context) { c.Set("db", db); c.Set("userID", uid); c.Set("cfg", cfg); c.Next() })
	r2.GET("/notifications/health", GetUserNotificationHealth)
	w := doHealthJSON(r2, "GET", "/notifications/health", "")
	require.Equal(t, http.StatusOK, w.Code)
	assert.Contains(t, w.Body.String(), `"auto_disable_enabled":true`)
}

func TestUserNotificationHealth_DatabaseFailuresAre500(t *testing.T) {
	logtest.AllowWarnings(t, "the handlers log the injected database failures")
	db, router := setupRouter(t)
	healthRouterUser(t, db, router)
	dbtest.HideTable(t, db, "notification_channel_health")

	w := doHealthJSON(router, "GET", "/notifications/health", "")
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	w = doHealthJSON(router, "POST", "/notifications/health/reenable", `{"channel":"ntfy"}`)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
}

func TestUserNotificationHealth_MissingUserIs404(t *testing.T) {
	logtest.AllowWarnings(t, "the handlers log the missing user")
	db, router := setupRouter(t)
	healthRouterUser(t, db, router)
	require.NoError(t, db.Exec("DELETE FROM users").Error)
	assert.Equal(t, http.StatusNotFound, doHealthJSON(router, "GET", "/notifications/health", "").Code)
	assert.Equal(t, http.StatusNotFound, doHealthJSON(router, "POST", "/notifications/health/reenable", `{"channel":"ntfy"}`).Code)
}

func TestUserNotificationHealth_ReenableAPNSDeviceThroughController(t *testing.T) {
	db, router := setupRouter(t)
	uid := healthRouterUser(t, db, router)
	relay := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))
	t.Cleanup(relay.Close)
	dev := models.DeviceRegistration{UserID: uid, Token: "apns-tok", Client: "apns", DeviceLabel: "iPhone"}
	require.NoError(t, db.Create(&dev).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{
		UserID: uid, Channel: "push", TargetKind: "apns", TargetID: dev.ID, ConsecutiveFailures: 4,
	}).Error)

	cfg := config.Config{APNSRelayURL: relay.URL}
	r := gin.New()
	r.Use(func(c *gin.Context) { c.Set("db", db); c.Set("userID", uid); c.Set("cfg", cfg); c.Next() })
	r.POST("/notifications/health/reenable", ReenableNotificationChannel)

	w := doHealthJSON(r, "POST", "/notifications/health/reenable",
		`{"channel":"push","target_kind":"apns","target_id":`+itoa(dev.ID)+`}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), `"ok":true`)
	assert.Contains(t, w.Body.String(), `"kind":"apns"`)
	assert.Contains(t, w.Body.String(), `"iPhone"`)
}

func TestUserNotificationHealth_ReenableWebDeviceThroughController(t *testing.T) {
	db, router := setupRouter(t)
	uid := healthRouterUser(t, db, router)
	fake := newFakeNtfyServer(t)
	sub := models.PushSubscription{UserID: uid, Endpoint: fake.URL() + "/p",
		P256dh: webPushP256dh(), Auth: webPushAuth(), DeviceLabel: "Laptop"}
	require.NoError(t, db.Create(&sub).Error)
	w := doHealthJSON(router, "POST", "/notifications/health/reenable", `{"channel":"push","target_kind":"web","target_id":`+itoa(sub.ID)+`}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), `"ok":true`)
	assert.Contains(t, w.Body.String(), `"Laptop"`)
}

func TestUserNotificationHealth_ReenablePushSkipsUnconfiguredAPNSDevice(t *testing.T) {
	db, router := setupRouter(t)
	uid := healthRouterUser(t, db, router)
	fake := newFakeNtfyServer(t)
	sub := models.PushSubscription{UserID: uid, Endpoint: fake.URL() + "/p",
		P256dh: webPushP256dh(), Auth: webPushAuth(), DeviceLabel: "Laptop"}
	require.NoError(t, db.Create(&sub).Error)
	apnsDev := models.DeviceRegistration{UserID: uid, Token: "apns-tok", Client: "apns", DeviceLabel: "iPhone"}
	require.NoError(t, db.Create(&apnsDev).Error)

	w := doHealthJSON(router, "POST", "/notifications/health/reenable", `{"channel":"push"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), `"ok":true`)

	var webState models.NotificationChannelState
	require.NoError(t, db.Where("user_id = ? AND channel = ? AND device_kind = ? AND device_id = ?",
		uid, "push", "web", sub.ID).First(&webState).Error)
	assert.Zero(t, webState.ConsecutiveFailures)
	assert.NotNil(t, webState.LastSuccessAt)
	var apnsCount int64
	require.NoError(t, db.Model(&models.NotificationChannelState{}).
		Where("user_id = ? AND channel = ? AND device_kind = ? AND device_id = ?", uid, "push", "apns", apnsDev.ID).
		Count(&apnsCount).Error)
	assert.Zero(t, apnsCount, "the skipped APNs device records no outcome")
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
