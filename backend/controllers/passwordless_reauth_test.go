package controllers

import (
	"encoding/json"
	"net/http"
	"strconv"
	"testing"
	"time"

	"mycorrhizal/internal/clock"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Passwordless sign-in enrolment needs re-authentication (maintainer spec for
// web passkeys and Android biometric sign-in): enabling either from Settings
// takes the account password, plus a live second factor when the account has
// TOTP on. The post-login offer instead rides a short single-use "fresh
// login" window that only an interactive sign-in opens. Both rules are
// enforced server-side on POST /webauthn/register/begin and
// POST /auth/device/grants.

// mountDeviceGrants adds the device-grant routes to the waEnv router behind
// the real auth middleware, so the caller's session id reaches the handler.
func (e *waEnv) mountDeviceGrants() {
	g := e.router.Group("/")
	g.Use(middleware.AuthMiddleware(e.cfg))
	g.POST("/auth/device/grants", middleware.ValidateJSONMiddleware(&models.DeviceGrantInput{}), CreateDeviceGrant)
	g.DELETE("/auth/device/grants/:id", RevokeDeviceGrant)
	e.router.POST("/auth/device/session", middleware.ValidateJSONMiddleware(&models.DeviceGrantSessionInput{}), func(c *gin.Context) { ExchangeDeviceGrant(c, e.cfg) })
}

// passwordLogin signs in through POST /login (an account with no second
// factor) and returns the minted session token.
func (e *waEnv) passwordLogin() string {
	e.t.Helper()
	w, cookies := doRequest(e.router, mustPost("/login", map[string]string{"identifier": e.user.Username, "password": strongPassword}))
	require.Equal(e.t, http.StatusOK, w.Code, w.Body.String())
	require.NotNil(e.t, cookies["auth_token"], "a password-only account gets its session from /login")
	return cookies["auth_token"].Value
}

// totpLogin signs in through POST /login + POST /login/2fa with a TOTP code
// one step ahead of the confirm step, and returns the minted session token.
func (e *waEnv) totpLogin(secret string, at time.Time) string {
	e.t.Helper()
	pending, _ := e.passwordStep()
	req := withPending(sessionRequest("POST", "/login/2fa", map[string]string{"code": totpCodeAt(e.t, secret, at)}, ""), pending)
	w, cookies := doRequest(e.router, req)
	require.Equal(e.t, http.StatusOK, w.Code, w.Body.String())
	require.NotNil(e.t, cookies["auth_token"])
	return cookies["auth_token"].Value
}

func (e *waEnv) grantCount() int64 {
	var n int64
	require.NoError(e.t, e.db.Model(&models.DeviceGrant{}).Where("user_id = ? AND revoked_at IS NULL", e.user.ID).Count(&n).Error)
	return n
}

func TestPasskeyEnrollment_RequiresPasswordOutsideTheLoginWindow(t *testing.T) {
	t.Run("session only is rejected, even for the first factor", func(t *testing.T) {
		e := newWAEnv(t)
		w, _ := e.do("POST", "/webauthn/register/begin", map[string]string{"name": "Evil"}, e.session())
		require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		assert.Contains(t, w.Body.String(), "current_password")
		w, _ = e.do("POST", "/webauthn/register/finish", e.auth().attestation("eA"), e.session())
		assert.Equal(t, http.StatusConflict, w.Code, "finish is unreachable without a begun ceremony")
		assert.Zero(t, e.credentialCount())
	})
	t.Run("wrong password is rejected and counts toward the proof lockout", func(t *testing.T) {
		e := newWAEnv(t)
		resetEnrollLock(t, e)
		tok := e.session()
		for i := 0; i < middleware.MaxLoginAttempts-1; i++ {
			w, _ := e.do("POST", "/webauthn/register/begin", map[string]string{"current_password": "not-the-password"}, tok)
			require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
			assert.Equal(t, "account_current_password_incorrect", reasonOf(t, w))
		}
		w, _ := e.do("POST", "/webauthn/register/begin", map[string]string{"current_password": "not-the-password"}, tok)
		assert.Equal(t, http.StatusTooManyRequests, w.Code, w.Body.String())
		// Locked even for the right password: no guessing around the bucket.
		w, _ = e.do("POST", "/webauthn/register/begin", map[string]string{"current_password": strongPassword}, tok)
		assert.Equal(t, http.StatusTooManyRequests, w.Code, w.Body.String())
		assert.Zero(t, e.credentialCount())
	})
	t.Run("correct password enrolls a first passkey", func(t *testing.T) {
		e := newWAEnv(t)
		w, _ := e.registerWith(e.auth(), "Laptop", e.session(), map[string]any{"current_password": strongPassword})
		assert.Equal(t, http.StatusCreated, w.Code, w.Body.String())
		assert.Equal(t, int64(1), e.credentialCount())
	})
}

func TestPasskeyEnrollment_TOTPAccountNeedsPasswordAndCode(t *testing.T) {
	t.Run("code without password is rejected", func(t *testing.T) {
		e := newWAEnv(t)
		resetEnrollLock(t, e)
		secret, session := e.enableTOTP(e.session())
		code := totpCodeAt(t, secret, time.Now().Add(30*time.Second))
		w, _ := e.do("POST", "/webauthn/register/begin", map[string]string{"code": code}, session)
		require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		assert.Contains(t, w.Body.String(), "current_password")
		assert.Zero(t, e.credentialCount())
	})
	t.Run("password without code is rejected", func(t *testing.T) {
		e := newWAEnv(t)
		_, session := e.enableTOTP(e.session())
		w, _ := e.do("POST", "/webauthn/register/begin", map[string]string{"current_password": strongPassword}, session)
		require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		assert.Zero(t, e.credentialCount())
	})
	t.Run("password and code enrolls", func(t *testing.T) {
		e := newWAEnv(t)
		secret, session := e.enableTOTP(e.session())
		code := totpCodeAt(t, secret, time.Now().Add(30*time.Second))
		w, _ := e.registerWith(e.auth(), "Phone", session, map[string]any{"current_password": strongPassword, "code": code})
		assert.Equal(t, http.StatusCreated, w.Code, w.Body.String())
		assert.Equal(t, int64(1), e.credentialCount())
	})
}

func TestPasskeyEnrollment_PostLoginWindow(t *testing.T) {
	t.Run("a password sign-in may enroll once without re-entering anything", func(t *testing.T) {
		e := newWAEnv(t)
		tok := e.passwordLogin()
		w, cookies := e.registerWith(e.auth(), "Laptop", tok, nil)
		require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
		// A first factor re-issues the caller's session; the re-issued session
		// is not an interactive sign-in, so it opens no new window.
		require.NotNil(t, cookies["auth_token"])
		w, _ = e.do("POST", "/webauthn/register/begin", map[string]string{"name": "Again"}, cookies["auth_token"].Value)
		assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		// The window is single use even on the session that consumed it.
		e2 := newWAEnv(t)
		resetEnrollLock(t, e2)
		tok2 := e2.passwordLogin()
		w, _ = e2.do("POST", "/webauthn/register/begin", map[string]string{"name": "First"}, tok2)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		w, _ = e2.do("POST", "/webauthn/register/begin", map[string]string{"name": "Again"}, tok2)
		assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	})
	t.Run("a password + TOTP sign-in counts for both factors", func(t *testing.T) {
		e := newWAEnv(t)
		secret, _ := e.enableTOTP(e.session())
		tok := e.totpLogin(secret, time.Now().Add(30*time.Second))
		w, _ := e.registerWith(e.auth(), "Laptop", tok, nil)
		assert.Equal(t, http.StatusCreated, w.Code, w.Body.String())
	})
	t.Run("the window expires", func(t *testing.T) {
		e := newWAEnv(t)
		fake := clock.NewFake(services.Now())
		defer services.SetClock(fake)()
		tok := e.passwordLogin()
		fake.Advance(services.FreshLoginWindow + time.Second)
		w, _ := e.do("POST", "/webauthn/register/begin", map[string]string{"name": "Late"}, tok)
		assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	})
	t.Run("a session not minted by an interactive sign-in has no window", func(t *testing.T) {
		e := newWAEnv(t)
		e.passwordLogin() // opens a window for a DIFFERENT session
		w, _ := e.do("POST", "/webauthn/register/begin", map[string]string{"name": "Other"}, e.session())
		assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	})
}

func TestDeviceGrantEnrollment_RequiresReauthentication(t *testing.T) {
	create := func(e *waEnv, tok string, body map[string]string) *http.Response {
		w, _ := e.do("POST", "/auth/device/grants", body, tok)
		return w.Result()
	}
	t.Run("session only is rejected", func(t *testing.T) {
		e := newWAEnv(t)
		e.mountDeviceGrants()
		resp := create(e, e.session(), map[string]string{"label": "Pixel"})
		assert.Equal(t, http.StatusBadRequest, resp.StatusCode)
		assert.Zero(t, e.grantCount())
	})
	t.Run("wrong password is rejected", func(t *testing.T) {
		e := newWAEnv(t)
		resetEnrollLock(t, e)
		e.mountDeviceGrants()
		resp := create(e, e.session(), map[string]string{"label": "Pixel", "current_password": "nope"})
		assert.Equal(t, http.StatusBadRequest, resp.StatusCode)
		assert.Zero(t, e.grantCount())
	})
	t.Run("correct password mints a grant", func(t *testing.T) {
		e := newWAEnv(t)
		e.mountDeviceGrants()
		resp := create(e, e.session(), map[string]string{"label": "Pixel", "current_password": strongPassword})
		assert.Equal(t, http.StatusCreated, resp.StatusCode)
		assert.Equal(t, int64(1), e.grantCount())
	})
	t.Run("TOTP account needs the code too", func(t *testing.T) {
		e := newWAEnv(t)
		resetEnrollLock(t, e)
		e.mountDeviceGrants()
		secret, session := e.enableTOTP(e.session())
		resp := create(e, session, map[string]string{"label": "Pixel", "current_password": strongPassword})
		assert.Equal(t, http.StatusBadRequest, resp.StatusCode)
		assert.Zero(t, e.grantCount())
		code := totpCodeAt(t, secret, time.Now().Add(30*time.Second))
		resp = create(e, session, map[string]string{"label": "Pixel", "current_password": strongPassword, "code": code})
		assert.Equal(t, http.StatusCreated, resp.StatusCode)
		assert.Equal(t, int64(1), e.grantCount())
	})
	t.Run("post-login window mints once", func(t *testing.T) {
		e := newWAEnv(t)
		e.mountDeviceGrants()
		tok := e.passwordLogin()
		assert.Equal(t, http.StatusCreated, create(e, tok, map[string]string{"label": "Pixel"}).StatusCode)
		assert.Equal(t, http.StatusBadRequest, create(e, tok, map[string]string{"label": "Pixel 2"}).StatusCode)
		assert.Equal(t, int64(1), e.grantCount())
	})
}

// Disabling removes the credential AND its login path, on both clients.
func TestPasswordlessDisable_RemovesTheLoginPath(t *testing.T) {
	t.Run("passkey", func(t *testing.T) {
		e := newWAEnv(t)
		owner := e.auth()
		id, codes, session := e.enroll(owner, "Owner", e.session())
		w, _ := e.do("DELETE", "/webauthn/credentials/"+id, map[string]string{"code": codes[0]}, session)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		assert.Zero(t, e.credentialCount())
		token, challenge := e.passwordlessBegin()
		w, cookies := e.passwordlessFinish(token, owner.assertion(challenge))
		assert.NotEqual(t, http.StatusOK, w.Code, w.Body.String())
		assert.Nil(t, cookies["auth_token"], "a removed passkey must not sign in")
	})
	t.Run("device grant", func(t *testing.T) {
		e := newWAEnv(t)
		e.mountDeviceGrants()
		w, _ := e.do("POST", "/auth/device/grants", map[string]string{"label": "Pixel", "current_password": strongPassword}, e.session())
		require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
		var created models.DeviceGrantCreateResponse
		require.NoError(t, json.Unmarshal(w.Body.Bytes(), &created))
		w, _ = e.do("DELETE", "/auth/device/grants/"+strconv.FormatUint(uint64(created.ID), 10), nil, e.session())
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		w, cookies := e.do("POST", "/auth/device/session", map[string]string{"device_token": created.Token}, "")
		assert.Equal(t, http.StatusUnauthorized, w.Code, w.Body.String())
		assert.Nil(t, cookies["auth_token"])
	})
}

// withPassword adds the account password to a register/begin body, for the
// fixtures that exercise the second-factor half of re-authentication.
func withPassword(body map[string]any) map[string]any {
	out := map[string]any{"current_password": strongPassword}
	for k, v := range body {
		out[k] = v
	}
	return out
}
