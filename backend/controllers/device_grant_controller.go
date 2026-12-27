package controllers

import (
	"errors"
	"fmt"
	"net/http"
	"strconv"

	"mycorrhizal/config"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	apperrors "mycorrhizal/errors"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// ExchangeDeviceGrant (POST /auth/device/session, public + rate-limited) is
// the possession exchange behind "fully biometric login" (issue #722): the
// device proves it holds an unrevoked device grant and receives a fresh
// session JWT — the same cookie shape as a password login. The caller is
// expected to have just passed its local biometric gate; the server cannot
// observe the biometric, only the grant, so this endpoint is rate-limited like
// /login and a revoked/unknown grant is rejected exactly like bad credentials.
func ExchangeDeviceGrant(c *gin.Context, cfg *config.Config) {
	input, appErr := middleware.GetValidated[models.DeviceGrantSessionInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	db := c.MustGet("db").(*gorm.DB)

	var grant models.DeviceGrant
	err := db.Where("token_hash = ? AND revoked_at IS NULL", services.HashDeviceGrantToken(input.DeviceToken)).First(&grant).Error
	if err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrInvalidCredentials())
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("query").WithError(err))
		}
		return
	}

	// The grant's user must still exist and be active — a deleted account's
	// grants mint nothing. (A user row can only vanish between this lookup and
	// the grant's own cascade deleting it first — covered by the deleted-user
	// test whichever order wins, so the branch itself is belt-and-braces.)
	var user models.User
	if err := db.First(&user, grant.UserID).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidCredentials()) // # pragma: no cover — race between user deletion and its grant cascade
		return
	}

	tokenString, err := services.IssueDeviceGrantSession(db, user, grant.ID, cfg, c.Request.UserAgent(), c.ClientIP())
	if err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrInvalidCredentials()) // # pragma: no cover — revoked between the lookup above and the session write
			return                                                         // # pragma: no cover — see above
		}
		apperrors.AbortWithError(c, apperrors.ErrInternal("Could not generate token").WithError(err))
		return
	}

	// T18 audit: a session minted via a device grant counts as a login (issue
	// #381) — same event the password path records, so the trail reads the
	// same way; the grant id is lost here by design (last_used_at carries the
	// activity).
	models.RecordAuditEvent(db, models.AuditEntityAuth, user.Username, models.AuditOpLogin, user.ID)

	// Issue #392: Strict, matching the cookie as set at login. Secure is set
	// unconditionally here (not just when cfg.CookieSecure is on): this
	// endpoint is the mobile bearer-capture path, which always talks TLS in
	// production and has no cookie jar that would reject a Secure cookie over
	// a cleartext dev backend (the value is captured from the Set-Cookie
	// header). The session cookie never travels without the Secure attribute.
	c.SetSameSite(http.SameSiteStrictMode)
	c.SetCookie(
		"auth_token",
		tokenString,
		cfg.JWTExpiryHours*3600,
		"/",
		cfg.CookieDomain,
		true,
		true,
	)

	c.JSON(http.StatusOK, gin.H{
		"language":    user.Language,
		"date_format": user.DateFormat,
		"time_format": user.TimeFormat,
	})
}

// ListDeviceGrants lists the caller's enrolled devices. Never returns the
// token — only enough to recognise and revoke a device.
func ListDeviceGrants(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var grants []models.DeviceGrant
	if err := db.Where("user_id = ? AND revoked_at IS NULL", userID).
		Order("created_at DESC").
		Find(&grants).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		return
	}

	response := make([]models.DeviceGrantResponse, len(grants))
	for i, g := range grants {
		response[i] = deviceGrantToResponse(g)
	}
	c.JSON(http.StatusOK, gin.H{"device_grants": response})
}

// CreateDeviceGrant (protected) mints a grant for the *authenticated* caller
// after re-authentication (see models.DeviceGrantInput): the post-login offer
// rides the fresh-login window, the Settings toggle sends the password (and a
// TOTP code when 2FA is on). The plaintext token is returned exactly once.
func CreateDeviceGrant(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	input, appErr := middleware.GetValidated[models.DeviceGrantInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	var user models.User
	if err := db.First(&user, userID).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query user").WithError(err))
		return
	}
	// A grant is a passwordless sign-in credential: minting one needs
	// re-authentication (password, plus a live TOTP/recovery code or passkey
	// assertion when any second factor is enrolled) or the post-login window.
	// OIDC-provisioned accounts hold no local password to re-prove, so they
	// keep the session-only bar for now.
	if !isOIDCUser(user) {
		cfg := currentConfig(c)
		methods, err := services.SecondFactorMethods(db, user)
		if err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("query second factors").WithError(err))
			return
		}
		needFactor := len(methods) > 0
		var waUser *services.WebAuthnUser
		if needFactor {
			waUser, _, err = services.LoadWebAuthnUser(db, user)
			if err != nil {
				apperrors.AbortWithError(c, apperrors.ErrDatabase("query passkeys").WithError(err))
				return
			}
		}
		in := reauthInput{
			CurrentPassword: input.CurrentPassword,
			secondFactorProofInput: secondFactorProofInput{
				Code:      input.Code,
				Assertion: input.Assertion,
			},
		}
		if !requireReauthentication(c, db, &cfg, &user, waUser, in, needFactor, services.FreshLoginEnrolment) {
			return
		}
	}

	// Issue #4021: the enrolling session's device now holds this grant, so link
	// the two. An API-token caller has no session to link.
	var grant *models.DeviceGrant
	var plaintext string
	err := db.Transaction(func(tx *gorm.DB) error {
		var err error
		grant, plaintext, err = services.CreateDeviceGrant(tx, userID, input.Label)
		if err != nil {
			return err
		}
		sid := currentSessionID(c)
		if sid == "" {
			return nil
		}
		return services.SetSessionDeviceGrant(tx, userID, sid, grant.ID)
	})
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("create").WithError(err))
		return
	}

	c.JSON(http.StatusCreated, models.DeviceGrantCreateResponse{
		DeviceGrantResponse: deviceGrantToResponse(*grant),
		Token:               plaintext,
	})
}

// RevokeDeviceGrant revokes one of the caller's grants by id. Ownership is
// scoped by user_id, so a caller can only ever revoke its own device.
func RevokeDeviceGrant(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	idParam := c.Param("id")
	id, err := strconv.ParseUint(idParam, 10, 64)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("id", "must be a positive integer").WithReason(apperrors.ReasonIntegrationIdInvalid, nil))
		return
	}

	var grant models.DeviceGrant
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&grant).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrNotFound("Device grant"))
		return
	}

	if _, err := revokeDeviceGrants(c, db, userID, []uint{grant.ID}); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update"))
		return
	}

	// T18 audit: device-grant revocation, under the auth lifecycle entity.
	auditDeviceGrantRevocations(db, []uint{grant.ID}, userID)

	c.JSON(http.StatusOK, gin.H{"message": "Device grant revoked successfully"})
}

// RevokeAllDeviceGrants ends every standing grant for the caller at once —
// the "lost phone" path, mirroring RevokeAllApiTokens.
func RevokeAllDeviceGrants(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	ids, err := services.ActiveDeviceGrantIDs(db, userID, nil)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		return
	}

	revoked, err := revokeDeviceGrants(c, db, userID, ids)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update"))
		return
	}

	auditDeviceGrantRevocations(db, ids, userID)

	c.JSON(http.StatusOK, gin.H{"revoked": revoked})
}

// LinkDeviceGrant (POST /auth/device/grants/link, protected) records that the
// caller's current session belongs to the device holding this grant (issue
// #4021). The app calls it after any interactive login, so that revoking that
// session also revokes its biometric sign-in. A grant that is unknown, revoked
// or someone else's is a 404, never a 401, which the app would read as an
// expired session.
func LinkDeviceGrant(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	input, appErr := middleware.GetValidated[models.DeviceGrantLinkInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	if err := services.LinkSessionDeviceGrant(db, userID, currentSessionID(c), input.DeviceToken); err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Device grant"))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("update").WithError(err))
		}
		return
	}

	c.JSON(http.StatusOK, gin.H{"message": "Device grant linked"})
}

// revokeDeviceGrants revokes grants and their linked sessions in one
// transaction, keeping the caller's own session (issue #4021).
func revokeDeviceGrants(c *gin.Context, db *gorm.DB, userID uint, ids []uint) (int64, error) {
	var revoked int64
	err := db.Transaction(func(tx *gorm.DB) error {
		var err error
		revoked, err = services.RevokeDeviceGrants(tx, userID, ids, currentSessionID(c))
		return err
	})
	return revoked, err
}

func auditDeviceGrantRevocations(db *gorm.DB, ids []uint, actorID uint) {
	for _, id := range ids {
		models.RecordAuditEvent(db, models.AuditEntityAuth, fmt.Sprintf("device_grant:%d", id), models.AuditOpRevoke, actorID)
	}
}

func deviceGrantToResponse(g models.DeviceGrant) models.DeviceGrantResponse {
	return models.DeviceGrantResponse{
		ID:         g.ID,
		Label:      g.Label,
		CreatedAt:  g.CreatedAt,
		LastUsedAt: g.LastUsedAt,
		RevokedAt:  g.RevokedAt,
	}
}
