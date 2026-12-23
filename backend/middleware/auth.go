package middleware

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/fireandforget"
	"mycorrhizal/logger"
	"mycorrhizal/models"
	"strings"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v4"
	"gorm.io/gorm"
)

func AuthMiddleware(cfg *config.Config) gin.HandlerFunc {
	return func(c *gin.Context) {
		var tokenString string
		now := clock.FromContext(c).Now()

		// First, try to get token from httpOnly cookie
		if cookie, err := c.Cookie("auth_token"); err == nil && cookie != "" {
			tokenString = cookie
		} else {
			// Fall back to Authorization header (for API clients like CardDAV)
			authHeader := c.GetHeader("Authorization")
			if authHeader == "" {
				apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Authorization token required").WithReason(apperrors.ReasonAuthAuthorizationTokenRequired, nil))
				return
			}

			// Check if Authorization header is formatted properly
			if !strings.HasPrefix(authHeader, "Bearer ") {
				apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Authorization header must start with Bearer").WithReason(apperrors.ReasonAuthAuthorizationHeaderNotBearer, nil))
				return
			}

			tokenString = strings.TrimPrefix(authHeader, "Bearer ")
		}

		// Handle API tokens (mycorrhizal_ prefix)
		if strings.HasPrefix(tokenString, "mycorrhizal_") {
			db := c.MustGet("db").(*gorm.DB)
			apiToken, ok := LookupAPIToken(db, tokenString, now)
			if !ok {
				apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token").WithReason(apperrors.ReasonAuthBearerTokenInvalid, nil))
				return
			}
			if !apiToken.HasAnyAPIScope() {
				message := "This token is scoped to CardDAV and cannot be used for the API"
				reason := apperrors.ReasonAuthTokenScopedCardDAV
				if !apiToken.HasScope(models.TokenScopeCardDAV) {
					message = "This token is scoped to CalDAV and cannot be used for the API"
					reason = apperrors.ReasonAuthTokenScopedCalDAV
				}
				apperrors.AbortWithError(c, apperrors.ErrForbidden(message).WithReason(reason, nil))
				return
			}
			c.Set("userID", apiToken.UserID)
			c.Set("isAPIToken", true)
			c.Set(apiTokenContextKey, apiToken)
			TouchAPIToken(db, apiToken.ID, now)
			c.Next()
			return
		}

		// Claims (exp / iat / nbf) are validated below against the injected
		// clock, not jwt's process-global TimeFunc (issue #1494), so the
		// parser's own time check is skipped.
		token, err := jwt.NewParser(jwt.WithoutClaimsValidation()).Parse(tokenString, func(token *jwt.Token) (any, error) {
			if _, ok := token.Method.(*jwt.SigningMethodHMAC); !ok {
				return nil, fmt.Errorf("unexpected signing method")
			}
			return []byte(cfg.JWTSecretKey), nil
		})
		if err == nil {
			err = ValidateTimeClaims(token.Claims, now)
		}

		if err != nil {
			if errors.Is(err, jwt.ErrTokenExpired) {
				apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Token expired").WithReason(apperrors.ReasonAuthBearerTokenExpired, nil))
				return
			}
			if errors.Is(err, jwt.ErrTokenMalformed) {
				apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Malformed token").WithReason(apperrors.ReasonAuthBearerTokenMalformed, nil))
				return
			}
			if errors.Is(err, jwt.ErrSignatureInvalid) {
				apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token signature").WithReason(apperrors.ReasonAuthBearerTokenSignatureInvalid, nil))
				return
			}
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token").WithReason(apperrors.ReasonAuthBearerTokenInvalid, nil))
			return
		}

		if !token.Valid {
			// # pragma: no cover — jwt.Parse returns a non-nil error whenever Valid is false, so this defense-in-depth arm is unreachable
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token").WithReason(apperrors.ReasonAuthBearerTokenInvalid, nil)) // # pragma: no cover — jwt.Parse returns a non-nil error whenever Valid is false
			return
		}

		// jwt.Parse always yields MapClaims, but handle the other case rather
		// than falling through to c.Next() with no userID set.
		claims, ok := token.Claims.(jwt.MapClaims)
		if !ok {
			// # pragma: no cover — jwt.Parse always yields MapClaims, so this defense-in-depth arm is unreachable
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token").WithReason(apperrors.ReasonAuthBearerTokenInvalid, nil)) // # pragma: no cover — jwt.Parse always yields MapClaims
			return
		}

		// N8 / #965: tokens that carry a `purpose` claim are single-purpose
		// exchange artifacts — the 2FA step-2 challenge (purpose: "2fa") and
		// the Android OIDC native-return code (purpose: "oidc_native_exchange")
		// — and are NEVER sessions. Rejecting every purpose here (not just
		// "2fa") keeps the gate total: a new single-use token type cannot
		// silently double as a bearer credential because its minting code
		// forgot to update this list. Session tokens never carry a purpose.
		if purpose, _ := claims["purpose"].(string); purpose != "" {
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token").WithReason(apperrors.ReasonAuthBearerTokenInvalid, nil))
			return
		}

		if username, exists := claims["username"].(string); exists {
			c.Set("username", username)
		}

		userID, ok := uintClaim(claims, "user_id")
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token").WithReason(apperrors.ReasonAuthBearerTokenInvalid, nil))
			return
		}

		// Tokens minted before token versioning existed carry no such claim.
		// Reject them rather than defaulting to 0, so the upgrade forces one
		// re-login instead of silently trusting unversioned tokens forever.
		tokenVersion, ok := uintClaim(claims, "token_version")
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token").WithReason(apperrors.ReasonAuthBearerTokenInvalid, nil))
			return
		}

		// JWTs are stateless, so the only way a password change can end an
		// existing session is to compare against server-side state.
		db := c.MustGet("db").(*gorm.DB)
		var user models.User
		if err := db.Select("token_version").First(&user, userID).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token").WithReason(apperrors.ReasonAuthBearerTokenInvalid, nil))
			return
		}
		if user.TokenVersion != tokenVersion {
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Session expired, please sign in again").WithReason(apperrors.ReasonAuthSessionExpired, nil))
			return
		}

		// Issue #866: every session JWT carries a `sid` naming a server-side
		// sessions row. A logout revokes just that row (per-device); an idle
		// period past SESSION_IDLE_TIMEOUT_HOURS times it out; a password/2FA
		// change revokes all of the user's rows. Tokens minted before
		// migration 000053 carry no `sid` — reject them, forcing one re-login,
		// exactly as the missing-token_version case above does.
		sid, _ := claims["sid"].(string)
		if sid == "" {
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Invalid token").WithReason(apperrors.ReasonAuthBearerTokenInvalid, nil))
			return
		}
		var session models.Session
		if err := db.Select("last_seen_at", "expires_at", "revoked_at").
			First(&session, "id = ?", sid).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Session expired, please sign in again").WithReason(apperrors.ReasonAuthSessionExpired, nil))
			return
		}
		idle := time.Duration(cfg.SessionIdleTimeoutHours) * time.Hour
		if session.RevokedAt != nil ||
			!session.ExpiresAt.After(now) ||
			(idle > 0 && now.Sub(session.LastSeenAt) > idle) {
			apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Session expired, please sign in again").WithReason(apperrors.ReasonAuthSessionExpired, nil))
			return
		}
		// Throttled: only the first request in each sessionTouchInterval writes.
		if now.Sub(session.LastSeenAt) >= sessionTouchInterval {
			TouchSession(db, sid, now)
		}

		c.Set("userID", userID)
		c.Set("sessionID", sid)
		c.Next()
	}
}

// sessionTouchInterval is how stale a session's last_seen_at must be before an
// authenticated request rewrites it. Coarse on purpose: the idle timeout is
// measured in hours, so a per-minute write is precise enough and keeps
// all-but-one request read-only (mirrors TouchAPIToken's fire-and-forget).
const sessionTouchInterval = time.Minute

// TouchSession advances a session's last_seen_at in the background. Failure is
// logged, never fatal to the request — an unwritable DB is surfaced elsewhere.
func TouchSession(db *gorm.DB, sid string, at time.Time) {
	// Tracked via fireandforget so a test's dbtest cleanup drains this write
	// before t.TempDir removes the database file (issue #703); a bare
	// goroutine held the DB connection past cleanup and raced the delete.
	fireandforget.Run(func() {
		if err := db.Model(&models.Session{}).Where("id = ?", sid).
			Update("last_seen_at", at).Error; err != nil {
			logger.Logger.Warn().Err(err).Str("session_id", sid).Msg("Failed to update session last_seen_at") // # pragma: no cover — background best-effort write; only a failing store trips this
		}
	})
}

// LookupAPIToken validates a raw "mycorrhizal_"-prefixed API token string
// against the database, returning the matching row if it exists, isn't
// revoked, and hasn't expired. Shared by AuthMiddleware's bearer-token
// branch and carddav/auth.go's Basic-Auth fallback.
func LookupAPIToken(db *gorm.DB, raw string, now time.Time) (*models.ApiToken, bool) {
	if !strings.HasPrefix(raw, "mycorrhizal_") {
		return nil, false
	}
	hash := fmt.Sprintf("%x", sha256.Sum256([]byte(raw)))
	var apiToken models.ApiToken
	// A NULL expires_at means "no expiry" and only occurs for rows
	// predating that column; tokens minted through the API always carry one.
	if err := db.Where(
		"token_hash = ? AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at > ?)",
		hash, now,
	).First(&apiToken).Error; err != nil {
		return nil, false
	}
	// The token row can outlive its owner — soft delete is a user's undo
	// button, not a deletion — so resolve the owner before trusting the
	// token. GORM's default scope excludes deleted_at, which is exactly the
	// check needed here; both Rest AuthMiddleware and the CardDAV Basic-Auth
	// fallback share this lookup (issue #2047).
	var owner models.User
	if err := db.Select("id").First(&owner, apiToken.UserID).Error; err != nil {
		return nil, false
	}
	return &apiToken, true
}

// TouchAPIToken asynchronously updates last_used_at for a validated token.
func TouchAPIToken(db *gorm.DB, id uint, at time.Time) {
	// Tracked via fireandforget for the same t.TempDir-cleanup reason as
	// TouchSession above.
	fireandforget.Run(func() {
		if err := db.Model(&models.ApiToken{}).Where("id = ?", id).Update("last_used_at", at).Error; err != nil {
			logger.Logger.Warn().Err(err).Uint("api_token_id", id).Msg("Failed to update api token last_used_at")
		}
	})
}

// uintClaim reads a numeric claim as uint. JSON round-tripping makes every
// number a float64, but tokens built in-process still hold their original type,
// so both are accepted.
func uintClaim(claims jwt.MapClaims, key string) (uint, bool) {
	value, exists := claims[key]
	if !exists {
		return 0, false
	}

	switch v := value.(type) {
	case float64:
		if v < 0 {
			return 0, false
		}
		return uint(v), true
	case int:
		if v < 0 {
			return 0, false
		}
		return uint(v), true
	case uint:
		return v, true
	default:
		return 0, false
	}
}

// ValidateTimeClaims applies the standard exp / iat / nbf checks of
// jwt.MapClaims.Valid, but against now rather than the jwt library's
// process-global TimeFunc, so token expiry is driven by the injected clock
// (issue #1494). Like the library, it compares whole unix seconds: a token is
// valid until its exp second begins and expired from then on.
// A claims value that is not MapClaims is left to the caller.
func ValidateTimeClaims(claims jwt.Claims, now time.Time) error {
	mc, ok := claims.(jwt.MapClaims)
	if !ok {
		return nil
	}
	ts := now.Unix()
	vErr := &jwt.ValidationError{}
	// exp is required on a session token, unlike iat/nbf. jwt's
	// VerifyExpiresAt(ts, false) deliberately treats a missing exp as valid,
	// which would accept a token that can never expire; require the claim
	// explicitly and reject it as invalid (401) rather than expired.
	if _, ok := mc["exp"]; !ok {
		vErr.Inner = errors.New("exp claim is required")
		vErr.Errors |= jwt.ValidationErrorClaimsInvalid
	}
	if !mc.VerifyExpiresAt(ts, false) {
		vErr.Inner = jwt.ErrTokenExpired
		vErr.Errors |= jwt.ValidationErrorExpired
	}
	if !mc.VerifyIssuedAt(ts, false) {
		vErr.Inner = jwt.ErrTokenUsedBeforeIssued
		vErr.Errors |= jwt.ValidationErrorIssuedAt
	}
	if !mc.VerifyNotBefore(ts, false) {
		vErr.Inner = jwt.ErrTokenNotValidYet
		vErr.Errors |= jwt.ValidationErrorNotValidYet
	}
	if vErr.Errors == 0 {
		return nil
	}
	return vErr
}
