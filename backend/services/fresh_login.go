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

// FreshLoginStore remembers which session ids were minted by an interactive
// sign-in (password, password + second factor, or a passkey) and when. Like
// the WebAuthn CeremonyStore it is process-local: a restart only closes the
// windows early, which falls back to asking for the password.
type FreshLoginStore struct {
	mu      sync.Mutex
	expires map[string]time.Time
}

// NewFreshLoginStore returns an empty store.
func NewFreshLoginStore() *FreshLoginStore {
	return &FreshLoginStore{expires: map[string]time.Time{}}
}

// DefaultFreshLogins is the process-wide store used by the controllers.
var DefaultFreshLogins = NewFreshLoginStore()

// Mark opens the window for sid, pruning windows that have already closed.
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
	s.expires[sid] = now.Add(FreshLoginWindow)
}

// Take reports whether sid's window is still open and closes it: the window
// authorises exactly one enrolment.
func (s *FreshLoginStore) Take(sid string) bool {
	if sid == "" {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	exp, ok := s.expires[sid]
	delete(s.expires, sid)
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
