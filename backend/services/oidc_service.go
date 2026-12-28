package services

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/httputil"
	"mycorrhizal/internal/faults"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"github.com/coreos/go-oidc/v3/oidc"
	"golang.org/x/oauth2"
	"gorm.io/gorm"
)

// oidcRequestTimeout bounds every outbound OIDC call (discovery, token
// exchange, JWKS, UserInfo). go-oidc / x/oauth2 use their default transports
// otherwise, which set no timeout — a stalled provider would hang the login
// callback for as long as the request context allowed (INT-02, issue #465).
const oidcRequestTimeout = 15 * time.Second

// faultOIDCRequest is the issue #434 failure-injection seam on the OIDC
// transport. Unarmed it is a no-op; armed, the sentinel is returned from every
// OIDC round trip so the callback's error path is what the injection test
// exercises.
const faultOIDCRequest = "services.oidc.request"

// ErrOIDCUnreachable / ErrOIDCPrivateAddress are the sentinels the guarded
// dialer surfaces when OIDC_BLOCK_PRIVATE_URLS is on.
var (
	ErrOIDCUnreachable    = errors.New("OIDC provider host could not be resolved")
	ErrOIDCPrivateAddress = errors.New("OIDC provider URL resolves to a private or loopback address")
)

// oidcRoundTripper adds the failure-injection seam (and nothing else) to the
// OIDC HTTP client, mirroring contactRoundTripper's shape.
type oidcRoundTripper struct {
	base http.RoundTripper
}

func (rt oidcRoundTripper) RoundTrip(req *http.Request) (*http.Response, error) {
	if err := faults.Hook(faultOIDCRequest); err != nil {
		return nil, err
	}
	return rt.base.RoundTrip(req)
}

// withHTTPClient threads the timeout-bounded (and optionally SSRF-guarded)
// client onto ctx for the go-oidc / oauth2 call about to be made. Test-built
// providers may have a nil client; those fall back to the library default.
func (p *OIDCProvider) withHTTPClient(ctx context.Context) context.Context {
	if p.httpClient == nil {
		return ctx
	}
	return oidc.ClientContext(ctx, p.httpClient)
}

// newOIDCHTTPClient builds the client threaded through every OIDC call via
// oidc.ClientContext. It always imposes oidcRequestTimeout; it only refuses
// private/loopback addresses when blockPrivate is set (OIDC_BLOCK_PRIVATE_URLS,
// default off — a LAN IdP must keep working). Same opt-in shape as
// NewContactSyncService.
func newOIDCHTTPClient(blockPrivate bool) *http.Client {
	transport := &http.Transport{}
	if blockPrivate {
		transport.DialContext = httputil.SafeDialContext(ErrOIDCUnreachable, ErrOIDCPrivateAddress)
	}
	return &http.Client{
		Timeout:   oidcRequestTimeout,
		Transport: oidcRoundTripper{base: transport},
	}
}

var ErrOIDCUserNotFound = errors.New("no account found for OIDC identity")

// ErrOIDCNoEmail means the provider supplied no email address in either the ID
// token or UserInfo, so no account can be provisioned. Usually a missing
// "email" scope, or a provider that serves email only from UserInfo while its
// UserInfo endpoint is unreachable.
var ErrOIDCNoEmail = errors.New("OIDC provider returned no email address")

// OIDCProvider holds the initialized OIDC provider and OAuth2 config.
type OIDCProvider struct {
	provider   *oidc.Provider
	oauth2Cfg  oauth2.Config
	verifier   *oidc.IDTokenVerifier
	httpClient *http.Client
}

// InitOIDCProvider fetches the OIDC discovery document and builds the OAuth2 config.
func InitOIDCProvider(ctx context.Context, cfg *config.Config) (*OIDCProvider, error) {
	httpClient := newOIDCHTTPClient(cfg.OIDC.BlockPrivateURLs)

	// Thread the timeout-bounded (and, when enabled, SSRF-guarded) client
	// through discovery and every later call. go-oidc reads it from the
	// context here and reuses it for the remote JWKS fetch; oauth2.Exchange
	// and provider.UserInfo read the same key.
	provider, err := oidc.NewProvider(oidc.ClientContext(ctx, httpClient), cfg.OIDC.ProviderURL)
	if err != nil {
		return nil, fmt.Errorf("failed to initialize OIDC provider: %w", err)
	}

	oauth2Cfg := oauth2.Config{
		ClientID:     cfg.OIDC.ClientID,
		ClientSecret: cfg.OIDC.ClientSecret,
		Endpoint:     provider.Endpoint(),
		RedirectURL:  cfg.OIDC.RedirectURL,
		Scopes:       cfg.OIDC.Scopes,
	}

	verifier := provider.Verifier(&oidc.Config{ClientID: cfg.OIDC.ClientID})

	return &OIDCProvider{
		provider:   provider,
		oauth2Cfg:  oauth2Cfg,
		verifier:   verifier,
		httpClient: httpClient,
	}, nil
}

// GenerateStateToken returns a 32-byte random hex string for CSRF protection.
func GenerateStateToken() (string, error) {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return hex.EncodeToString(b), nil
}

// GeneratePKCEVerifier returns a fresh PKCE code verifier.
func GeneratePKCEVerifier() string {
	return oauth2.GenerateVerifier()
}

// BuildAuthURL constructs the provider's authorization URL with the given state,
// nonce and PKCE verifier. PKCE is sent even though this is a confidential
// client: OAuth 2.1 requires it for every client type, and it binds the
// authorization code to this specific login attempt so a stolen or injected
// code cannot be redeemed elsewhere.
func (p *OIDCProvider) BuildAuthURL(state, nonce, pkceVerifier string) string {
	return p.oauth2Cfg.AuthCodeURL(
		state,
		oauth2.SetAuthURLParam("nonce", nonce),
		oauth2.S256ChallengeOption(pkceVerifier),
	)
}

// BuildReauthURL is BuildAuthURL for a step-up sign-in (issue #4028):
// prompt=login and max_age=0 require the provider to authenticate the user
// again, and max_age makes it report auth_time (OIDC Core 3.1.2.1).
func (p *OIDCProvider) BuildReauthURL(state, nonce, pkceVerifier string) string {
	return p.oauth2Cfg.AuthCodeURL(
		state,
		oauth2.SetAuthURLParam("nonce", nonce),
		oauth2.SetAuthURLParam("prompt", "login"),
		oauth2.SetAuthURLParam("max_age", "0"),
		oauth2.S256ChallengeOption(pkceVerifier),
	)
}

// AuthTime returns a verified ID token's auth_time (zero when absent), after
// the same authorized-party check ClaimsFor applies.
func (p *OIDCProvider) AuthTime(idToken *oidc.IDToken) (time.Time, error) {
	var raw struct {
		AuthorizedParty string  `json:"azp"`
		AuthTime        float64 `json:"auth_time"`
	}
	if err := idToken.Claims(&raw); err != nil {
		return time.Time{}, fmt.Errorf("failed to extract claims: %w", err)
	}
	if err := p.verifyAuthorizedParty(idToken, raw.AuthorizedParty); err != nil {
		return time.Time{}, err
	}
	if raw.AuthTime <= 0 {
		return time.Time{}, nil
	}
	return time.Unix(int64(raw.AuthTime), 0), nil
}

// ExchangeAndVerify exchanges an authorization code for tokens and verifies the
// ID token. The OAuth2 token is returned alongside it because the UserInfo
// request needs its access token — see ClaimsFor. The raw ID token JWT is also
// returned so callers can retain it as an id_token_hint for RP-Initiated
// Logout (OIDC RP-Initiated Logout 1.0) — it is otherwise discarded once
// verified.
func (p *OIDCProvider) ExchangeAndVerify(ctx context.Context, code, pkceVerifier string) (*oidc.IDToken, *oauth2.Token, string, error) {
	ctx = p.withHTTPClient(ctx)

	token, err := p.oauth2Cfg.Exchange(ctx, code, oauth2.VerifierOption(pkceVerifier))
	if err != nil {
		return nil, nil, "", fmt.Errorf("failed to exchange code: %w", err)
	}

	rawIDToken, ok := token.Extra("id_token").(string)
	if !ok {
		return nil, nil, "", errors.New("missing id_token in token response")
	}

	idToken, err := p.verifier.Verify(ctx, rawIDToken)
	if err != nil {
		return nil, nil, "", fmt.Errorf("failed to verify id_token: %w", err)
	}

	return idToken, token, rawIDToken, nil
}

// EndSessionEndpoint returns the provider's RP-Initiated Logout endpoint from
// its cached discovery document, or "" if the provider doesn't advertise one
// (the field is optional per OpenID Connect Session Management / RP-Initiated
// Logout 1.0). No network I/O — the discovery document was already fetched
// once at startup (InitOIDCProvider).
func (p *OIDCProvider) EndSessionEndpoint() (string, error) {
	var metadata struct {
		EndSessionEndpoint string `json:"end_session_endpoint"`
	}
	if err := p.provider.Claims(&metadata); err != nil {
		return "", fmt.Errorf("failed to read end_session_endpoint from discovery document: %w", err)
	}
	return metadata.EndSessionEndpoint, nil
}

// OIDCClaims holds the normalized user identity from an ID token.
type OIDCClaims struct {
	Subject       string
	Email         string
	EmailVerified bool
	Name          string
	Provider      string
	// AMR is the ID token's `amr` claim (RFC 8176 authentication method
	// references): how the provider authenticated this sign-in. Taken from
	// the verified ID token only, never UserInfo. See OIDCAMRIsMultiFactor.
	AMR []string
}

// ErrOIDCLinkRequiresSignIn is returned when a provider identity would be
// linked by email onto an account that must not be linked that way: one with
// a local second factor, or one already linked to a different subject at this
// provider (GHSA-vc54-fx27-hrjw).
var ErrOIDCLinkRequiresSignIn = errors.New("OIDC: this account cannot be linked by email; sign in another way")

// amr values (RFC 8176 section 2) grouped by authentication factor class.
// "mfa"/"mca" are the provider's own multi-factor assertion. Values that are
// not a factor (user presence, risk-based, geolocation, ...) are absent.
var amrFactorClass = map[string]string{
	"pwd": "knowledge", "pin": "knowledge", "kba": "knowledge",
	"hwk": "possession", "swk": "possession", "sc": "possession",
	"otp": "possession", "sms": "possession", "tel": "possession",
	"face": "inherence", "fpt": "inherence", "iris": "inherence",
	"retina": "inherence", "vbm": "inherence",
}

// OIDCAMRIsMultiFactor reports whether a provider sign-in, as described by its
// amr claim, already used two authentication factors: either the provider
// asserts it ("mfa", or "mca" multiple-channel), or the methods span at least
// two distinct factor classes (knowledge, possession, inherence) — password +
// authenticator code, or a device key + biometric. A missing claim is one
// factor (GHSA-vc54-fx27-hrjw).
func OIDCAMRIsMultiFactor(amr []string) bool {
	classes := map[string]bool{}
	for _, m := range amr {
		m = strings.ToLower(strings.TrimSpace(m))
		if m == "mfa" || m == "mca" {
			return true
		}
		if c, ok := amrFactorClass[m]; ok {
			classes[c] = true
		}
	}
	return len(classes) >= 2
}

// stringList decodes a JSON array of strings, tolerating a lone string and
// null, for claims like amr that some providers flatten.
type stringList []string

func (l *stringList) UnmarshalJSON(data []byte) error {
	if string(data) == "null" {
		*l = nil
		return nil
	}
	var one string
	if err := json.Unmarshal(data, &one); err == nil {
		*l = stringList{one}
		return nil
	}
	var many []string
	if err := json.Unmarshal(data, &many); err != nil {
		return err
	}
	*l = many
	return nil
}

// flexibleBool decodes a JSON boolean that some providers send as a quoted
// string. AWS Cognito is the well-known offender, and go-oidc carries the same
// workaround for the UserInfo response — but it does not expose it for ID token
// claims, so decoding `"email_verified": "true"` into a plain bool fails the
// whole claim decode and therefore the entire login.
type flexibleBool bool

func (b *flexibleBool) UnmarshalJSON(data []byte) error {
	switch string(data) {
	case "true", `"true"`:
		*b = true
	case "false", `"false"`, "null":
		*b = false
	default:
		return fmt.Errorf("invalid boolean value %s", data)
	}
	return nil
}

// idTokenClaims is the subset of ID token claims this app reads.
type idTokenClaims struct {
	Email             string       `json:"email"`
	EmailVerified     flexibleBool `json:"email_verified"`
	Name              string       `json:"name"`
	PreferredUsername string       `json:"preferred_username"`
	// AuthorizedParty is the `azp` claim, checked in verifyAuthorizedParty.
	AuthorizedParty string `json:"azp"`
	// AMR is the `amr` claim (OIDC Core 2, RFC 8176).
	AMR stringList `json:"amr"`
}

// displayName prefers `name` but accepts `preferred_username`, so a provider
// that sends only the latter does not trigger an avoidable UserInfo round trip.
func (c idTokenClaims) displayName() string {
	if c.Name != "" {
		return c.Name
	}
	return c.PreferredUsername
}

// verifyAuthorizedParty applies OIDC Core 3.1.3.7 steps 4 and 5, which go-oidc's
// verifier does not: it confirms this client is present in `aud` but ignores
// `azp` entirely. An ID token minted for a different client but listing us in a
// multi-valued `aud` would otherwise be accepted.
func (p *OIDCProvider) verifyAuthorizedParty(idToken *oidc.IDToken, azp string) error {
	if len(idToken.Audience) > 1 && azp == "" {
		return errors.New("id_token has multiple audiences but no azp claim")
	}
	if azp != "" && azp != p.oauth2Cfg.ClientID {
		return fmt.Errorf("id_token azp %q is not this client", azp)
	}
	return nil
}

// ClaimsFor normalizes the caller's identity from a verified ID token, falling
// back to the UserInfo endpoint for anything the ID token left out.
//
// The fallback is not optional in practice. Nothing in OIDC requires a provider
// to put `email`/`name` in the ID token — several (Authelia among them)
// deliberately return only `sub` there and serve the rest from UserInfo. Without
// this, those providers yield an empty email, which skips account linking and
// produces users the database cannot even store more than one of
// (users.email is UNIQUE NOT NULL).
func (p *OIDCProvider) ClaimsFor(ctx context.Context, idToken *oidc.IDToken, token *oauth2.Token, providerURL string) (*OIDCClaims, error) {
	var raw idTokenClaims
	if err := idToken.Claims(&raw); err != nil {
		return nil, fmt.Errorf("failed to extract claims: %w", err)
	}

	if err := p.verifyAuthorizedParty(idToken, raw.AuthorizedParty); err != nil {
		return nil, err
	}

	claims := &OIDCClaims{
		Subject:       idToken.Subject,
		Email:         raw.Email,
		EmailVerified: bool(raw.EmailVerified),
		Name:          raw.displayName(),
		Provider:      providerURL,
		AMR:           []string(raw.AMR),
	}

	if claims.Email == "" || claims.Name == "" {
		if err := p.enrichFromUserInfo(ctx, idToken.Subject, token, claims); err != nil {
			// Not fatal on its own: if the ID token already carried an email we
			// can still proceed. FindOrProvisionUser rejects the case where we
			// end up with nothing usable.
			logger.Warn().Err(err).Str("subject", idToken.Subject).Msg("OIDC: UserInfo lookup failed")
		}
	}

	return claims, nil
}

// enrichFromUserInfo fills blank claims from the provider's UserInfo endpoint.
func (p *OIDCProvider) enrichFromUserInfo(ctx context.Context, subject string, token *oauth2.Token, claims *OIDCClaims) error {
	if token == nil {
		return errors.New("no oauth2 token available for UserInfo request")
	}

	ctx = p.withHTTPClient(ctx)

	info, err := p.provider.UserInfo(ctx, oauth2.StaticTokenSource(token))
	if err != nil {
		return fmt.Errorf("userinfo request failed: %w", err)
	}

	// OIDC Core 5.3.2: the UserInfo `sub` MUST match the ID token's `sub`.
	// Skipping this check would let a provider (or anything able to swap the
	// access token) attach one identity's profile to another's session.
	if info.Subject != subject {
		return fmt.Errorf("userinfo subject %q does not match id_token subject %q", info.Subject, subject)
	}

	if claims.Email == "" && info.Email != "" {
		claims.Email = info.Email
		claims.EmailVerified = info.EmailVerified
	}

	if claims.Name == "" {
		var extra struct {
			Name              string `json:"name"`
			PreferredUsername string `json:"preferred_username"`
		}
		if err := info.Claims(&extra); err == nil {
			if extra.Name != "" {
				claims.Name = extra.Name
			} else if extra.PreferredUsername != "" {
				claims.Name = extra.PreferredUsername
			}
		}
	}

	return nil
}

// FindOrProvisionUser finds an existing user by OIDC subject/email, or creates one
// when auto-provisioning is enabled. Returns ErrOIDCUserNotFound if the user cannot
// be found and auto-provisioning is disabled.
func FindOrProvisionUser(db *gorm.DB, claims *OIDCClaims, cfg *config.Config) (*models.User, error) {
	var user models.User

	// 1. Look up by oidc_subject + oidc_provider (fastest path on subsequent logins)
	err := db.Where("oidc_subject = ? AND oidc_provider = ?", claims.Subject, claims.Provider).First(&user).Error
	if err == nil {
		return &user, nil
	}
	if !errors.Is(err, gorm.ErrRecordNotFound) {
		return nil, fmt.Errorf("database error looking up OIDC subject: %w", err)
	}

	// 2. Match by email and link the OIDC identity to the existing account.
	// Require email_verified to prevent account takeover via unverified email claims,
	// unless OIDC_TRUST_EMAIL is set (safe for self-hosted trusted providers).
	if claims.Email != "" && (claims.EmailVerified || cfg.OIDC.TrustEmail) {
		err = db.Where("email = ?", strings.ToLower(claims.Email)).First(&user).Error
		if err == nil {
			// GHSA-vc54-fx27-hrjw: email-linking proves only control of the
			// mailbox. It must not attach a provider identity to an account
			// protected by a local second factor (whatever amr the provider
			// sends: anyone able to self-register at the IdP with that email
			// could enrol their own MFA there), nor move an account already
			// linked to another subject at this provider.
			if user.OIDCSubject != nil && *user.OIDCSubject != "" && *user.OIDCSubject != claims.Subject &&
				user.OIDCProvider != nil && *user.OIDCProvider == claims.Provider {
				return nil, ErrOIDCLinkRequiresSignIn
			}
			methods, mErr := SecondFactorMethods(db, user)
			if mErr != nil {
				return nil, fmt.Errorf("checking second factors before OIDC link: %w", mErr)
			}
			if len(methods) > 0 {
				return nil, ErrOIDCLinkRequiresSignIn
			}
			// Issue #4375: write only the two link columns; saving the whole row
			// would revert a concurrent password reset.
			if saveErr := db.Model(&user).Updates(map[string]any{
				"oidc_subject":  claims.Subject,
				"oidc_provider": claims.Provider,
			}).Error; saveErr != nil {
				return nil, fmt.Errorf("failed to link OIDC identity to existing account: %w", saveErr)
			}
			return &user, nil
		}
		if !errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, fmt.Errorf("database error looking up email: %w", err)
		}
	}

	// 3. Auto-provision a new user if enabled
	if !cfg.OIDC.AllowAutoProvision {
		return nil, ErrOIDCUserNotFound
	}

	// users.email is UNIQUE NOT NULL, so provisioning without one inserts an
	// empty string that the *next* such user then collides with, locking
	// everyone after the first out. Refuse up front with a diagnosable error
	// rather than creating an account that cannot receive mail or reset its
	// password anyway.
	if claims.Email == "" {
		return nil, ErrOIDCNoEmail
	}

	username := deriveUsername(claims)
	base := username
	for i := 1; i <= 100; i++ {
		var count int64
		// Unchecked, a failed Count reads as 0 and "claims" a username that
		// was never actually verified free.
		if err := db.Model(&models.User{}).Where("username = ?", username).Count(&count).Error; err != nil {
			return nil, fmt.Errorf("checking OIDC username availability: %w", err)
		}
		if count == 0 {
			break
		}
		if i == 100 {
			return nil, fmt.Errorf("could not derive a unique username for OIDC user")
		}
		username = fmt.Sprintf("%s%d", base, i)
	}

	email := strings.ToLower(claims.Email)
	newUser := models.User{
		Username:     username,
		Password:     "", // OIDC-only accounts have no password
		Email:        email,
		OIDCSubject:  &claims.Subject,
		OIDCProvider: &claims.Provider,
	}

	if err := db.Create(&newUser).Error; err != nil {
		return nil, fmt.Errorf("failed to create OIDC user: %w", err)
	}

	// Create the user's default self-contact.
	if err := EnsureSelfContact(db, &newUser); err != nil {
		logger.Warn().Err(err).Uint("user_id", newUser.ID).
			Msg("OIDC: failed to create self contact")
	}

	return &newUser, nil
}

// deriveUsername builds a clean lowercase username from email local-part or display name.
func deriveUsername(claims *OIDCClaims) string {
	if claims.Email != "" {
		parts := strings.Split(claims.Email, "@")
		if len(parts) > 0 && parts[0] != "" {
			cleaned := strings.Map(func(r rune) rune {
				switch {
				case r >= 'a' && r <= 'z' || r >= '0' && r <= '9':
					return r
				case r == '_' || r == '-' || r == '.':
					return '_'
				default:
					return -1
				}
			}, strings.ToLower(parts[0]))
			if cleaned != "" {
				return cleaned
			}
		}
	}
	if claims.Name != "" {
		return strings.Map(func(r rune) rune {
			if r >= 'a' && r <= 'z' || r >= '0' && r <= '9' {
				return r
			}
			return '_'
		}, strings.ToLower(claims.Name))
	}
	return "oidc_user"
}

// ProviderName returns the SSO button label: the operator-configured
// OIDC_PROVIDER_NAME when set, else the provider URL's host (e.g.
// "accounts.google.com"), else "SSO". Display-only.
func ProviderName(providerURL, configuredName string) string {
	if n := strings.TrimSpace(configuredName); n != "" {
		return n
	}
	u, err := url.Parse(providerURL)
	if err != nil || u.Host == "" {
		return "SSO"
	}
	return u.Host
}
