package services

import (
	"sync"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// FreshLoginWindow is how long after an interactive sign-in the new session
// may enroll a passwordless credential (a passkey, or an Android device grant)
// without re-entering the password and second factor. It exists for the
// post-login enrolment offer: the user has just proved every factor the
// account has, so asking again a few seconds later adds friction, not
// assurance. Outside the window enrolment needs re-authentication.
const FreshLoginWindow = 5 * time.Minute

// FreshLoginPurpose names what a fresh-login window authorises. Each purpose
// has its own single-use window, so spending one never spends another: a user
// who approves a device right after signing in still gets the passkey offer
// without a password prompt.
type FreshLoginPurpose string

const (
	// FreshLoginEnrolment covers enrolling a passwordless credential: a passkey
	// (WebAuthnRegisterBegin) or an Android biometric device grant
	// (CreateDeviceGrant).
	FreshLoginEnrolment FreshLoginPurpose = "enrolment"
	// FreshLoginDeviceAuthApproval covers approving an RFC 8628 device flow
	// (ApproveDeviceAuth).
	FreshLoginDeviceAuthApproval FreshLoginPurpose = "device_auth_approval"
)

// freshLoginPurposes is the closed set Mark opens a window for.
var freshLoginPurposes = []FreshLoginPurpose{FreshLoginEnrolment, FreshLoginDeviceAuthApproval}

type freshLoginKey struct {
	sid     string
	purpose FreshLoginPurpose
}

// FreshLoginStore remembers which session ids were minted by an interactive
// sign-in (password, password + second factor, or a passkey) and when. Like
// the WebAuthn CeremonyStore it is process-local: a restart only closes the
// windows early, which falls back to asking for the password.
type FreshLoginStore struct {
	mu      sync.Mutex
	expires map[freshLoginKey]time.Time
}

// NewFreshLoginStore returns an empty store.
func NewFreshLoginStore() *FreshLoginStore {
	return &FreshLoginStore{expires: map[freshLoginKey]time.Time{}}
}

// DefaultFreshLogins is the process-wide store used by the controllers.
var DefaultFreshLogins = NewFreshLoginStore()

// Mark opens one window per purpose for sid, pruning windows that have already closed.
func (s *FreshLoginStore) Mark(sid string) {
	if sid == "" {
		return
	}
	now := Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	for id, exp := range s.expires {
		if !now.Before(exp) {
			delete(s.expires, id)
		}
	}
	for _, purpose := range freshLoginPurposes {
		s.expires[freshLoginKey{sid, purpose}] = now.Add(FreshLoginWindow)
	}
}

// Take reports whether sid's window for purpose is still open and closes it:
// the window authorises exactly one use. Other purposes' windows are untouched.
func (s *FreshLoginStore) Take(sid string, purpose FreshLoginPurpose) bool {
	if sid == "" {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	key := freshLoginKey{sid, purpose}
	exp, ok := s.expires[key]
	delete(s.expires, key)
	return ok && Now().Before(exp)
}

// IssueInteractiveSession is IssueSession for a completed interactive sign-in:
// it also opens the session's FreshLoginWindow. Session re-issues (after a
// posture change) and device-grant exchanges use plain IssueSession, so they
// never open a window.
func IssueInteractiveSession(db *gorm.DB, user models.User, cfg *config.Config, userAgent, ip string) (string, error) {
	sid, err := CreateSession(db, user.ID, cfg, userAgent, ip)
	if err != nil {
		return "", err
	}
	token, err := GenerateToken(user, cfg, sid)
	if err != nil {
		return "", err // # pragma: no cover — GenerateToken only fails on an empty JWT secret, which CreateSession's callers never reach with
	}
	DefaultFreshLogins.Mark(sid)
	return token, nil
}
