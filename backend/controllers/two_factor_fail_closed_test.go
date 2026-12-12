package controllers

import (
	"net/http"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #3458 (decision A): enabling or disabling 2FA ends every device grant
// and session in the SAME transaction. A revocation failure rolls the 2FA
// change back and answers 500, so a stolen grant or session is never left
// alive beside a changed second-factor posture.

// failClosedEnv builds a bare router (no AuthMiddleware: hiding the sessions
// table would make the middleware itself fail) for a user whose TOTP secret is
// stored and, when enabled, confirmed.
func failClosedEnv(t *testing.T, enabled bool) (*gorm.DB, *gin.Engine, models.User, string) {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	isolateAccountLimiter(t)
	db := dbtest.New(t)
	cfg := config.Config{JWTSecretKey: testJWTSecret, JWTExpiryHours: 24}

	const secret = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
	enc, err := services.EncryptCredential(cfg.JWTSecretKey, secret)
	require.NoError(t, err)
	name := strings.ToLower("tfc_" + strings.ReplaceAll(strings.TrimPrefix(t.Name(), "Test"), "/", "_"))
	if len(name) > 50 {
		name = name[:50]
	}
	user := models.User{Username: name, Email: name + "@example.com", Password: strongPassword,
		TOTPEnabled: enabled, TOTPSecretEncrypted: &enc}
	require.NoError(t, db.Create(&user).Error)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", user.ID)
		c.Set("cfg", cfg)
		c.Next()
	})
	router.POST("/confirm", ConfirmTwoFactor)
	router.POST("/disable", DisableTwoFactor)
	return db, router, user, secret
}

func TestConfirmTwoFactor_RevocationFailureRollsBackEnablement(t *testing.T) {
	for _, table := range []string{"sessions", "device_grants"} {
		t.Run(table, func(t *testing.T) {
			db, router, user, secret := failClosedEnv(t, false)
			// A live grant that a half-applied enablement would leave alive.
			_, _, err := services.CreateDeviceGrant(db, user.ID, "phone")
			require.NoError(t, err)
			dbtest.HideTable(t, db, table)

			code := totpCode(t, secret)
			w, _ := doRequest(router, sessionRequest("POST", "/confirm", map[string]string{"code": code}, ""))
			require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

			var stored models.User
			require.NoError(t, db.First(&stored, user.ID).Error)
			assert.False(t, stored.TOTPEnabled, "a failed revocation must not leave 2FA enabled")
			assert.Nil(t, stored.TOTPConfirmedAt)
			assert.Nil(t, stored.TOTPLastUsedStep, "the rolled-back attempt must not burn the code")
			assert.Equal(t, user.TokenVersion, stored.TokenVersion, "token_version bump rolled back")
			var codes int64
			require.NoError(t, db.Model(&models.RecoveryCode{}).Where("user_id = ?", user.ID).Count(&codes).Error)
			assert.Zero(t, codes, "no recovery codes persisted by the rolled-back enablement")
		})
	}
}

func TestConfirmTwoFactor_RetrySucceedsAfterRolledBackAttempt(t *testing.T) {
	db, router, user, secret := failClosedEnv(t, false)
	_, _, err := services.CreateDeviceGrant(db, user.ID, "phone")
	require.NoError(t, err)
	code := totpCode(t, secret)

	dbtest.HideTable(t, db, "sessions")
	w, _ := doRequest(router, sessionRequest("POST", "/confirm", map[string]string{"code": code}, ""))
	require.Equal(t, http.StatusInternalServerError, w.Code)
	require.NoError(t, db.Exec(`ALTER TABLE "sessions__hidden_by_test" RENAME TO "sessions"`).Error)

	// Same code: the failed attempt rolled back its single-use burn.
	w, _ = doRequest(router, sessionRequest("POST", "/confirm", map[string]string{"code": code}, ""))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var grant models.DeviceGrant
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&grant).Error)
	assert.NotNil(t, grant.RevokedAt, "a successful enablement revokes device grants")
}

func TestDisableTwoFactor_RevocationFailureRollsBackDisable(t *testing.T) {
	for _, table := range []string{"sessions", "device_grants"} {
		t.Run(table, func(t *testing.T) {
			db, router, user, secret := failClosedEnv(t, true)
			dbtest.HideTable(t, db, table)

			w, _ := doRequest(router, sessionRequest("POST", "/disable", map[string]string{"code": totpCode(t, secret)}, ""))
			require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

			var stored models.User
			require.NoError(t, db.First(&stored, user.ID).Error)
			assert.True(t, stored.TOTPEnabled, "a failed revocation must not leave 2FA disabled")
			assert.NotNil(t, stored.TOTPSecretEncrypted)
			assert.Equal(t, user.TokenVersion, stored.TokenVersion, "token_version bump rolled back")
		})
	}
}

// A user deleted between the password step and the TOTP step must get the same
// 401 as an invalid challenge, not a 500 or a login.
func TestComplete2FALogin_UserDeletedBetweenPasswordAndTOTP(t *testing.T) {
	db, router, cfg, user := twoFactorTestEnv(t)
	secret, _, _ := enableTwoFactor(t, db, router, cfg, user)

	w, cookies := doRequest(router, mustPost("/login", map[string]string{
		"identifier": user.Username, "password": strongPassword,
	}))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	pending := cookies["2fa_pending"]
	require.NotNil(t, pending)

	require.NoError(t, db.Unscoped().Delete(&models.User{}, user.ID).Error)

	req := sessionRequest("POST", "/login/2fa", map[string]string{"code": totpCodeAt(t, secret, time.Now())}, "")
	req.AddCookie(&http.Cookie{Name: "2fa_pending", Value: pending.Value})
	w, cookies = doRequest(router, req)
	assert.Equal(t, http.StatusUnauthorized, w.Code, w.Body.String())
	assert.Nil(t, cookies["auth_token"], "no session for a deleted user")
}
