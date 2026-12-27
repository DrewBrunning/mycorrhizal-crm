package services

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"sync"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/golang-jwt/jwt/v4"
	"golang.org/x/oauth2"
)

// ---------------------------------------------------------------------------
// Android OIDC native return (issue #965).
//
// The custom-scheme deep link an Android app receives is first-come-first-
// served: any app on the device may register `mycorrhizal://` and receive the
// intent. Delivering the session JWT in that URI therefore hands it to whatever
// app wins the race. Instead the backend hands back a short-lived, single-
// purpose exchange code bound to a PKCE challenge the app generated and never
// transmits until it redeems the code over a direct HTTPS request. An
// interceptor gets only a code that is useless without the verifier.
//
// Like the 2FA step-2 challenge, the code is a JWT carrying a `purpose` claim
// that AuthMiddleware refuses, so it can never double as a session bearer.
// Redemption is bound to the app's PKCE verifier (RFC 7636), so an interceptor
// of the interceptable custom-scheme redirect cannot use the code.
// ---------------------------------------------------------------------------

const (
	// OIDCNativeExchangePurpose is the JWT claim marking the Android OIDC
	// native-return exchange code. AuthMiddleware rejects any token carrying a
	// purpose claim, so this code is redeemable only at the exchange endpoint.
	OIDCNativeExchangePurpose = "oidc_native_exchange"

	// oidcNativeExchangeTTL bounds how long the code is redeemable. The app
	// redeems it within the same deep-link handling that received it, so a
	// couple of minutes is generous while keeping the window tiny.
	oidcNativeExchangeTTL = 2 * time.Minute
)

// OIDCNativeExchangeStore tracks the jti of every minted exchange code until
// its expiry. Redemption atomically removes the jti, making the code
// single-use. Storing issued rather than spent codes means a process restart
// invalidates outstanding codes instead of making them replayable.
//
// Like OIDCReauthStore the state is process-local: the app is a single
// process, so a restart only discards outstanding codes and the user signs in
// again.
type OIDCNativeExchangeStore struct {
	mu     sync.Mutex
	issued map[string]time.Time
}

// NewOIDCNativeExchangeStore returns an empty store.
func NewOIDCNativeExchangeStore() *OIDCNativeExchangeStore {
	return &OIDCNativeExchangeStore{issued: map[string]time.Time{}}
}

// DefaultOIDCNativeExchanges is the process-wide store used by mint and
// redemption.
var DefaultOIDCNativeExchanges = NewOIDCNativeExchangeStore()

func (s *OIDCNativeExchangeStore) prune(now time.Time) {
	for jti, expires := range s.issued {
		if !now.Before(expires) {
			delete(s.issued, jti)
		}
	}
}

// Issue records jti as redeemable until expires.
func (s *OIDCNativeExchangeStore) Issue(jti string, expires time.Time) {
	now := Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.prune(now)
	s.issued[jti] = expires
}

// Consume atomically claims jti once. It returns false when the jti is
// unknown, already spent, or expired.
func (s *OIDCNativeExchangeStore) Consume(jti string) bool {
	now := Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.prune(now)
	expires, ok := s.issued[jti]
	if !ok || !now.Before(expires) {
		return false
	}
	delete(s.issued, jti)
	return true
}

// MintOIDCNativeExchangeCode builds the short-lived code the OIDC callback
// returns to the Android app. It binds the authenticated user to the app's
// PKCE challenge (RFC 7636 S256), so redeeming it requires the code verifier
// that never left the app.
func MintOIDCNativeExchangeCode(user models.User, codeChallenge string, cfg *config.Config) (string, error) {
	if cfg == nil || cfg.JWTSecretKey == "" {
		return "", errors.New("JWT secret key is empty")
	}
	if codeChallenge == "" {
		return "", errors.New("PKCE code challenge is required")
	}

	jtiBytes := make([]byte, 32)
	if _, err := rand.Read(jtiBytes); err != nil {
		return "", err // # pragma: no cover — crypto/rand only fails on catastrophic OS entropy exhaustion
	}

	now := Now()
	jti := base64.RawURLEncoding.EncodeToString(jtiBytes)
	expires := now.Add(oidcNativeExchangeTTL)
	claims := jwt.MapClaims{
		"purpose":        OIDCNativeExchangePurpose,
		"user_id":        user.ID,
		"username":       user.Username,
		"code_challenge": codeChallenge,
		"jti":            jti,
		"token_version":  user.TokenVersion,
		"iat":            now.Unix(),
		"exp":            expires.Unix(),
	}
	token := jwt.NewWithClaims(jwt.SigningMethodHS256, claims)
	signed, err := token.SignedString([]byte(cfg.JWTSecretKey))
	if err != nil {
		return "", err // # pragma: no cover — HS256 signing with a non-empty []byte key cannot fail
	}
	DefaultOIDCNativeExchanges.Issue(jti, expires)
	return signed, nil
}

// OIDCNativeExchangeClaims are the validated claims of a native exchange
// code.
type OIDCNativeExchangeClaims struct {
	UserID        uint
	CodeChallenge string
	JTI           string
	TokenVersion  uint
}

// ParseOIDCNativeExchangeCodeClaims validates an exchange code and returns its
// claims. ok is false for anything that is not a valid, unexpired,
// correctly-signed exchange code carrying the challenge, jti and token_version
// bindings.
func ParseOIDCNativeExchangeCodeClaims(raw string, cfg *config.Config) (OIDCNativeExchangeClaims, bool) {
	if raw == "" || cfg == nil || cfg.JWTSecretKey == "" {
		return OIDCNativeExchangeClaims{}, false
	}

	// exp is checked against the injected clock (issue #1494), not jwt's
	// process-global TimeFunc.
	parser := jwt.NewParser(jwt.WithValidMethods([]string{"HS256"}), jwt.WithoutClaimsValidation())
	token, err := parser.Parse(raw, func(t *jwt.Token) (any, error) {
		return []byte(cfg.JWTSecretKey), nil
	})
	if err == nil && token != nil {
		err = middleware.ValidateTimeClaims(token.Claims, Now())
	}
	if err != nil || token == nil || !token.Valid {
		return OIDCNativeExchangeClaims{}, false
	}

	claims, isMap := token.Claims.(jwt.MapClaims)
	if !isMap {
		return OIDCNativeExchangeClaims{}, false // # pragma: no cover — jwt.Parse always constructs MapClaims; defensive
	}
	if purpose, _ := claims["purpose"].(string); purpose != OIDCNativeExchangePurpose {
		return OIDCNativeExchangeClaims{}, false
	}

	idFloat, isFloat := claims["user_id"].(float64)
	if !isFloat || idFloat <= 0 {
		return OIDCNativeExchangeClaims{}, false
	}
	challenge, _ := claims["code_challenge"].(string)
	if challenge == "" {
		return OIDCNativeExchangeClaims{}, false
	}
	jti, _ := claims["jti"].(string)
	if jti == "" {
		return OIDCNativeExchangeClaims{}, false
	}
	tokenVersion, ok := exchangeClaimUint(claims, "token_version")
	if !ok {
		return OIDCNativeExchangeClaims{}, false
	}

	return OIDCNativeExchangeClaims{
		UserID:        uint(idFloat),
		CodeChallenge: challenge,
		JTI:           jti,
		TokenVersion:  tokenVersion,
	}, true
}

func exchangeClaimUint(claims jwt.MapClaims, key string) (uint, bool) {
	value, ok := claims[key].(float64)
	if !ok || value < 0 {
		return 0, false
	}
	return uint(value), true
}

// ParseOIDCNativeExchangeCode validates an exchange code and returns the user
// it was minted for plus the bound PKCE challenge. ok is false for anything
// that is not a valid, unexpired, correctly-signed exchange code.
func ParseOIDCNativeExchangeCode(raw string, cfg *config.Config) (userID uint, codeChallenge string, ok bool) {
	claims, ok := ParseOIDCNativeExchangeCodeClaims(raw, cfg)
	return claims.UserID, claims.CodeChallenge, ok
}

// VerifyOIDCNativePKCE reports whether verifier hashes to challenge under PKCE
// S256 (RFC 7636 §4.6). The comparison is constant-time so a wrong verifier
// cannot be recovered byte-by-byte.
func VerifyOIDCNativePKCE(verifier, challenge string) bool {
	if verifier == "" || challenge == "" {
		return false
	}
	computed := oauth2.S256ChallengeFromVerifier(verifier)
	return subtle.ConstantTimeCompare([]byte(computed), []byte(challenge)) == 1
}
