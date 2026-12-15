package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"

	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// The post-login "fresh login" window is per purpose: approving an RFC 8628
// device flow and enrolling a passwordless credential (passkey, Android device
// grant) each get their own single-use window from one interactive sign-in, so
// neither consumes the other's. Before this, the two shared one window and
// approving a device right after sign-in made the passkey offer ask for a
// password (v1.9.0 review, #3678).

// mountDeviceAuth adds the device-flow start (public) and approve (session)
// routes to the waEnv router.
func (e *waEnv) mountDeviceAuth() {
	e.router.POST("/device-auth", func(c *gin.Context) { StartDeviceAuth(c, e.cfg) })
	g := e.router.Group("/")
	g.Use(middleware.AuthMiddleware(e.cfg))
	g.POST("/device-auth/approve", middleware.ValidateJSONMiddleware(&models.DeviceAuthApproveInput{}), ApproveDeviceAuth)
}

// startDeviceFlow starts a device flow and returns its user code.
func (e *waEnv) startDeviceFlow() string {
	e.t.Helper()
	req := httptest.NewRequest(http.MethodPost, "/device-auth", strings.NewReader(url.Values{"client_id": {deviceAuthTestClient}, "name": {"Pixel 8a"}}.Encode()))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.RemoteAddr = deviceAuthTestIP + ":40000"
	w := httptest.NewRecorder()
	e.router.ServeHTTP(w, req)
	require.Equal(e.t, http.StatusOK, w.Code, w.Body.String())
	var resp models.DeviceAuthStartResponse
	require.NoError(e.t, json.Unmarshal(w.Body.Bytes(), &resp))
	return resp.UserCode
}

// approveDevice approves a fresh device flow with no credentials.
func (e *waEnv) approveDevice(tok string) *httptest.ResponseRecorder {
	e.t.Helper()
	w, _ := e.do("POST", "/device-auth/approve", map[string]any{"user_code": e.startDeviceFlow(), "decision": "approve"}, tok)
	return w
}

func (e *waEnv) registerBegin(tok string) *httptest.ResponseRecorder {
	e.t.Helper()
	w, _ := e.do("POST", "/webauthn/register/begin", map[string]string{"name": "Laptop"}, tok)
	return w
}

func TestFreshLoginWindows_ArePerPurpose(t *testing.T) {
	t.Run("approving a device does not spend the passkey offer", func(t *testing.T) {
		e := newWAEnv(t)
		e.mountDeviceAuth()
		tok := e.passwordLogin()
		w := e.approveDevice(tok)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		w = e.registerBegin(tok)
		assert.Equal(t, http.StatusOK, w.Code, w.Body.String())
	})
	t.Run("enrolling a passkey does not spend the device approval", func(t *testing.T) {
		e := newWAEnv(t)
		e.mountDeviceAuth()
		tok := e.passwordLogin()
		w := e.registerBegin(tok)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		w = e.approveDevice(tok)
		assert.Equal(t, http.StatusOK, w.Code, w.Body.String())
	})
	t.Run("each window is still single use", func(t *testing.T) {
		e := newWAEnv(t)
		resetEnrollLock(t, e)
		e.mountDeviceAuth()
		tok := e.passwordLogin()
		require.Equal(t, http.StatusOK, e.approveDevice(tok).Code)
		w := e.approveDevice(tok)
		assert.Equal(t, http.StatusBadRequest, w.Code, "a second credential-less approval needs the password: %s", w.Body.String())
		require.Equal(t, http.StatusOK, e.registerBegin(tok).Code)
		w = e.registerBegin(tok)
		assert.Equal(t, http.StatusBadRequest, w.Code, "a second credential-less enrolment needs the password: %s", w.Body.String())
	})
}
