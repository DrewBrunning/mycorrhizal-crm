package controllers

import (
	"bytes"
	"errors"
	"net/http"
	"net/http/httptest"
	"strconv"
	"sync/atomic"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v4"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"golang.org/x/crypto/bcrypt"
	"gorm.io/gorm"
)

// Issue #4375: a user handler must not write back a users row it read before a
// concurrent request changed it.

// afterFirstUserLoad runs sql once, right after the handler's first read of
// users: the deterministic form of a second request committing in between.
func afterFirstUserLoad(t *testing.T, db *gorm.DB, sql string, args ...any) *atomic.Bool {
	t.Helper()
	var fired atomic.Bool
	require.NoError(t, db.Callback().Query().After("gorm:query").Register("test:user_race", func(tx *gorm.DB) {
		if _, ok := tx.Statement.Dest.(*models.User); !ok || !fired.CompareAndSwap(false, true) {
			return
		}
		if err := tx.Session(&gorm.Session{NewDB: true}).Exec(sql, args...).Error; err != nil {
			t.Errorf("concurrent write: %v", err)
		}
	}))
	t.Cleanup(func() { _ = db.Callback().Query().Remove("test:user_race") })
	return &fired
}

func patchUser(t *testing.T, router *gin.Engine, id uint, body string) *httptest.ResponseRecorder {
	t.Helper()
	req, err := http.NewRequest("PATCH", "/users/"+strconv.FormatUint(uint64(id), 10), bytes.NewBufferString(body))
	require.NoError(t, err)
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

func TestUpdateUser_KeepsAConcurrentPasswordReset(t *testing.T) {
	db, router := setupRouter(t)
	router.PATCH("/users/:id", withValidated(func() any { return &models.AdminUserUpdateInput{} }), UpdateUser)
	target := models.User{Username: "target", Email: "target@example.com", Password: "old-hash"}
	require.NoError(t, db.Create(&target).Error)
	fired := afterFirstUserLoad(t, db, "UPDATE users SET password = 'new-hash', token_version = token_version + 1 WHERE id = ?", target.ID)

	w := patchUser(t, router, target.ID, `{"email":"Renamed@example.com"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	require.True(t, fired.Load())

	var after models.User
	require.NoError(t, db.First(&after, target.ID).Error)
	assert.Equal(t, "renamed@example.com", after.Email)
	assert.Equal(t, "new-hash", after.Password, "the old password works again")
	assert.Equal(t, target.TokenVersion+1, after.TokenVersion, "revoked sessions' token version is valid again")
}

// A request naming no field still succeeds, advances updated_at and leaves
// every credential alone.
func TestUpdateUser_EmptyRequestOnlyTouchesUpdatedAt(t *testing.T) {
	db, router := setupRouter(t)
	router.PATCH("/users/:id", withValidated(func() any { return &models.AdminUserUpdateInput{} }), UpdateUser)
	target := models.User{Username: "target", Email: "target@example.com", Password: "old-hash", TokenVersion: 3}
	require.NoError(t, db.Create(&target).Error)
	old := time.Date(2001, 1, 1, 0, 0, 0, 0, time.UTC)
	require.NoError(t, db.Model(&target).UpdateColumn("updated_at", old).Error)

	w := patchUser(t, router, target.ID, `{}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var after models.User
	require.NoError(t, db.First(&after, target.ID).Error)
	assert.True(t, after.UpdatedAt.After(old), "updated_at must move")
	assert.Equal(t, "target", after.Username)
	assert.Equal(t, "old-hash", after.Password)
	assert.Equal(t, uint(3), after.TokenVersion)
}

// The account vanishing between the read and the write must not recreate it.
func TestUpdateUser_ConcurrentlyDeletedUserIsNotRecreated(t *testing.T) {
	db, router := setupRouter(t)
	router.PATCH("/users/:id", withValidated(func() any { return &models.AdminUserUpdateInput{} }), UpdateUser)
	target := models.User{Username: "target", Email: "target@example.com", Password: "old-hash"}
	require.NoError(t, db.Create(&target).Error)
	fired := afterFirstUserLoad(t, db, "DELETE FROM users WHERE id = ?", target.ID)

	w := patchUser(t, router, target.ID, `{"email":"renamed@example.com"}`)
	require.True(t, fired.Load())
	assert.Equal(t, http.StatusNotFound, w.Code, w.Body.String())

	var count int64
	require.NoError(t, db.Unscoped().Model(&models.User{}).Where("id = ?", target.ID).Count(&count).Error)
	assert.Zero(t, count)
}

// changePasswordRouter gives "tester" strongPassword and routes ChangePassword
// as that user.
func changePasswordRouter(t *testing.T) (*gorm.DB, *gin.Engine, models.User) {
	t.Helper()
	db, router := setupRouter(t)
	hash, err := services.HashPassword(strongPassword)
	require.NoError(t, err)
	var me models.User
	require.NoError(t, db.First(&me).Error)
	require.NoError(t, db.Model(&me).Update("password", hash).Error)
	router.POST("/change", func(c *gin.Context) {
		c.Set("userID", me.ID)
		c.Set("cfg", config.Config{JWTSecretKey: testJWTSecret, JWTExpiryHours: 1})
		c.Set("validated", &models.ChangePasswordInput{CurrentPassword: strongPassword, NewPassword: strongPasswordAnother})
		ChangePassword(c, &config.Config{})
	})
	return db, router, me
}

// A password change started with the old password must not beat an admin reset
// that commits while it is still hashing (or waiting on the breach check).
func TestChangePassword_DoesNotOverrideAConcurrentAdminReset(t *testing.T) {
	db, router, me := changePasswordRouter(t)
	grant := models.DeviceGrant{UserID: me.ID, TokenHash: "grant-hash", Label: "phone"}
	require.NoError(t, db.Create(&grant).Error)
	now := time.Now()
	require.NoError(t, db.Create(&models.Session{ID: "sess-1", UserID: me.ID, CreatedAt: now, LastSeenAt: now, ExpiresAt: now.Add(time.Hour)}).Error)
	fired := afterFirstUserLoad(t, db, "UPDATE users SET password = 'admin-hash', token_version = token_version + 1 WHERE id = ?", me.ID)

	w := serveRaw(router, "POST", "/change", `{}`)
	require.True(t, fired.Load())
	requireReason(t, w, http.StatusBadRequest, "account_current_password_incorrect")
	assert.Empty(t, w.Result().Cookies(), "no session may be issued")

	var after models.User
	require.NoError(t, db.First(&after, me.ID).Error)
	assert.Equal(t, "admin-hash", after.Password, "the admin's reset was overwritten")
	assert.Equal(t, me.TokenVersion+1, after.TokenVersion)

	var sessions []models.Session
	require.NoError(t, db.Where("user_id = ?", me.ID).Find(&sessions).Error)
	require.Len(t, sessions, 1, "no new session row")
	assert.Nil(t, sessions[0].RevokedAt)
	var reloadedGrant models.DeviceGrant
	require.NoError(t, db.First(&reloadedGrant, grant.ID).Error)
	assert.Nil(t, reloadedGrant.RevokedAt)
	var audits int64
	require.NoError(t, db.Model(&models.AuditEvent{}).Where("operation = ?", models.AuditOpPasswordChange).Count(&audits).Error)
	assert.Zero(t, audits)
}

// The re-issued session must carry the stored token_version, even when another
// request bumped it after the user was read; otherwise the caller is signed out.
func TestChangePassword_ReissuedSessionCarriesStoredTokenVersion(t *testing.T) {
	db, router, me := changePasswordRouter(t)
	fired := afterFirstUserLoad(t, db, "UPDATE users SET token_version = token_version + 1 WHERE id = ?", me.ID)

	w := serveRaw(router, "POST", "/change", `{}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	require.True(t, fired.Load())

	var after models.User
	require.NoError(t, db.First(&after, me.ID).Error)
	assert.Equal(t, me.TokenVersion+2, after.TokenVersion)

	cookies := w.Result().Cookies()
	require.Len(t, cookies, 1)
	claims := jwt.MapClaims{}
	_, _, err := jwt.NewParser().ParseUnverified(cookies[0].Value, claims)
	require.NoError(t, err)
	assert.EqualValues(t, after.TokenVersion, claims["token_version"])
}

// failSecondUserLoad makes the handler's re-read of users (its second read)
// fail.
func failSecondUserLoad(t *testing.T, db *gorm.DB) {
	t.Helper()
	var loads atomic.Int32
	require.NoError(t, db.Callback().Query().Before("gorm:query").Register("test:user_reread_fault", func(tx *gorm.DB) {
		if _, ok := tx.Statement.Dest.(*models.User); ok && loads.Add(1) == 2 {
			_ = tx.AddError(errors.New("injected re-read failure"))
		}
	}))
	t.Cleanup(func() { _ = db.Callback().Query().Remove("test:user_reread_fault") })
}

// A failed re-read rolls the write back rather than answering with stale data.
func TestUpdateUser_ReReadFailureRollsBack(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs: Failed to re-read updated user")
	db, router := setupRouter(t)
	router.PATCH("/users/:id", withValidated(func() any { return &models.AdminUserUpdateInput{} }), UpdateUser)
	target := models.User{Username: "target", Email: "target@example.com", Password: "old-hash"}
	require.NoError(t, db.Create(&target).Error)
	failSecondUserLoad(t, db)

	w := patchUser(t, router, target.ID, `{"email":"renamed@example.com"}`)
	mzErrorCode(t, w, http.StatusInternalServerError, "DATABASE_ERROR")

	require.NoError(t, db.Callback().Query().Remove("test:user_reread_fault"))
	var after models.User
	require.NoError(t, db.First(&after, target.ID).Error)
	assert.Equal(t, "target@example.com", after.Email)
}

func TestChangePassword_ReReadFailureRollsBack(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs: Failed to re-read user after password change")
	db, router, me := changePasswordRouter(t)
	failSecondUserLoad(t, db)

	w := serveRaw(router, "POST", "/change", `{}`)
	mzErrorCode(t, w, http.StatusInternalServerError, "DATABASE_ERROR")
	assert.Empty(t, w.Result().Cookies())

	require.NoError(t, db.Callback().Query().Remove("test:user_reread_fault"))
	var after models.User
	require.NoError(t, db.First(&after, me.ID).Error)
	assert.NoError(t, bcrypt.CompareHashAndPassword([]byte(after.Password), []byte(strongPassword)))
	assert.Equal(t, me.TokenVersion, after.TokenVersion)
}
