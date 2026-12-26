package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4069: a passkey-only account (TOTP disabled, at least one
// WebAuthnCredential) has a second factor, so account deletion, device-grant
// enrollment and device-auth approval must all require a live proof (a passkey
// assertion or a recovery code). Password alone must never satisfy them, and
// failed proofs share the existing per-account 2fa-proof lockout bucket.

const (
	reviewDeleteAccount = "delete account"
	reviewDeviceGrant   = "device grant"
	reviewDeviceApprove = "device auth approve"
)

var reviewSecondFactorEndpoints = []string{reviewDeleteAccount, reviewDeviceGrant, reviewDeviceApprove}

// mountDeviceAuth wires the device-authorization routes onto waEnv behind the
// same auth middleware routes.go uses (mirroring mountDeviceGrants).
func (e *waEnv) mountReviewDeviceAuth() {
	e.router.POST("/device-auth", func(c *gin.Context) { StartDeviceAuth(c, e.cfg) })
	g := e.router.Group("/")
	g.Use(middleware.AuthMiddleware(e.cfg))
	g.POST("/device-auth/verify", middleware.ValidateJSONMiddleware(&models.DeviceAuthVerifyInput{}), VerifyDeviceAuth)
	g.POST("/device-auth/approve", middleware.ValidateJSONMiddleware(&models.DeviceAuthApproveInput{}), ApproveDeviceAuth)
	e.router.POST("/device-auth/token", DeviceAuthToken)
}

func (e *waEnv) startReviewDeviceAuth() models.DeviceAuthStartResponse {
	e.t.Helper()
	w, _ := e.do("POST", "/device-auth", map[string]string{
		"client_id": "review-cli", "name": "Pixel 8a",
	}, "")
	require.Equal(e.t, http.StatusOK, w.Code, w.Body.String())
	var resp models.DeviceAuthStartResponse
	require.NoError(e.t, json.Unmarshal(w.Body.Bytes(), &resp))
	return resp
}

func (e *waEnv) pollReviewDeviceAuth(deviceCode string) *httptest.ResponseRecorder {
	e.t.Helper()
	w, _ := e.do("POST", "/device-auth/token", map[string]string{
		"grant_type":    models.DeviceAuthGrantType,
		"device_code":   deviceCode,
		"client_id":     "review-cli",
		"client_secret": "",
	}, "")
	return w
}

func (e *waEnv) reviewDeviceAuthStatus(deviceCode string) string {
	e.t.Helper()
	var row models.DeviceAuthorization
	require.NoError(e.t, e.db.Where("device_code_hash = ?", services.HashDeviceAuthCode(deviceCode)).First(&row).Error)
	return row.Status
}

func (e *waEnv) reviewAPITokenCount() int64 {
	e.t.Helper()
	var n int64
	require.NoError(e.t, e.db.Model(&models.ApiToken{}).Where("user_id = ?", e.user.ID).Count(&n).Error)
	return n
}

func requireReviewMissingField(t *testing.T, w *httptest.ResponseRecorder, field string) {
	t.Helper()
	require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	var body struct {
		Error struct {
			Code    string `json:"code"`
			Details struct {
				Field string `json:"field"`
			} `json:"details"`
		} `json:"error"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body), w.Body.String())
	assert.Equal(t, "MISSING_FIELD", body.Error.Code, w.Body.String())
	assert.Equal(t, field, body.Error.Details.Field, w.Body.String())
}

// reviewPasskeyOnlyEnv enrolls a first passkey on a TOTP-disabled account.
func reviewPasskeyOnlyEnv(t *testing.T) (e *waEnv, va *virtualAuthenticator, session string, codes []string) {
	t.Helper()
	e = newWAEnv(t)
	va = e.auth()
	_, codes, session = e.enroll(va, "phone", e.session())
	return e, va, session, codes
}

func reviewEndpointEnv(t *testing.T, endpoint string) (e *waEnv, session, userCode string) {
	t.Helper()
	e = newWAEnv(t)
	e.mountDeviceGrants()
	e.mountReviewDeviceAuth()
	session = e.session()
	if endpoint == reviewDeviceApprove {
		flow := e.startReviewDeviceAuth()
		userCode = flow.UserCode
	}
	return e, session, userCode
}

// reviewRequest sends one re-authentication-gated action with the given proof
// fields merged into the body (nil for password only).
func reviewRequest(e *waEnv, endpoint, session, userCode string, proof map[string]any) *httptest.ResponseRecorder {
	body := map[string]any{"current_password": strongPassword}
	for k, v := range proof {
		body[k] = v
	}
	switch endpoint {
	case reviewDeleteAccount:
		w, _ := e.do("DELETE", "/account", body, session)
		return w
	case reviewDeviceGrant:
		body["label"] = "laptop"
		w, _ := e.do("POST", "/auth/device/grants", body, session)
		return w
	case reviewDeviceApprove:
		body["user_code"] = userCode
		body["decision"] = "approve"
		w, _ := e.do("POST", "/device-auth/approve", body, session)
		return w
	default:
		e.t.Fatalf("unknown endpoint %q", endpoint)
		return nil
	}
}

func reviewProofCodeField(endpoint string) string {
	if endpoint == reviewDeleteAccount {
		return "totp_code"
	}
	return "code"
}

func reviewSuccessStatus(endpoint string) int {
	if endpoint == reviewDeviceGrant {
		return http.StatusCreated
	}
	return http.StatusOK
}

func reviewEndpointSucceeded(e *waEnv, endpoint, flowDeviceCode string) bool {
	switch endpoint {
	case reviewDeleteAccount:
		var n int64
		require.NoError(e.t, e.db.Unscoped().Model(&models.User{}).Where("id = ?", e.user.ID).Count(&n).Error)
		return n == 0
	case reviewDeviceGrant:
		return e.grantCount() > 0
	case reviewDeviceApprove:
		if flowDeviceCode == "" {
			return false
		}
		return e.reviewDeviceAuthStatus(flowDeviceCode) == models.DeviceAuthStatusApproved
	default:
		e.t.Fatalf("unknown endpoint %q", endpoint)
		return false
	}
}

func TestReviewAuth_DeleteOwnAccountRequiresPasskeyProof(t *testing.T) {
	t.Run("password alone is rejected and nothing is deleted", func(t *testing.T) {
		e, _, session, _ := reviewPasskeyOnlyEnv(t)
		w, _ := e.do("DELETE", "/account", map[string]string{"current_password": strongPassword}, session)
		requireReviewMissingField(t, w, "totp_code")
		var stored models.User
		require.NoError(t, e.db.First(&stored, e.user.ID).Error)
		assert.Equal(t, int64(1), e.credentialCount())
	})

	t.Run("a valid passkey assertion deletes the account", func(t *testing.T) {
		e, va, session, _ := reviewPasskeyOnlyEnv(t)
		proof := e.proofFrom(va, session)
		proof["current_password"] = strongPassword
		w, _ := e.do("DELETE", "/account", proof, session)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		var n int64
		require.NoError(t, e.db.Unscoped().Model(&models.User{}).Where("id = ?", e.user.ID).Count(&n).Error)
		assert.Zero(t, n)
	})

	t.Run("an unused recovery code deletes the account", func(t *testing.T) {
		e, _, session, codes := reviewPasskeyOnlyEnv(t)
		w, _ := e.do("DELETE", "/account", map[string]string{
			"current_password": strongPassword,
			"totp_code":        codes[0],
		}, session)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	})
}

func TestReviewAuth_DeviceGrantRequiresPasskeyProof(t *testing.T) {
	t.Run("password alone is rejected and mints no grant", func(t *testing.T) {
		e, _, session, _ := reviewPasskeyOnlyEnv(t)
		e.mountDeviceGrants()
		w, _ := e.do("POST", "/auth/device/grants", map[string]string{
			"label": "laptop", "current_password": strongPassword,
		}, session)
		requireReviewMissingField(t, w, "code")
		assert.Zero(t, e.grantCount())
	})

	t.Run("a valid passkey assertion mints a grant", func(t *testing.T) {
		e, va, session, _ := reviewPasskeyOnlyEnv(t)
		e.mountDeviceGrants()
		proof := e.proofFrom(va, session)
		proof["label"] = "laptop"
		proof["current_password"] = strongPassword
		w, _ := e.do("POST", "/auth/device/grants", proof, session)
		require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
		assert.Equal(t, int64(1), e.grantCount())
	})

	t.Run("an unused recovery code mints a grant", func(t *testing.T) {
		e, _, session, codes := reviewPasskeyOnlyEnv(t)
		e.mountDeviceGrants()
		w, _ := e.do("POST", "/auth/device/grants", map[string]string{
			"label": "laptop", "current_password": strongPassword, "code": codes[0],
		}, session)
		require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
		assert.Equal(t, int64(1), e.grantCount())
	})
}

func TestReviewAuth_DeviceAuthApproveRequiresPasskeyProof(t *testing.T) {
	t.Run("password alone is rejected and creates no token", func(t *testing.T) {
		e, _, session, _ := reviewPasskeyOnlyEnv(t)
		e.mountReviewDeviceAuth()
		flow := e.startReviewDeviceAuth()
		w, _ := e.do("POST", "/device-auth/approve", map[string]string{
			"user_code": flow.UserCode, "decision": "approve", "current_password": strongPassword,
		}, session)
		requireReviewMissingField(t, w, "code")
		assert.Equal(t, models.DeviceAuthStatusPending, e.reviewDeviceAuthStatus(flow.DeviceCode))
		assert.Zero(t, e.reviewAPITokenCount())
	})

	t.Run("a valid passkey assertion approves and mints a token", func(t *testing.T) {
		e, va, session, _ := reviewPasskeyOnlyEnv(t)
		e.mountReviewDeviceAuth()
		flow := e.startReviewDeviceAuth()
		proof := e.proofFrom(va, session)
		proof["user_code"] = flow.UserCode
		proof["decision"] = "approve"
		proof["current_password"] = strongPassword
		w, _ := e.do("POST", "/device-auth/approve", proof, session)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		assert.Equal(t, models.DeviceAuthStatusApproved, e.reviewDeviceAuthStatus(flow.DeviceCode))
		poll := e.pollReviewDeviceAuth(flow.DeviceCode)
		require.Equal(t, http.StatusOK, poll.Code, poll.Body.String())
		assert.Equal(t, int64(1), e.reviewAPITokenCount())
	})

	t.Run("an unused recovery code approves", func(t *testing.T) {
		e, _, session, codes := reviewPasskeyOnlyEnv(t)
		e.mountReviewDeviceAuth()
		flow := e.startReviewDeviceAuth()
		w, _ := e.do("POST", "/device-auth/approve", map[string]string{
			"user_code": flow.UserCode, "decision": "approve",
			"current_password": strongPassword, "code": codes[0],
		}, session)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		assert.Equal(t, models.DeviceAuthStatusApproved, e.reviewDeviceAuthStatus(flow.DeviceCode))
	})
}

// The stricter passkey-only check must not change how accounts with no factor,
// TOTP only, or TOTP plus a passkey behave.
func TestReviewAuth_PasskeyOnlyEndpointsPreserveFactorBehavior(t *testing.T) {
	t.Run("no factor: password alone succeeds", func(t *testing.T) {
		for _, endpoint := range reviewSecondFactorEndpoints {
			t.Run(endpoint, func(t *testing.T) {
				e, session, userCode := reviewEndpointEnv(t, endpoint)
				flowCode := ""
				if endpoint == reviewDeviceApprove {
					flow := e.startReviewDeviceAuth()
					userCode = flow.UserCode
					flowCode = flow.DeviceCode
				}
				w := reviewRequest(e, endpoint, session, userCode, nil)
				require.Equal(t, reviewSuccessStatus(endpoint), w.Code, w.Body.String())
				assert.True(t, reviewEndpointSucceeded(e, endpoint, flowCode))
			})
		}
	})

	t.Run("TOTP only: password alone is rejected, TOTP code succeeds", func(t *testing.T) {
		for _, endpoint := range reviewSecondFactorEndpoints {
			t.Run(endpoint, func(t *testing.T) {
				e, session, userCode := reviewEndpointEnv(t, endpoint)
				secret, session := e.enableTOTP(session)
				flow := e.startReviewDeviceAuth()
				flowCode := ""
				if endpoint == reviewDeviceApprove {
					userCode = flow.UserCode
					flowCode = flow.DeviceCode
				}

				w := reviewRequest(e, endpoint, session, userCode, nil)
				requireReviewMissingField(t, w, reviewProofCodeField(endpoint))
				assert.False(t, reviewEndpointSucceeded(e, endpoint, flowCode))

				code := totpCodeAt(t, secret, time.Now().Add(30*time.Second))
				w = reviewRequest(e, endpoint, session, userCode, map[string]any{reviewProofCodeField(endpoint): code})
				require.Equal(t, reviewSuccessStatus(endpoint), w.Code, w.Body.String())
				assert.True(t, reviewEndpointSucceeded(e, endpoint, flowCode))
			})
		}
	})

	t.Run("TOTP plus passkey: password alone is rejected, either factor succeeds", func(t *testing.T) {
		for _, endpoint := range reviewSecondFactorEndpoints {
			t.Run(endpoint+"/assertion", func(t *testing.T) {
				e, session, userCode := reviewEndpointEnv(t, endpoint)
				va := e.auth()
				_, _, session = e.enroll(va, "phone", session)
				_, session = e.enableTOTP(session)
				flow := e.startReviewDeviceAuth()
				flowCode := ""
				if endpoint == reviewDeviceApprove {
					userCode = flow.UserCode
					flowCode = flow.DeviceCode
				}

				w := reviewRequest(e, endpoint, session, userCode, nil)
				requireReviewMissingField(t, w, reviewProofCodeField(endpoint))
				assert.False(t, reviewEndpointSucceeded(e, endpoint, flowCode))

				proof := e.proofFrom(va, session)
				w = reviewRequest(e, endpoint, session, userCode, proof)
				require.Equal(t, reviewSuccessStatus(endpoint), w.Code, w.Body.String())
				assert.True(t, reviewEndpointSucceeded(e, endpoint, flowCode))
			})

			t.Run(endpoint+"/totp code", func(t *testing.T) {
				e, session, userCode := reviewEndpointEnv(t, endpoint)
				va := e.auth()
				_, _, session = e.enroll(va, "phone", session)
				secret, session := e.enableTOTP(session)
				flow := e.startReviewDeviceAuth()
				flowCode := ""
				if endpoint == reviewDeviceApprove {
					userCode = flow.UserCode
					flowCode = flow.DeviceCode
				}

				code := totpCodeAt(t, secret, time.Now().Add(30*time.Second))
				w := reviewRequest(e, endpoint, session, userCode, map[string]any{reviewProofCodeField(endpoint): code})
				require.Equal(t, reviewSuccessStatus(endpoint), w.Code, w.Body.String())
				assert.True(t, reviewEndpointSucceeded(e, endpoint, flowCode))
			})
		}
	})
}

func TestReviewAuth_PasskeyOnlyProofsShareLockout(t *testing.T) {
	// The bucket is shared across the three actions: spreading wrong codes
	// across endpoints still locks the account, and the correct proof is then
	// refused too.
	e, _, session, codes := reviewPasskeyOnlyEnv(t)
	e.mountDeviceGrants()
	e.mountReviewDeviceAuth()
	flow := e.startReviewDeviceAuth()

	wrong := "ZZZZZ-ZZZZZ-ZZZZZ"
	for i := 0; i < middleware.MaxLoginAttempts; i++ {
		endpoint := reviewSecondFactorEndpoints[i%len(reviewSecondFactorEndpoints)]
		w := reviewRequest(e, endpoint, session, flow.UserCode, map[string]any{
			reviewProofCodeField(endpoint): wrong,
		})
		if i == middleware.MaxLoginAttempts-1 {
			assert.Equal(t, http.StatusTooManyRequests, w.Code, "the attempt that trips the limit: %s", w.Body.String())
		} else {
			assert.Equal(t, http.StatusBadRequest, w.Code, "miss %d on %s: %s", i+1, endpoint, w.Body.String())
		}
	}

	for _, endpoint := range reviewSecondFactorEndpoints {
		w := reviewRequest(e, endpoint, session, flow.UserCode, map[string]any{
			reviewProofCodeField(endpoint): codes[0],
		})
		assert.Equal(t, http.StatusTooManyRequests, w.Code, "%s with a correct code while locked: %s", endpoint, w.Body.String())
		assert.False(t, reviewEndpointSucceeded(e, endpoint, flow.DeviceCode))
	}
	assert.True(t, e.hasRecoveryCode(codes[0]), "a locked request must not consume the recovery code")
}

func TestReviewAuth_SecondFactorLookupFailureIs500(t *testing.T) {
	for _, endpoint := range reviewSecondFactorEndpoints {
		t.Run(endpoint, func(t *testing.T) {
			e, session, userCode := reviewEndpointEnv(t, endpoint)
			flow := e.startReviewDeviceAuth()
			flowCode := ""
			if endpoint == reviewDeviceApprove {
				userCode = flow.UserCode
				flowCode = flow.DeviceCode
			}
			dbtest.HideTable(t, e.db, "webauthn_credentials")

			w := reviewRequest(e, endpoint, session, userCode, nil)
			require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
			var body struct {
				Error struct {
					Details struct {
						Operation string `json:"operation"`
					} `json:"details"`
				} `json:"error"`
			}
			require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body), w.Body.String())
			assert.Equal(t, "query second factors", body.Error.Details.Operation)
			assert.False(t, reviewEndpointSucceeded(e, endpoint, flowCode))
		})
	}
}

func TestReviewAuth_PasskeyLoadFailureIs500(t *testing.T) {
	for _, endpoint := range reviewSecondFactorEndpoints {
		t.Run(endpoint, func(t *testing.T) {
			e, session, userCode := reviewEndpointEnv(t, endpoint)
			va := e.auth()
			_, _, session = e.enroll(va, "phone", session)
			flow := e.startReviewDeviceAuth()
			flowCode := ""
			if endpoint == reviewDeviceApprove {
				userCode = flow.UserCode
				flowCode = flow.DeviceCode
			}
			// Let the factor-set Count succeed, then fail the follow-up
			// LoadWebAuthnUser Find so the handler's passkey-load 500 branch
			// is exercised without the earlier lookup masking it.
			failDBTableAfterNCalls(t, e.db, "webauthn_credentials", 1)

			// Deletion rejects a completely proof-less request before loading
			// the passkey rows, so supply a placeholder code to reach the load.
			proof := map[string]any(nil)
			if endpoint == reviewDeleteAccount {
				proof = map[string]any{"totp_code": "000000"}
			}
			w := reviewRequest(e, endpoint, session, userCode, proof)
			require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
			var body struct {
				Error struct {
					Details struct {
						Operation string `json:"operation"`
					} `json:"details"`
				} `json:"error"`
			}
			require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body), w.Body.String())
			assert.Equal(t, "query passkeys", body.Error.Details.Operation)
			assert.False(t, reviewEndpointSucceeded(e, endpoint, flowCode))
		})
	}
}

func TestReviewAuth_OIDCDeleteWithPasskeyNeedsBothProofs(t *testing.T) {
	e := newReauthEnv(t)
	u := e.user("oidc-with-passkey", reauthSubject, false)
	require.NoError(t, e.db.Create(&models.WebAuthnCredential{
		UserID: u.ID, CredentialID: []byte("cred-1"), PublicKey: []byte("pub-1"), Name: "phone",
	}).Error)
	codes := []string{"AAAAA-BBBBB-CCCCC"}
	require.NoError(t, services.StoreRecoveryCodes(e.db, u.ID, codes))

	token := e.session(u)
	proof := e.webProof(token, reauthSubject)

	res := e.delete(token, map[string]any{}, proof)
	require.Equal(t, http.StatusBadRequest, res.Code, res.Body.String())
	assert.Contains(t, res.Body.String(), "totp_code")
	assert.True(t, e.exists(u), "the OIDC proof alone must not delete an account that also has a passkey")

	res = e.delete(token, map[string]any{"totp_code": codes[0]}, proof)
	require.Equal(t, http.StatusOK, res.Code, res.Body.String())
	assert.False(t, e.exists(u))
}
