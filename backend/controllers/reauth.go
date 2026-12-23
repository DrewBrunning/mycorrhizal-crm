package controllers

import (
	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"golang.org/x/crypto/bcrypt"
	"gorm.io/gorm"
)

// reauthInput is the re-authentication half of a passwordless-enrolment
// request body: the account password plus, when the account needs it, a live
// second-factor proof.
type reauthInput struct {
	CurrentPassword string `json:"current_password"`
	secondFactorProofInput
}

func (in reauthInput) empty() bool {
	return in.CurrentPassword == "" && in.Code == "" && len(in.Assertion) == 0
}

// requireReauthentication gates enrolling a passwordless sign-in credential:
// a passkey (WebAuthnRegisterBegin) or an Android device grant
// (CreateDeviceGrant). purpose picks which fresh-login window the caller may
// consume. Either of two things satisfies it:
//
//   - the caller's session was minted by an interactive sign-in less than
//     services.FreshLoginWindow ago and has not used its window yet (the
//     post-login enrolment offer). Only a request that carries no credentials
//     consumes it, so a Settings request with a typo'd password never burns
//     the window; or
//   - requirePasswordReauthentication: the account password and, when the
//     account holds a second factor, a live proof.
//
// Returns false after aborting the request.
func requireReauthentication(c *gin.Context, db *gorm.DB, cfg *config.Config, user *models.User, waUser *services.WebAuthnUser, in reauthInput, needFactor bool, purpose services.FreshLoginPurpose) bool {
	if in.empty() {
		if sid, _ := c.Get("sessionID"); sid != nil {
			if s, ok := sid.(string); ok && services.DefaultFreshLogins.Take(s, purpose) {
				return true
			}
		}
	}
	return requirePasswordReauthentication(c, db, cfg, user, waUser, in, needFactor)
}

// requirePasswordReauthentication demands the account password
// (current_password) and, when needFactor says the account holds a second
// factor, a live proof (code or assertion) checked by requireSecondFactorProof.
// No fresh-login window satisfies it. ApproveDeviceAuth calls it directly: an
// approval hands a token to another device, and the approval link can be built
// by whoever started the flow, so a recent sign-in proves nothing about intent
// (#3774).
//
// A wrong password counts toward the same per-account proof bucket as a wrong
// code (secondFactorProofLockKey), so a stolen session cannot guess either.
// Returns false after aborting the request.
func requirePasswordReauthentication(c *gin.Context, db *gorm.DB, cfg *config.Config, user *models.User, waUser *services.WebAuthnUser, in reauthInput, needFactor bool) bool {
	if in.CurrentPassword == "" {
		apperrors.AbortWithError(c, apperrors.ErrMissingField("current_password"))
		return false
	}
	limiter := middleware.GetAccountRateLimiter()
	key := secondFactorProofLockKey(user.ID)
	if locked, secs := limiter.IsLocked(key); locked {
		abortLocked(c, secs, "Too many failed verification attempts. Please try again later.")
		return false
	}
	if bcrypt.CompareHashAndPassword([]byte(user.Password), []byte(in.CurrentPassword)) != nil {
		if locked, secs := limiter.RecordFailedAttempt(key); locked {
			abortLocked(c, secs, "Too many failed verification attempts. Please try again later.")
			return false
		}
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("current_password", "Current password is incorrect").WithReason(apperrors.ReasonAccountCurrentPasswordIncorrect, nil))
		return false
	}
	if !needFactor {
		limiter.RecordSuccessfulLogin(key)
		return true
	}
	if in.Code == "" && len(in.Assertion) == 0 {
		apperrors.AbortWithError(c, apperrors.ErrMissingField("code"))
		return false
	}
	return requireSecondFactorProof(c, db, cfg, user, waUser, in.secondFactorProofInput, proofOptions{field: "code"})
}
