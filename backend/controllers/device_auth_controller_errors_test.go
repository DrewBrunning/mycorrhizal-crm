package controllers

import (
	"crypto/tls"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3440: the failure paths of the device-authorization handlers. Store
// failures are forced on the real migrated schema with dbtest.HideTable or a
// test-only SQLite trigger, so each branch is reached for real.

func (e *deviceAuthEnv) trigger(name, when, body string) {
	e.t.Helper()
	require.NoError(e.t, e.db.Exec(`CREATE TRIGGER `+name+` `+when+` ON device_authorizations BEGIN `+body+`; END`).Error)
	e.t.Cleanup(func() { e.db.Exec(`DROP TRIGGER IF EXISTS ` + name) })
}

func assertStatus(t *testing.T, w *httptest.ResponseRecorder, code int) {
	t.Helper()
	require.Equal(t, code, w.Code, w.Body.String())
}

func TestDeviceAuthErrors_VerificationURIFallsBackToRequestOrigin(t *testing.T) {
	for _, tc := range []struct {
		name, frontend, want string
		tls                  bool
	}{
		{"empty over http", "", "http://crm.local:8080/device", false},
		{"wildcard over https", "*", "https://crm.local:8080/device", true},
		{"configured origin wins", "https://crm.example.test/", "https://crm.example.test/device", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			c, _ := gin.CreateTestContext(httptest.NewRecorder())
			c.Request = httptest.NewRequest(http.MethodPost, "/device-auth", nil)
			c.Request.Host = "crm.local:8080"
			if tc.tls {
				c.Request.TLS = &tls.ConnectionState{}
			}
			assert.Equal(t, tc.want, deviceAuthVerificationURI(c, &config.Config{FrontendURL: tc.frontend}))
		})
	}
}

// The handlers read their input through GetValidated; wired without the
// validation middleware (a routing mistake) they fail closed, not open.
func TestDeviceAuthErrors_HandlersRejectUnvalidatedInput(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	r := gin.New()
	r.Use(func(c *gin.Context) {
		c.Set("db", e.db)
		c.Set("userID", alice.ID)
		clock.Install(c, e.clk)
		c.Next()
	})
	cfg := e.cfg
	r.POST("/start", func(c *gin.Context) { StartDeviceAuth(c, &cfg) })
	r.POST("/token", DeviceAuthToken)
	r.POST("/verify", VerifyDeviceAuth)
	r.POST("/approve", ApproveDeviceAuth)
	for _, path := range []string{"/start", "/token", "/verify", "/approve"} {
		w := httptest.NewRecorder()
		r.ServeHTTP(w, httptest.NewRequest(http.MethodPost, path, nil))
		assert.GreaterOrEqual(t, w.Code, 400, path)
		assert.NotEqual(t, http.StatusOK, w.Code, path)
	}
}

func TestDeviceAuthErrors_SessionRoutesNeedAUser(t *testing.T) {
	e := newDeviceAuthEnv(t)
	resp := e.start("Pixel 8a")
	assertStatus(t, e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": resp.UserCode}, 0, ""), http.StatusUnauthorized)
	assertStatus(t, e.do(http.MethodPost, "/device-auth/approve", map[string]any{"user_code": resp.UserCode, "decision": "deny"}, 0, ""), http.StatusUnauthorized)
}

func TestDeviceAuthErrors_MissingTableFailsEveryEndpoint(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	dbtest.HideTable(t, e.db, "device_authorizations")

	assertStatus(t, e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}}, nil), http.StatusInternalServerError)
	assertStatus(t, e.poll(resp.DeviceCode), http.StatusInternalServerError)
	assertStatus(t, e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": resp.UserCode}, alice.ID, ""), http.StatusInternalServerError)
}

func TestDeviceAuthErrors_InsertFailureIsAServerError(t *testing.T) {
	e := newDeviceAuthEnv(t)
	e.trigger("deny_insert", "BEFORE INSERT", "SELECT RAISE(ABORT, 'disk on fire')")
	assertStatus(t, e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}}, nil), http.StatusInternalServerError)
}

// A user-code collision is retried with a fresh draw; only repeated
// collisions give up.
func TestDeviceAuthErrors_PersistentCodeCollisionGivesUp(t *testing.T) {
	e := newDeviceAuthEnv(t)
	e.trigger("collide", "BEFORE INSERT", "SELECT RAISE(ABORT, 'UNIQUE constraint failed: device_authorizations.user_code_hash')")
	assertStatus(t, e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}}, nil), http.StatusInternalServerError)
	var n int64
	require.NoError(t, e.db.Model(&models.DeviceAuthorization{}).Count(&n).Error)
	assert.Zero(t, n)
}

func TestDeviceAuthErrors_UpdateFailuresAreServerErrors(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	pending := e.start("Pending phone")
	approved := e.start("Approved phone")
	require.Equal(t, http.StatusOK, e.decide(alice, approved.UserCode, "approve").Code)
	e.trigger("deny_update", "BEFORE UPDATE", "SELECT RAISE(ABORT, 'disk on fire')")

	assertStatus(t, e.poll(pending.DeviceCode), http.StatusInternalServerError)
	e.clk.Advance(time.Minute)
	assertStatus(t, e.poll(approved.DeviceCode), http.StatusInternalServerError)
	assertStatus(t, e.decide(alice, pending.UserCode, "deny"), http.StatusInternalServerError)
	assert.Zero(t, e.apiTokenCount(alice.ID), "a failed mint leaves no token behind")
}

// When the token insert fails the transaction rolls back, so the flow stays
// approved and the next poll can still mint.
func TestDeviceAuthErrors_FailedMintLeavesFlowApproved(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	require.Equal(t, http.StatusOK, e.decide(alice, resp.UserCode, "approve").Code)
	require.NoError(t, e.db.Exec(`CREATE TRIGGER deny_token BEFORE INSERT ON api_tokens BEGIN SELECT RAISE(ABORT, 'disk on fire'); END`).Error)

	e.clk.Advance(time.Minute)
	assertStatus(t, e.poll(resp.DeviceCode), http.StatusInternalServerError)
	require.NoError(t, e.db.Exec(`DROP TRIGGER deny_token`).Error)

	var row models.DeviceAuthorization
	require.NoError(t, e.db.First(&row).Error)
	assert.Equal(t, models.DeviceAuthStatusApproved, row.Status)
	assertStatus(t, e.poll(resp.DeviceCode), http.StatusOK)
}

// A decision that loses the race to another decision (or to expiry) between
// the lookup and the conditional UPDATE is refused, not double-recorded.
func TestDeviceAuthErrors_LostDecisionRaceIsRefused(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	e.trigger("skip_update", "BEFORE UPDATE", "SELECT RAISE(IGNORE)")

	w := e.decide(alice, resp.UserCode, "deny")
	assertStatus(t, w, http.StatusBadRequest)
	assert.Equal(t, "auth_device_auth_user_code_invalid", decodeDeviceAuthErr(t, w).Error.ReasonCode)
	assert.Empty(t, e.auditOps(models.AuditEntityDeviceAuth))
}

func TestDeviceAuthErrors_ApproveForAVanishedUserIsAServerError(t *testing.T) {
	e := newDeviceAuthEnv(t)
	resp := e.start("Pixel 8a")
	assertStatus(t, e.decide(models.User{ID: 999999}, resp.UserCode, "approve"), http.StatusInternalServerError)
}

// An OIDC-provisioned account has no local password to re-prove.
func TestDeviceAuthErrors_OIDCAccountApprovesWithoutPassword(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	require.NoError(t, e.db.Model(&alice).Update("oidc_subject", "sub-123").Error)
	resp := e.start("Pixel 8a")
	w := e.do(http.MethodPost, "/device-auth/approve", map[string]any{"user_code": resp.UserCode, "decision": "approve"}, alice.ID, "")
	assertStatus(t, w, http.StatusOK)
}

// Wrong passwords on approval count against the account's shared proof
// bucket, and a locked bucket refuses even the right password.
func TestDeviceAuthErrors_WrongPasswordsLockApproval(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")

	var last *httptest.ResponseRecorder
	for range 10 {
		last = e.do(http.MethodPost, "/device-auth/approve", map[string]any{"user_code": resp.UserCode, "decision": "approve", "current_password": "nope"}, alice.ID, "")
		if last.Code == http.StatusTooManyRequests {
			break
		}
	}
	assertStatus(t, last, http.StatusTooManyRequests)
	assertStatus(t, e.decide(alice, resp.UserCode, "approve"), http.StatusTooManyRequests)

	assertPollError(t, e.poll(resp.DeviceCode), "authorization_pending", "auth_device_auth_pending")
}
