package controllers

import (
	stdcontext "context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"time"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/i18n"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/fireandforget"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"golang.org/x/crypto/bcrypt"
	"gorm.io/gorm"
)

func RegisterUser(cfg *config.Config) gin.HandlerFunc {
	return func(context *gin.Context) {
		if cfg.RegistrationDisabled {
			context.JSON(http.StatusForbidden, gin.H{"error": gin.H{
				"code":        "registration_disabled",
				"message":     "Registration is disabled.",
				"reason_code": string(apperrors.ReasonAuthRegistrationDisabled),
			}})
			return
		}

		// Get validated registration input from middleware
		// Uses UserRegistrationInput DTO which intentionally excludes IsAdmin to prevent mass assignment
		input, err := middleware.GetValidated[models.UserRegistrationInput](context)
		if err != nil {
			apperrors.AbortWithError(context, err)
			return
		}

		if cfg.HIBPCheckEnabled {
			if breached, _ := services.CheckPasswordBreached(context.Request.Context(), input.Password); breached {
				apperrors.AbortWithError(context, apperrors.ErrInvalidInput("password",
					"This password has appeared in a known data breach; please choose a different one.").
					WithReason(apperrors.ReasonAuthPasswordBreached, nil))
				return
			}
		}

		hashedPassword, hashErr := services.HashPassword(input.Password)
		if hashErr != nil {
			if errors.Is(hashErr, services.ErrPasswordTooLong) {
				apperrors.AbortWithError(context, apperrors.ErrValidation(hashErr.Error()).WithReason(apperrors.ReasonAuthPasswordTooLong, nil))
			} else {
				apperrors.AbortWithError(context, apperrors.ErrInternal("Could not hash password").WithError(hashErr))
			}
			return
		}

		db := context.MustGet("db").(*gorm.DB)

		// Grant admin to the first registered user. The count and insert share
		// one transaction: the production DSN's _txlock=immediate takes
		// SQLite's write lock at BEGIN (backend trap 9), so concurrent first
		// registrations serialize and only the first observes zero users.
		// A failed Count must abort: left unchecked, userCount stays 0 and a
		// transient DB error would grant admin to a non-first registrant.
		var user models.User
		txErr := db.Transaction(func(tx *gorm.DB) error {
			var userCount int64
			if err := tx.Model(&models.User{}).Count(&userCount).Error; err != nil {
				return apperrors.ErrDatabase("count users").WithError(err)
			}

			user = models.User{
				Username: strings.ToLower(input.Username),
				Email:    strings.ToLower(input.Email),
				Password: hashedPassword,
				Language: input.Language,
				IsAdmin:  userCount == 0,
			}
			if err := tx.Create(&user).Error; err != nil {
				return apperrors.ErrAlreadyExists("User").WithDetails("email", user.Email)
			}
			return nil
		})
		if txErr != nil {
			var appErr *apperrors.AppError
			if errors.As(txErr, &appErr) {
				apperrors.AbortWithError(context, appErr)
			} else {
				apperrors.AbortWithError(context, apperrors.ErrDatabase("register user").WithError(txErr)) // # pragma: no cover — the closure only returns *AppError; Transaction's own begin/commit failure is not injectable
			}
			return
		}

		// T18 audit: account creation is an auth lifecycle event (issue #381).
		models.RecordAuditEvent(db, models.AuditEntityUser, fmt.Sprintf("%d", user.ID), models.AuditOpRegister, user.ID)

		// Create the user's default self-contact.
		if err := services.EnsureSelfContact(db, &user); err != nil {
			logger.FromContext(context).Error().Err(err).Uint("user_id", user.ID).
				Msg("Failed to create self contact during registration")
		}

		context.JSON(http.StatusCreated, gin.H{"message": "User registered successfully"})
	}
}

// LoginInput represents the DTO for login requests
type LoginInput struct {
	Identifier string `json:"identifier"` // Can be username or email
	Email      string `json:"email"`      // Legacy field for backward compatibility
	Password   string `json:"password"`
}

func LoginUser(context *gin.Context, cfg *config.Config) {
	var input LoginInput
	var foundUser models.User

	err := context.ShouldBindJSON(&input)
	if err != nil {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("", err.Error()).WithReason(apperrors.ReasonAuthLoginRequestInvalid, map[string]any{"reason": err.Error()}))
		return
	}

	// Support both "identifier" and legacy "email" field
	identifier := input.Identifier
	if identifier == "" {
		identifier = input.Email
	}

	if identifier == "" {
		apperrors.AbortWithError(context, apperrors.ErrMissingField("identifier"))
		return
	}

	// Normalize to lowercase for case-insensitive matching
	identifier = strings.ToLower(identifier)

	if input.Password == "" {
		apperrors.AbortWithError(context, apperrors.ErrMissingField("password"))
		return
	}

	// Check login rate limiting before attempting authentication. Issue #867:
	// the lockout is keyed on (identifier, client IP), so a failed run only
	// denies the source that caused it — an attacker who knows the identifier
	// can't lock the legitimate user out from their own IP.
	clientIP := context.ClientIP()
	accountLimiter := middleware.GetAccountRateLimiter()

	db := context.MustGet("db").(*gorm.DB)

	// Check if identifier contains @ to determine if it's an email or username
	var query *gorm.DB
	if strings.Contains(identifier, "@") {
		query = db.Where("email = ?", identifier)
	} else {
		query = db.Where("username = ?", identifier)
	}

	lookupErr := query.First(&foundUser).Error
	if lookupErr != nil && !errors.Is(lookupErr, gorm.ErrRecordNotFound) {
		apperrors.AbortWithError(context, apperrors.ErrDatabase("Failed to query user").WithError(lookupErr))
		return
	}
	// GHSA-vc54-fx27-hrjw: the lockout budget belongs to the account, so a
	// resolved identifier is keyed on the username (the key /login/2fa and the
	// passkey step already use) whichever of username or email was typed. An
	// unknown identifier keeps the typed string, so locked and unlocked
	// responses look the same for registered and unregistered identifiers.
	if lookupErr == nil {
		identifier = foundUser.Username
	}
	if isLocked, remainingSecs := accountLimiter.IsLoginLocked(identifier, clientIP); isLocked {
		abortLoginLocked(context, remainingSecs)
		return
	}

	if err := lookupErr; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			// Issue #862: spend the same bcrypt cost as a real wrong-password
			// attempt so response timing can't be used to tell a registered
			// identifier from an unregistered one.
			services.SpendDummyPasswordHash(input.Password)
			// Record failed attempt even for non-existent users to prevent enumeration
			accountLimiter.RecordLoginFailure(identifier, clientIP)
			apperrors.AbortWithError(context, apperrors.ErrInvalidCredentials())
		} else {
			apperrors.AbortWithError(context, apperrors.ErrDatabase("Failed to query user").WithError(err))
		}
		return
	}

	// Compare the hashed password
	if err := bcrypt.CompareHashAndPassword([]byte(foundUser.Password), []byte(input.Password)); err != nil {
		// T18 audit: failed authentication for a known account (issue #381).
		// Unknown-identifier failures are intentionally not audited — the
		// account id is unknown and the design deliberately cannot
		// distinguish them (anti-enumeration); they stay in the request log.
		models.RecordAuditEvent(db, models.AuditEntityAuth, foundUser.Username, models.AuditOpLoginFailed, foundUser.ID)
		// Record failed attempt for password mismatch
		isLocked, lockoutSecs := accountLimiter.RecordLoginFailure(identifier, clientIP)
		if isLocked {
			abortLoginLocked(context, lockoutSecs)
			return
		}
		apperrors.AbortWithError(context, apperrors.ErrInvalidCredentials())
		return
	}

	// N8: account has 2FA enabled (TOTP and/or, issue #593, a passkey) — the password alone must not mint a
	// session. Issue a short-lived, single-purpose challenge (no usable
	// session, purpose=2fa JWT in an httpOnly cookie) and demand a TOTP or
	// recovery code via POST /login/2fa before the real auth_token cookie.
	methods, err := services.SecondFactorMethods(db, foundUser)
	if err != nil {
		apperrors.AbortWithError(context, apperrors.ErrDatabase("Failed to query second factors").WithError(err))
		return
	}
	if len(methods) > 0 {
		// Issue #2048: do NOT clear the shared (username, client-IP) failure
		// bucket on a password-only success here. Otherwise an attacker who
		// knows the password can alternate this step with a wrong /login/2fa
		// code and never trip the second-factor lockout. Complete2FALogin
		// clears the bucket once the second factor actually succeeds.
		pendingToken, err := services.Generate2FAChallengeToken(foundUser, cfg)
		if err != nil {
			apperrors.AbortWithError(context, apperrors.ErrInternal("Could not generate two-factor challenge").WithError(err))
			return
		}
		// Issue #392: Strict, not Lax — this cookie is only ever read by a
		// same-origin XHR from POST /login/2fa, never across a top-level
		// cross-site navigation (unlike the OIDC state cookies in
		// oidc_controller.go, which must stay Lax).
		context.SetSameSite(http.SameSiteStrictMode)
		context.SetCookie(
			"2fa_pending",    // name
			pendingToken,     // value
			600,              // maxAge in seconds (short-lived challenge)
			"/",              // path
			cfg.CookieDomain, // domain
			cfg.CookieSecure, // secure
			true,             // httpOnly
		)
		context.JSON(http.StatusOK, gin.H{"two_factor_required": true, "methods": methods})
		return
	}

	// A completed password-only login is a real success, so clear the failed
	// attempt tracking for this (identifier, IP). Accounts that require a
	// second factor clear it in Complete2FALogin instead (issue #2048).
	accountLimiter.RecordLoginSuccess(identifier, clientIP)

	// Mint the server-side session row (issue #866) and a JWT carrying its id.
	tokenString, err := services.IssueInteractiveSession(db, foundUser, cfg, context.Request.UserAgent(), context.ClientIP())
	if err != nil {
		apperrors.AbortWithError(context, apperrors.ErrInternal("Could not generate token").WithError(err))
		return
	}

	// T18 audit: successful password authentication (issue #381) — only after
	// the session token is actually minted. For 2FA accounts the session is
	// not minted until Complete2FALogin succeeds, which records the same
	// event, so "login" here always means a real session was issued.
	models.RecordAuditEvent(db, models.AuditEntityAuth, foundUser.Username, models.AuditOpLogin, foundUser.ID)

	// Set httpOnly cookie with the JWT token
	maxAge := cfg.JWTExpiryHours * 3600 // Convert hours to seconds
	// Issue #392: Strict — closes the residual sibling-subdomain/CSRF gap
	// left by Lax. Only ever read by same-origin XHR from the SPA.
	context.SetSameSite(http.SameSiteStrictMode)
	context.SetCookie(
		"auth_token",     // name
		tokenString,      // value
		maxAge,           // maxAge in seconds
		"/",              // path
		cfg.CookieDomain, // domain (empty = current domain)
		cfg.CookieSecure, // secure (true = HTTPS only)
		true,             // httpOnly (not accessible via JavaScript)
	)

	// Return user preferences (token is now in httpOnly cookie)
	context.JSON(http.StatusOK, gin.H{
		"language":    foundUser.Language,
		"date_format": foundUser.DateFormat,
		"time_format": foundUser.TimeFormat,
	})
}

// LogoutUser clears the auth cookies to log out the user, and — if this
// session was authenticated via OIDC — also returns a redirect_url to the
// provider's RP-Initiated Logout endpoint so the IdP's own session ends too
// (otherwise "Sign in with SSO" would silently re-authenticate without a
// prompt). Local logout always succeeds regardless of whether the IdP round
// trip can be built.
func LogoutUser(context *gin.Context, cfg *config.Config, oidcProvider *services.OIDCProvider) {
	log := logger.FromContext(context)

	// Issue #866: revoke this device's server-side session row so a copy of
	// the auth_token cookie made before logout stops working immediately,
	// instead of staying valid for its whole absolute expiry. Best-effort and
	// scoped to *this* session only (per-device logout) — /logout runs
	// outside AuthMiddleware, so the sid is read from the cookie's own signed
	// token. A missing/invalid token or a failing store just means the cookie
	// clear below is the only effect, exactly as before.
	if raw, err := context.Cookie("auth_token"); err == nil {
		if sid := services.SessionIDFromToken(raw, cfg); sid != "" {
			db := context.MustGet("db").(*gorm.DB)
			if err := services.RevokeSession(db, sid); err != nil {
				log.Error().Err(err).Msg("logout: failed to revoke session row") // # pragma: no cover — best-effort; only a failing store trips this
			}
		}
	}

	// Issue #392: Strict, matching the cookie as set at login.
	context.SetSameSite(http.SameSiteStrictMode)
	context.SetCookie("auth_token", "", -1, "/", cfg.CookieDomain, cfg.CookieSecure, true)

	idTokenCookie, idTokenErr := context.Cookie("id_token")
	context.SetCookie("id_token", "", -1, "/", cfg.CookieDomain, cfg.CookieSecure, true)

	if oidcProvider != nil && idTokenErr == nil && idTokenCookie != "" {
		redirectURL, err := buildEndSessionRedirect(oidcProvider, cfg, idTokenCookie)
		if err != nil {
			log.Warn().Err(err).Msg("OIDC: failed to build RP-Initiated Logout redirect, falling back to local-only logout")
		} else if redirectURL != "" {
			context.JSON(http.StatusOK, gin.H{"message": "Logged out successfully", "redirect_url": redirectURL})
			return
		}
	}

	context.JSON(http.StatusOK, gin.H{"message": "Logged out successfully"})
}

// buildEndSessionRedirect builds the provider's RP-Initiated Logout URL
// (id_token_hint + post_logout_redirect_uri). Returns "" (no error) if the
// provider doesn't advertise an end_session_endpoint — not every IdP
// supports RP-Initiated Logout.
func buildEndSessionRedirect(provider *services.OIDCProvider, cfg *config.Config, idTokenHint string) (string, error) {
	endSessionEndpoint, err := provider.EndSessionEndpoint()
	if err != nil {
		return "", err
	}
	if endSessionEndpoint == "" {
		return "", nil
	}

	u, err := url.Parse(endSessionEndpoint)
	if err != nil {
		return "", err
	}

	q := u.Query()
	q.Set("id_token_hint", idTokenHint)
	q.Set("post_logout_redirect_uri", cfg.OIDC.PostLogoutRedirectURL)
	u.RawQuery = q.Encode()

	return u.String(), nil
}

// CheckPasswordStrength evaluates password strength without registration
func CheckPasswordStrength(context *gin.Context) {
	var request struct {
		Password string `json:"password" binding:"required"`
	}

	if err := context.ShouldBindJSON(&request); err != nil {
		apperrors.AbortWithError(context, apperrors.ErrMissingField("password"))
		return
	}

	strength := middleware.EvaluatePasswordStrength(request.Password)
	context.JSON(http.StatusOK, strength)
}

// RequestPasswordReset generates a reset token and sends instructions to the user.
func RequestPasswordReset(context *gin.Context, cfg *config.Config) {
	// Check if demo mode is enabled - password changes are disabled in demo
	if cfg.DemoMode {
		apperrors.AbortWithError(context, apperrors.ErrForbidden("Password changes are disabled in demo mode").WithReason(apperrors.ReasonAuthPasswordChangeDisabledDemo, nil))
		return
	}

	log := logger.FromContext(context)

	validated, exists := context.Get("validated")
	if !exists {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("", "validation data not found").WithReason(apperrors.ReasonValidationDataNotFound, nil))
		return
	}

	inputPtr, ok := validated.(*models.PasswordResetRequestInput)
	if !ok || inputPtr == nil {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("", "invalid validation data type").WithReason(apperrors.ReasonValidationDataTypeInvalid, nil))
		return
	}
	input := *inputPtr

	// Normalize email to lowercase for case-insensitive matching
	email := strings.ToLower(input.Email)

	db := context.MustGet("db").(*gorm.DB)

	// Issue #1473: the response MUST NOT branch on whether the account exists,
	// on the outcome of the persist or the send, or (#1569) on the cooldown.
	// Every path answers this same 200.
	const resetAccepted = "If an account exists, password reset instructions were sent"

	var user models.User
	if err := db.Where("email = ?", email).First(&user).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			context.JSON(http.StatusOK, gin.H{"message": resetAccepted})
			return
		}

		log.Error().Err(err).Msg("Failed to lookup user for password reset")
		apperrors.AbortWithError(context, apperrors.ErrDatabase("query user").WithError(err))
		return
	}

	// Issue #4065: an account with no local password (OIDC-provisioned) must
	// not acquire one through email reset, which would bypass the IdP's MFA,
	// disablement and linking policy. Answer exactly like an unknown email
	// right here so the request still does one SELECT before responding (no
	// timing oracle, #1554/#1569); issue no token and send no email.
	if user.Password == "" {
		log.Info().Uint("user_id", user.ID).Msg("Password reset request refused: account has no local password")
		context.JSON(http.StatusOK, gin.H{"message": resetAccepted})
		return
	}

	now := clock.FromContext(context).Now()

	// Issue #1569: at most one reset email per account per cooldown. The
	// endpoint is only per-IP rate limited, so a caller spread over several
	// IPs could otherwise mail one victim repeatedly. The authoritative check
	// is repeated inside the background transaction below (two requests can
	// both pass this one); this early return just skips the token work.
	if services.PasswordResetThrottled(user.PasswordResetRequestedAt, now) {
		log.Info().Uint("user_id", user.ID).Msg("Password reset request throttled by the per-account cooldown")
		context.JSON(http.StatusOK, gin.H{"message": resetAccepted})
		return
	}

	token, hash, err := services.GeneratePasswordResetToken()
	if err != nil {
		log.Error().Err(err).Msg("Failed to generate password reset token")
		apperrors.AbortWithError(context, apperrors.ErrInternal("Could not generate password reset token").WithError(err))
		return
	}
	expires := services.PasswordResetExpiryFrom(now)

	// Issues #1554 and #1569: everything that touches the database or the mail
	// transport for a known account runs off the request path. An unknown,
	// throttled or fresh request then does the same work before answering (one
	// SELECT), so neither a slow mail send (#1554) nor the token write's WAL
	// fsync (#1569) is a timing oracle for "this email is registered". The
	// request context is cancelled once the handler returns, so failures are
	// recorded under context.Background(). Persist and send failures are
	// logged at ERROR and recorded as a system_event so the operator still
	// sees them (#1473).
	//
	// Issue #4066: gin.Context is reused after the handler returns, so capture
	// everything the background closure needs as locals before launching it,
	// and give the outbound email its own timeout-bounded context instead of
	// the request context (which net/http cancels as soon as the response is
	// written).
	runUserID := user.ID
	runNow := now
	runToken := token
	runHash := hash
	runExpires := expires
	runLog := log
	runDB := db
	runCfg := cfg
	fireandforget.Run(func() {
		var (
			claimed             bool
			userEmail, userLang string
		)
		// _txlock=immediate makes BEGIN take the write lock, so concurrent
		// requests for one account serialize here: the second re-reads the
		// first's password_reset_requested_at and is throttled.
		err := runDB.Transaction(func(tx *gorm.DB) error {
			var u models.User
			if err := tx.First(&u, runUserID).Error; err != nil {
				return err
			}
			if services.PasswordResetThrottled(u.PasswordResetRequestedAt, runNow) {
				return nil
			}
			if err := tx.Model(&u).UpdateColumns(map[string]any{
				"password_reset_token_hash":   runHash,
				"password_reset_expires_at":   runExpires,
				"password_reset_requested_at": runNow,
			}).Error; err != nil {
				return err
			}
			// T18/issue #411 audit: reset requested for a known account
			// (operator-only, never part of the response).
			models.RecordAuditEvent(tx, models.AuditEntityUser, fmt.Sprintf("%d", runUserID), models.AuditOpPasswordResetRequested, runUserID)
			claimed, userEmail, userLang = true, u.Email, u.Language
			return nil
		})
		if err != nil {
			runLog.Error().Err(err).Uint("user_id", runUserID).Msg("Failed to persist password reset token")
			recordPasswordResetFailure(stdcontext.Background(), runDB, runUserID, "persist_token", err)
			return
		}
		if !claimed {
			runLog.Info().Uint("user_id", runUserID).Msg("Password reset request throttled by the per-account cooldown")
			return
		}
		sendCtx, cancel := stdcontext.WithTimeout(stdcontext.Background(), 30*time.Second)
		defer cancel()
		if err := services.SendPasswordResetEmail(sendCtx, userEmail, runToken, userLang, runCfg); err != nil {
			runLog.Error().Err(err).Uint("user_id", runUserID).Msg("Failed to send password reset email")
			recordPasswordResetFailure(stdcontext.Background(), runDB, runUserID, "send_email", err)
		}
	})

	context.JSON(http.StatusOK, gin.H{"message": resetAccepted})
}

// recordPasswordResetFailure records an operator-visible system_event for a
// password-reset request that could not be completed for a known account,
// without altering the (non-enumerating) HTTP response (issue #1473).
func recordPasswordResetFailure(ctx stdcontext.Context, db *gorm.DB, userID uint, stage string, err error) {
	uid := userID
	models.RecordSystemEvent(ctx, db, models.SystemEvent{
		EventType: models.SysEventIntegrationFailed,
		Component: logger.ComponentEmail,
		Operation: "password_reset_request",
		Result:    models.SysResult(logger.ResultFailure),
		Error:     err.Error(),
		Detail:    "stage=" + stage,
		UserID:    &uid,
	})
}

// ConfirmPasswordReset validates the token and updates the password.
func ConfirmPasswordReset(context *gin.Context, cfg *config.Config) {
	// Check if demo mode is enabled - password changes are disabled in demo
	if cfg.DemoMode {
		apperrors.AbortWithError(context, apperrors.ErrForbidden("Password changes are disabled in demo mode").WithReason(apperrors.ReasonAuthPasswordChangeDisabledDemo, nil))
		return
	}

	log := logger.FromContext(context)

	validated, exists := context.Get("validated")
	if !exists {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("", "validation data not found").WithReason(apperrors.ReasonValidationDataNotFound, nil))
		return
	}

	inputPtr, ok := validated.(*models.PasswordResetConfirmInput)
	if !ok || inputPtr == nil {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("", "invalid validation data type").WithReason(apperrors.ReasonValidationDataTypeInvalid, nil))
		return
	}
	input := *inputPtr

	db := context.MustGet("db").(*gorm.DB)

	tokenHash := services.HashPasswordResetToken(input.Token)

	var user models.User
	if err := db.Where("password_reset_token_hash = ?", tokenHash).First(&user).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(context, apperrors.ErrInvalidInput("token", "Password reset token is invalid or expired").WithReason(apperrors.ReasonAuthResetTokenInvalid, nil))
			return
		}

		log.Error().Err(err).Msg("Failed to lookup password reset token")
		apperrors.AbortWithError(context, apperrors.ErrDatabase("query user").WithError(err))
		return
	}

	// Issue #4065: an OIDC-only account has no local password and must never
	// gain one through reset, including tokens issued before the request-side
	// refusal landed. Refuse with the same invalid-token error as any other
	// unusable token, before hashing or writing anything.
	if user.Password == "" {
		log.Info().Uint("user_id", user.ID).Msg("Password reset confirmation refused: account has no local password")
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("token", "Password reset token is invalid or expired").WithReason(apperrors.ReasonAuthResetTokenInvalid, nil))
		return
	}

	now := clock.FromContext(context).Now()
	if user.PasswordResetExpiresAt == nil || now.After(*user.PasswordResetExpiresAt) {
		// Clear conditionally on the same hash: an expired confirmation racing
		// a fresh request must not wipe the newer token (issue #2059).
		if err := db.Model(&models.User{}).
			Where("id = ? AND password_reset_token_hash = ?", user.ID, tokenHash).
			Updates(map[string]any{
				"password_reset_token_hash":   nil,
				"password_reset_expires_at":   nil,
				"password_reset_requested_at": nil,
			}).Error; err != nil {
			log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to clear expired reset token")
		}
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("token", "Password reset token is invalid or expired").WithReason(apperrors.ReasonAuthResetTokenInvalid, nil))
		return
	}

	if cfg.HIBPCheckEnabled {
		if breached, _ := services.CheckPasswordBreached(context.Request.Context(), input.Password); breached {
			apperrors.AbortWithError(context, apperrors.ErrInvalidInput("password",
				"This password has appeared in a known data breach; please choose a different one.").
				WithReason(apperrors.ReasonAuthPasswordBreached, nil))
			return
		}
	}

	hashedPassword, err := services.HashPassword(input.Password)
	if err != nil {
		if errors.Is(err, services.ErrPasswordTooLong) {
			apperrors.AbortWithError(context, apperrors.ErrValidation(err.Error()).WithReason(apperrors.ReasonAuthPasswordTooLong, nil))
		} else {
			log.Error().Err(err).Msg("Failed to hash password during reset")
			apperrors.AbortWithError(context, apperrors.ErrInternal("Could not hash password").WithError(err))
		}
		return
	}

	// Consume the token and change the password in one conditional write. The
	// WHERE re-checks the exact token hash (and expiry) that was loaded above,
	// so of two concurrent confirmations only the first can match; the loser
	// gets RowsAffected == 0 and the same invalid/expired-token 4xx rather
	// than a second success (issue #2059). token_version is incremented in the
	// same statement, so every old session dies exactly once.
	//
	// Issue #4067: the recovery-path revocations (API tokens, feeds, device
	// grants, sessions) share this transaction with the password write. A
	// revocation failure rolls the password/token write back and answers 500,
	// so a changed password never sits beside a live standing credential.
	errResetTokenConsumed := errors.New("password reset token consumed or rotated")
	txErr := db.Transaction(func(tx *gorm.DB) error {
		result := tx.Model(&models.User{}).
			Where("id = ? AND password_reset_token_hash = ? AND password_reset_expires_at IS NOT NULL AND password_reset_expires_at >= ?",
				user.ID, tokenHash, now).
			Updates(map[string]any{
				"password":                    hashedPassword,
				"password_reset_token_hash":   nil,
				"password_reset_expires_at":   nil,
				"password_reset_requested_at": nil,
				"token_version":               gorm.Expr("token_version + 1"),
			})
		if result.Error != nil {
			log.Error().Err(result.Error).Uint("user_id", user.ID).Msg("Failed to persist password reset")
			return apperrors.ErrDatabase("update user").WithError(result.Error)
		}
		if result.RowsAffected != 1 {
			return errResetTokenConsumed
		}

		// Issue #411: a reset is the recovery path for a suspected compromise,
		// so standing API tokens must not survive it either -- TokenVersion
		// above only covers JWTs, which carry no version of their own (see
		// ChangePassword's comment on why *that* self-service path leaves them
		// alone; here the threat model is different). Issue #413 extracted
		// this into services.RevokeAllAPITokens, now shared with UpdateUser's
		// admin password reset and the self-service revoke-all endpoint.
		if _, err := services.RevokeAllAPITokens(tx, user.ID); err != nil {
			log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to revoke API tokens after password reset")
			return apperrors.ErrDatabase("revoke API tokens").WithError(err)
		}
		// Issue #382 (ADR 0030 decision 6): a feed URL grants read access to
		// the same data a leaked API token would, so the compromise response
		// ends both.
		if _, err := services.RevokeAllFeeds(tx, user.ID); err != nil {
			log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to revoke feeds after password reset")
			return apperrors.ErrDatabase("revoke feeds").WithError(err)
		}
		// Issue #722: the same compromise logic applies to device grants — a
		// "forgot my password" reset must not leave a remembered device able to
		// mint fresh sessions.
		if _, err := services.RevokeAllDeviceGrants(tx, user.ID); err != nil {
			log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to revoke device grants after password reset")
			return apperrors.ErrDatabase("revoke device grants").WithError(err)
		}
		// Issue #866: mark the server-side session rows revoked too. The
		// TokenVersion bump above already stops every JWT; this leaves the
		// rows in a revoked state (for the /sessions timeline) instead of
		// lingering until the idle/expiry purge.
		if _, err := services.RevokeAllSessions(tx, user.ID); err != nil {
			log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to revoke sessions after password reset")
			return apperrors.ErrDatabase("revoke sessions").WithError(err)
		}
		return nil
	})
	if txErr != nil {
		if errors.Is(txErr, errResetTokenConsumed) {
			// Another confirmation consumed or rotated the token between the
			// load above and this write. Same generic response as an invalid
			// token.
			apperrors.AbortWithError(context, apperrors.ErrInvalidInput("token", "Password reset token is invalid or expired").WithReason(apperrors.ReasonAuthResetTokenInvalid, nil))
			return
		}
		var appErr *apperrors.AppError
		if errors.As(txErr, &appErr) {
			apperrors.AbortWithError(context, appErr)
		} else {
			apperrors.AbortWithError(context, apperrors.ErrDatabase("reset password").WithError(txErr))
		}
		return
	}

	// T18 audit: password changed via the recovery path (issue #381).
	models.RecordAuditEvent(db, models.AuditEntityUser, fmt.Sprintf("%d", user.ID), models.AuditOpPasswordReset, user.ID)

	// Issue #411 / ASVS 2.2.3: let the account owner know a reset happened,
	// so they notice if it wasn't them. Best-effort -- the password is
	// already changed and every session/token already revoked above, so a
	// failed notification must not turn into a failed reset.
	if err := services.SendPasswordChangedEmail(context.Request.Context(), user.Email, user.Language, cfg); err != nil {
		log.Warn().Err(err).Uint("user_id", user.ID).Msg("Failed to send password-changed notification email")
	}

	context.JSON(http.StatusOK, gin.H{"message": "Password reset successful"})
}

// ChangePassword lets authenticated users rotate their password.
// UpdateLanguageInput represents the request body for updating user language
type UpdateLanguageInput struct {
	Language string `json:"language" validate:"required,oneof=en de it es fr nl"`
}

// UpdateDateFormatInput represents the request body for updating user date format
type UpdateDateFormatInput struct {
	DateFormat string `json:"date_format" validate:"required,oneof=eu us iso ca eu-hyphen us-mmm us-mmmm eu-mmm eu-mmmm"`
}

// UpdateLanguage updates the authenticated user's language preference
func UpdateLanguage(context *gin.Context) {
	log := logger.FromContext(context)

	var input UpdateLanguageInput
	if err := context.ShouldBindJSON(&input); err != nil {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("language", "Invalid language value").WithReason(apperrors.ReasonAccountLanguageInvalid, nil))
		return
	}

	// Validate language is supported, and normalize it (e.g. "EN-US" -> "en")
	// -- the raw, unnormalized value must never be persisted.
	normalizedLang, validLang := i18n.NormalizeSupportedLanguage(input.Language)
	if !validLang {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("language", "Unsupported language. Supported: "+strings.Join(i18n.SupportedLanguages, ", ")).WithReason(apperrors.ReasonAccountLanguageUnsupported, map[string]any{"supported": strings.Join(i18n.SupportedLanguages, ", ")}))
		return
	}

	userID, ok := currentUserID(context)
	if !ok {
		return
	}

	db := context.MustGet("db").(*gorm.DB)
	if err := db.Model(&models.User{}).Where("id = ?", userID).Update("language", normalizedLang).Error; err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to update user language")
		apperrors.AbortWithError(context, apperrors.ErrDatabase("update user").WithError(err))
		return
	}

	context.JSON(http.StatusOK, gin.H{"message": "Language updated successfully", "language": normalizedLang})
}

// UpdateDateFormat updates the authenticated user's date format preference
func UpdateDateFormat(context *gin.Context) {
	log := logger.FromContext(context)

	var input UpdateDateFormatInput
	if err := context.ShouldBindJSON(&input); err != nil {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("date_format", "Invalid date format value").WithReason(apperrors.ReasonAccountDateFormatInvalid, nil))
		return
	}

	// Validate date format is supported
	supportedDateFormats := []string{"eu", "us", "iso", "ca", "eu-hyphen", "us-mmm", "us-mmmm", "eu-mmm", "eu-mmmm"}
	isSupported := false
	for _, f := range supportedDateFormats {
		if input.DateFormat == f {
			isSupported = true
			break
		}
	}
	if !isSupported {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("date_format", "Unsupported date format. Supported: eu, us, iso, ca, eu-hyphen, us-mmm, us-mmmm, eu-mmm, eu-mmmm").WithReason(apperrors.ReasonAccountDateFormatUnsupported, nil))
		return
	}

	userID, ok := currentUserID(context)
	if !ok {
		return
	}

	db := context.MustGet("db").(*gorm.DB)
	if err := db.Model(&models.User{}).Where("id = ?", userID).Update("date_format", input.DateFormat).Error; err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to update user date format")
		apperrors.AbortWithError(context, apperrors.ErrDatabase("update user").WithError(err))
		return
	}

	context.JSON(http.StatusOK, gin.H{"message": "Date format updated successfully", "date_format": input.DateFormat})
}

// UpdateTimeFormatInput represents the request body for updating the user's
// time-format preference (issue #1830). Keep the allowed values in sync with
// models.User.TimeFormat's oneof and the frontend TIME_FORMATS list.
type UpdateTimeFormatInput struct {
	TimeFormat string `json:"time_format"`
}

// UpdateTimeFormat updates the authenticated user's 12/24-hour preference.
// An explicit "auto" is stored as "auto": it is a real non-empty value, and
// the column is written with a targeted Update so GORM's zero-value default
// handling can never swallow it.
func UpdateTimeFormat(context *gin.Context) {
	log := logger.FromContext(context)

	var input UpdateTimeFormatInput
	if err := context.ShouldBindJSON(&input); err != nil {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("time_format", "Invalid time format value").WithReason(apperrors.ReasonAccountTimeFormatInvalid, nil))
		return
	}
	if !models.IsValidTimeFormat(input.TimeFormat) {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("time_format", "Unsupported time format. Supported: auto, 12h, 24h").WithReason(apperrors.ReasonAccountTimeFormatUnsupported, nil))
		return
	}

	userID, ok := currentUserID(context)
	if !ok {
		return
	}

	db := context.MustGet("db").(*gorm.DB)
	if err := db.Model(&models.User{}).Where("id = ?", userID).Update("time_format", input.TimeFormat).Error; err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to update user time format")
		apperrors.AbortWithError(context, apperrors.ErrDatabase("update user").WithError(err))
		return
	}

	context.JSON(http.StatusOK, gin.H{"message": "Time format updated successfully", "time_format": input.TimeFormat})
}

// UpdateDAVPasswordPolicy toggles whether the account password may
// authenticate CardDAV/CalDAV for a user with no enrolled second factor
// (issue #2010). The password is always rejected once a second factor exists,
// so enabling this setting is refused in that state rather than silently
// storing a value that cannot take effect.
func UpdateDAVPasswordPolicy(c *gin.Context) {
	log := logger.FromContext(c)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	input, appErr := middleware.GetValidated[models.DAVPasswordPolicyInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	if input.Allow == nil {
		apperrors.AbortWithError(c, apperrors.ErrMissingField("allow"))
		return
	}
	allow := *input.Allow

	db := c.MustGet("db").(*gorm.DB)
	var user models.User
	if err := db.First(&user, userID).Error; err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to lookup user for DAV password policy")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query user").WithError(err))
		return
	}

	if allow {
		methods, err := services.SecondFactorMethods(db, user)
		if err != nil {
			log.Error().Err(err).Uint("user_id", userID).Msg("Failed to check second factors for DAV password policy")
			apperrors.AbortWithError(c, apperrors.ErrDatabase("query second factors").WithError(err))
			return
		}
		if len(methods) > 0 {
			apperrors.AbortWithError(c, apperrors.ErrConflict(
				"Account-password authentication cannot be enabled while two-factor authentication is enrolled; use an app password instead").
				WithReason(apperrors.ReasonAccountDAVPasswordRequiresNoTwoFactor, nil))
			return
		}
	}

	if err := db.Model(&models.User{}).Where("id = ?", userID).
		Update("allow_dav_password", allow).Error; err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to update DAV password policy")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update user").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"message":            "DAV password policy updated successfully",
		"allow_dav_password": allow,
	})
}

// UpdateEnabledContactFields updates which extended contact fields are visible in the UI
func UpdateEnabledContactFields(c *gin.Context) {
	log := logger.FromContext(c)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	input, err := middleware.GetValidated[models.EnabledContactFieldsInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	db := c.MustGet("db").(*gorm.DB)

	var user models.User
	if err := db.First(&user, userID).Error; err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to lookup user for enabled contact fields update")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query user").WithError(err))
		return
	}

	user.EnabledContactFields = input.Fields
	// Scope the write to just this column so we never rewrite the password hash / OIDC fields.
	if err := db.Model(&user).Select("EnabledContactFields").Updates(&user).Error; err != nil {
		log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to update user enabled contact fields")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update user").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"message":                "Enabled contact fields updated successfully",
		"enabled_contact_fields": user.EnabledContactFields,
	})
}

// GetEnabledContactFields returns which extended contact fields are visible in the UI.
// Returns null when the user has never configured it, so the client applies its defaults.
func GetEnabledContactFields(c *gin.Context) {
	log := logger.FromContext(c)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	db := c.MustGet("db").(*gorm.DB)

	var user models.User
	if err := db.First(&user, userID).Error; err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to lookup user for enabled contact fields")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query user").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"enabled_contact_fields": user.EnabledContactFields,
		// Issue #1997: the account-wide hide-empty default (additive).
		"hide_empty_fields": user.HideEmptyFields,
	})
}

func ChangePassword(context *gin.Context, cfg *config.Config) {
	// Check if demo mode is enabled - password changes are disabled in demo
	if cfg.DemoMode {
		apperrors.AbortWithError(context, apperrors.ErrForbidden("Password changes are disabled in demo mode").WithReason(apperrors.ReasonAuthPasswordChangeDisabledDemo, nil))
		return
	}

	// Password changes are session-only credential management: an API token
	// must be refused before any password work (issue #4070).
	if isAPIToken, _ := context.Get("isAPIToken"); isAPIToken == true {
		apperrors.AbortWithError(context, apperrors.ErrForbidden(
			"This endpoint requires an interactive session; API tokens cannot manage credentials").
			WithReason(apperrors.ReasonAuthInteractiveSessionRequired, nil))
		return
	}

	log := logger.FromContext(context)

	validated, exists := context.Get("validated")
	if !exists {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("", "validation data not found").WithReason(apperrors.ReasonValidationDataNotFound, nil))
		return
	}

	inputPtr, ok := validated.(*models.ChangePasswordInput)
	if !ok || inputPtr == nil {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("", "invalid validation data type").WithReason(apperrors.ReasonValidationDataTypeInvalid, nil))
		return
	}
	input := *inputPtr

	userID, ok := currentUserID(context)
	if !ok {
		return
	}

	db := context.MustGet("db").(*gorm.DB)

	var user models.User
	if err := db.Where("id = ?", userID).First(&user).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(context, apperrors.ErrUnauthorized("Authentication required").WithReason(apperrors.ReasonAuthRequired, nil))
			return
		}

		log.Error().Err(err).Msg("Failed to lookup user for password change")
		apperrors.AbortWithError(context, apperrors.ErrDatabase("query user").WithError(err))
		return
	}

	if err := bcrypt.CompareHashAndPassword([]byte(user.Password), []byte(input.CurrentPassword)); err != nil {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("current_password", "Current password is incorrect").WithReason(apperrors.ReasonAccountCurrentPasswordIncorrect, nil))
		return
	}

	if err := bcrypt.CompareHashAndPassword([]byte(user.Password), []byte(input.NewPassword)); err == nil {
		apperrors.AbortWithError(context, apperrors.ErrInvalidInput("new_password", "New password must differ from current password").WithReason(apperrors.ReasonAccountNewPasswordSameAsCurrent, nil))
		return
	}

	if cfg.HIBPCheckEnabled {
		if breached, _ := services.CheckPasswordBreached(context.Request.Context(), input.NewPassword); breached {
			apperrors.AbortWithError(context, apperrors.ErrInvalidInput("new_password",
				"This password has appeared in a known data breach; please choose a different one.").
				WithReason(apperrors.ReasonAuthPasswordBreached, nil))
			return
		}
	}

	hashedPassword, err := services.HashPassword(input.NewPassword)
	if err != nil {
		if errors.Is(err, services.ErrPasswordTooLong) {
			apperrors.AbortWithError(context, apperrors.ErrValidation(err.Error()).WithReason(apperrors.ReasonAuthPasswordTooLong, nil))
		} else {
			log.Error().Err(err).Msg("Failed to hash password during change")
			apperrors.AbortWithError(context, apperrors.ErrInternal("Could not hash password").WithError(err))
		}
		return
	}

	// Issue #1476: the password write and the two revocations are one unit.
	// The DB-fault sweep found that a failing revocation was logged and
	// swallowed — the request returned 200 "Password updated" with the new
	// password stored but the device grants (which let biometric unlock mint a
	// fresh session with no password) and session rows still standing. Now a
	// revocation failure rolls the password change back and surfaces as a 500,
	// so a changed password always means the old credentials are gone.
	txErr := db.Transaction(func(tx *gorm.DB) error {
		// Issue #4375: match the hash verified above, so a password reset that
		// committed meanwhile wins. The token_version bump invalidates every JWT
		// issued before this change, including any held by someone who learned
		// the old password.
		result := tx.Model(&models.User{}).
			Where("id = ? AND password = ?", user.ID, user.Password).
			Updates(map[string]any{
				"password":                    hashedPassword,
				"password_reset_token_hash":   nil,
				"password_reset_expires_at":   nil,
				"password_reset_requested_at": nil,
				"token_version":               gorm.Expr("token_version + 1"),
			})
		if result.Error != nil {
			log.Error().Err(result.Error).Uint("user_id", user.ID).Msg("Failed to persist password change")
			return apperrors.ErrDatabase("update user").WithError(result.Error)
		}
		if result.RowsAffected != 1 {
			return apperrors.ErrInvalidInput("current_password", "Current password is incorrect").WithReason(apperrors.ReasonAccountCurrentPasswordIncorrect, nil)
		}
		// The session re-issued below must carry the stored token_version.
		var stored models.User
		if err := tx.First(&stored, user.ID).Error; err != nil {
			log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to re-read user after password change")
			return apperrors.ErrDatabase("query user").WithError(err)
		}
		user = stored

		// Issue #722: a self-service password change also revokes every device
		// grant. Unlike API tokens (deliberately left standing here — see the
		// comment in ConfirmPasswordReset), a device grant is the thing that lets
		// *biometric* unlock mint a fresh session without any password, so one
		// that outlives a password change would let anyone who learned the old
		// password keep an unlocked door. The caller re-enrolls on next login.
		if _, err := services.RevokeAllDeviceGrants(tx, user.ID); err != nil {
			log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to revoke device grants after password change")
			return apperrors.ErrDatabase("revoke device grants").WithError(err)
		}
		// Issue #866: revoke the server-side session rows alongside the
		// TokenVersion bump, so a password change signs out other devices at the
		// row level too (the caller's own row is re-created by the re-issue below).
		if _, err := services.RevokeAllSessions(tx, user.ID); err != nil {
			log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to revoke sessions after password change")
			return apperrors.ErrDatabase("revoke sessions").WithError(err)
		}
		return nil
	})
	if txErr != nil {
		var appErr *apperrors.AppError
		if errors.As(txErr, &appErr) {
			apperrors.AbortWithError(context, appErr)
		} else {
			apperrors.AbortWithError(context, apperrors.ErrDatabase("change password").WithError(txErr)) // # pragma: no cover — the closure only returns *AppError; Transaction's own begin/commit failure is not injectable
		}
		return
	}

	// T18 audit: self-service password change (issue #381). Recorded only once
	// the transaction has committed, so a rolled-back change leaves no event.
	models.RecordAuditEvent(db, models.AuditEntityUser, fmt.Sprintf("%d", user.ID), models.AuditOpPasswordChange, user.ID)

	// The bump above also invalidated the caller's own token. Re-issue it so
	// changing your password signs out your *other* sessions rather than
	// kicking you out of the one you are using. Cookie-authenticated callers
	// only: API tokens are separate credentials and carry no token version.
	if isAPIToken, _ := context.Get("isAPIToken"); isAPIToken != true {
		cfg := currentConfig(context)
		tokenString, err := services.IssueSession(db, user, &cfg, context.Request.UserAgent(), context.ClientIP())
		if err != nil {
			// The password change already succeeded; failing here would be
			// misleading. Report success and let the client re-authenticate.
			log.Error().Err(err).Uint("user_id", user.ID).Msg("Failed to re-issue token after password change")
			context.JSON(http.StatusOK, gin.H{"message": "Password updated successfully"})
			return
		}

		// Issue #392: Strict, matching the cookie as set at login.
		context.SetSameSite(http.SameSiteStrictMode)
		context.SetCookie(
			"auth_token",
			tokenString,
			cfg.JWTExpiryHours*3600,
			"/",
			cfg.CookieDomain,
			cfg.CookieSecure,
			true,
		)
	}

	context.JSON(http.StatusOK, gin.H{"message": "Password updated successfully"})
}

// deleteOwnAccountInput is the DeleteOwnAccount request body. PromoteUserID
// is only consulted when soleAdminPromotionCandidates finds it's needed —
// omitting it otherwise is fine.
type deleteOwnAccountInput struct {
	CurrentPassword string          `json:"current_password"`
	TOTPCode        string          `json:"totp_code"`
	Assertion       json.RawMessage `json:"assertion"`
	PromoteUserID   *uint           `json:"promote_user_id"`
	// Issue #4028, password-less accounts only. A web client sends neither:
	// its proof is the oidc_reauth_proof cookie.
	OIDCReauthProof        string `json:"oidc_reauth_proof"`
	OIDCReauthCodeVerifier string `json:"oidc_reauth_code_verifier"`
}

// soleAdminPromotionCandidates implements issue #972's promote-then-delete
// guard: if userID is the only admin AND other user rows exist, self-deleting
// alone would strand them permanently (RegisterUser only re-grants admin when
// the user table is completely empty, so this holds regardless of whether
// registration is disabled). Returns the other user rows as eligible
// promotion targets in that case, or nil when no promotion is needed —
// either userID isn't the only admin, or there are no other users at all (a
// genuinely single-user instance self-deletes freely, leaving a clean
// zero-user instance).
func soleAdminPromotionCandidates(db *gorm.DB, userID uint) ([]models.User, error) {
	var user models.User
	if err := db.First(&user, userID).Error; err != nil {
		return nil, err
	}
	if !user.IsAdmin {
		return nil, nil
	}

	var adminCount int64
	if err := db.Model(&models.User{}).Where("is_admin = ?", true).Count(&adminCount).Error; err != nil {
		return nil, err // # pragma: no cover — DB failure; the preceding db.First already proved the users table reachable, so isolating just this query's failure needs a fault a table-drop can't express
	}
	if adminCount > 1 {
		return nil, nil
	}

	var others []models.User
	if err := db.Where("id != ?", userID).Find(&others).Error; err != nil {
		return nil, err // # pragma: no cover — same reasoning as the admin-count query above
	}
	if len(others) == 0 {
		return nil, nil
	}
	return others, nil
}

// promotionRequiredError is the 409 the frontend's danger-zone dialog reacts
// to by rendering a "choose who becomes the new admin" picker (issue #972
// decision 1). candidates uses the same id+username shape as
// ListUserDirectory for frontend consistency.
func promotionRequiredError(candidates []models.User) *apperrors.AppError {
	entries := make([]UserDirectoryEntry, len(candidates))
	for i, u := range candidates {
		entries[i] = UserDirectoryEntry{ID: u.ID, Username: u.Username}
	}
	return apperrors.ErrConflict("You are the only admin; choose another user to promote to admin before deleting your account").
		WithDetails("candidates", entries).
		WithReason(apperrors.ReasonAccountSoleAdminPromotionRequired, nil)
}

// DeleteOwnAccount lets the authenticated caller delete their own account and
// all their data (issue #972) — the self-service counterpart to the
// admin-only DeleteUser, closing the gap where the sole user on a
// single-user self-hosted instance (who is necessarily the admin) had no
// in-product way to exercise the erasure docs/privacy.md promises. For a
// genuinely single-user deployment wanting the whole instance gone (not just
// this account's data while the instance keeps running), tearing down the
// container/database directly is the more complete operator action — this
// endpoint's job is logical erasure of one account.
//
// An account with no password presents a fresh OIDC re-authentication proof
// instead of current_password (issue #4028).
//
// Re-proof mirrors this codebase's convention for its most sensitive
// self-service actions: current password (ChangePassword), plus a live
// TOTP/recovery-code proof if 2FA is enabled (DisableTwoFactor) — defense in
// depth on the single most destructive endpoint in the app.
//
// See soleAdminPromotionCandidates for the sole-admin guard: when it applies,
// the caller must name another existing user to promote to admin
// (promote_user_id) in the same request; that user is promoted before the
// caller's own account and data are deleted, in the same transaction.
func DeleteOwnAccount(c *gin.Context, cfg *config.Config) {
	if cfg.DemoMode {
		apperrors.AbortWithError(c, apperrors.ErrForbidden("Account deletion is disabled in demo mode").WithReason(apperrors.ReasonAccountDeletionDisabledDemo, nil))
		return
	}

	log := logger.FromContext(c)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	var user models.User
	if err := db.First(&user, userID).Error; err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to load user for self-deletion")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query user").WithError(err))
		return
	}

	var input deleteOwnAccountInput
	bindErr := c.ShouldBindJSON(&input)

	// An account created by OIDC sign-in has no password to confirm with; it
	// presents a fresh re-authentication instead (issue #4028, ADR 0020). The
	// proof is checked here and spent only once every other guard has passed.
	passwordless := user.Password == ""
	proof := input.OIDCReauthProof
	sessionID := c.GetString("sessionID")
	if passwordless {
		if proof == "" {
			proof, _ = c.Cookie(oidcReauthProofCookie)
		}
		granted, ok := services.DefaultOIDCReauths.CheckProof(proof, userID, sessionID, input.OIDCReauthCodeVerifier)
		if bindErr != nil || !ok || user.OIDCSubject == nil || *user.OIDCSubject != granted.Subject ||
			user.OIDCProvider == nil || *user.OIDCProvider != granted.Provider {
			apperrors.AbortWithError(c, apperrors.ErrMissingField("oidc_reauth_proof"))
			return
		}
	} else {
		if bindErr != nil || input.CurrentPassword == "" {
			apperrors.AbortWithError(c, apperrors.ErrMissingField("current_password"))
			return
		}
		if err := bcrypt.CompareHashAndPassword([]byte(user.Password), []byte(input.CurrentPassword)); err != nil {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("current_password", "Current password is incorrect").WithReason(apperrors.ReasonAccountCurrentPasswordIncorrect, nil))
			return
		}
	}

	methods, err := services.SecondFactorMethods(db, user)
	if err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to load second factors for self-deletion")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query second factors").WithError(err))
		return
	}
	if len(methods) > 0 {
		if input.TOTPCode == "" && len(input.Assertion) == 0 {
			apperrors.AbortWithError(c, apperrors.ErrMissingField("totp_code"))
			return
		}
		waUser, _, err := services.LoadWebAuthnUser(db, user)
		if err != nil {
			log.Error().Err(err).Uint("user_id", userID).Msg("Failed to load passkeys for self-deletion")
			apperrors.AbortWithError(c, apperrors.ErrDatabase("query passkeys").WithError(err))
			return
		}
		if !requireSecondFactorProof(c, db, cfg, &user, waUser, secondFactorProofInput{
			Code:      input.TOTPCode,
			Assertion: input.Assertion,
		}, proofOptions{field: "totp_code"}) {
			return
		}
	}

	// A failing candidate lookup is reached by the DB-fault sweep
	// (routes/db_fault_sweep_test.go, issue #1476).
	candidates, err := soleAdminPromotionCandidates(db, userID)
	if err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to check sole-admin promotion requirement")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("check admin count").WithError(err))
		return
	}

	var promoteUser *models.User
	if len(candidates) > 0 {
		if input.PromoteUserID != nil {
			for i := range candidates {
				if candidates[i].ID == *input.PromoteUserID {
					promoteUser = &candidates[i]
					break
				}
			}
		}
		if promoteUser == nil {
			apperrors.AbortWithError(c, promotionRequiredError(candidates))
			return
		}
	}

	// Capture attachment stored names before the transaction removes the
	// rows, so their files can be cleaned from disk afterwards (mirrors
	// DeleteUser).
	var userAttachmentNames []string
	if err := db.Model(&models.Attachment{}).Where("user_id = ?", userID).Pluck("stored_name", &userAttachmentNames).Error; err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to load attachments for self-deletion")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("load user attachments").WithError(err))
		return
	}

	// Capture gallery image names too (ADR 0040); both variants live on disk.
	userImageNames, err := loadUserImageNames(db, userID, &models.ActivityImage{}, &models.NoteImage{}, &models.ContactImage{})
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("load user images").WithError(err))
		return
	}

	// Capture contact profile-photo names too (issue #4084), including trashed
	// contacts; the files are removed after the transaction commits.
	userPhotoNames, err := services.CollectUserContactPhotoFiles(db, userID)
	if err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to load contact profile photos for self-deletion")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("load user profile photos").WithError(err))
		return
	}

	// Single use: a concurrent request holding the same proof loses here.
	if passwordless && !services.DefaultOIDCReauths.ConsumeProof(proof, userID, sessionID, input.OIDCReauthCodeVerifier) {
		apperrors.AbortWithError(c, apperrors.ErrMissingField("oidc_reauth_proof")) // # pragma: no cover — needs a concurrent spend or expiry between the check and here
		return                                                                      // # pragma: no cover
	}

	flushAuditBeforeUserDelete(db, userID)
	err = deleteUserWithAuditChain(db, func(tx *gorm.DB) error {
		if promoteUser != nil {
			if err := tx.Model(&models.User{}).Where("id = ?", promoteUser.ID).Update("is_admin", true).Error; err != nil {
				return err // # pragma: no cover — DB failure; the caller is already loaded and promoteUser was just validated against a live query, so isolating just this Update needs a fault a table-drop can't express
			}
		}
		return deleteUserCascade(tx, userID)
	})
	if err != nil {
		log.Error().Err(err).Uint("user_id", userID).Msg("Failed to delete own account")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("delete account").WithError(err))
		return
	}

	// Remove the user's attachment files after the transaction committed
	// (file deletion can't be rolled back) — mirrors DeleteUser.
	deleteUserAttachmentFiles(c, userAttachmentNames)
	deleteUserImageFiles(c, userID, userImageNames)
	services.RemovePurgedFiles(currentConfig(c), services.PurgedFiles{Photos: userPhotoNames})

	// Issue #972 decision 3: audit_events.user_id is NOT NULL with an
	// ON DELETE CASCADE FK to users.id, and actor == target here, so no
	// audit_events row can durably record this operation — recording it
	// before the user row is gone gets cascade-deleted right along with it;
	// recording it after hits a dangling FK and is silently dropped by the
	// fire-and-forget audit logger. A structured server log line is the
	// operational record instead, which is arguably correct for erasure
	// anyway: no durable trace of this user, including audit rows about
	// them, should remain. The same reasoning covers the promotion
	// side-effect below.
	if promoteUser != nil {
		log.Info().Uint("deleted_user_id", userID).Uint("promoted_user_id", promoteUser.ID).
			Msg("Self-service account deletion promoted another user to admin")
	} else {
		log.Info().Uint("deleted_user_id", userID).Msg("Self-service account deletion")
	}

	// The account is gone — clear the session cookie the same way LogoutUser
	// does. Issue #392: Strict, matching the cookie as set at login.
	c.SetSameSite(http.SameSiteStrictMode)
	c.SetCookie("auth_token", "", -1, "/", cfg.CookieDomain, cfg.CookieSecure, true)
	c.SetCookie("id_token", "", -1, "/", cfg.CookieDomain, cfg.CookieSecure, true)
	if passwordless {
		c.SetCookie(oidcReauthProofCookie, "", -1, oidcReauthProofPath, cfg.CookieDomain, cfg.CookieSecure, true)
	}

	c.JSON(http.StatusOK, gin.H{"message": "Your account and all its data have been deleted"})
}
