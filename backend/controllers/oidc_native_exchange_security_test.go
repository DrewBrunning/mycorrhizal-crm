package controllers

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v4"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4072: the OIDC native exchange code is single-use within its TTL and
// bound to the account's current token_version.

func newNativeExchangeSecurityRouter(t *testing.T) (*gorm.DB, *gin.Engine, *config.Config) {
	t.Helper()
	db, router := setupRouter(t)
	cfg := exchangeTestConfig()
	router.POST("/exchange",
		middleware.ValidateJSONMiddleware(&models.OIDCNativeExchangeInput{}),
		OIDCNativeExchangeHandler(cfg),
	)
	return db, router, cfg
}

func TestReviewAuth_OIDCNativeExchangeCodeSingleUse(t *testing.T) {
	db, router, cfg := newNativeExchangeSecurityRouter(t)

	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	code, err := services.MintOIDCNativeExchangeCode(user, nativeTestChallenge, cfg)
	require.NoError(t, err)

	w := postExchange(t, router, models.OIDCNativeExchangeInput{
		Code:         code,
		CodeVerifier: nativeTestVerifier,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	w = postExchange(t, router, models.OIDCNativeExchangeInput{
		Code:         code,
		CodeVerifier: nativeTestVerifier,
	})
	mzErrorCode(t, w, http.StatusUnauthorized, "INVALID_CREDENTIALS")

	var sessions int64
	require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", user.ID).Count(&sessions).Error)
	assert.EqualValues(t, 1, sessions, "a reused exchange code must not mint a second session")
}

func TestReviewAuth_OIDCNativeExchangeRejectsTokenVersionBump(t *testing.T) {
	db, router, cfg := newNativeExchangeSecurityRouter(t)

	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	code, err := services.MintOIDCNativeExchangeCode(user, nativeTestChallenge, cfg)
	require.NoError(t, err)

	require.NoError(t, db.Model(&models.User{}).Where("id = ?", user.ID).
		Update("token_version", user.TokenVersion+1).Error)

	w := postExchange(t, router, models.OIDCNativeExchangeInput{
		Code:         code,
		CodeVerifier: nativeTestVerifier,
	})
	mzErrorCode(t, w, http.StatusUnauthorized, "INVALID_CREDENTIALS")

	var sessions int64
	require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", user.ID).Count(&sessions).Error)
	assert.Zero(t, sessions, "a code minted before a credential revocation must not issue a session")
}

func TestReviewAuth_OIDCNativeExchangeRejectsLegacyCodeWithoutTokenVersion(t *testing.T) {
	db, router, cfg := newNativeExchangeSecurityRouter(t)

	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	now := services.Now()
	raw, err := jwt.NewWithClaims(jwt.SigningMethodHS256, jwt.MapClaims{
		"purpose":        services.OIDCNativeExchangePurpose,
		"user_id":        user.ID,
		"username":       user.Username,
		"code_challenge": nativeTestChallenge,
		"jti":            "legacy-code-without-token-version",
		"iat":            now.Unix(),
		"exp":            now.Add(time.Minute).Unix(),
	}).SignedString([]byte(cfg.JWTSecretKey))
	require.NoError(t, err)

	w := postExchange(t, router, models.OIDCNativeExchangeInput{
		Code:         raw,
		CodeVerifier: nativeTestVerifier,
	})
	mzErrorCode(t, w, http.StatusUnauthorized, "INVALID_CREDENTIALS")

	var sessions int64
	require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", user.ID).Count(&sessions).Error)
	assert.Zero(t, sessions)
}

func TestReviewAuth_OIDCNativeExchangeRejectsUnissuedCode(t *testing.T) {
	db, router, cfg := newNativeExchangeSecurityRouter(t)

	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	now := services.Now()
	// A correctly signed code with all the right claims but no issued-jti
	// record (the state after a process restart) must be refused.
	raw, err := jwt.NewWithClaims(jwt.SigningMethodHS256, jwt.MapClaims{
		"purpose":        services.OIDCNativeExchangePurpose,
		"user_id":        user.ID,
		"username":       user.Username,
		"code_challenge": nativeTestChallenge,
		"jti":            "never-issued-jti",
		"token_version":  user.TokenVersion,
		"iat":            now.Unix(),
		"exp":            now.Add(time.Minute).Unix(),
	}).SignedString([]byte(cfg.JWTSecretKey))
	require.NoError(t, err)

	w := postExchange(t, router, models.OIDCNativeExchangeInput{
		Code:         raw,
		CodeVerifier: nativeTestVerifier,
	})
	mzErrorCode(t, w, http.StatusUnauthorized, "INVALID_CREDENTIALS")

	var sessions int64
	require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", user.ID).Count(&sessions).Error)
	assert.Zero(t, sessions)
}

func TestReviewAuth_OIDCNativeExchangeWrongVerifierDoesNotConsumeCode(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test legitimately logs: OIDC native exchange: PKCE verifier mismatch")
	db, router, cfg := newNativeExchangeSecurityRouter(t)

	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	code, err := services.MintOIDCNativeExchangeCode(user, nativeTestChallenge, cfg)
	require.NoError(t, err)

	w := postExchange(t, router, models.OIDCNativeExchangeInput{
		Code:         code,
		CodeVerifier: "the-wrong-verifier",
	})
	mzErrorCode(t, w, http.StatusUnauthorized, "INVALID_CREDENTIALS")

	w = postExchange(t, router, models.OIDCNativeExchangeInput{
		Code:         code,
		CodeVerifier: nativeTestVerifier,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var sessions int64
	require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", user.ID).Count(&sessions).Error)
	assert.EqualValues(t, 1, sessions)
}

func TestReviewAuth_OIDCNativeExchangeExpiresOnFakeClock(t *testing.T) {
	clk := clock.NewFake(time.Date(2026, 12, 20, 12, 0, 0, 0, time.UTC))
	t.Cleanup(services.SetClock(clk))

	db, router, cfg := newNativeExchangeSecurityRouter(t)
	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	code, err := services.MintOIDCNativeExchangeCode(user, nativeTestChallenge, cfg)
	require.NoError(t, err)

	clk.Advance(2*time.Minute + time.Second)

	w := postExchange(t, router, models.OIDCNativeExchangeInput{
		Code:         code,
		CodeVerifier: nativeTestVerifier,
	})
	mzErrorCode(t, w, http.StatusUnauthorized, "INVALID_CREDENTIALS")

	var sessions int64
	require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", user.ID).Count(&sessions).Error)
	assert.Zero(t, sessions)
}

func TestReviewAuth_OIDCNativeExchangeConcurrentDoubleRedemption(t *testing.T) {
	db, router, cfg := newNativeExchangeSecurityRouter(t)

	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	code, err := services.MintOIDCNativeExchangeCode(user, nativeTestChallenge, cfg)
	require.NoError(t, err)

	raw, err := json.Marshal(models.OIDCNativeExchangeInput{
		Code:         code,
		CodeVerifier: nativeTestVerifier,
	})
	require.NoError(t, err)

	start := make(chan struct{})
	statuses := make([]int, 2)
	var wg sync.WaitGroup
	for i := 0; i < 2; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			req, reqErr := http.NewRequest(http.MethodPost, "/exchange", bytes.NewReader(raw))
			if reqErr != nil {
				statuses[i] = -1
				return
			}
			req.Header.Set("Content-Type", "application/json")
			w := httptest.NewRecorder()
			<-start
			router.ServeHTTP(w, req)
			statuses[i] = w.Code
		}()
	}
	close(start)
	wg.Wait()

	okCount, unauthorizedCount := 0, 0
	for _, status := range statuses {
		switch status {
		case http.StatusOK:
			okCount++
		case http.StatusUnauthorized:
			unauthorizedCount++
		}
	}
	assert.Equal(t, 1, okCount, "exactly one concurrent redemption may succeed; statuses=%v", statuses)
	assert.Equal(t, 1, unauthorizedCount, "the losing concurrent redemption must be rejected; statuses=%v", statuses)

	var sessions int64
	require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", user.ID).Count(&sessions).Error)
	assert.EqualValues(t, 1, sessions, "concurrent double redemption must create exactly one session row")
}
