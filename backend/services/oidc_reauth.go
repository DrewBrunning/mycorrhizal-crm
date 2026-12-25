package services

import (
	"crypto/sha256"
	"sync"
	"time"
)

// Fresh OIDC re-authentication (issue #4028, ADR 0020): an account with no
// password proves itself for a destructive action by signing in at the
// provider again. The flow has two short-lived, single-use artefacts, both
// held here: the pending request (created by the signed-in caller, spent by
// the provider callback) and the proof the callback hands back.
//
// Like FreshLoginStore the store is process-local: a restart only discards
// outstanding requests and proofs, so the user re-authenticates again.

const (
	// OIDCReauthPendingTTL is how long the user has to sign in at the provider.
	OIDCReauthPendingTTL = 10 * time.Minute
	// OIDCReauthProofTTL is how long the proof stays usable after that sign-in:
	// long enough to read the confirmation and pick a new admin.
	OIDCReauthProofTTL = 5 * time.Minute
	// oidcReauthClockSkew is the tolerated clock difference between this server
	// and the provider when judging `auth_time`.
	oidcReauthClockSkew = time.Minute
)

// CheckOIDCAuthTime reports whether an ID token's auth_time shows the user
// authenticated for this request (started at started). A provider that ignores
// prompt=login / max_age=0 reports the older sign-in, or nothing, and fails.
func CheckOIDCAuthTime(authTime, started, now time.Time) bool {
	return !authTime.IsZero() &&
		!authTime.Before(started.Add(-oidcReauthClockSkew)) &&
		!authTime.After(now.Add(oidcReauthClockSkew))
}

// OIDCReauthPending is a re-authentication the signed-in user has started.
type OIDCReauthPending struct {
	UserID    uint
	SessionID string
	// Subject and Provider are the account's linked identity: the provider
	// sign-in must be that same identity.
	Subject  string
	Provider string
	// Nonce and PKCEVerifier belong to the server's own exchange with the provider.
	Nonce        string
	PKCEVerifier string
	// AppState and AppChallenge are set for native clients only: the proof is
	// delivered by deep link and is useless without the app's code verifier.
	// A web request (both empty) is bound to the browser by a state cookie.
	AppState     string
	AppChallenge string
	StartedAt    time.Time
}

// Native reports whether a native app started the request.
func (p OIDCReauthPending) Native() bool { return p.AppChallenge != "" }

type oidcReauthProof struct {
	OIDCReauthPending
	expires time.Time
}

// OIDCReauthStore holds pending requests (by state) and proofs (by hash).
type OIDCReauthStore struct {
	mu      sync.Mutex
	pending map[string]OIDCReauthPending
	proofs  map[[sha256.Size]byte]oidcReauthProof
}

// NewOIDCReauthStore returns an empty store.
func NewOIDCReauthStore() *OIDCReauthStore {
	return &OIDCReauthStore{
		pending: map[string]OIDCReauthPending{},
		proofs:  map[[sha256.Size]byte]oidcReauthProof{},
	}
}

// DefaultOIDCReauths is the process-wide store used by the controllers.
var DefaultOIDCReauths = NewOIDCReauthStore()

// prune drops expired entries, plus sessionID's outstanding request so each
// session holds at most one. Callers hold s.mu.
func (s *OIDCReauthStore) prune(now time.Time, sessionID string) {
	for state, p := range s.pending {
		if p.SessionID == sessionID || !now.Before(p.StartedAt.Add(OIDCReauthPendingTTL)) {
			delete(s.pending, state)
		}
	}
	for key, proof := range s.proofs {
		if !now.Before(proof.expires) {
			delete(s.proofs, key)
		}
	}
}

// Begin records p, stamps its start time and returns the OAuth2 state naming it.
func (s *OIDCReauthStore) Begin(p OIDCReauthPending) (string, error) {
	state, err := GenerateStateToken()
	if err != nil {
		return "", err // # pragma: no cover — crypto/rand only fails on catastrophic OS entropy exhaustion
	}
	now := Now()
	p.StartedAt = now
	s.mu.Lock()
	defer s.mu.Unlock()
	s.prune(now, p.SessionID)
	s.pending[state] = p
	return state, nil
}

// Pending returns the live request for state without spending it.
func (s *OIDCReauthStore) Pending(state string) (OIDCReauthPending, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	p, ok := s.pending[state]
	if !ok || !Now().Before(p.StartedAt.Add(OIDCReauthPendingTTL)) {
		return OIDCReauthPending{}, false
	}
	return p, true
}

// TakePending returns the live request for state and spends it.
func (s *OIDCReauthStore) TakePending(state string) (OIDCReauthPending, bool) {
	p, ok := s.Pending(state)
	s.mu.Lock()
	defer s.mu.Unlock()
	_, still := s.pending[state]
	delete(s.pending, state)
	return p, ok && still
}

// Grant mints the proof for a completed re-authentication.
func (s *OIDCReauthStore) Grant(p OIDCReauthPending) (string, error) {
	proof, err := GenerateStateToken()
	if err != nil {
		return "", err // # pragma: no cover — crypto/rand only fails on catastrophic OS entropy exhaustion
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.proofs[sha256.Sum256([]byte(proof))] = oidcReauthProof{OIDCReauthPending: p, expires: Now().Add(OIDCReauthProofTTL)}
	return proof, nil
}

// lookup returns the proof if it is live and belongs to this user and session
// (and, for a native request, codeVerifier matches). Callers hold s.mu.
func (s *OIDCReauthStore) lookup(proof string, userID uint, sessionID, codeVerifier string) (OIDCReauthPending, bool) {
	p, ok := s.proofs[sha256.Sum256([]byte(proof))]
	if proof == "" || !ok || !Now().Before(p.expires) || p.UserID != userID || p.SessionID != sessionID {
		return OIDCReauthPending{}, false
	}
	if p.Native() && !VerifyOIDCNativePKCE(codeVerifier, p.AppChallenge) {
		return OIDCReauthPending{}, false
	}
	return p.OIDCReauthPending, true
}

// CheckProof validates a proof without spending it, so a request refused for
// another reason (a missing TOTP code, a new admin to pick) can be retried.
func (s *OIDCReauthStore) CheckProof(proof string, userID uint, sessionID, codeVerifier string) (OIDCReauthPending, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.lookup(proof, userID, sessionID, codeVerifier)
}

// ConsumeProof spends a proof: it authorises exactly one action.
func (s *OIDCReauthStore) ConsumeProof(proof string, userID uint, sessionID, codeVerifier string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.lookup(proof, userID, sessionID, codeVerifier); !ok {
		return false
	}
	delete(s.proofs, sha256.Sum256([]byte(proof)))
	return true
}
