package services

import (
	"crypto/rand"
	"encoding/base64"
	"errors"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// sessionIDBytes is the entropy of a session id / JWT `sid` claim. 32 bytes
// (256 bits) matches the device-grant token and is well past ASVS 3.2.2's
// 64-bit floor; the id is an opaque lookup key, never shown to the user.
const sessionIDBytes = 32

// sessionRevokedGrace is how long a revoked (but not yet absolutely expired)
// row is kept before the purge job removes it, so "when did this session end?"
// stays answerable on the admin timeline for a while after a logout.
const sessionRevokedGrace = 24 * time.Hour

// sessionPurgeMinInterval guards the scheduled purge against a double run on
// overlap / rapid restart, slightly under the 6h cron cadence (mirrors the
// other purge jobs' constants).
var sessionPurgeMinInterval = JobCatchupWindow(6 * time.Hour)

// CreateSession writes one server-side session row and returns its id, which
// the caller embeds in the JWT's `sid` claim. expires_at is the absolute
// ceiling (created_at + JWT_EXPIRY_HOURS) — the same window the token's own
// `exp` carries — so a row can never outlive the token that points at it.
func CreateSession(db *gorm.DB, userID uint, cfg *config.Config, userAgent, ip string) (string, error) {
	return createSession(db, userID, cfg, userAgent, ip, nil)
}

func createSession(db *gorm.DB, userID uint, cfg *config.Config, userAgent, ip string, deviceGrantID *uint) (string, error) {
	raw := make([]byte, sessionIDBytes)
	if _, err := rand.Read(raw); err != nil {
		return "", err // # pragma: no cover — crypto/rand only fails on catastrophic OS entropy exhaustion
	}
	id := base64.RawURLEncoding.EncodeToString(raw)

	now := Now()
	session := models.Session{
		ID:         id,
		UserID:     userID,
		CreatedAt:  now,
		LastSeenAt: now,
		ExpiresAt:  now.Add(time.Duration(cfg.JWTExpiryHours) * time.Hour),
		UserAgent:  truncate(userAgent, 512),
		IP:         truncate(ip, 64),

		DeviceGrantID: deviceGrantID,
	}
	if err := db.Create(&session).Error; err != nil {
		return "", err
	}
	return id, nil
}

// IssueSession mints the server-side session row and returns a signed JWT
// carrying its id in the `sid` claim. It is the one entry point every
// interactive-login path uses (password login, 2FA completion, OIDC callback,
// device-grant exchange, and the post-password-change re-issue) so the token
// and its row are always created together.
func IssueSession(db *gorm.DB, user models.User, cfg *config.Config, userAgent, ip string) (string, error) {
	sid, err := CreateSession(db, user.ID, cfg, userAgent, ip)
	if err != nil {
		return "", err
	}
	return GenerateToken(user, cfg, sid)
}

// IssueDeviceGrantSession is IssueSession for a device-grant exchange: the
// session is linked to the grant (issue #4021). The grant is re-checked in the
// same transaction that writes the session, so a concurrent revocation cannot
// leave a live session behind; a revoked grant returns gorm.ErrRecordNotFound.
func IssueDeviceGrantSession(db *gorm.DB, user models.User, grantID uint, cfg *config.Config, userAgent, ip string) (string, error) {
	var sid string
	err := db.Transaction(func(tx *gorm.DB) error {
		var grant models.DeviceGrant
		if err := tx.Where("id = ? AND user_id = ? AND revoked_at IS NULL", grantID, user.ID).First(&grant).Error; err != nil {
			return err
		}
		if err := tx.Model(&grant).Update("last_used_at", Now()).Error; err != nil {
			return err // # pragma: no cover — a single-row UPDATE failing after a successful read needs a failing store
		}
		var err error
		sid, err = createSession(tx, user.ID, cfg, userAgent, ip, &grant.ID)
		return err
	})
	if err != nil {
		return "", err
	}
	return GenerateToken(user, cfg, sid)
}

// SetSessionDeviceGrant links userID's live session to a grant. It returns
// gorm.ErrRecordNotFound when there is no such session.
func SetSessionDeviceGrant(db *gorm.DB, userID uint, sessionID string, grantID uint) error {
	result := db.Model(&models.Session{}).
		Where("id = ? AND user_id = ? AND revoked_at IS NULL", sessionID, userID).
		Update("device_grant_id", grantID)
	if result.Error != nil {
		return result.Error // # pragma: no cover — needs a failing store
	}
	if result.RowsAffected == 0 {
		return gorm.ErrRecordNotFound
	}
	return nil
}

// sessionDeviceGrantID is the grant linked to userID's session, or nil when the
// session is unlinked or unknown (an API-token caller has no session).
func sessionDeviceGrantID(db *gorm.DB, userID uint, sessionID string) (*uint, error) {
	var sessions []models.Session
	if err := db.Where("id = ? AND user_id = ?", sessionID, userID).Limit(1).Find(&sessions).Error; err != nil {
		return nil, err
	}
	if len(sessions) == 0 {
		return nil, nil
	}
	return sessions[0].DeviceGrantID, nil
}

// RevokeSessionAndDeviceGrant ends one of the user's sessions from the session
// management surface and, in the same transaction, the device grant linked to
// it, so that device cannot sign back in with biometrics (issue #4021). When
// the target is a different session of the same device as the caller, the grant
// is kept: it belongs to the device in the user's hand. Logout does not use
// this — ADR 0014 keeps the grant after an explicit logout.
//
// It returns the ids of the grants it revoked, for the audit trail.
func RevokeSessionAndDeviceGrant(db *gorm.DB, target models.Session, currentSessionID string) ([]uint, error) {
	var revoked []uint
	err := db.Transaction(func(tx *gorm.DB) error {
		if err := RevokeSession(tx, target.ID); err != nil {
			return err // # pragma: no cover — a single-row UPDATE failing needs a failing store
		}
		if target.DeviceGrantID == nil {
			return nil
		}
		current, err := sessionDeviceGrantID(tx, target.UserID, currentSessionID)
		if err != nil {
			return err // # pragma: no cover — needs a failing store
		}
		if target.ID != currentSessionID && current != nil && *current == *target.DeviceGrantID {
			return nil
		}
		ids := []uint{*target.DeviceGrantID}
		count, err := RevokeDeviceGrants(tx, target.UserID, ids, currentSessionID)
		if count > 0 {
			revoked = ids
		}
		return err
	})
	if err != nil {
		return nil, err
	}
	return revoked, nil
}

// RevokeOtherSessionsAndDeviceGrants ends every session of the user except
// currentSessionID, and every device grant except the one linked to it, in one
// transaction (issue #4021). It returns how many sessions were revoked and the
// ids of the revoked grants.
func RevokeOtherSessionsAndDeviceGrants(db *gorm.DB, userID uint, currentSessionID string) (int64, []uint, error) {
	var sessions int64
	var grantIDs []uint
	err := db.Transaction(func(tx *gorm.DB) error {
		result := tx.Model(&models.Session{}).
			Where("user_id = ? AND revoked_at IS NULL AND id <> ?", userID, currentSessionID).
			Update("revoked_at", Now())
		if result.Error != nil {
			return result.Error
		}
		sessions = result.RowsAffected
		current, err := sessionDeviceGrantID(tx, userID, currentSessionID)
		if err != nil {
			return err // # pragma: no cover — needs a failing store
		}
		grantIDs, err = ActiveDeviceGrantIDs(tx, userID, current)
		if err != nil {
			return err // # pragma: no cover — needs a failing store
		}
		_, err = RevokeDeviceGrants(tx, userID, grantIDs, currentSessionID)
		return err
	})
	if err != nil {
		return 0, nil, err
	}
	return sessions, grantIDs, nil
}

// RevokeSession marks a single session revoked (the per-device logout path).
// A no-op — no error — when the id is empty, unknown, or already revoked, so
// callers on the best-effort logout path don't have to special-case any of
// those.
func RevokeSession(db *gorm.DB, sid string) error {
	if sid == "" {
		return nil
	}
	return db.Model(&models.Session{}).
		Where("id = ? AND revoked_at IS NULL", sid).
		Update("revoked_at", Now()).Error
}

// RevokeAllSessions revokes every currently-active session for a user and
// returns how many were revoked. Shared by every call site that already ends
// a user's sessions in bulk by bumping TokenVersion — password change/reset,
// admin password reset, 2FA enable/disable/regenerate — so those actions also
// leave the server-side rows in a revoked state instead of lingering until
// the idle/expiry purge. Mirrors RevokeAllDeviceGrants.
func RevokeAllSessions(db *gorm.DB, userID uint) (int64, error) {
	result := db.Model(&models.Session{}).
		Where("user_id = ? AND revoked_at IS NULL", userID).
		Update("revoked_at", Now())
	return result.RowsAffected, result.Error
}

// PurgeExpiredSessions hard-deletes sessions rows that are past their absolute
// expiry or have been revoked longer than the grace window. A no-op-safe
// DELETE; unlike the retention-days purges there is no operator knob to
// disable it — an expired session row is dead weight with no recovery value.
//
// It returns the delete error (nil on success) so the scheduled caller records
// a failing purge as `failed` instead of advancing last_run_at as success
// (issue #975).
func PurgeExpiredSessions(db *gorm.DB) error {
	now := Now()
	result := db.Exec(
		"DELETE FROM sessions WHERE expires_at < ? OR (revoked_at IS NOT NULL AND revoked_at < ?)",
		now, now.Add(-sessionRevokedGrace),
	)
	if result.Error != nil {
		logger.Error().Err(result.Error).Msg("session purge: failed to delete expired sessions")
		return result.Error
	}
	if result.RowsAffected > 0 {
		logger.Info().Int64("rows", result.RowsAffected).Msg("Purged expired sessions")
	}
	return nil
}

// PurgeExpiredSessionsScheduled is the scheduled cron entry point; it acquires
// a job lock so concurrent runs (multi-instance, rapid restarts) don't
// double-purge. The purge's outcome is passed to releaseJobLock so a failure
// is recorded as `failed` and leaves last_run_at stale for job_stopped
// (issue #975).
func PurgeExpiredSessionsScheduled(db *gorm.DB) (err error) {
	acquired, lockErr := acquireJobLock(db, models.JobNameSessionPurge, sessionPurgeMinInterval)
	if lockErr != nil { // # pragma: no cover — this branch only propagates the error whose acquireJobLock cases are covered in job_lock_test.go
		logger.Error().Err(lockErr).Msg("session purge: failed to check job lock") // # pragma: no cover — see the comment above
		return lockErr                                                             // # pragma: no cover — see the comment above
	}
	if !acquired {
		return nil
	}
	defer func() {
		if relErr := releaseJobLock(db, models.JobNameSessionPurge, err == nil); relErr != nil {
			logger.Error().Err(relErr).Msg("session purge: failed to release job lock") // # pragma: no cover — releaseJobLock only errors on a failing store
			err = errors.Join(err, relErr)                                              // # pragma: no cover — see the comment above
		}
	}()

	return PurgeExpiredSessions(db)
}

// truncate caps a captured string field at n bytes so a hostile User-Agent /
// forwarded-for header can't bloat the row. Byte-wise is fine — the value is
// display-only and never re-parsed.
func truncate(s string, n int) string {
	if len(s) <= n {
		return s
	}
	return s[:n]
}
