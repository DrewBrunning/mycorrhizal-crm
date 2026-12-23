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

// The post-login "fresh login" window covers passwordless enrolment (passkey,
// Android device grant) only. Approving an RFC 8628 device flow always needs
// the password (#3774), and neither a refused nor a password-backed approval
// spends the enrolment window, so the passkey offer still works after a user
// approves a device right after signing in (#3678 review).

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

// approveDevice approves a fresh device flow, with the given password ("" for none).
func (e *waEnv) approveDevice(tok, password string) *httptest.ResponseRecorder {
	e.t.Helper()
	body := map[string]any{"user_code": e.startDeviceFlow(), "decision": "approve"}
	if password != "" {
		body["current_password"] = password
	}
	w, _ := e.do("POST", "/device-auth/approve", body, tok)
	return w
}

func (e *waEnv) registerBegin(tok string) *httptest.ResponseRecorder {
	e.t.Helper()
	w, _ := e.do("POST", "/webauthn/register/begin", map[string]string{"name": "Laptop"}, tok)
	return w
}

func TestFreshLoginWindow_NeverApprovesADevice(t *testing.T) {
	t.Run("a fresh sign-in still needs the password to approve", func(t *testing.T) {
		e := newWAEnv(t)
		e.mountDeviceAuth()
		tok := e.passwordLogin()
		w := e.approveDevice(tok, "")
		require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		assert.Contains(t, w.Body.String(), "current_password")
		w = e.registerBegin(tok)
		assert.Equal(t, http.StatusOK, w.Code, "a refused approval leaves the passkey offer: %s", w.Body.String())
	})
	t.Run("approving with the password does not spend the passkey offer", func(t *testing.T) {
		e := newWAEnv(t)
		resetEnrollLock(t, e)
		e.mountDeviceAuth()
		tok := e.passwordLogin()
		w := e.approveDevice(tok, strongPassword)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		w = e.registerBegin(tok)
		assert.Equal(t, http.StatusOK, w.Code, w.Body.String())
	})
	t.Run("the enrolment window is still single use", func(t *testing.T) {
		e := newWAEnv(t)
		e.mountDeviceAuth()
		tok := e.passwordLogin()
		require.Equal(t, http.StatusOK, e.registerBegin(tok).Code)
		w := e.registerBegin(tok)
		assert.Equal(t, http.StatusBadRequest, w.Code, "a second credential-less enrolment needs the password: %s", w.Body.String())
	})
}
