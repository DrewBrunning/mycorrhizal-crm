package controllers

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"golang.org/x/crypto/bcrypt"
	"gorm.io/gorm"
)

// Issue #4070: the authenticated account handlers resolve identity from the
// user_id context value (set by AuthMiddleware from the session or API token),
// never from the JWT username claim.

var reviewAuthTokenSeq atomic.Int64

func newReviewAuthEnv(t *testing.T) (*gorm.DB, *gin.Engine, *config.Config, models.User) {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	logtest.Guard(t)

	db := dbtest.New(t)
	cfg := &config.Config{
		JWTSecretKey:   "review-auth-test-secret-key-32-bytes!!",
		JWTExpiryHours: 24,
		CookieSecure:   false,
	}

	hashed, err := services.HashPassword(strongPassword)
	require.NoError(t, err)
	user := models.User{
		Username: "tester",
		Email:    "tester@example.com",
		Password: hashed,
	}
	require.NoError(t, db.Create(&user).Error)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})

	return db, router, cfg, user
}

func createReviewAPIToken(t *testing.T, db *gorm.DB, userID uint, scopes ...string) string {
	t.Helper()
	raw := fmt.Sprintf("mycorrhizal_review_%d_%d", userID, reviewAuthTokenSeq.Add(1))
	sum := sha256.Sum256([]byte(raw))
	expires := time.Now().Add(24 * time.Hour)
	require.NoError(t, db.Create(&models.ApiToken{
		UserID:    userID,
		Name:      "review-auth",
		TokenHash: hex.EncodeToString(sum[:]),
		Scopes:    scopes,
		ExpiresAt: &expires,
	}).Error)
	return raw
}

func reviewAuthDo(t *testing.T, router *gin.Engine, method, path, body, bearer string) *httptest.ResponseRecorder {
	t.Helper()
	req, err := http.NewRequest(method, path, bytes.NewBufferString(body))
	require.NoError(t, err)
	req.Header.Set("Content-Type", "application/json")
	if bearer != "" {
		req.Header.Set("Authorization", "Bearer "+bearer)
	}
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

func TestReviewAuth_APITokenCanUpdateLanguageAndDateFormat(t *testing.T) {
	db, router, cfg, user := newReviewAuthEnv(t)

	token := createReviewAPIToken(t, db, user.ID, models.TokenScopeAPIWrite)
	protected := router.Group("/api/v1")
	protected.Use(middleware.AuthMiddleware(cfg))
	protected.Use(middleware.RequireAPIScopeForMethod())
	protected.PATCH("/users/language", UpdateLanguage)
	protected.PATCH("/users/date-format", UpdateDateFormat)

	w := reviewAuthDo(t, router, http.MethodPatch, "/api/v1/users/language", `{"language":"de"}`, token)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	w = reviewAuthDo(t, router, http.MethodPatch, "/api/v1/users/date-format", `{"date_format":"iso"}`, token)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var updated models.User
	require.NoError(t, db.First(&updated, user.ID).Error)
	assert.Equal(t, "de", updated.Language)
	assert.Equal(t, "iso", updated.DateFormat)
}

func TestReviewAuth_APITokenCannotChangePassword(t *testing.T) {
	db, router, cfg, user := newReviewAuthEnv(t)

	token := createReviewAPIToken(t, db, user.ID, models.TokenScopeAPIWrite)
	originalHash := user.Password

	protected := router.Group("/api/v1")
	protected.Use(middleware.AuthMiddleware(cfg))
	protected.POST("/users/change-password",
		middleware.ValidateJSONMiddleware(&models.ChangePasswordInput{}),
		func(c *gin.Context) { ChangePassword(c, cfg) })

	w := reviewAuthDo(t, router, http.MethodPost, "/api/v1/users/change-password",
		`{"current_password":"`+strongPassword+`","new_password":"`+strongPasswordAlt+`"}`, token)

	requireReason(t, w, http.StatusForbidden, "auth_interactive_session_required")

	var reloaded models.User
	require.NoError(t, db.First(&reloaded, user.ID).Error)
	assert.Equal(t, originalHash, reloaded.Password, "an API token must not change the password hash")
	assert.NoError(t, bcrypt.CompareHashAndPassword([]byte(reloaded.Password), []byte(strongPassword)))
	assert.Equal(t, uint(0), reloaded.TokenVersion)
	var sessions int64
	require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", user.ID).Count(&sessions).Error)
	assert.Zero(t, sessions)
}

func TestReviewAuth_ChangePasswordMissingAccountIsUnauthorized(t *testing.T) {
	db, router, cfg, _ := newReviewAuthEnv(t)

	router.POST("/change-password", func(c *gin.Context) {
		c.Set("userID", uint(999999))
		c.Set("validated", &models.ChangePasswordInput{
			CurrentPassword: strongPassword,
			NewPassword:     strongPasswordAlt,
		})
		ChangePassword(c, cfg)
	})

	w := reviewAuthDo(t, router, http.MethodPost, "/change-password", `{}`, "")
	requireReason(t, w, http.StatusUnauthorized, "auth_required")

	var users int64
	require.NoError(t, db.Model(&models.User{}).Count(&users).Error)
	assert.EqualValues(t, 1, users)
}

func TestReviewAuth_RenameDoesNotOrphanSessionIdentity(t *testing.T) {
	db, router, cfg, userA := newReviewAuthEnv(t)

	// Mint user A's session while it still carries the old username claim.
	oldUsername := userA.Username
	tokenA, err := services.IssueSession(db, userA, cfg, "review-auth", "127.0.0.1")
	require.NoError(t, err)

	// An admin rename persists the new username without bumping token_version.
	require.NoError(t, db.Model(&models.User{}).Where("id = ?", userA.ID).
		Update("username", "renamed-a").Error)

	// A second account later registers the old username.
	hashedB, err := services.HashPassword(strongPasswordAnother)
	require.NoError(t, err)
	userB := models.User{
		Username:   oldUsername,
		Email:      "old-username-new-owner@example.com",
		Password:   hashedB,
		Language:   "it",
		DateFormat: "ca",
	}
	require.NoError(t, db.Create(&userB).Error)

	protected := router.Group("/api/v1")
	protected.Use(middleware.AuthMiddleware(cfg))
	protected.PATCH("/users/language", UpdateLanguage)
	protected.PATCH("/users/date-format", UpdateDateFormat)
	protected.POST("/users/change-password",
		middleware.ValidateJSONMiddleware(&models.ChangePasswordInput{}),
		func(c *gin.Context) { ChangePassword(c, cfg) })

	w := reviewAuthDo(t, router, http.MethodPatch, "/api/v1/users/language", `{"language":"de"}`, tokenA)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	w = reviewAuthDo(t, router, http.MethodPatch, "/api/v1/users/date-format", `{"date_format":"iso"}`, tokenA)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	w = reviewAuthDo(t, router, http.MethodPost, "/api/v1/users/change-password",
		`{"current_password":"`+strongPassword+`","new_password":"`+strongPasswordAnother+`"}`, tokenA)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var updatedA, updatedB models.User
	require.NoError(t, db.First(&updatedA, userA.ID).Error)
	require.NoError(t, db.First(&updatedB, userB.ID).Error)

	assert.Equal(t, "renamed-a", updatedA.Username)
	assert.Equal(t, "de", updatedA.Language)
	assert.Equal(t, "iso", updatedA.DateFormat)
	assert.NoError(t, bcrypt.CompareHashAndPassword([]byte(updatedA.Password), []byte(strongPasswordAnother)),
		"the renamed account's password must change")
	assert.Equal(t, uint(1), updatedA.TokenVersion)

	assert.Equal(t, "it", updatedB.Language, "the new account holding the old username must be untouched")
	assert.Equal(t, "ca", updatedB.DateFormat, "the new account holding the old username must be untouched")
	assert.Equal(t, hashedB, updatedB.Password, "the new account holding the old username must be untouched")
}

// Ensure the API-token test actually has no username context value, matching
// AuthMiddleware's API-token branch (issue #4070).
func TestReviewAuth_APITokenSetsNoUsernameClaim(t *testing.T) {
	db, router, cfg, user := newReviewAuthEnv(t)
	token := createReviewAPIToken(t, db, user.ID, models.TokenScopeAPIRead)

	var sawUsername bool
	var sawUserID uint
	protected := router.Group("/api/v1")
	protected.Use(middleware.AuthMiddleware(cfg))
	protected.GET("/probe", func(c *gin.Context) {
		_, sawUsername = c.Get("username")
		if v, ok := c.Get("userID"); ok {
			sawUserID, _ = v.(uint)
		}
		c.Status(http.StatusOK)
	})

	w := reviewAuthDo(t, router, http.MethodGet, "/api/v1/probe", ``, token)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.False(t, sawUsername, "API tokens must not set a username context value")
	assert.Equal(t, user.ID, sawUserID)
}
