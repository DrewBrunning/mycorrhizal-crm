package middleware

// Edges of token handling, idempotency and lockout, written to raise the
// middleware-auth mutation floor (issue #4596).

import (
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/fireandforget"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v4"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// An empty auth cookie must not shadow a good Authorization header.
func TestAuthMiddleware_EmptyCookieFallsBackToBearer(t *testing.T) {
	db, router := setupAuthTestRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	const plaintext = "mycorrhizal_emptycookietoken123"
	require.NoError(t, db.Create(&models.ApiToken{UserID: user.ID, Name: "t", TokenHash: hashToken(plaintext)}).Error)

	req := httptest.NewRequest(http.MethodGet, "/protected", nil)
	req.AddCookie(&http.Cookie{Name: "auth_token", Value: ""})
	req.Header.Set("Authorization", "Bearer "+plaintext)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	fireandforget.Wait()

	assert.Equal(t, http.StatusOK, w.Code, w.Body.String())
}

// The background last-used writes are quiet when they work.
func TestTouchWrites_AreQuietOnSuccess(t *testing.T) {
	logtest.Guard(t)
	db, _ := setupAuthTestRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	token := models.ApiToken{UserID: user.ID, Name: "t", TokenHash: "h"}
	require.NoError(t, db.Create(&token).Error)

	TouchAPIToken(db, token.ID, time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC))
	TouchSession(db, "no-such-session", time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC))
	fireandforget.Wait()

	require.NoError(t, db.First(&token, token.ID).Error)
	require.NotNil(t, token.LastUsedAt)
}

func TestUintClaim_Zero(t *testing.T) {
	for _, value := range []any{float64(0), int(0)} {
		got, ok := uintClaim(jwt.MapClaims{"k": value}, "k")
		assert.True(t, ok, "%T", value)
		assert.Zero(t, got)
	}
}

// Every failed check stays in the bitmask, not only the last one.
func TestValidateTimeClaims_ReportsEveryFailure(t *testing.T) {
	now := time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)
	future := float64(now.Add(time.Hour).Unix())
	past := float64(now.Add(-time.Hour).Unix())
	check := func(claims jwt.MapClaims, want uint32) {
		t.Helper()
		var vErr *jwt.ValidationError
		require.True(t, errors.As(ValidateTimeClaims(claims, now), &vErr))
		assert.Equal(t, want, vErr.Errors)
	}
	check(jwt.MapClaims{"exp": past, "iat": future, "nbf": future},
		jwt.ValidationErrorExpired|jwt.ValidationErrorIssuedAt|jwt.ValidationErrorNotValidYet)
	check(jwt.MapClaims{"iat": future}, jwt.ValidationErrorClaimsInvalid|jwt.ValidationErrorIssuedAt)
}

func TestIdempotency_OnlyTwoHundredsAreStored(t *testing.T) {
	r, _, _ := idempotencyTestRouter(t)
	statuses := map[string]int{"/api/v1/ok": http.StatusOK, "/api/v1/choices": http.StatusMultipleChoices}
	runs := map[string]int{}
	for path, status := range statuses {
		r.POST(path, func(c *gin.Context) {
			runs[path]++
			c.JSON(status, gin.H{})
		})
	}
	for path := range statuses {
		for range 2 {
			req := httptest.NewRequest(http.MethodPost, path, nil)
			req.Header.Set("Idempotency-Key", "key"+path)
			r.ServeHTTP(httptest.NewRecorder(), req)
		}
	}
	assert.Equal(t, 1, runs["/api/v1/ok"], "a 200 is replayed")
	assert.Equal(t, 2, runs["/api/v1/choices"], "a 300 runs again")
}

// When the global backstop outlasts the pair lock, its time is the one given.
func TestRecordLoginFailure_ReturnsTheLongestLock(t *testing.T) {
	a := NewAccountRateLimiter(time.Hour)
	fake := clock.NewFake(time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC))
	a.SetClock(fake)
	for i := range GlobalAccountLoginAttempts {
		a.RecordLoginFailure("alice", "10.0.0."+string(rune('a'+i%26)))
	}
	locked, secs := a.RecordLoginFailure("alice", "192.0.2.1")
	assert.True(t, locked)
	assert.Equal(t, int(GlobalAccountLockoutDuration.Seconds()), secs)
}

// The spray throttle's remaining time is reported when it is the longer lock.
func TestRecordLoginFailure_ReportsTheSprayThrottle(t *testing.T) {
	a, clk := newVelocityLimiter(velocityTestConfig())
	sprayFailures(a, clk, 10)
	require.True(t, a.AuthVelocity().Throttled)

	locked, secs := a.RecordLoginFailure("new@example.com", "192.0.2.50")

	assert.True(t, locked)
	assert.Equal(t, a.AuthVelocity().RetryAfterSecs, secs)
	assert.Positive(t, secs)
}
