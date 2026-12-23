package controllers

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/rs/zerolog"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// fakeNtfyServer is a minimal ntfy stand-in for the controller tests: it
// records whether it was hit and answers 200.
type fakeNtfyServer struct {
	server *httptest.Server
	mu     sync.Mutex
	hit    bool
	path   string
}

func newFakeNtfyServer(t *testing.T) *fakeNtfyServer {
	t.Helper()
	f := &fakeNtfyServer{}
	f.server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.Copy(io.Discard, r.Body) //nolint:errcheck
		f.mu.Lock()
		f.hit = true
		f.path = r.URL.Path
		f.mu.Unlock()
		w.WriteHeader(http.StatusOK)
	}))
	t.Cleanup(f.server.Close)
	return f
}

func (f *fakeNtfyServer) URL() string { return f.server.URL }

func (f *fakeNtfyServer) wasHit() bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.hit
}

func TestNotificationConfig_GetReturnsDefaults(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notifications/config", GetNotificationConfig)

	req, _ := http.NewRequest("GET", "/notifications/config", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var resp notificationConfigResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Empty(t, resp.NtfyURL)
	assert.Empty(t, resp.GotifyURL)
	assert.False(t, resp.GotifyHasToken)
	assert.False(t, resp.NotifyNtfy)
	assert.False(t, resp.NotifyGotify)
	assert.False(t, resp.NotifyPush)
	assert.NotEmpty(t, resp.VAPIDPublicKey, "the VAPID public key must be available for the browser to subscribe")

	// The generated VAPID keys are persisted for reuse.
	var count int64
	require.NoError(t, db.Model(&models.ServerSetting{}).Count(&count).Error)
	assert.Equal(t, int64(2), count)
}

func TestNotificationConfig_SaveAndReload(t *testing.T) {
	_, router := setupRouter(t)
	router.PUT("/notifications/config", withValidated(func() any { return &models.NotificationConfigInput{} }), SaveNotificationConfig)
	router.GET("/notifications/config", GetNotificationConfig)

	trueVal := true
	body, _ := json.Marshal(models.NotificationConfigInput{
		NtfyURL:     "https://ntfy.example.com",
		NtfyTopic:   "alerts",
		GotifyURL:   "https://gotify.example.com",
		GotifyToken: "secret",
		NotifyNtfy:  &trueVal,
	})
	req, _ := http.NewRequest("PUT", "/notifications/config", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var resp notificationConfigResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Equal(t, "https://ntfy.example.com", resp.NtfyURL)
	assert.Equal(t, "alerts", resp.NtfyTopic)
	assert.Equal(t, "https://gotify.example.com", resp.GotifyURL)
	assert.True(t, resp.GotifyHasToken)
	assert.True(t, resp.NotifyNtfy)

	// Reload via GET sees the saved state.
	req, _ = http.NewRequest("GET", "/notifications/config", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Equal(t, "https://ntfy.example.com", resp.NtfyURL)
	assert.True(t, resp.NotifyNtfy)

	// The token is never returned.
	assert.NotContains(t, w.Body.String(), "secret")
}

func TestNotificationConfig_InvalidURLRejected(t *testing.T) {
	_, router := setupRouter(t)
	router.PUT("/notifications/config", withValidated(func() any { return &models.NotificationConfigInput{} }), SaveNotificationConfig)

	// A malformed URL is rejected at save time with a 400, not accepted and
	// left to fail silently on first dispatch.
	body, _ := json.Marshal(models.NotificationConfigInput{NtfyURL: "not a url"})
	req, _ := http.NewRequest("PUT", "/notifications/config", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusBadRequest, w.Code)

	// A dangerous scheme is rejected by the middleware's safeurl validator too.
	verrs := middleware.ValidateStruct(&models.NotificationConfigInput{NtfyURL: "javascript:alert(1)"})
	require.NotEmpty(t, verrs, "a scriptable scheme must be rejected by safeurl")
}

func TestNotificationConfig_TestNtfy(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/notifications/config", withValidated(func() any { return &models.NotificationConfigInput{} }), SaveNotificationConfig)
	router.POST("/notifications/config/test", TestNotificationChannel)

	fake := newFakeNtfyServer(t)
	trueVal := true
	body, _ := json.Marshal(models.NotificationConfigInput{
		NtfyURL:    fake.URL(),
		NtfyTopic:  "alerts",
		NotifyNtfy: &trueVal,
	})
	req, _ := http.NewRequest("PUT", "/notifications/config", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)

	req, _ = http.NewRequest("POST", "/notifications/config/test", bytes.NewBufferString(`{"channel":"ntfy"}`))
	req.Header.Set("Content-Type", "application/json")
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var result map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &result))
	assert.Equal(t, true, result["ok"])
	assert.True(t, fake.wasHit(), "the test button must reach the ntfy server")

	// No reminder-scoped delivery rows are written by a test notification.
	var deliveries []models.NotificationDelivery
	require.NoError(t, db.Find(&deliveries).Error)
	assert.Empty(t, deliveries)
}

func TestNotificationConfig_TestUnconfiguredChannel(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: Test notification channel failed")
	_, router := setupRouter(t)
	router.POST("/notifications/config/test", TestNotificationChannel)

	req, _ := http.NewRequest("POST", "/notifications/config/test", bytes.NewBufferString(`{"channel":"ntfy"}`))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	// A diagnosed failure is a successful response carrying the health-row
	// reason class, never the raw Go diagnostic (issue #3737).
	assert.Equal(t, http.StatusOK, w.Code)
	var result map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &result))
	assert.Equal(t, false, result["ok"])
	assert.Equal(t, "not_configured", result["reason"])
	assert.NotContains(t, result["error"], "set a URL and topic and save first",
		"the legacy error field must be a safe generic sentence, not the raw Go error")
}

func TestNotificationConfig_TestUnknownChannel(t *testing.T) {
	_, router := setupRouter(t)
	router.POST("/notifications/config/test", TestNotificationChannel)

	req, _ := http.NewRequest("POST", "/notifications/config/test", bytes.NewBufferString(`{"channel":"sms"}`))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	env := mzErrorCode(t, w, http.StatusBadRequest, "VALIDATION_ERROR")
	assert.Contains(t, env.Error.Details, "Channel")
}

// newNotificationTestRouter wires the Settings card's notification endpoints
// (config save + test button) under an explicit cfg. The shared setupRouter
// middleware hardcodes its own cfg, so the test route is registered with a
// per-request override to exercise the SSRF policy (issue #606).
func newNotificationTestRouter(t testing.TB, cfg config.Config) *gin.Engine {
	_, router := setupRouter(t)
	router.PUT("/notifications/config", withValidated(func() any { return &models.NotificationConfigInput{} }), SaveNotificationConfig)
	router.POST("/notifications/config/test", func(c *gin.Context) {
		c.Set("cfg", cfg)
		c.Next()
	}, TestNotificationChannel)
	return router
}

func testChannel(t *testing.T, router http.Handler, channel string) map[string]any {
	t.Helper()
	req, _ := http.NewRequest("POST", "/notifications/config/test", bytes.NewBufferString(`{"channel":"`+channel+`"}`))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	var result map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &result))
	return result
}

// TestNotificationConfig_TestNtfy_NoRawErrorLeak pins issue #3737 on the older
// "Send test notification" path: whatever WEBHOOK_BLOCK_PRIVATE_URLS is set
// to, the response carries only a health-row reason class (+ params) and a
// safe legacy fallback, never the raw Go transport error / resolver address.
// The full diagnostic still reaches the server log.
func TestNotificationConfig_TestNtfy_NoRawErrorLeak(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs the raw test-notification failure")
	router := newNotificationTestRouter(t, config.Config{})
	buf := captureTestLogger(t) // after the router: its Guard swaps the logger (issue #1474)

	long := strings.Repeat("a", 300)
	body, _ := json.Marshal(models.NotificationConfigInput{NtfyURL: "http://" + long + ".invalid", NtfyTopic: "alerts"})
	req, _ := http.NewRequest("PUT", "/notifications/config", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)

	result := testChannel(t, router, "ntfy")
	assert.Equal(t, false, result["ok"])
	assert.Equal(t, "unreachable", result["reason"])
	bodyText, _ := json.Marshal(result)
	for _, leaked := range []string{"Post \"http://", long, "no such host", "dial tcp"} {
		assert.NotContains(t, string(bodyText), leaked,
			"the client response must never echo the raw Go transport error")
	}
	assert.Equal(t, "the service could not be reached", result["error"],
		"the legacy error field carries a safe English fallback only")

	// The full diagnostic — unbounded — still reaches the server log.
	assert.Contains(t, buf.String(), "no such host", "the raw dial error must be logged server-side")
}

// TestNotificationConfig_TestNtfy_PrivateAddressCollapsedWhenGuarded pins
// issue #606's core fix in the reason-code world: with
// WEBHOOK_BLOCK_PRIVATE_URLS on, a private-address target reports the same
// blocked_address reason class regardless of which guard rule it tripped, and
// the distinct sentinel stays in the server log.
func TestNotificationConfig_TestNtfy_PrivateAddressCollapsedWhenGuarded(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs the raw test-notification failure")
	router := newNotificationTestRouter(t, config.Config{WebhookBlockPrivateURLs: true})
	buf := captureTestLogger(t) // after the router: its Guard swaps the logger (issue #1474)

	body, _ := json.Marshal(models.NotificationConfigInput{NtfyURL: "http://127.0.0.1:1", NtfyTopic: "alerts"})
	req, _ := http.NewRequest("PUT", "/notifications/config", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)

	result := testChannel(t, router, "ntfy")
	assert.Equal(t, false, result["ok"])
	assert.Equal(t, "blocked_address", result["reason"],
		"a private-address target must report the blocked_address reason class")
	bodyText, _ := json.Marshal(result)
	assert.NotContains(t, string(bodyText), "127.0.0.1")
	assert.NotContains(t, string(bodyText), "private or loopback")
	assert.Contains(t, buf.String(), "notification URL resolves to a private or loopback address",
		"the raw guard sentinel must still be distinguishable in the server log")
}

// TestNotificationConfig_TestNtfy_UnresolvableCollapsedWhenGuarded is the
// unresolvable-target half of issue #606's collapse: under the same hardened
// policy, a target that cannot be resolved yields exactly the SAME
// blocked_address reason class as a private-address target, so the flag cannot
// be used to probe which rule a target tripped.
func TestNotificationConfig_TestNtfy_UnresolvableCollapsedWhenGuarded(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs the raw test-notification failure")
	router := newNotificationTestRouter(t, config.Config{WebhookBlockPrivateURLs: true})
	buf := captureTestLogger(t) // after the router: its Guard swaps the logger (issue #1474)

	body, _ := json.Marshal(models.NotificationConfigInput{NtfyURL: "http://nonexistent.invalid", NtfyTopic: "alerts"})
	req, _ := http.NewRequest("PUT", "/notifications/config", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)

	result := testChannel(t, router, "ntfy")
	assert.Equal(t, false, result["ok"])
	assert.Equal(t, "blocked_address", result["reason"],
		"an unresolvable target must collapse to the same reason class as a private-address target")
	bodyText, _ := json.Marshal(result)
	assert.NotContains(t, string(bodyText), "nonexistent.invalid")
	assert.NotContains(t, string(bodyText), "no such host")
	assert.Contains(t, buf.String(), "notification URL resolves to a private or loopback address",
		"the raw guard sentinel must still be distinguishable in the server log")
}

// captureTestLogger swaps the global logger for an in-memory buffer so a test
// can assert on what reached the server-side log.
func captureTestLogger(t *testing.T) *bytes.Buffer {
	t.Helper()
	buf := &bytes.Buffer{}
	oldLogger := logger.Logger
	oldLevel := zerolog.GlobalLevel()
	logger.Logger = zerolog.New(buf)
	zerolog.SetGlobalLevel(zerolog.DebugLevel)
	t.Cleanup(func() {
		logger.Logger = oldLogger
		zerolog.SetGlobalLevel(oldLevel)
	})
	return buf
}

func TestPushSubscription_CRUD(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notifications/push-subscriptions", ListPushSubscriptions)
	router.POST("/notifications/push-subscriptions", withValidated(func() any { return &models.PushSubscriptionInput{} }), CreatePushSubscription)
	router.DELETE("/notifications/push-subscriptions/:id", DeletePushSubscription)

	body, _ := json.Marshal(models.PushSubscriptionInput{
		Endpoint:    "https://push.example.com/abc",
		P256dh:      "key1",
		Auth:        "auth1",
		DeviceLabel: "Desktop",
	})
	req, _ := http.NewRequest("POST", "/notifications/push-subscriptions", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusCreated, w.Code)

	var created models.PushSubscription
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &created))
	assert.Equal(t, "https://push.example.com/abc", created.Endpoint)

	req, _ = http.NewRequest("GET", "/notifications/push-subscriptions", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)
	var listResp struct {
		Subscriptions []models.PushSubscription `json:"subscriptions"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &listResp))
	require.Len(t, listResp.Subscriptions, 1)

	req, _ = http.NewRequest("DELETE", "/notifications/push-subscriptions/"+itoa(created.ID), nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)

	var remaining int64
	require.NoError(t, db.Model(&models.PushSubscription{}).Count(&remaining).Error)
	assert.Zero(t, remaining)
}

func TestPushSubscription_DeleteOwnershipScoping(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/notifications/push-subscriptions/:id", DeletePushSubscription)

	// The seeded "tester" is the current user. A subscription owned by a
	// different user must be untouchable (404) and survive the attempt.
	other := models.User{Username: "other", Password: "password123", Email: "other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	others := models.PushSubscription{
		UserID:   other.ID,
		Endpoint: "https://push.example.com/other",
		P256dh:   "key",
		Auth:     "auth",
	}
	require.NoError(t, db.Create(&others).Error)

	req, _ := http.NewRequest("DELETE", "/notifications/push-subscriptions/"+itoa(others.ID), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusNotFound, w.Code)

	var stillThere models.PushSubscription
	require.NoError(t, db.First(&stillThere, others.ID).Error)
	assert.Equal(t, others.Endpoint, stillThere.Endpoint)
}

func TestPushSubscription_CreateOwnershipScoped(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notifications/push-subscriptions", ListPushSubscriptions)

	// Another user's subscription must not leak into the current user's list.
	other := models.User{Username: "other", Password: "password123", Email: "other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	others := models.PushSubscription{
		UserID:   other.ID,
		Endpoint: "https://push.example.com/other",
		P256dh:   "key",
		Auth:     "auth",
	}
	require.NoError(t, db.Create(&others).Error)

	req, _ := http.NewRequest("GET", "/notifications/push-subscriptions", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var listResp struct {
		Subscriptions []models.PushSubscription `json:"subscriptions"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &listResp))
	assert.Empty(t, listResp.Subscriptions, "a user must only ever see their own subscriptions")
}

// TestDeviceRegistration_CRUD exercises fcm registration and the CRUD paths.
func TestDeviceRegistration_CRUD(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notifications/devices", ListDeviceRegistrations)
	router.POST("/notifications/devices", withValidated(func() any { return &models.DeviceRegistrationInput{} }), CreateDeviceRegistration)
	router.DELETE("/notifications/devices/:id", DeleteDeviceRegistration)

	body, _ := json.Marshal(models.DeviceRegistrationInput{
		Token:       "fcm-token-123",
		Client:      "fcm",
		DeviceLabel: "Pixel 8",
	})
	req, _ := http.NewRequest("POST", "/notifications/devices", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusCreated, w.Code)

	var created models.DeviceRegistration
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &created))
	assert.Equal(t, "fcm-token-123", created.Token)
	assert.Equal(t, "fcm", created.Client)

	req, _ = http.NewRequest("GET", "/notifications/devices", nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)
	var listResp struct {
		Devices []models.DeviceRegistration `json:"devices"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &listResp))
	require.Len(t, listResp.Devices, 1)

	req, _ = http.NewRequest("DELETE", "/notifications/devices/"+itoa(created.ID), nil)
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusOK, w.Code)
	var remaining int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Count(&remaining).Error)
	assert.Zero(t, remaining)
}

// TestDeviceRegistration_APNSAccepted pins issue #3843's chosen behaviour:
// an apns registration keeps succeeding (removing the accepted enum value
// would be a MAINT-02 breaking change), but it is stored-only and reported as
// undeliverable by the health surface rather than silently promised delivery.
func TestDeviceRegistration_APNSAccepted(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/notifications/devices", withValidated(func() any { return &models.DeviceRegistrationInput{} }), CreateDeviceRegistration)

	body, _ := json.Marshal(models.DeviceRegistrationInput{
		Token:       "apns-token-123",
		Client:      "apns",
		DeviceLabel: "iPhone",
	})
	req, _ := http.NewRequest("POST", "/notifications/devices", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusCreated, w.Code, w.Body.String())

	var created models.DeviceRegistration
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &created))
	assert.Equal(t, "apns", created.Client)
	assert.Equal(t, "iPhone", created.DeviceLabel)

	var count int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("client = ?", "apns").Count(&count).Error)
	assert.Equal(t, int64(1), count)
}

func TestDeviceRegistration_InvalidClientRejected(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/notifications/devices", middleware.ValidateJSONMiddleware(&models.DeviceRegistrationInput{}), CreateDeviceRegistration)

	// The middleware's oneof validator rejects an unknown push client — the
	// registration surface must not grow ad-hoc platform strings.
	body, _ := json.Marshal(models.DeviceRegistrationInput{
		Token:  "token",
		Client: "bogus",
	})
	req, _ := http.NewRequest("POST", "/notifications/devices", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	env := mzErrorCode(t, w, http.StatusBadRequest, "VALIDATION_ERROR")
	assert.Contains(t, env.Error.Details, "Client")
	var count int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Count(&count).Error)
	assert.Zero(t, count, "an unknown push client must not be registered")
}

func TestDeviceRegistration_DeleteOwnershipScoping(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/notifications/devices/:id", DeleteDeviceRegistration)

	other := models.User{Username: "other", Password: "password123", Email: "other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	others := models.DeviceRegistration{
		UserID: other.ID,
		Token:  "fcm-other",
		Client: "fcm",
	}
	require.NoError(t, db.Create(&others).Error)

	req, _ := http.NewRequest("DELETE", "/notifications/devices/"+itoa(others.ID), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusNotFound, w.Code)

	var stillThere models.DeviceRegistration
	require.NoError(t, db.First(&stillThere, others.ID).Error)
	assert.Equal(t, others.Token, stillThere.Token)
}

func TestDeviceRegistration_ListOwnershipScoped(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/notifications/devices", ListDeviceRegistrations)

	other := models.User{Username: "other", Password: "password123", Email: "other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	others := models.DeviceRegistration{
		UserID: other.ID,
		Token:  "fcm-other",
		Client: "fcm",
	}
	require.NoError(t, db.Create(&others).Error)

	req, _ := http.NewRequest("GET", "/notifications/devices", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var listResp struct {
		Devices []models.DeviceRegistration `json:"devices"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &listResp))
	assert.Empty(t, listResp.Devices, "a user must only ever see their own device registrations")
}

// TestPushSubscription_OverCapRejected pins issue #415's per-user push-sub
// bound: once a user holds MaxPushSubscriptionsPerUser registrations, the
// next one is rejected with 409, and another user's quota is independent.
func TestPushSubscription_OverCapRejected(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/notifications/push-subscriptions", withValidated(func() any { return &models.PushSubscriptionInput{} }), CreatePushSubscription)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	for i := 0; i < MaxPushSubscriptionsPerUser; i++ {
		body, _ := json.Marshal(models.PushSubscriptionInput{
			Endpoint:    fmt.Sprintf("https://push.example.com/sub-%d", i),
			P256dh:      "key",
			Auth:        "auth",
			DeviceLabel: "Desktop",
		})
		req, _ := http.NewRequest("POST", "/notifications/push-subscriptions", bytes.NewBuffer(body))
		req.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		assert.Equal(t, http.StatusCreated, w.Code, "registrations up to the cap must succeed")
	}

	body, _ := json.Marshal(models.PushSubscriptionInput{
		Endpoint:    "https://push.example.com/over-cap",
		P256dh:      "key",
		Auth:        "auth",
		DeviceLabel: "Desktop",
	})
	req, _ := http.NewRequest("POST", "/notifications/push-subscriptions", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusConflict, w.Code, "a registration beyond the cap must be rejected")
	requireReason(t, w, 409, "notification_push_subscription_limit")

	var count int64
	require.NoError(t, db.Model(&models.PushSubscription{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(MaxPushSubscriptionsPerUser), count, "the over-cap registration must not be persisted")
}

// TestDeviceRegistration_OverCapRejected pins issue #415's per-user device
// bound, mirroring TestPushSubscription_OverCapRejected.
func TestDeviceRegistration_OverCapRejected(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/notifications/devices", withValidated(func() any { return &models.DeviceRegistrationInput{} }), CreateDeviceRegistration)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	for i := 0; i < MaxDeviceRegistrationsPerUser; i++ {
		body, _ := json.Marshal(models.DeviceRegistrationInput{
			Token:       fmt.Sprintf("fcm-token-%d", i),
			Client:      "fcm",
			DeviceLabel: "Pixel",
		})
		req, _ := http.NewRequest("POST", "/notifications/devices", bytes.NewBuffer(body))
		req.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		assert.Equal(t, http.StatusCreated, w.Code, "registrations up to the cap must succeed")
	}

	body, _ := json.Marshal(models.DeviceRegistrationInput{
		Token:       "fcm-token-over-cap",
		Client:      "fcm",
		DeviceLabel: "Pixel",
	})
	req, _ := http.NewRequest("POST", "/notifications/devices", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusConflict, w.Code, "a registration beyond the cap must be rejected")
	requireReason(t, w, 409, "notification_device_registration_limit")

	var count int64
	require.NoError(t, db.Model(&models.DeviceRegistration{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(MaxDeviceRegistrationsPerUser), count, "the over-cap registration must not be persisted")
}

func itoa(id uint) string {
	return strconv.FormatUint(uint64(id), 10)
}

// Credential-exfiltration guard (GHSA-vc54-fx27-hrjw): the ntfy and Gotify
// tokens are write-only and an empty token means "keep the stored one", so
// moving that channel's URL to a different origin without re-entering the
// token is a 400 that changes nothing — otherwise the stored token would be
// sent to whatever server the new URL names. A same-origin path change, an
// emptied URL, and an origin change with a fresh token are all accepted.
func TestNotificationConfig_OriginChangeRequiresToken(t *testing.T) {
	cases := []struct {
		name, urlKey, tokenKey string
		storedURL              func(nc models.NotificationConfig) string
		storedToken            func(nc models.NotificationConfig) string
	}{
		{"ntfy", "ntfy_url", "ntfy_token",
			func(nc models.NotificationConfig) string { return nc.NtfyURL },
			func(nc models.NotificationConfig) string { return nc.NtfyTokenEncrypted }},
		{"gotify", "gotify_url", "gotify_token",
			func(nc models.NotificationConfig) string { return nc.GotifyURL },
			func(nc models.NotificationConfig) string { return nc.GotifyTokenEncrypted }},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db, router := setupRouter(t)
			router.PUT("/notifications/config", withValidated(func() any { return &models.NotificationConfigInput{} }), SaveNotificationConfig)
			save := func(url, token string) *httptest.ResponseRecorder {
				body := map[string]any{tc.urlKey: url, "ntfy_topic": "alerts"}
				if token != "" {
					body[tc.tokenKey] = token
				}
				return putJSON(t, router, "/notifications/config", body)
			}
			stored := func() models.NotificationConfig {
				var nc models.NotificationConfig
				require.NoError(t, db.Where("user_id = ?", uint(1)).First(&nc).Error)
				return nc
			}

			require.Equal(t, http.StatusOK, save("https://push.example", "first-token").Code)
			before := stored()
			require.NotEmpty(t, tc.storedToken(before))

			w := save("https://attacker.example", "")
			require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
			assert.Contains(t, w.Body.String(), tc.tokenKey)
			// The same reason every other integration uses for a cross-origin move without
			// the secret re-entered, with no English prose in reason_params (trap 4).
			var envelope struct {
				Error struct {
					ReasonCode   string         `json:"reason_code"`
					ReasonParams map[string]any `json:"reason_params"`
				} `json:"error"`
			}
			require.NoError(t, json.Unmarshal(w.Body.Bytes(), &envelope), w.Body.String())
			assert.Equal(t, "integration_password_reentry_required", envelope.Error.ReasonCode)
			assert.Empty(t, envelope.Error.ReasonParams)
			after := stored()
			assert.Equal(t, "https://push.example", tc.storedURL(after), "a refused save must change nothing")
			assert.Equal(t, tc.storedToken(before), tc.storedToken(after))

			// Same origin, different path keeps the stored token.
			require.Equal(t, http.StatusOK, save("https://PUSH.example:443/sub", "").Code)
			assert.Equal(t, tc.storedToken(before), tc.storedToken(stored()))

			// Re-entering the token makes the origin change legal.
			require.Equal(t, http.StatusOK, save("https://other.example", "second-token").Code)
			assert.Equal(t, "https://other.example", tc.storedURL(stored()))

			// Emptying the URL (turning the channel off) is always allowed, and
			// pointing it somewhere new afterwards still needs the token.
			require.Equal(t, http.StatusOK, save("", "").Code)
			require.Equal(t, http.StatusBadRequest, save("https://attacker.example", "").Code)
		})
	}
}
