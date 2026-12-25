package services

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"fmt"

	"mycorrhizal/models"

	"gorm.io/gorm"
)

// generateDeviceGrantToken mints a new plaintext device grant (32 random
// bytes, base64url) and its SHA-256 hash for storage. The plaintext is the
// one secret a device holds to prove it enrolled; it is returned exactly once
// (at creation) and must never be logged or persisted.
func generateDeviceGrantToken() (plaintext, hash string, err error) {
	rawBytes := make([]byte, 32)
	if _, err := rand.Read(rawBytes); err != nil {
		return "", "", err // # pragma: no cover — crypto/rand failure only fires on catastrophic OS entropy exhaustion
	}
	plaintext = base64.RawURLEncoding.EncodeToString(rawBytes)
	hash = fmt.Sprintf("%x", sha256.Sum256([]byte(plaintext)))
	return plaintext, hash, nil
}

// HashDeviceGrantToken derives the stored hash for a submitted plaintext grant
// — the same SHA-256 the generator produces, so exchange and creation can
// never disagree about how a hash is formed.
func HashDeviceGrantToken(token string) string {
	return fmt.Sprintf("%x", sha256.Sum256([]byte(token)))
}

// CreateDeviceGrant issues a new grant for a user and returns the model row
// plus the one-time plaintext token. The user is expected to have just
// authenticated interactively (password / 2FA / OIDC) — a grant must never be
// minted for an unauthenticated caller.
func CreateDeviceGrant(db *gorm.DB, userID uint, label string) (*models.DeviceGrant, string, error) {
	plaintext, hash, err := generateDeviceGrantToken()
	if err != nil {
		return nil, "", err // # pragma: no cover — mirrors the crypto/rand failure in generateDeviceGrantToken
	}
	grant := models.DeviceGrant{
		UserID:    userID,
		TokenHash: hash,
		Label:     label,
	}
	if err := db.Create(&grant).Error; err != nil {
		return nil, "", err
	}
	return &grant, plaintext, nil
}

// RevokeAllDeviceGrants revokes every currently-active grant for a user and
// returns how many were revoked. Shared by every call site that must end a
// user's standing grants as part of a bigger action: password change/reset
// and 2FA enable/disable/regenerate (the same sites that bump TokenVersion),
// so a stolen password or a 2FA change cannot silently re-mint sessions from
// a remembered device.
func RevokeAllDeviceGrants(db *gorm.DB, userID uint) (int64, error) {
	result := db.Model(&models.DeviceGrant{}).
		Where("user_id = ? AND revoked_at IS NULL", userID).
		Update("revoked_at", Now())
	return result.RowsAffected, result.Error
}

// RevokeDeviceGrants revokes the named grants of userID together with every
// live session linked to one of them, except keepSessionID (issue #4021): a
// revoked device must not keep working on a session the grant minted. The
// caller's own session is kept so that turning biometric sign-in off does not
// also sign that device out. Call it inside a transaction. It returns how many
// grants were newly revoked.
func RevokeDeviceGrants(tx *gorm.DB, userID uint, grantIDs []uint, keepSessionID string) (int64, error) {
	if len(grantIDs) == 0 {
		return 0, nil
	}
	now := Now()
	grants := tx.Model(&models.DeviceGrant{}).
		Where("user_id = ? AND id IN ? AND revoked_at IS NULL", userID, grantIDs).
		Update("revoked_at", now)
	if grants.Error != nil {
		return 0, grants.Error
	}
	if err := tx.Model(&models.Session{}).
		Where("user_id = ? AND device_grant_id IN ? AND id <> ? AND revoked_at IS NULL", userID, grantIDs, keepSessionID).
		Update("revoked_at", now).Error; err != nil {
		return 0, err
	}
	return grants.RowsAffected, nil
}

// ActiveDeviceGrantIDs lists userID's unrevoked grants, leaving out exceptID
// when it is set.
func ActiveDeviceGrantIDs(db *gorm.DB, userID uint, exceptID *uint) ([]uint, error) {
	query := db.Model(&models.DeviceGrant{}).Where("user_id = ? AND revoked_at IS NULL", userID)
	if exceptID != nil {
		query = query.Where("id <> ?", *exceptID)
	}
	var ids []uint
	if err := query.Pluck("id", &ids).Error; err != nil {
		return nil, err
	}
	return ids, nil
}

// LinkSessionDeviceGrant records that sessionID's device holds the grant whose
// plaintext is token (issue #4021). The grant must belong to userID and be
// unrevoked, and the session must be userID's live session; otherwise it
// returns gorm.ErrRecordNotFound and changes nothing.
func LinkSessionDeviceGrant(db *gorm.DB, userID uint, sessionID, token string) error {
	return db.Transaction(func(tx *gorm.DB) error {
		var grant models.DeviceGrant
		if err := tx.Where("token_hash = ? AND user_id = ? AND revoked_at IS NULL", HashDeviceGrantToken(token), userID).
			First(&grant).Error; err != nil {
			return err
		}
		return SetSessionDeviceGrant(tx, userID, sessionID, grant.ID)
	})
}
