package services

import (
	"errors"
	"fmt"
	"net/url"
	"strings"
	"sync"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/models"

	"github.com/go-webauthn/webauthn/protocol"
	"github.com/go-webauthn/webauthn/webauthn"
	"github.com/google/uuid"
	"gorm.io/gorm"
)

// ---------------------------------------------------------------------------
// WebAuthn / passkeys (issue #593, backend half of #560).
//
// A passkey is an ALTERNATIVE second factor to TOTP: login demands either.
// This file holds the relying-party construction, the user adapter the
// go-webauthn library needs, credential (de)serialization, the factor
// bookkeeping shared with the TOTP paths, and the in-memory ceremony store.
// ---------------------------------------------------------------------------

// ErrWebAuthnNotConfigured is returned when the relying party cannot be built
// because FRONTEND_URL is not a concrete origin (e.g. the dev wildcard "*").
// A browser refuses a ceremony against a mismatched RPID, so failing here with
// a clear message beats a confusing browser-side failure.
var ErrWebAuthnNotConfigured = errors.New("passkeys require FRONTEND_URL to be set to the concrete origin users load the app from (not '*')")

// Second-factor method tokens as reported by POST /login's `methods` field.
// Mirrored by hand in frontend/Android clients.
const (
	SecondFactorTOTP     = "totp"
	SecondFactorWebAuthn = "webauthn"
)

// webAuthnCeremonyTTL bounds how long a begin→finish ceremony may stay open.
const webAuthnCeremonyTTL = 5 * time.Minute

// NewWebAuthn builds the relying party from cfg.FrontendURL: RPID is the bare
// hostname, the sole allowed origin is FrontendURL itself.
func NewWebAuthn(cfg *config.Config) (*webauthn.WebAuthn, error) {
	origin := strings.TrimRight(strings.TrimSpace(cfg.FrontendURL), "/")
	if origin == "" || origin == "*" {
		return nil, ErrWebAuthnNotConfigured
	}
	u, err := url.Parse(origin)
	if err != nil || u.Hostname() == "" || (u.Scheme != "https" && u.Scheme != "http") {
		return nil, ErrWebAuthnNotConfigured
	}
	wa, err := webauthn.New(&webauthn.Config{
		RPDisplayName: "Mycorrhizal",
		RPID:          u.Hostname(),
		RPOrigins:     []string{origin},
		// Native Android passkeys (ADR 0034): the android:apk-key-hash: origins
		// are opaque origins, compared by exact string and never widening
		// RPOrigins. Nil unless the feature is effective.
		RPOpaqueOrigins: cfg.AndroidPasskeys().Origins(),
	})
	if err != nil {
		return nil, fmt.Errorf("%w: %v", ErrWebAuthnNotConfigured, err)
	}
	return wa, nil
}

// WebAuthnUser adapts a models.User plus its stored credentials to the
// library's webauthn.User interface.
type WebAuthnUser struct {
	User        models.User
	Credentials []webauthn.Credential
}

// WebAuthnID is the opaque user handle (a per-RP correlator, never displayed).
func (u *WebAuthnUser) WebAuthnID() []byte { return []byte(fmt.Sprintf("user-%d", u.User.ID)) }

func (u *WebAuthnUser) WebAuthnName() string { return u.User.Username }

func (u *WebAuthnUser) WebAuthnDisplayName() string { return u.User.Username }

func (u *WebAuthnUser) WebAuthnCredentials() []webauthn.Credential { return u.Credentials }

// LoadWebAuthnUser loads the user's stored credentials into a library adapter.
func LoadWebAuthnUser(db *gorm.DB, user models.User) (*WebAuthnUser, []models.WebAuthnCredential, error) {
	var rows []models.WebAuthnCredential
	if err := db.Where("user_id = ?", user.ID).Order("created_at ASC").Find(&rows).Error; err != nil {
		return nil, nil, err
	}
	creds := make([]webauthn.Credential, 0, len(rows))
	for _, r := range rows {
		creds = append(creds, credentialFromRow(r))
	}
	return &WebAuthnUser{User: user, Credentials: creds}, rows, nil
}

func credentialFromRow(r models.WebAuthnCredential) webauthn.Credential {
	var transports []protocol.AuthenticatorTransport
	for _, t := range strings.Split(r.Transports, ",") {
		if t = strings.TrimSpace(t); t != "" {
			transports = append(transports, protocol.AuthenticatorTransport(t))
		}
	}
	return webauthn.Credential{
		ID:              r.CredentialID,
		PublicKey:       r.PublicKey,
		AttestationType: r.AttestationType,
		Transport:       transports,
		Flags: webauthn.CredentialFlags{
			UserPresent:    true,
			BackupEligible: r.BackupEligible,
			BackupState:    r.BackupState,
		},
		Authenticator: webauthn.Authenticator{
			AAGUID:    r.AAGUID,
			SignCount: r.SignCount,
		},
	}
}

// RowFromCredential converts a freshly registered library credential into a
// storable row for userID.
func RowFromCredential(userID uint, name string, c *webauthn.Credential) models.WebAuthnCredential {
	transports := make([]string, 0, len(c.Transport))
	for _, t := range c.Transport {
		transports = append(transports, string(t))
	}
	return models.WebAuthnCredential{
		UserID:          userID,
		CredentialID:    c.ID,
		PublicKey:       c.PublicKey,
		AttestationType: c.AttestationType,
		AAGUID:          c.Authenticator.AAGUID,
		SignCount:       c.Authenticator.SignCount,
		Transports:      strings.Join(transports, ","),
		BackupEligible:  c.Flags.BackupEligible,
		BackupState:     c.Flags.BackupState,
		Name:            name,
	}
}

// RecordWebAuthnUse persists the post-assertion counter / backup state and
// stamps last_used_at for the credential that just authenticated.
func RecordWebAuthnUse(db *gorm.DB, userID uint, c *webauthn.Credential) error {
	return db.Model(&models.WebAuthnCredential{}).
		Where("user_id = ? AND credential_id = ?", userID, c.ID).
		Updates(map[string]any{
			"sign_count":   c.Authenticator.SignCount,
			"backup_state": c.Flags.BackupState,
			"last_used_at": Now(),
		}).Error
}

// CountWebAuthnCredentials returns how many passkeys userID has enrolled.
func CountWebAuthnCredentials(db *gorm.DB, userID uint) (int64, error) {
	var n int64
	err := db.Model(&models.WebAuthnCredential{}).Where("user_id = ?", userID).Count(&n).Error
	return n, err
}

// SecondFactorMethods lists the enrolled second factors for user, in the
// stable order ["totp", "webauthn"]. Empty means the account has no second
// factor and password login alone mints a session.
func SecondFactorMethods(db *gorm.DB, user models.User) ([]string, error) {
	methods := []string{}
	if user.TOTPEnabled {
		methods = append(methods, SecondFactorTOTP)
	}
	n, err := CountWebAuthnCredentials(db, user.ID)
	if err != nil {
		return nil, err
	}
	if n > 0 {
		methods = append(methods, SecondFactorWebAuthn)
	}
	return methods, nil
}

// ---------------------------------------------------------------------------
// Ceremony store. Session data (challenge etc.) must survive between the begin
// and finish requests. This is a single-process app, so an in-memory,
// single-use, short-TTL store is enough and needs no cookie: a keyed begin
// overwrites any earlier in-flight ceremony for the same key, and finish
// consumes it so a captured response can never be replayed. Second-factor
// ceremonies key on (purpose, user); a discoverable login keys on
// (purpose, random token) because the user is unknown at begin.
// ---------------------------------------------------------------------------

// Ceremony purposes.
const (
	CeremonyRegister          = "register"
	CeremonyLogin             = "login"
	CeremonyProof             = "proof"        // re-authentication for a sensitive operation
	CeremonyPasswordlessLogin = "passwordless" // client-side discoverable (usernameless) login
)

type ceremonyEntry struct {
	session webauthn.SessionData
	name    string
	expires time.Time
}

// CeremonyStore is a concurrency-safe single-use store of in-flight ceremonies.
type CeremonyStore struct {
	mu      sync.Mutex
	entries map[string]ceremonyEntry
	now     func() time.Time
}

// NewCeremonyStore returns an empty store.
func NewCeremonyStore() *CeremonyStore {
	return &CeremonyStore{entries: map[string]ceremonyEntry{}, now: Now}
}

// DefaultCeremonies is the process-wide store used by the controllers.
var DefaultCeremonies = NewCeremonyStore()

func ceremonyKey(purpose string, userID uint) string { return fmt.Sprintf("%s:%d", purpose, userID) }

func ceremonyTokenKey(purpose, token string) string { return purpose + ":" + token }

// Put stores (replacing any prior) the ceremony for (purpose, userID).
func (s *CeremonyStore) Put(purpose string, userID uint, session webauthn.SessionData, name string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := s.now()
	for k, e := range s.entries { // opportunistic sweep; the map stays tiny
		if now.After(e.expires) {
			delete(s.entries, k)
		}
	}
	s.entries[ceremonyKey(purpose, userID)] = ceremonyEntry{session: session, name: name, expires: now.Add(webAuthnCeremonyTTL)}
}

// Take removes and returns the ceremony for (purpose, userID); ok is false if
// there is none or it expired.
func (s *CeremonyStore) Take(purpose string, userID uint) (session webauthn.SessionData, name string, ok bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := ceremonyKey(purpose, userID)
	e, found := s.entries[k]
	if !found {
		return webauthn.SessionData{}, "", false
	}
	delete(s.entries, k)
	if s.now().After(e.expires) {
		return webauthn.SessionData{}, "", false
	}
	return e.session, e.name, true
}

// PutToken stores a discoverable-login ceremony under an unguessable client
// token instead of a user id: at begin time the user is not known yet. The
// token travels in the begin response (never a cookie) and is single-use.
func (s *CeremonyStore) PutToken(purpose, token string, session webauthn.SessionData) {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := s.now()
	for k, e := range s.entries { // opportunistic sweep; the map stays tiny
		if now.After(e.expires) {
			delete(s.entries, k)
		}
	}
	s.entries[ceremonyTokenKey(purpose, token)] = ceremonyEntry{session: session, expires: now.Add(webAuthnCeremonyTTL)}
}

// TakeToken removes and returns the ceremony stored under token; ok is false
// if there is none or it expired.
func (s *CeremonyStore) TakeToken(purpose, token string) (session webauthn.SessionData, ok bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := ceremonyTokenKey(purpose, token)
	e, found := s.entries[k]
	if !found {
		return webauthn.SessionData{}, false
	}
	delete(s.entries, k)
	if s.now().After(e.expires) {
		return webauthn.SessionData{}, false
	}
	return e.session, true
}

// RandomCredentialLabel is the last-resort label when the client supplies
// none and its User-Agent names no recognisable browser or platform.
func RandomCredentialLabel() string {
	return "Passkey " + strings.ReplaceAll(uuid.NewString(), "-", "")[:4]
}

// DefaultCredentialLabel names an unnamed passkey after the browser and
// platform that enrolled it, e.g. "Chrome 153 on Linux" (issue #1793). A
// random "Passkey a419" told the user nothing about which device held the
// credential. RandomCredentialLabel is the fallback when the UA is unknown.
func DefaultCredentialLabel(userAgent string) string {
	browser, token := "", ""
	switch {
	// The Android app's own agent (issue #4025).
	case strings.HasPrefix(userAgent, "Mycorrhizal/"):
		browser, token = "Mycorrhizal", "Mycorrhizal/" //nolint:gosec // G101 false positive: a User-Agent marker, not a credential
	// iOS browsers are WebKit shells whose UA also carries "Safari/"; their
	// own token comes first so Chrome/Firefox/Edge on iOS are not "Safari".
	case strings.Contains(userAgent, "CriOS/"):
		browser, token = "Chrome", "CriOS/"
	case strings.Contains(userAgent, "FxiOS/"):
		browser, token = "Firefox", "FxiOS/"
	case strings.Contains(userAgent, "EdgiOS/"):
		browser, token = "Edge", "EdgiOS/"
	case strings.Contains(userAgent, "Edg/"):
		browser, token = "Edge", "Edg/"
	case strings.Contains(userAgent, "OPR/"):
		browser, token = "Opera", "OPR/"
	case strings.Contains(userAgent, "SamsungBrowser/"):
		browser, token = "Samsung Internet", "SamsungBrowser/"
	case strings.Contains(userAgent, "Firefox/"):
		browser, token = "Firefox", "Firefox/"
	case strings.Contains(userAgent, "Chrome/"):
		browser, token = "Chrome", "Chrome/"
	case strings.Contains(userAgent, "Safari/"):
		browser, token = "Safari", "Version/"
	}
	platform := ""
	switch {
	case strings.Contains(userAgent, "Windows"):
		platform = "Windows"
	case strings.Contains(userAgent, "iPhone"):
		platform = "iPhone"
	case strings.Contains(userAgent, "iPad"):
		platform = "iPad"
	case strings.Contains(userAgent, "Android"):
		platform = "Android"
	case strings.Contains(userAgent, "CrOS"):
		platform = "Chrome OS"
	case strings.Contains(userAgent, "Mac OS X"), strings.Contains(userAgent, "Macintosh"):
		// iPadOS 13+ Safari sends a desktop "Macintosh" UA by default; the
		// server cannot tell it from a Mac (no touch hint in the UA), so this
		// stays "macOS" -- the user can rename the passkey (#1793).
		platform = "macOS"
	case strings.Contains(userAgent, "Linux"):
		platform = "Linux"
	}

	label := browser
	if browser != "" && token != "" {
		version := majorVersionAfter(userAgent, token)
		// The app is released by major.minor; browsers are known by major alone.
		if version != "" && browser == "Mycorrhizal" {
			rest := userAgent[len(token)+len(version):]
			if strings.HasPrefix(rest, ".") {
				if minor := majorVersionAfter(rest, "."); minor != "" {
					version += "." + minor
				}
			}
		}
		if version != "" {
			label += " " + version
		}
	}
	switch {
	case label != "" && platform != "":
		return label + " on " + platform
	case label != "":
		return label
	case platform != "":
		return platform
	default:
		return RandomCredentialLabel()
	}
}

// majorVersionAfter returns the leading integer of the version token (e.g.
// "153" from "Chrome/153.0.0.0"), or "" when the token is absent.
func majorVersionAfter(s, token string) string {
	i := strings.Index(s, token)
	if i < 0 {
		return ""
	}
	rest := s[i+len(token):]
	end := 0
	for end < len(rest) && rest[end] >= '0' && rest[end] <= '9' {
		end++
	}
	return rest[:end]
}
