package controllers

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #3440: RFC 8628 device authorization for native clients. These tests
// drive the four device-auth endpoints against a real migrated database, with
// a fake clock on the request context so expiry and the poll interval are
// deterministic.

type deviceAuthEnv struct {
	t      *testing.T
	db     *gorm.DB
	router *gin.Engine
	clk    *clock.Fake
	cfg    config.Config
}

const deviceAuthTestIP = "198.51.100.7"

func newDeviceAuthEnv(t *testing.T) *deviceAuthEnv {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	isolateAccountLimiter(t)

	db := dbtest.New(t)
	cfg := config.Config{JWTSecretKey: testJWTSecret, JWTExpiryHours: 24, FrontendURL: "https://crm.example.test"}
	// The TOTP check reads services.Now(); keep the request clock near real
	// time so a real authenticator code is valid against both.
	clk := clock.NewFake(time.Now().UTC().Truncate(time.Second))

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", cfg)
		clock.Install(c, clk)
		if raw := c.GetHeader("X-Test-User"); raw != "" {
			id, err := strconv.ParseUint(raw, 10, 64)
			require.NoError(t, err)
			c.Set("userID", uint(id))
		}
		// The session id AuthMiddleware would set, so the post-login window
		// (services.DefaultFreshLogins) can be exercised.
		if sid := c.GetHeader("X-Test-Session"); sid != "" {
			c.Set("sessionID", sid)
		}
		c.Next()
	})
	// The two public endpoints bind their own form or JSON parameters (RFC 8628
	// §3.1/§3.4), so they carry no JSON-validation middleware.
	router.POST("/device-auth", func(c *gin.Context) { StartDeviceAuth(c, &cfg) })
	router.POST("/device-auth/token", DeviceAuthToken)
	router.POST("/device-auth/verify", middleware.ValidateJSONMiddleware(&models.DeviceAuthVerifyInput{}), VerifyDeviceAuth)
	router.POST("/device-auth/approve", middleware.ValidateJSONMiddleware(&models.DeviceAuthApproveInput{}), ApproveDeviceAuth)
	router.GET("/api-tokens", ListApiTokens)
	router.DELETE("/api-tokens/:id", RevokeApiToken)

	// A real AuthMiddleware-guarded route proves the minted credential is an
	// ordinary API token.
	authed := router.Group("/authed")
	authed.Use(middleware.AuthMiddleware(&cfg))
	authed.GET("/whoami", func(c *gin.Context) {
		uid, _ := c.Get("userID")
		c.JSON(http.StatusOK, gin.H{"user_id": uid})
	})

	return &deviceAuthEnv{t: t, db: db, router: router, clk: clk, cfg: cfg}
}

func (e *deviceAuthEnv) user(name string) models.User {
	e.t.Helper()
	hashed, err := services.HashPassword(strongPassword)
	require.NoError(e.t, err)
	u := models.User{Username: name, Email: name + "@example.com", Password: hashed}
	require.NoError(e.t, e.db.Create(&u).Error)
	return u
}

func (e *deviceAuthEnv) do(method, path string, body any, userID uint, ip string) *httptest.ResponseRecorder {
	e.t.Helper()
	var buf bytes.Buffer
	if body != nil {
		require.NoError(e.t, json.NewEncoder(&buf).Encode(body))
	}
	req := httptest.NewRequest(method, path, &buf)
	req.Header.Set("Content-Type", "application/json")
	if userID != 0 {
		req.Header.Set("X-Test-User", strconv.FormatUint(uint64(userID), 10))
	}
	if ip == "" {
		ip = deviceAuthTestIP
	}
	req.RemoteAddr = ip + ":40000"
	w := httptest.NewRecorder()
	e.router.ServeHTTP(w, req)
	return w
}

// form posts an application/x-www-form-urlencoded body, the encoding RFC
// 8628 §3.1/§3.4 requires of a client, from the default test IP.
func (e *deviceAuthEnv) form(path string, vals url.Values, header http.Header) *httptest.ResponseRecorder {
	e.t.Helper()
	return e.raw(path, "application/x-www-form-urlencoded", vals.Encode(), header)
}

// raw posts body with an arbitrary Content-Type from the default test IP.
func (e *deviceAuthEnv) raw(path, contentType, body string, header http.Header) *httptest.ResponseRecorder {
	e.t.Helper()
	req := httptest.NewRequest(http.MethodPost, path, strings.NewReader(body))
	req.Header.Set("Content-Type", contentType)
	for k, vs := range header {
		for _, v := range vs {
			req.Header.Add(k, v)
		}
	}
	req.RemoteAddr = deviceAuthTestIP + ":40000"
	w := httptest.NewRecorder()
	e.router.ServeHTTP(w, req)
	return w
}

const deviceAuthTestClient = "mycorrhizal-test-cli"

func (e *deviceAuthEnv) start(name string) models.DeviceAuthStartResponse {
	e.t.Helper()
	w := e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}, "name": {name}}, nil)
	require.Equal(e.t, http.StatusOK, w.Code, w.Body.String())
	var resp models.DeviceAuthStartResponse
	require.NoError(e.t, json.Unmarshal(w.Body.Bytes(), &resp))
	return resp
}

func (e *deviceAuthEnv) poll(deviceCode string) *httptest.ResponseRecorder {
	e.t.Helper()
	return e.form("/device-auth/token", url.Values{
		"grant_type": {models.DeviceAuthGrantType}, "device_code": {deviceCode}, "client_id": {deviceAuthTestClient},
	}, nil)
}

func (e *deviceAuthEnv) decide(u models.User, userCode, decision string) *httptest.ResponseRecorder {
	e.t.Helper()
	return e.do(http.MethodPost, "/device-auth/approve", map[string]any{
		"user_code": userCode, "decision": decision, "current_password": strongPassword,
	}, u.ID, "")
}

type deviceAuthErr struct {
	Error struct {
		Code         string         `json:"code"`
		ReasonCode   string         `json:"reason_code"`
		ReasonParams map[string]any `json:"reason_params"`
		Details      map[string]any `json:"details"`
	} `json:"error"`
}

func decodeDeviceAuthErr(t *testing.T, w *httptest.ResponseRecorder) deviceAuthErr {
	t.Helper()
	var out deviceAuthErr
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &out), w.Body.String())
	return out
}

// assertOAuthError pins an RFC 6749 §5.2 error response: the status, the
// top-level error code, a non-empty error_description, the translatable
// reason_code extension member, and the no-store/no-cache headers.
func assertOAuthError(t *testing.T, w *httptest.ResponseRecorder, status int, rfcError, reason string) models.DeviceAuthOAuthError {
	t.Helper()
	require.Equal(t, status, w.Code, w.Body.String())
	assert.Equal(t, "no-store", w.Header().Get("Cache-Control"))
	assert.Equal(t, "no-cache", w.Header().Get("Pragma"))
	var raw map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw), w.Body.String())
	require.IsType(t, "", raw["error"], "error must be a top-level string: %s", w.Body.String())
	var got models.DeviceAuthOAuthError
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &got))
	assert.Equal(t, rfcError, got.Error)
	assert.NotEmpty(t, got.ErrorDescription)
	assert.Regexp(t, `^[\x20-\x21\x23-\x5B\x5D-\x7E]+$`, got.ErrorDescription, "RFC 6749 §5.2 error_description charset")
	assert.Equal(t, reason, got.ReasonCode)
	return got
}

// assertPollError pins the RFC 8628 §3.5 error a token request returns.
func assertPollError(t *testing.T, w *httptest.ResponseRecorder, rfcError, reason string) models.DeviceAuthOAuthError {
	t.Helper()
	return assertOAuthError(t, w, http.StatusBadRequest, rfcError, reason)
}

func (e *deviceAuthEnv) apiTokenCount(userID uint) int64 {
	e.t.Helper()
	var n int64
	require.NoError(e.t, e.db.Model(&models.ApiToken{}).Where("user_id = ?", userID).Count(&n).Error)
	return n
}

func (e *deviceAuthEnv) auditOps(entityType string) []string {
	e.t.Helper()
	var ops []string
	require.NoError(e.t, e.db.Model(&models.AuditEvent{}).Where("entity_type = ?", entityType).Order("id").Pluck("operation", &ops).Error)
	return ops
}

// Scenario 1: given no session, when a client starts device auth, then it
// receives a code pair without authenticating.
func TestDeviceAuth_StartWithoutSessionReturnsCodePair(t *testing.T) {
	e := newDeviceAuthEnv(t)

	resp := e.start("Pixel 8a")

	assert.GreaterOrEqual(t, len(resp.DeviceCode), 40, "device_code must carry at least 32 random bytes")
	assert.Regexp(t, regexp.MustCompile(`^[BCDFGHJKLMNPQRSTVWXZ]{4}-[BCDFGHJKLMNPQRSTVWXZ]{4}$`), resp.UserCode)
	assert.Equal(t, "https://crm.example.test/device", resp.VerificationURI)
	assert.Equal(t, "https://crm.example.test/device?user_code="+resp.UserCode, resp.VerificationURIComplete)
	assert.Equal(t, int(models.DeviceAuthTTL/time.Second), resp.ExpiresIn)
	assert.Equal(t, models.DeviceAuthDefaultIntervalSeconds, resp.Interval)

	// Both codes are stored only as hashes, and the pending row is unowned.
	var row models.DeviceAuthorization
	require.NoError(t, e.db.First(&row).Error)
	assert.Equal(t, services.HashDeviceAuthCode(resp.DeviceCode), row.DeviceCodeHash)
	assert.Equal(t, services.HashDeviceAuthCode(services.NormalizeUserCode(resp.UserCode)), row.UserCodeHash)
	assert.NotContains(t, row.DeviceCodeHash+row.UserCodeHash, resp.DeviceCode)
	assert.Nil(t, row.UserID)
	assert.Equal(t, models.DeviceAuthStatusPending, row.Status)
	assert.Equal(t, "Pixel 8a", row.ClientName)
	assert.Equal(t, deviceAuthTestClient, row.ClientID)
	assert.Equal(t, models.FullTokenScopes, row.ScopeList(), "no scope parameter requests the default full set")
	assert.True(t, row.ExpiresAt.Equal(e.clk.Now().Add(models.DeviceAuthTTL)))
}

// RFC 8628 §3.1: client_id is REQUIRED of a public client.
func TestDeviceAuth_StartRequiresClientID(t *testing.T) {
	e := newDeviceAuthEnv(t)
	got := assertOAuthError(t, e.form("/device-auth", url.Values{"name": {"Pixel 8a"}}, nil), http.StatusBadRequest, "invalid_request", "auth_device_auth_invalid_request")
	assert.Equal(t, "client_id", got.ReasonParams["field"])
}

// Scenario 2: given a signed-in user approves the code, when the client polls,
// then it receives exactly one token — an ordinary API token that is listed
// in the API-token UI and authenticates.
func TestDeviceAuth_ApprovedPollMintsExactlyOneToken(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")

	// Before approval: pending.
	assertPollError(t, e.poll(resp.DeviceCode), "authorization_pending", "auth_device_auth_pending")

	approved := e.decide(alice, resp.UserCode, "approve")
	require.Equal(t, http.StatusOK, approved.Code, approved.Body.String())

	e.clk.Advance(time.Duration(resp.Interval) * time.Second)
	w := e.poll(resp.DeviceCode)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var tok models.DeviceAuthTokenResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &tok))
	assert.Regexp(t, `^mycorrhizal_`, tok.AccessToken)
	assert.Equal(t, "Bearer", tok.TokenType)
	assert.Positive(t, tok.ExpiresIn)
	assert.NotZero(t, tok.TokenID)
	// RFC 6749 §5.1: the success response is never cached.
	assert.Equal(t, "no-store", w.Header().Get("Cache-Control"))
	assert.Equal(t, "no-cache", w.Header().Get("Pragma"))
	assert.Equal(t, strings.Join(models.FullTokenScopes, " "), tok.Scope)

	// Exactly one token, owned by the approver, under the client's name.
	assert.Equal(t, int64(1), e.apiTokenCount(alice.ID))
	var stored models.ApiToken
	require.NoError(t, e.db.First(&stored, tok.TokenID).Error)
	assert.Equal(t, alice.ID, stored.UserID)
	assert.Equal(t, "Pixel 8a", stored.Name)
	assert.NotEqual(t, tok.AccessToken, stored.TokenHash)

	// The device code is single use: a second poll mints nothing.
	e.clk.Advance(time.Duration(resp.Interval) * time.Second)
	assertPollError(t, e.poll(resp.DeviceCode), "invalid_grant", "auth_device_auth_invalid_grant")
	assert.Equal(t, int64(1), e.apiTokenCount(alice.ID))

	// Listed in the API-token UI.
	list := e.do(http.MethodGet, "/api-tokens", nil, alice.ID, "")
	require.Equal(t, http.StatusOK, list.Code)
	assert.Contains(t, list.Body.String(), `"name":"Pixel 8a"`)

	// Authenticates as alice.
	req := httptest.NewRequest(http.MethodGet, "/authed/whoami", nil)
	req.Header.Set("Authorization", "Bearer "+tok.AccessToken)
	who := httptest.NewRecorder()
	e.router.ServeHTTP(who, req)
	require.Equal(t, http.StatusOK, who.Code, who.Body.String())
	assert.JSONEq(t, fmt.Sprintf(`{"user_id":%d}`, alice.ID), who.Body.String())

	// Audit: approve then mint, and the API-token issuance itself.
	assert.Equal(t, []string{models.AuditOpAccept, models.AuditOpCreate}, e.auditOps(models.AuditEntityDeviceAuth))
	assert.Equal(t, []string{models.AuditOpCreate}, e.auditOps(models.AuditEntityAPIToken))
}

// Concurrent polls of one approved code race for the mint; exactly one wins.
func TestDeviceAuth_ConcurrentPollsMintOneToken(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	require.Equal(t, http.StatusOK, e.decide(alice, resp.UserCode, "approve").Code)
	e.clk.Advance(time.Hour / 60)

	const n = 8
	codes := make([]int, n)
	var wg sync.WaitGroup
	for i := range n {
		wg.Go(func() { codes[i] = e.poll(resp.DeviceCode).Code })
	}
	wg.Wait()

	ok := 0
	for _, c := range codes {
		if c == http.StatusOK {
			ok++
		}
	}
	assert.Equal(t, 1, ok, "status codes: %v", codes)
	assert.Equal(t, int64(1), e.apiTokenCount(alice.ID))
}

// RFC 8628 §3.5: polling faster than the interval answers slow_down and
// raises the interval by 5 seconds.
func TestDeviceAuth_PollingTooFastSlowsDown(t *testing.T) {
	e := newDeviceAuthEnv(t)
	resp := e.start("Pixel 8a")

	assertPollError(t, e.poll(resp.DeviceCode), "authorization_pending", "auth_device_auth_pending")
	got := assertPollError(t, e.poll(resp.DeviceCode), "slow_down", "auth_device_auth_slow_down")
	assert.EqualValues(t, resp.Interval+5, got.ReasonParams["interval"])

	// After waiting the raised interval the client is back to pending.
	e.clk.Advance(time.Duration(resp.Interval+5) * time.Second)
	assertPollError(t, e.poll(resp.DeviceCode), "authorization_pending", "auth_device_auth_pending")
}

// Scenario 3a: given the code expires, polling returns expired_token and
// mints nothing — even when it had been approved before expiring.
func TestDeviceAuth_ExpiredCodeMintsNothing(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	require.Equal(t, http.StatusOK, e.decide(alice, resp.UserCode, "approve").Code)

	e.clk.Advance(models.DeviceAuthTTL)
	assertPollError(t, e.poll(resp.DeviceCode), "expired_token", "auth_device_auth_expired")
	assert.Zero(t, e.apiTokenCount(alice.ID))
}

// An expired user code cannot be approved either.
func TestDeviceAuth_ExpiredCodeCannotBeApproved(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")

	e.clk.Advance(models.DeviceAuthTTL + time.Second)
	w := e.decide(alice, resp.UserCode, "approve")
	require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	assert.Equal(t, "auth_device_auth_user_code_invalid", decodeDeviceAuthErr(t, w).Error.ReasonCode)
	assertPollError(t, e.poll(resp.DeviceCode), "expired_token", "auth_device_auth_expired")
}

// Scenario 3b: given the code is denied, polling returns access_denied and
// mints nothing; the denial is audited.
func TestDeviceAuth_DeniedCodeMintsNothing(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")

	denied := e.decide(alice, resp.UserCode, "deny")
	require.Equal(t, http.StatusOK, denied.Code, denied.Body.String())

	assertPollError(t, e.poll(resp.DeviceCode), "access_denied", "auth_device_auth_denied")
	assert.Zero(t, e.apiTokenCount(alice.ID))
	assert.Equal(t, []string{models.AuditOpDecline}, e.auditOps(models.AuditEntityDeviceAuth))

	// A denied code cannot be approved afterwards.
	again := e.decide(alice, resp.UserCode, "approve")
	assert.Equal(t, http.StatusBadRequest, again.Code)
	assertPollError(t, e.poll(resp.DeviceCode), "access_denied", "auth_device_auth_denied")
}

// Scenario 4: given the minted token is revoked, then it stops authenticating
// like any API token.
func TestDeviceAuth_RevokedTokenStopsAuthenticating(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	require.Equal(t, http.StatusOK, e.decide(alice, resp.UserCode, "approve").Code)
	e.clk.Advance(time.Minute)
	w := e.poll(resp.DeviceCode)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var tok models.DeviceAuthTokenResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &tok))

	whoami := func() int {
		req := httptest.NewRequest(http.MethodGet, "/authed/whoami", nil)
		req.Header.Set("Authorization", "Bearer "+tok.AccessToken)
		rec := httptest.NewRecorder()
		e.router.ServeHTTP(rec, req)
		return rec.Code
	}
	require.Equal(t, http.StatusOK, whoami())

	revoke := e.do(http.MethodDelete, fmt.Sprintf("/api-tokens/%d", tok.TokenID), nil, alice.ID, "")
	require.Equal(t, http.StatusOK, revoke.Code, revoke.Body.String())
	assert.Equal(t, http.StatusUnauthorized, whoami())
}

// Scenario 5: given repeated wrong user codes, then approval is locked — the
// lock holds even for a correct code, so the code space cannot be searched.
func TestDeviceAuth_RepeatedWrongUserCodesLockApproval(t *testing.T) {
	e := newDeviceAuthEnv(t)
	mallory := e.user("mallory")
	resp := e.start("Pixel 8a")

	for i := range middleware.MaxLoginAttempts - 1 {
		w := e.decide(mallory, "BBBB-BBBB", "approve")
		require.Equal(t, http.StatusBadRequest, w.Code, "attempt %d: %s", i, w.Body.String())
		assert.Equal(t, "auth_device_auth_user_code_invalid", decodeDeviceAuthErr(t, w).Error.ReasonCode)
	}
	locked := e.decide(mallory, "BBBB-BBBB", "approve")
	require.Equal(t, http.StatusTooManyRequests, locked.Code, locked.Body.String())
	var flat map[string]any
	require.NoError(t, json.Unmarshal(locked.Body.Bytes(), &flat))
	assert.Equal(t, "auth_account_locked", flat["reason_code"])

	// Locked even for the right code, and verify shares the bucket.
	assert.Equal(t, http.StatusTooManyRequests, e.decide(mallory, resp.UserCode, "approve").Code)
	assert.Equal(t, http.StatusTooManyRequests, e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": resp.UserCode}, mallory.ID, "").Code)
	assertPollError(t, e.poll(resp.DeviceCode), "authorization_pending", "auth_device_auth_pending")
}

// The per-IP bucket stops an attacker who spreads guesses over accounts.
func TestDeviceAuth_WrongUserCodesLockPerIP(t *testing.T) {
	e := newDeviceAuthEnv(t)
	const ip = "203.0.113.40"
	for i := range middleware.MaxLoginAttempts {
		u := e.user(fmt.Sprintf("spray%d", i))
		w := e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": "BBBB-BBBB"}, u.ID, ip)
		require.Contains(t, []int{http.StatusBadRequest, http.StatusTooManyRequests}, w.Code)
	}
	fresh := e.user("fresh")
	resp := e.start("Pixel 8a")
	w := e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": resp.UserCode}, fresh.ID, ip)
	assert.Equal(t, http.StatusTooManyRequests, w.Code, w.Body.String())

	// The same account from another source is unaffected.
	other := e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": resp.UserCode}, fresh.ID, "203.0.113.41")
	assert.Equal(t, http.StatusOK, other.Code, other.Body.String())
}

// Verify shows the approver what is asking before they decide (RFC 8628 §5.4
// remote phishing mitigation); the user code is case- and dash-insensitive.
func TestDeviceAuth_VerifyShowsClientName(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Work tablet")

	loose := regexp.MustCompile(`-`).ReplaceAllString(resp.UserCode, "")
	w := e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": " " + toLower(loose) + " "}, alice.ID, "")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var info models.DeviceAuthVerifyResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &info))
	assert.Equal(t, "Work tablet", info.Name)
	assert.True(t, info.ExpiresAt.Equal(e.clk.Now().Add(models.DeviceAuthTTL)))

	// Verify is read-only: nothing is approved and nothing audited.
	assertPollError(t, e.poll(resp.DeviceCode), "authorization_pending", "auth_device_auth_pending")
	assert.Empty(t, e.auditOps(models.AuditEntityDeviceAuth))
}

func toLower(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'A' && c <= 'Z' {
			b[i] = c + 'a' - 'A'
		}
	}
	return string(b)
}

// Approving mints a long-lived credential from a session, so it needs the
// same re-authentication as enrolling a passkey or a device grant: the
// password, plus a live TOTP code when 2FA is on.
func TestDeviceAuth_ApproveRequiresReauthentication(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")

	missing := e.do(http.MethodPost, "/device-auth/approve", map[string]any{"user_code": resp.UserCode, "decision": "approve"}, alice.ID, "")
	require.Equal(t, http.StatusBadRequest, missing.Code, missing.Body.String())
	assert.Equal(t, "MISSING_FIELD", decodeDeviceAuthErr(t, missing).Error.Code)

	wrong := e.do(http.MethodPost, "/device-auth/approve", map[string]any{"user_code": resp.UserCode, "decision": "approve", "current_password": "nope"}, alice.ID, "")
	require.Equal(t, http.StatusBadRequest, wrong.Code, wrong.Body.String())
	assert.Equal(t, "account_current_password_incorrect", decodeDeviceAuthErr(t, wrong).Error.ReasonCode)

	assertPollError(t, e.poll(resp.DeviceCode), "authorization_pending", "auth_device_auth_pending")
	assert.Empty(t, e.auditOps(models.AuditEntityDeviceAuth))
}

func TestDeviceAuth_ApproveRequiresTOTPWhenEnabled(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	secret := "JBSWY3DPEHPK3PXP"
	enc, err := services.EncryptCredential(e.cfg.JWTSecretKey, secret)
	require.NoError(t, err)
	require.NoError(t, e.db.Model(&alice).Updates(map[string]any{"totp_enabled": true, "totp_secret_encrypted": enc}).Error)
	resp := e.start("Pixel 8a")

	noCode := e.decide(alice, resp.UserCode, "approve")
	require.Equal(t, http.StatusBadRequest, noCode.Code, noCode.Body.String())
	assert.Equal(t, "MISSING_FIELD", decodeDeviceAuthErr(t, noCode).Error.Code)

	ok := e.do(http.MethodPost, "/device-auth/approve", map[string]any{
		"user_code": resp.UserCode, "decision": "approve", "current_password": strongPassword, "code": totpCode(t, secret),
	}, alice.ID, "")
	require.Equal(t, http.StatusOK, ok.Code, ok.Body.String())
}

// Denying hands out nothing, so it needs no re-authentication.
func TestDeviceAuth_DenyNeedsNoReauthentication(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	w := e.do(http.MethodPost, "/device-auth/approve", map[string]any{"user_code": resp.UserCode, "decision": "deny"}, alice.ID, "")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
}

// A code is decided once: a second user cannot take over an approved code.
func TestDeviceAuth_ApprovalIsSingleUse(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	bob := e.user("bob")
	resp := e.start("Pixel 8a")

	require.Equal(t, http.StatusOK, e.decide(alice, resp.UserCode, "approve").Code)
	second := e.decide(bob, resp.UserCode, "approve")
	require.Equal(t, http.StatusBadRequest, second.Code, second.Body.String())

	e.clk.Advance(time.Minute)
	require.Equal(t, http.StatusOK, e.poll(resp.DeviceCode).Code)
	assert.Equal(t, int64(1), e.apiTokenCount(alice.ID))
	assert.Zero(t, e.apiTokenCount(bob.ID))
}

func TestDeviceAuth_UnknownDeviceCodeIsInvalidGrant(t *testing.T) {
	e := newDeviceAuthEnv(t)
	e.start("Pixel 8a")
	assertPollError(t, e.poll("not-a-real-device-code-but-long-enough-0000000"), "invalid_grant", "auth_device_auth_invalid_grant")
}

// Approval is session-only: an API token must never mint another credential.
func TestDeviceAuth_ApprovalIsCredentialManagementRoute(t *testing.T) {
	assert.True(t, middleware.IsCredentialManagementRoute("/api/v1/device-auth/approve"))
	assert.True(t, middleware.IsCredentialManagementRoute("/api/v1/device-auth/verify"))
}

// Starting a flow never deletes anything: the public, unauthenticated route
// carries no table-wide DELETE. Expired rows are purged by the scheduled
// device_auth_purge job (services.PurgeExpiredDeviceAuthorizations).
func TestDeviceAuth_StartDoesNotDeleteLongExpiredRows(t *testing.T) {
	e := newDeviceAuthEnv(t)
	old := e.start("Old phone")
	e.clk.Advance(models.DeviceAuthTTL + models.DeviceAuthRetention + time.Second)
	e.start("New phone")

	var names []string
	require.NoError(t, e.db.Model(&models.DeviceAuthorization{}).Order("id").Pluck("client_name", &names).Error)
	assert.Equal(t, []string{"Old phone", "New phone"}, names)
	assertPollError(t, e.poll(old.DeviceCode), "expired_token", "auth_device_auth_expired")
}

// A correct user code never resets the guess counter: an attacker can always
// start a flow of their own to obtain one, so a reset would let them guess
// forever in batches of four.
func TestDeviceAuth_ValidCodeDoesNotResetGuessCounter(t *testing.T) {
	e := newDeviceAuthEnv(t)
	mallory := e.user("mallory")
	own := e.start("Mallory's phone")
	verify := func(code string) int {
		return e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": code}, mallory.ID, "").Code
	}
	for range middleware.MaxLoginAttempts - 1 {
		require.Equal(t, http.StatusBadRequest, verify("BBBB-BBBB"))
	}
	require.Equal(t, http.StatusOK, verify(own.UserCode))
	assert.Equal(t, http.StatusTooManyRequests, verify("BBBB-BBBB"))
}

// Verify only resolves a live, pending flow: an expired or already-decided
// code is indistinguishable from an unknown one, so the approval screen never
// shows a stale device's name.
func TestDeviceAuth_VerifyRejectsDecidedAndExpiredCodes(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	denied := e.start("Old phone")
	require.Equal(t, http.StatusOK, e.decide(alice, denied.UserCode, "deny").Code)
	stale := e.start("Lost tablet")
	e.clk.Advance(models.DeviceAuthTTL + time.Second)

	for _, code := range []string{denied.UserCode, stale.UserCode} {
		w := e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": code}, alice.ID, "")
		require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		assert.Equal(t, "auth_device_auth_user_code_invalid", decodeDeviceAuthErr(t, w).Error.ReasonCode)
	}
}

// The mint's conditional approved->consumed UPDATE is what makes the token
// single-use under concurrency: a poll holding a snapshot read before another
// poll consumed the flow must mint nothing. This drives that interleaving
// deterministically instead of relying on a goroutine race.
func TestDeviceAuth_MintFromStaleSnapshotMintsNothing(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	require.Equal(t, http.StatusOK, e.decide(alice, resp.UserCode, "approve").Code)

	var snapshot models.DeviceAuthorization
	require.NoError(t, e.db.Where("device_code_hash = ?", services.HashDeviceAuthCode(resp.DeviceCode)).First(&snapshot).Error)
	require.Equal(t, models.DeviceAuthStatusApproved, snapshot.Status)

	e.clk.Advance(time.Hour / 60)
	require.Equal(t, http.StatusOK, e.poll(resp.DeviceCode).Code)
	require.Equal(t, int64(1), e.apiTokenCount(alice.ID))

	w := httptest.NewRecorder()
	c, _ := gin.CreateTestContext(w)
	c.Request = httptest.NewRequest(http.MethodPost, "/device-auth/token", nil)
	mintDeviceAuthToken(c, e.db, snapshot, e.clk.Now())
	assertPollError(t, w, "invalid_grant", "auth_device_auth_invalid_grant")
	assert.Equal(t, int64(1), e.apiTokenCount(alice.ID))
}

// Approving hands a long-lived token to another device, and the approval link
// can be built by whoever started the flow, so it always re-authenticates: the
// post-login window that lets the passkey offer skip the password does not
// cover it (#3774). A refused attempt leaves the flow pending and the
// enrolment window unspent.
func TestDeviceAuth_ApproveIgnoresThePostLoginWindow(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	sid := "device-auth-fresh-" + strconv.FormatInt(time.Now().UnixNano(), 10)
	services.DefaultFreshLogins.Mark(sid)

	approve := func(body map[string]any) *httptest.ResponseRecorder {
		var buf bytes.Buffer
		require.NoError(t, json.NewEncoder(&buf).Encode(body))
		req := httptest.NewRequest(http.MethodPost, "/device-auth/approve", &buf)
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("X-Test-User", strconv.FormatUint(uint64(alice.ID), 10))
		req.Header.Set("X-Test-Session", sid)
		req.RemoteAddr = deviceAuthTestIP + ":40000"
		w := httptest.NewRecorder()
		e.router.ServeHTTP(w, req)
		return w
	}
	w := approve(map[string]any{"user_code": resp.UserCode, "decision": "approve"})
	require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	assert.Equal(t, "MISSING_FIELD", decodeDeviceAuthErr(t, w).Error.Code)
	assertPollError(t, e.poll(resp.DeviceCode), "authorization_pending", "auth_device_auth_pending")
	assert.Empty(t, e.auditOps(models.AuditEntityDeviceAuth))

	w = approve(map[string]any{"user_code": resp.UserCode, "decision": "approve", "current_password": strongPassword})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.True(t, services.DefaultFreshLogins.Take(sid, services.FreshLoginEnrolment), "approval never spends the enrolment window")
}
