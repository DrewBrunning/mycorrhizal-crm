package services

import (
	"crypto/rand"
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

// Begin records p with a fresh nonce and start time, and returns it with the
// OAuth2 state naming it.
func (s *OIDCReauthStore) Begin(p OIDCReauthPending) (string, OIDCReauthPending) {
	state := rand.Text()
	p.Nonce = rand.Text()
	p.StartedAt = Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.prune(p.StartedAt, p.SessionID)
	s.pending[state] = p
	return state, p
}

// Claim looks up the live request for state and, for a native request or the
// browser that started a web one, spends it. Anyone else sees it (found, not
// claimed) and leaves it for that browser.
func (s *OIDCReauthStore) Claim(state string, ownBrowser bool) (p OIDCReauthPending, claimed, found bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	p, found = s.pending[state]
	if !found || !Now().Before(p.StartedAt.Add(OIDCReauthPendingTTL)) {
		return OIDCReauthPending{}, false, false
	}
	if !p.Native() && !ownBrowser {
		return p, false, true
	}
	delete(s.pending, state)
	return p, true, true
}

// Grant mints the proof for a completed re-authentication.
func (s *OIDCReauthStore) Grant(p OIDCReauthPending) string {
	proof := rand.Text()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.proofs[sha256.Sum256([]byte(proof))] = oidcReauthProof{OIDCReauthPending: p, expires: Now().Add(OIDCReauthProofTTL)}
	return proof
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
