package controllers

import (
	"context"
	"crypto/rand"
	"crypto/rsa"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"math/big"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/golang-jwt/jwt/v4"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// --- OIDCConfigHandler ---

func TestOIDCConfigHandler_Disabled(t *testing.T) {
	cfg := &config.Config{OIDC: config.OIDCConfig{Enabled: false}}
	_, router := setupRouter(t)
	router.GET("/config", OIDCConfigHandler(cfg))

	req, _ := http.NewRequest("GET", "/config", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, false, body["enabled"])
	assert.NotContains(t, body, "provider_name")
	assert.Equal(t, false, body["registration_disabled"])
}

func TestOIDCConfigHandler_RegistrationDisabled(t *testing.T) {
	cfg := &config.Config{RegistrationDisabled: true}
	_, router := setupRouter(t)
	router.GET("/config", OIDCConfigHandler(cfg))

	req, _ := http.NewRequest("GET", "/config", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, true, body["registration_disabled"])
}

func TestOIDCConfigHandler_Enabled(t *testing.T) {
	cfg := &config.Config{OIDC: config.OIDCConfig{Enabled: true, ProviderURL: "https://accounts.google.com"}}
	_, router := setupRouter(t)
	router.GET("/config", OIDCConfigHandler(cfg))

	req, _ := http.NewRequest("GET", "/config", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, true, body["enabled"])
	assert.Equal(t, "accounts.google.com", body["provider_name"])
}

func TestOIDCConfigHandler_ConfiguredProviderName(t *testing.T) {
	cfg := &config.Config{OIDC: config.OIDCConfig{Enabled: true, ProviderURL: "https://accounts.google.com", ProviderName: "Pocket ID"}}
	_, router := setupRouter(t)
	router.GET("/config", OIDCConfigHandler(cfg))

	req, _ := http.NewRequest("GET", "/config", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, "Pocket ID", body["provider_name"])
}

// --- OIDCLoginHandler ---

func TestOIDCLoginHandler(t *testing.T) {
	// Reuses the fake discovery-only IdP already established for logout
	// tests (newFakeOIDCProviderForLogout, logout_controller_test.go) since
	// BuildAuthURL only needs a real, discovery-initialized OIDCProvider --
	// it never hits /token.
	provider := newFakeOIDCProviderForLogout(t, "")
	cfg := &config.Config{CookieDomain: "", CookieSecure: false}

	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, cfg))

	req, _ := http.NewRequest("GET", "/login", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusFound, w.Code)

	stateCookie := findCookie(w.Result().Cookies(), "oidc_state")
	require.NotNil(t, stateCookie)
	assert.NotEmpty(t, stateCookie.Value)
	nonceCookie := findCookie(w.Result().Cookies(), "oidc_nonce")
	require.NotNil(t, nonceCookie)
	assert.NotEmpty(t, nonceCookie.Value)
	pkceCookie := findCookie(w.Result().Cookies(), "oidc_pkce")
	require.NotNil(t, pkceCookie)
	assert.NotEmpty(t, pkceCookie.Value)
	assert.NotEqual(t, stateCookie.Value, nonceCookie.Value)

	loc := w.Header().Get("Location")
	parsedLoc, err := url.Parse(loc)
	require.NoError(t, err)
	q := parsedLoc.Query()
	assert.Equal(t, "code", q.Get("response_type"))
	assert.Equal(t, "test-client", q.Get("client_id"))
	assert.Equal(t, stateCookie.Value, q.Get("state"))
	assert.Equal(t, nonceCookie.Value, q.Get("nonce"))
	assert.Equal(t, "S256", q.Get("code_challenge_method"))
	assert.NotEmpty(t, q.Get("code_challenge"))
}

// TestOIDCLoginHandler_AndroidClientCookie pins M6's login half: only
// ?client=android sets the oidc_client cookie (the callback's flag for the
// deep-link return), the other three cookies are always set, and the
// client=android marker must NOT leak into the provider authorization URL.
func TestOIDCLoginHandler_AndroidClientCookie(t *testing.T) {
	provider := newFakeOIDCProviderForLogout(t, "")
	cfg := &config.Config{CookieDomain: "", CookieSecure: false}

	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, cfg))

	// Issue #965: the android start must carry the app's state + S256 PKCE
	// challenge, so this M6 flag test sends them just like the real app.
	req, _ := http.NewRequest("GET",
		"/login?client=android&state=app-state&code_challenge=app-challenge", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusFound, w.Code)

	clientCookie := findCookie(w.Result().Cookies(), "oidc_client")
	require.NotNil(t, clientCookie, "client=android must set the oidc_client cookie")
	assert.Equal(t, "android", clientCookie.Value)
	// Issue #605: with COOKIE_SECURE=false (the plain-HTTP deployment) the
	// cookie must NOT carry the Secure attribute, or a browser would reject
	// it outright and the android hint would never reach the callback.
	assert.False(t, clientCookie.Secure, "oidc_client must respect CookieSecure=false")
	for _, name := range []string{"oidc_state", "oidc_nonce", "oidc_pkce"} {
		require.NotNil(t, findCookie(w.Result().Cookies(), name), "%s cookie must still be set", name)
	}

	loc := w.Header().Get("Location")
	parsedLoc, err := url.Parse(loc)
	require.NoError(t, err)
	assert.NotEqual(t, "android", parsedLoc.Query().Get("client"),
		"the client=android marker must not be forwarded to the provider")
}

func TestOIDCLoginHandler_AndroidClientCookieSecureWhenConfigured(t *testing.T) {
	provider := newFakeOIDCProviderForLogout(t, "")
	cfg := &config.Config{CookieDomain: "", CookieSecure: true}

	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, cfg))

	req, _ := http.NewRequest("GET",
		"/login?client=android&state=app-state&code_challenge=app-challenge", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusFound, w.Code)
	clientCookie := findCookie(w.Result().Cookies(), "oidc_client")
	require.NotNil(t, clientCookie)
	assert.True(t, clientCookie.Secure, "oidc_client must respect CookieSecure=true")
}

func TestOIDCLoginHandler_NoClientCookieWithoutAndroidParam(t *testing.T) {
	provider := newFakeOIDCProviderForLogout(t, "")
	cfg := &config.Config{CookieDomain: "", CookieSecure: false}

	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, cfg))

	req, _ := http.NewRequest("GET", "/login?client=web", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusFound, w.Code)
	assert.Nil(t, findCookie(w.Result().Cookies(), "oidc_client"),
		"any value other than android must keep the default web flow")
}

// Issue #965: a ?client=android start without the app's state nonce and S256
// PKCE challenge must fail closed — the exchange flow cannot bind a code to
// nothing, and the old deep-link-token shape is exactly what #965 removed.
func TestOIDCLoginHandler_AndroidRequiresNativePKCEBinding(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC login: android client without native state/PKCE binding")
	provider := newFakeOIDCProviderForLogout(t, "")
	cfg := &config.Config{CookieDomain: "", CookieSecure: false}

	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, cfg))

	req, _ := http.NewRequest("GET", "/login?client=android", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusFound, w.Code)
	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc_error", loc.Query().Get("error"))
	assert.Nil(t, findCookie(w.Result().Cookies(), "oidc_client"),
		"a binding-less android start must not set the deep-link flag")
}

// Issue #965: a well-formed android start records the app's state nonce and
// S256 challenge as separate, path-scoped cookies the callback binds the
// exchange code to.
func TestOIDCLoginHandler_AndroidSetsNativePKCECookies(t *testing.T) {
	provider := newFakeOIDCProviderForLogout(t, "")
	cfg := &config.Config{CookieDomain: "", CookieSecure: false}

	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, cfg))

	// code_challenge_method omitted on purpose: S256 is the default.
	req, _ := http.NewRequest("GET",
		"/login?client=android&state=app-state&code_challenge=app-challenge", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusFound, w.Code)
	stateCookie := findCookie(w.Result().Cookies(), "oidc_app_state")
	require.NotNil(t, stateCookie)
	assert.Equal(t, "app-state", stateCookie.Value)
	challengeCookie := findCookie(w.Result().Cookies(), "oidc_app_challenge")
	require.NotNil(t, challengeCookie)
	assert.Equal(t, "app-challenge", challengeCookie.Value)
	require.NotNil(t, findCookie(w.Result().Cookies(), "oidc_client"))

	// The app's state must NOT be reused as the IdP round-trip state — that is
	// generated server-side and is a different value.
	parsedLoc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.NotEqual(t, "app-state", parsedLoc.Query().Get("state"))
}

func TestOIDCLoginHandler_AndroidRejectsNonS256Challenge(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC login: android client without native state/PKCE binding")
	provider := newFakeOIDCProviderForLogout(t, "")
	cfg := &config.Config{CookieDomain: "", CookieSecure: false}

	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, cfg))

	req, _ := http.NewRequest("GET",
		"/login?client=android&state=app-state&code_challenge=app-challenge&code_challenge_method=plain", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc_error", loc.Query().Get("error"))
}

// --- fakeCallbackIDP: a full OpenID Provider (discovery + JWKS + /token)
// backed by httptest.Server, issuing real RS256-signed ID tokens verified by
// go-oidc over the wire. Replicated here (package controllers) from
// services/oidc_service_test.go's fakeIDP, which cannot be imported
// cross-package -- see that file for the canonical version and rationale.

type fakeCallbackIDP struct {
	Server   *httptest.Server
	key      *rsa.PrivateKey
	kid      string
	clientID string

	// IDTokenClaims seeds the ID token issued by /token. Tests mutate this
	// directly to control what the callback handler receives.
	IDTokenClaims jwt.MapClaims

	// SigningKey, when set, signs the ID token instead of the IdP's own key --
	// used to simulate a token an attacker forged / that got corrupted in
	// transit, so ExchangeAndVerify's signature check can be exercised for
	// real rather than assumed.
	SigningKey *rsa.PrivateKey
}

func newFakeCallbackIDP(t *testing.T, clientID string) *fakeCallbackIDP {
	t.Helper()

	key, err := rsa.GenerateKey(rand.Reader, 2048)
	require.NoError(t, err)

	idp := &fakeCallbackIDP{
		key:      key,
		kid:      "test-kid",
		clientID: clientID,
		IDTokenClaims: jwt.MapClaims{
			"sub":            "test-subject",
			"email":          "test-user@example.com",
			"email_verified": true,
			"name":           "Test User",
		},
	}
	idp.Server = httptest.NewServer(http.HandlerFunc(idp.handle))
	t.Cleanup(idp.Server.Close)
	return idp
}

func (idp *fakeCallbackIDP) handle(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	switch r.URL.Path {
	case "/.well-known/openid-configuration":
		fmt.Fprintf(w, `{"issuer":%q,"authorization_endpoint":%q,"token_endpoint":%q,"jwks_uri":%q}`,
			idp.Server.URL, idp.Server.URL+"/auth", idp.Server.URL+"/token", idp.Server.URL+"/keys")
	case "/keys":
		n := base64.RawURLEncoding.EncodeToString(idp.key.PublicKey.N.Bytes())
		e := base64.RawURLEncoding.EncodeToString(big.NewInt(int64(idp.key.PublicKey.E)).Bytes())
		fmt.Fprintf(w, `{"keys":[{"kty":"RSA","kid":%q,"use":"sig","alg":"RS256","n":%q,"e":%q}]}`, idp.kid, n, e)
	case "/token":
		signed, err := idp.signIDToken()
		if err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		fmt.Fprintf(w, `{"access_token":"test-access-token","token_type":"Bearer","id_token":%q}`, signed)
	default:
		http.NotFound(w, r)
	}
}

func (idp *fakeCallbackIDP) signIDToken() (string, error) {
	now := time.Now()
	claims := jwt.MapClaims{}
	for k, v := range idp.IDTokenClaims {
		claims[k] = v
	}
	if _, ok := claims["iss"]; !ok {
		claims["iss"] = idp.Server.URL
	}
	if _, ok := claims["aud"]; !ok {
		claims["aud"] = idp.clientID
	}
	claims["exp"] = now.Add(time.Hour).Unix()
	claims["iat"] = now.Unix()

	key := idp.key
	if idp.SigningKey != nil {
		key = idp.SigningKey
	}

	tok := jwt.NewWithClaims(jwt.SigningMethodRS256, claims)
	tok.Header["kid"] = idp.kid
	return tok.SignedString(key)
}

// newCallbackTestSetup builds a real *services.OIDCProvider (via the
// exported InitOIDCProvider, exactly like newFakeOIDCProviderForLogout) plus
// a matching *config.Config, pointed at idp.
func newCallbackTestSetup(t *testing.T, idp *fakeCallbackIDP) (*services.OIDCProvider, *config.Config) {
	t.Helper()

	cfg := &config.Config{
		OIDC: config.OIDCConfig{
			Enabled:      true,
			ProviderURL:  idp.Server.URL,
			ClientID:     idp.clientID,
			ClientSecret: "test-client-secret",
			RedirectURL:  "https://mycorrhizal.example.com/api/v1/auth/oidc/callback",
			Scopes:       []string{"openid", "email", "profile"},
		},
		JWTSecretKey:   "test-jwt-secret-key-for-oidc-callback-tests",
		JWTExpiryHours: 24,
		CookieDomain:   "",
		CookieSecure:   false,
	}

	provider, err := services.InitOIDCProvider(context.Background(), cfg)
	require.NoError(t, err)
	return provider, cfg
}

// callbackRequest builds a GET /callback request carrying the given
// state/nonce/pkce cookies (only those with non-empty name are attached, so
// tests can omit one to exercise the "missing cookie" branches) and query
// parameters.
func callbackRequest(cookies map[string]string, query url.Values) *http.Request {
	req, _ := http.NewRequest("GET", "/callback?"+query.Encode(), nil)
	for name, value := range cookies {
		req.AddCookie(&http.Cookie{Name: name, Value: value})
	}
	return req
}

func fullCookieSet(state, nonce, pkce string) map[string]string {
	return map[string]string{"oidc_state": state, "oidc_nonce": nonce, "oidc_pkce": pkce}
}

// androidCookieSet is fullCookieSet plus M6's oidc_client=android cookie plus
// the issue #965 native-PKCE binding cookies (the app's own state nonce and
// its S256 code challenge), the pair that routes the callback to the app's
// deep link and binds the returned exchange code.
func androidCookieSet(state, nonce, pkce string) map[string]string {
	return map[string]string{
		"oidc_state":  state,
		"oidc_nonce":  nonce,
		"oidc_pkce":   pkce,
		"oidc_client": "android",
		// Distinct from the IdP state on purpose: these are the app's values,
		// carried separately so the deep link can echo the app's own state.
		"oidc_app_state":     "app-state",
		"oidc_app_challenge": "app-code-challenge",
	}
}

// requireWarning asserts a warn-level record with the exact message, and that
// its raw line contains wantField (skipped when empty).
func requireWarning(t *testing.T, rec *logtest.Recorder, msg, wantField string) {
	t.Helper()
	for _, r := range rec.Warnings() {
		if r.Message == msg {
			if wantField != "" {
				assert.Contains(t, r.Raw, wantField)
			}
			return
		}
	}
	t.Errorf("expected warn log %q, got: %s", msg, rec.String())
}

func assertRedirectsTo(t *testing.T, w *httptest.ResponseRecorder, path string) {
	t.Helper()
	assert.Equal(t, http.StatusFound, w.Code)
	assert.Equal(t, path, w.Header().Get("Location"))
}

// --- OIDCCallbackHandler: pre-exchange validation (no real IdP needed) ---

func TestOIDCCallbackHandler_ProviderDenied(t *testing.T) {
	_, router := setupRouter(t)
	rec := logtest.Capture(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(nil, url.Values{"error": {"access_denied"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/login?error=oidc_denied")
	// Operators otherwise see only a login-page flash and an empty log.
	requireWarning(t, rec, "OIDC callback: provider returned an error", "access_denied")
}

func TestOIDCCallbackHandler_ProviderDeniedLogsBoundedErrorCode(t *testing.T) {
	_, router := setupRouter(t)
	rec := logtest.Capture(t)
	router.GET("/callback", OIDCCallbackHandler(nil, &config.Config{}))

	long := strings.Repeat("é", 500)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, callbackRequest(nil, url.Values{"error": {long}}))

	assertRedirectsTo(t, w, "/login?error=oidc_denied")
	requireWarning(t, rec, "OIDC callback: provider returned an error", strings.Repeat("é", 100))
	assert.NotContains(t, rec.String(), strings.Repeat("é", 101), "IdP-supplied code must be capped at 100 runes")
}

func TestOIDCCallbackHandler_MissingStateCookie(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: missing state cookie")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(map[string]string{"oidc_nonce": "n", "oidc_pkce": "p"}, url.Values{"state": {"s"}, "code": {"c"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/login?error=oidc_error")
}

func TestOIDCCallbackHandler_MissingNonceCookie(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: missing nonce cookie")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(map[string]string{"oidc_state": "s", "oidc_pkce": "p"}, url.Values{"state": {"s"}, "code": {"c"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/login?error=oidc_error")
}

func TestOIDCCallbackHandler_MissingPKCECookie(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: missing PKCE verifier cookie")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(map[string]string{"oidc_state": "s", "oidc_nonce": "n"}, url.Values{"state": {"s"}, "code": {"c"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/login?error=oidc_error")
}

func TestOIDCCallbackHandler_StateMismatch(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: state mismatch")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(fullCookieSet("cookie-state", "n", "p"), url.Values{"state": {"different-state"}, "code": {"c"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/login?error=oidc_error")
}

func TestOIDCCallbackHandler_MissingCode(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: missing code")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(fullCookieSet("s", "n", "p"), url.Values{"state": {"s"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/login?error=oidc_error")
}

// State/nonce/PKCE cookies are cleared on every callback regardless of
// outcome -- verified once here since every other test only checks the
// redirect.
func TestOIDCCallbackHandler_ClearsCookiesEvenOnFailure(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: state mismatch")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(fullCookieSet("s", "n", "p"), url.Values{"state": {"wrong"}, "code": {"c"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	// Booted with cfg := &config.Config{} (CookieSecure=false); Issue #605:
	// the clears must follow the same flag rule as the sets, or the clear
	// would itself be rejected by a browser on plain HTTP.
	for _, name := range []string{
		"oidc_state", "oidc_nonce", "oidc_pkce", "oidc_client",
		"oidc_app_state", "oidc_app_challenge",
	} {
		c := findCookie(w.Result().Cookies(), name)
		require.NotNil(t, c, "expected %s cookie to be cleared", name)
		assert.Equal(t, -1, c.MaxAge)
		assert.False(t, c.Secure, "%s clear must respect CookieSecure=false", name)
	}
}

// --- OIDCCallbackHandler: real exchange against the fake IdP ---

func TestOIDCCallbackHandler_ExchangeFailsOnForgedSignature(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC token exchange/verification failed")
	idp := newFakeCallbackIDP(t, "test-client")
	forgedKey, err := rsa.GenerateKey(rand.Reader, 2048)
	require.NoError(t, err)
	idp.SigningKey = forgedKey

	provider, cfg := newCallbackTestSetup(t, idp)

	_, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	req := callbackRequest(fullCookieSet("good-state", "good-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	// This proves the callback handler genuinely calls ExchangeAndVerify's
	// real signature check (not a stub): a token signed by an unpublished
	// key must be rejected the same way TestExchangeAndVerify_RejectsTokenSignedByUnknownKey
	// proves it at the services layer.
	assertRedirectsTo(t, w, "/login?error=oidc_error")
}

func TestOIDCCallbackHandler_NonceMismatch(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: nonce mismatch")
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "nonce-from-idp"

	provider, cfg := newCallbackTestSetup(t, idp)

	_, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	req := callbackRequest(fullCookieSet("good-state", "cookie-nonce-does-not-match", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/login?error=oidc_error")
}

func TestOIDCCallbackHandler_ClaimsRejectsMultipleAudienceWithoutAzp(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC: failed to extract claims")
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["aud"] = []string{"test-client", "some-other-client"}

	provider, cfg := newCallbackTestSetup(t, idp)

	_, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	req := callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	// ExchangeAndVerify's signature/aud-contains-client checks pass here (the
	// token really is validly signed and test-client is in aud); it's
	// ClaimsFor's OIDC Core 3.1.3.7 azp check that must reject this, proving
	// that path is wired into the callback handler for real.
	assertRedirectsTo(t, w, "/login?error=oidc_error")
}

func TestOIDCCallbackHandler_NoAccountAndAutoProvisionDisabled(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["email"] = "unknown-oidc-user@example.com"

	provider, cfg := newCallbackTestSetup(t, idp)
	cfg.OIDC.AllowAutoProvision = false

	_, router := setupRouter(t)
	rec := logtest.Capture(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	req := callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/login?error=oidc_no_account")
	requireWarning(t, rec, "OIDC callback: no matching account and OIDC_AUTO_PROVISION is disabled", "")
	assert.NotContains(t, rec.String(), "unknown-oidc-user@example.com", "the email is PII and must not be logged")
}

func TestOIDCCallbackHandler_NoEmailWithAutoProvisionEnabled(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC: UserInfo lookup failed; OIDC: provider returned no email; check that the 'email' scope is granted and the UserInfo endpoint is reachable")
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	delete(idp.IDTokenClaims, "email")
	delete(idp.IDTokenClaims, "email_verified")
	// No UserInfo endpoint is advertised in discovery, so ClaimsFor's
	// fallback cannot recover an email either.

	provider, cfg := newCallbackTestSetup(t, idp)
	cfg.OIDC.AllowAutoProvision = true

	_, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	req := callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/login?error=oidc_no_email")
}

func TestOIDCCallbackHandler_SuccessLinksExistingUserByOIDCSubject(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "existing-subject"

	provider, cfg := newCallbackTestSetup(t, idp)

	db, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	subject := "existing-subject"
	providerURL := idp.Server.URL
	linkedUser := models.User{
		Username:     "already-linked",
		Password:     "",
		Email:        "already-linked@example.com",
		OIDCSubject:  &subject,
		OIDCProvider: &providerURL,
	}
	require.NoError(t, db.Create(&linkedUser).Error)

	req := callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/")

	authCookie := findCookie(w.Result().Cookies(), "auth_token")
	require.NotNil(t, authCookie)
	assert.NotEmpty(t, authCookie.Value)
	assert.Equal(t, 24*3600, authCookie.MaxAge)

	idTokenCookie := findCookie(w.Result().Cookies(), "id_token")
	require.NotNil(t, idTokenCookie)
	assert.NotEmpty(t, idTokenCookie.Value)

	// The retained id_token cookie must be the actual verified JWT from the
	// IdP, not a placeholder -- it's later used as id_token_hint for RP-
	// Initiated Logout.
	assert.Equal(t, 3, len(splitJWT(idTokenCookie.Value)), "expected a well-formed JWT (header.payload.signature)")
}

func TestOIDCCallbackHandler_SuccessLinksExistingUserByVerifiedEmail(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "brand-new-subject-not-yet-linked"
	idp.IDTokenClaims["email"] = "tester@example.com" // matches setupRouter's seeded user
	idp.IDTokenClaims["email_verified"] = true

	provider, cfg := newCallbackTestSetup(t, idp)

	db, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	req := callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/")

	var user models.User
	require.NoError(t, db.Where("email = ?", "tester@example.com").First(&user).Error)
	require.NotNil(t, user.OIDCSubject)
	assert.Equal(t, "brand-new-subject-not-yet-linked", *user.OIDCSubject)
}

func TestOIDCCallbackHandler_SuccessAutoProvisionsNewUser(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "auto-provisioned-subject"
	idp.IDTokenClaims["email"] = "newperson@example.com"
	idp.IDTokenClaims["email_verified"] = true
	idp.IDTokenClaims["name"] = "New Person"

	provider, cfg := newCallbackTestSetup(t, idp)
	cfg.OIDC.AllowAutoProvision = true

	db, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	req := callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertRedirectsTo(t, w, "/")

	var user models.User
	require.NoError(t, db.Where("email = ?", "newperson@example.com").First(&user).Error)
	require.NotNil(t, user.OIDCSubject)
	assert.Equal(t, "auto-provisioned-subject", *user.OIDCSubject)

	authCookie := findCookie(w.Result().Cookies(), "auth_token")
	require.NotNil(t, authCookie)
	assert.NotEmpty(t, authCookie.Value)
}

// --- M6: the client=android callback returns the token via the app's
// custom-scheme deep link instead of the web SPA's cookie + "/" redirect.

func TestOIDCCallbackHandler_AndroidSuccessDeepLink(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "existing-subject"

	provider, cfg := newCallbackTestSetup(t, idp)

	db, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	subject := "existing-subject"
	providerURL := idp.Server.URL
	linkedUser := models.User{
		Username:     "android-linked",
		Password:     "",
		Email:        "android-linked@example.com",
		OIDCSubject:  &subject,
		OIDCProvider: &providerURL,
		// Non-default values: the deep link must carry the user's real
		// language/date_format, not the defaults or a hardcoded pair.
		Language:   "de",
		DateFormat: "us",
	}
	require.NoError(t, db.Create(&linkedUser).Error)

	req := callbackRequest(androidCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusFound, w.Code)
	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc", loc.Host)
	assert.Equal(t, "/callback", loc.Path)

	q := loc.Query()
	// Issue #965: the deep link must carry a short-lived exchange code and the
	// app's state nonce, NEVER the session JWT — the custom scheme is
	// interceptable, so a stolen redirect must not be a usable credential.
	assert.Empty(t, q.Get("token"), "the session JWT must never be delivered in the deep link")
	code := q.Get("code")
	require.NotEmpty(t, code, "the deep link must carry a single-use exchange code")
	assert.Equal(t, 3, len(splitJWT(code)), "expected a well-formed JWT (header.payload.signature)")
	assert.Equal(t, "app-state", q.Get("state"), "the deep link must echo the app's own state nonce")
	assert.Equal(t, "de", q.Get("language"))
	assert.Equal(t, "us", q.Get("date_format"))

	// The code must not be usable as a bearer credential even if it leaks:
	// it is single-purpose and rejected by AuthMiddleware.
	_, _, ok := services.ParseOIDCNativeExchangeCode(code, cfg)
	assert.True(t, ok, "the code must be a well-formed exchange token")

	// The native client cannot read a cookie set in a Custom Tab's browser
	// context, so the android flow must NOT mint one.
	assert.Nil(t, findCookie(w.Result().Cookies(), "auth_token"))
	assert.Nil(t, findCookie(w.Result().Cookies(), "id_token"))

	// One-time cookies (including oidc_client and the native-PKCE pair) are
	// cleared like the web flow.
	for _, name := range []string{
		"oidc_state", "oidc_nonce", "oidc_pkce", "oidc_client",
		"oidc_app_state", "oidc_app_challenge",
	} {
		c := findCookie(w.Result().Cookies(), name)
		require.NotNil(t, c, "expected %s cookie to be cleared", name)
		assert.Equal(t, -1, c.MaxAge)
	}
}

func TestOIDCCallbackHandler_AndroidProviderDeniedUsesDeepLink(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: provider returned an error")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(androidCookieSet("s", "n", "p"), url.Values{"error": {"access_denied"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc_denied", loc.Query().Get("error"))
}

func TestOIDCCallbackHandler_AndroidStateMismatchUsesDeepLink(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: state mismatch")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	// Same missing/cleared-cookie mechanics the web flow enforces, routed to
	// the app's deep link instead of /login?error=… — state/nonce/PKCE are
	// verified identically for both clients (M6's test bar).
	req := callbackRequest(androidCookieSet("cookie-state", "n", "p"), url.Values{"state": {"different-state"}, "code": {"c"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc_error", loc.Query().Get("error"))
}

func TestOIDCCallbackHandler_AndroidStillRequiresPKCE(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: missing PKCE verifier cookie")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(map[string]string{"oidc_state": "s", "oidc_nonce": "n", "oidc_client": "android"},
		url.Values{"state": {"s"}, "code": {"c"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc_error", loc.Query().Get("error"))
}

// Issue #965: even with a fully valid IdP handshake, an android callback that
// is missing the app's native state/PKCE cookies must fail closed rather than
// emit a code that cannot be bound to a verifier.
func TestOIDCCallbackHandler_AndroidMissingNativeBinding(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: android flow missing native state/PKCE binding")
	_, router := setupRouter(t)
	cfg := &config.Config{}
	router.GET("/callback", OIDCCallbackHandler(nil, cfg))

	req := callbackRequest(
		map[string]string{"oidc_state": "s", "oidc_nonce": "n", "oidc_pkce": "p", "oidc_client": "android"},
		url.Values{"state": {"s"}, "code": {"c"}},
	)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc_error", loc.Query().Get("error"))
}

// Issue #965: the native mint must fail closed. With no JWT secret configured
// (an impossible-but-defensive config), a fully valid android callback still
// must not hand back a code — it redirects to the app's error target instead.
func TestOIDCCallbackHandler_AndroidMintFailureRedirectsToError(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC: failed to mint native exchange code")
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "existing-subject"

	provider, cfg := newCallbackTestSetup(t, idp)
	cfg.JWTSecretKey = ""

	db, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	subject := "existing-subject"
	providerURL := idp.Server.URL
	linkedUser := models.User{
		Username:     "mint-failure",
		Password:     "",
		Email:        "mint-failure@example.com",
		OIDCSubject:  &subject,
		OIDCProvider: &providerURL,
	}
	require.NoError(t, db.Create(&linkedUser).Error)

	req := callbackRequest(androidCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc_error", loc.Query().Get("error"))
	assert.Empty(t, loc.Query().Get("code"), "no exchange code may be emitted")
}

func splitJWT(s string) []string {
	var parts []string
	start := 0
	for i, r := range s {
		if r == '.' {
			parts = append(parts, s[start:i])
			start = i + 1
		}
	}
	parts = append(parts, s[start:])
	return parts
}

// --- GHSA-vc54-fx27-hrjw: an OIDC sign-in must reach two factors. ---

func seedLinkedSecondFactorUser(t *testing.T, db *gorm.DB, idp *fakeCallbackIDP) models.User {
	t.Helper()
	subject, providerURL := "existing-subject", idp.Server.URL
	u := models.User{
		Username: "sso-2fa", Email: "sso-2fa@example.com",
		OIDCSubject: &subject, OIDCProvider: &providerURL, TOTPEnabled: true,
	}
	require.NoError(t, db.Create(&u).Error)
	return u
}

// A single-factor provider sign-in to an account with a local second factor
// does not mint a session: it hands over to the existing /login/2fa step with
// the same 2fa_pending challenge a correct password would earn.
func TestOIDCCallbackHandler_SingleFactorSignInStepsUpToLocalSecondFactor(t *testing.T) {
	for name, amr := range map[string]any{"no amr": nil, "pwd only": []string{"pwd"}} {
		t.Run(name, func(t *testing.T) {
			idp := newFakeCallbackIDP(t, "test-client")
			idp.IDTokenClaims["nonce"] = "matching-nonce"
			idp.IDTokenClaims["sub"] = "existing-subject"
			if amr != nil {
				idp.IDTokenClaims["amr"] = amr
			}
			provider, cfg := newCallbackTestSetup(t, idp)
			db, router := setupRouter(t)
			router.GET("/callback", OIDCCallbackHandler(provider, cfg))
			u := seedLinkedSecondFactorUser(t, db, idp)

			w := httptest.NewRecorder()
			router.ServeHTTP(w, callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
				url.Values{"state": {"good-state"}, "code": {"auth-code"}}))

			assertRedirectsTo(t, w, "/login?second_factor=totp")
			assert.Nil(t, findCookie(w.Result().Cookies(), "auth_token"), "no session before the second factor")
			pending := findCookie(w.Result().Cookies(), "2fa_pending")
			require.NotNil(t, pending)
			userID, _, ok := services.Parse2FAChallengeToken(pending.Value, cfg)
			require.True(t, ok)
			assert.Equal(t, u.ID, userID)
			var sessions int64
			require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", u.ID).Count(&sessions).Error)
			assert.Zero(t, sessions)
		})
	}
}

// When the provider asserts multi-factor authentication, the provider's two
// factors count and the session is minted as before.
func TestOIDCCallbackHandler_MultiFactorSignInSkipsLocalStepUp(t *testing.T) {
	for name, amr := range map[string][]string{"mfa": {"pwd", "mfa"}, "pwd+otp": {"pwd", "otp"}, "hwk+fpt": {"hwk", "fpt"}} {
		t.Run(name, func(t *testing.T) {
			idp := newFakeCallbackIDP(t, "test-client")
			idp.IDTokenClaims["nonce"] = "matching-nonce"
			idp.IDTokenClaims["sub"] = "existing-subject"
			idp.IDTokenClaims["amr"] = amr
			provider, cfg := newCallbackTestSetup(t, idp)
			db, router := setupRouter(t)
			router.GET("/callback", OIDCCallbackHandler(provider, cfg))
			seedLinkedSecondFactorUser(t, db, idp)

			w := httptest.NewRecorder()
			router.ServeHTTP(w, callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
				url.Values{"state": {"good-state"}, "code": {"auth-code"}}))
			assertRedirectsTo(t, w, "/")
			require.NotNil(t, findCookie(w.Result().Cookies(), "auth_token"))
			assert.Nil(t, findCookie(w.Result().Cookies(), "2fa_pending"))
		})
	}
}

// The native app cannot run the web 2FA step from a deep link yet, so a
// single-factor sign-in to a second-factor account fails closed there with a
// distinct error code, and never carries an exchange code.
func TestOIDCCallbackHandler_AndroidSingleFactorSignInFailsClosed(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "existing-subject"
	provider, cfg := newCallbackTestSetup(t, idp)
	db, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))
	seedLinkedSecondFactorUser(t, db, idp)

	w := httptest.NewRecorder()
	router.ServeHTTP(w, callbackRequest(androidCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}}))
	assert.Equal(t, http.StatusFound, w.Code)
	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc_second_factor_required", loc.Query().Get("error"))
	assert.Empty(t, loc.Query().Get("code"))
}

// Verified email never links a provider identity onto an account with a local
// second factor; the user is told to sign in another way.
func TestOIDCCallbackHandler_EmailLinkOntoSecondFactorAccountRefused(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "attacker-subject"
	idp.IDTokenClaims["email"] = "victim-2fa@example.com"
	idp.IDTokenClaims["email_verified"] = true
	idp.IDTokenClaims["amr"] = []string{"mfa"}
	provider, cfg := newCallbackTestSetup(t, idp)
	db, router := setupRouter(t)
	rec := logtest.Capture(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))
	victim := models.User{Username: "victim-2fa", Email: "victim-2fa@example.com", TOTPEnabled: true}
	require.NoError(t, db.Create(&victim).Error)

	w := httptest.NewRecorder()
	router.ServeHTTP(w, callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}}))
	assertRedirectsTo(t, w, "/login?error=oidc_link_requires_sign_in")
	requireWarning(t, rec, "OIDC callback: refused to link the provider identity by email to a protected account", "")
	assert.NotContains(t, rec.String(), "victim-2fa@example.com", "the email is PII and must not be logged")
	assert.Nil(t, findCookie(w.Result().Cookies(), "auth_token"))
	var reloaded models.User
	require.NoError(t, db.First(&reloaded, victim.ID).Error)
	assert.Nil(t, reloaded.OIDCSubject)
}

// GHSA-vc54-fx27-hrjw: the step-up check fails closed. If the account's second
// factors cannot be read, or the 2FA challenge cannot be minted, the callback
// mints no session and reports a generic SSO error.
func TestOIDCCallbackHandler_StepUpFailsClosed(t *testing.T) {
	for _, tc := range []struct {
		name    string
		breakIt func(t *testing.T, db *gorm.DB, cfg *config.Config)
	}{
		{"second factors unreadable", func(t *testing.T, db *gorm.DB, _ *config.Config) {
			require.NoError(t, db.Exec("DROP TABLE webauthn_credentials").Error)
		}},
		{"challenge cannot be minted", func(_ *testing.T, _ *gorm.DB, cfg *config.Config) {
			cfg.JWTSecretKey = ""
		}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			logtest.AllowWarnings(t, "the path under test logs the failed second-factor step it refuses")
			idp := newFakeCallbackIDP(t, "test-client")
			idp.IDTokenClaims["nonce"] = "matching-nonce"
			idp.IDTokenClaims["sub"] = "existing-subject"
			provider, cfg := newCallbackTestSetup(t, idp)
			db, router := setupRouter(t)
			router.GET("/callback", OIDCCallbackHandler(provider, cfg))
			u := seedLinkedSecondFactorUser(t, db, idp)
			tc.breakIt(t, db, cfg)

			w := httptest.NewRecorder()
			router.ServeHTTP(w, callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
				url.Values{"state": {"good-state"}, "code": {"auth-code"}}))

			assertRedirectsTo(t, w, "/login?error=oidc_error")
			assert.Nil(t, findCookie(w.Result().Cookies(), "auth_token"))
			assert.Nil(t, findCookie(w.Result().Cookies(), "2fa_pending"))
			var sessions int64
			require.NoError(t, db.Model(&models.Session{}).Where("user_id = ?", u.ID).Count(&sessions).Error)
			assert.Zero(t, sessions)
		})
	}
}

// --- OIDC_TRUST_PROVIDER_MFA: operator opt-in to trust the provider's sign-in
// as the account's second factor (v1.9.1). ---

// With the opt-in on, a single-factor provider sign-in to an account that is
// already linked to this provider mints the session without the local step-up.
func TestOIDCCallbackHandler_TrustProviderMFA_WebSkipsLocalStepUp(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "existing-subject"
	provider, cfg := newCallbackTestSetup(t, idp)
	cfg.OIDC.TrustProviderMFA = true
	db, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))
	seedLinkedSecondFactorUser(t, db, idp)

	w := httptest.NewRecorder()
	router.ServeHTTP(w, callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}}))
	assertRedirectsTo(t, w, "/")
	require.NotNil(t, findCookie(w.Result().Cookies(), "auth_token"))
	assert.Nil(t, findCookie(w.Result().Cookies(), "2fa_pending"))
}

// The native app gets its exchange code instead of oidc_second_factor_required.
func TestOIDCCallbackHandler_TrustProviderMFA_AndroidGetsExchangeCode(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "existing-subject"
	provider, cfg := newCallbackTestSetup(t, idp)
	cfg.OIDC.TrustProviderMFA = true
	db, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))
	seedLinkedSecondFactorUser(t, db, idp)

	w := httptest.NewRecorder()
	router.ServeHTTP(w, callbackRequest(androidCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}}))
	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Empty(t, loc.Query().Get("error"))
	assert.NotEmpty(t, loc.Query().Get("code"))
}

// The opt-in never relaxes email linking: a verified email still cannot attach
// a provider identity to an account with a local second factor.
func TestOIDCCallbackHandler_TrustProviderMFA_StillRefusesEmailLink(t *testing.T) {
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "attacker-subject"
	idp.IDTokenClaims["email"] = "victim-2fa@example.com"
	idp.IDTokenClaims["email_verified"] = true
	provider, cfg := newCallbackTestSetup(t, idp)
	cfg.OIDC.TrustProviderMFA = true
	db, router := setupRouter(t)
	logtest.AllowWarnings(t, "the path under test legitimately logs: OIDC callback: refused to link the provider identity by email to a protected account")
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))
	victim := models.User{Username: "victim-2fa", Email: "victim-2fa@example.com", TOTPEnabled: true}
	require.NoError(t, db.Create(&victim).Error)

	w := httptest.NewRecorder()
	router.ServeHTTP(w, callbackRequest(fullCookieSet("good-state", "matching-nonce", "good-pkce"),
		url.Values{"state": {"good-state"}, "code": {"auth-code"}}))
	assertRedirectsTo(t, w, "/login?error=oidc_link_requires_sign_in")
	assert.Nil(t, findCookie(w.Result().Cookies(), "auth_token"))
	var reloaded models.User
	require.NoError(t, db.First(&reloaded, victim.ID).Error)
	assert.Nil(t, reloaded.OIDCSubject)
}

// Issue #3840: client=native is the documented generic native-client value
// (iOS ASWebAuthenticationSession and any other third-party client). It
// follows the same state/PKCE-bound deep-link flow as client=android, which
// stays unchanged.
func TestOIDCLoginHandler_NativeClientSetsBindingCookies(t *testing.T) {
	provider := newFakeOIDCProviderForLogout(t, "")
	cfg := &config.Config{CookieDomain: "", CookieSecure: false}

	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, cfg))

	req, _ := http.NewRequest("GET",
		"/login?client=native&state=app-state&code_challenge=app-challenge", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusFound, w.Code)
	cookies := w.Result().Cookies()
	clientCookie := findCookie(cookies, "oidc_client")
	require.NotNil(t, clientCookie, "client=native must set the oidc_client cookie")
	assert.Equal(t, "native", clientCookie.Value)
	require.NotNil(t, findCookie(cookies, oidcAppStateCookie))
	require.NotNil(t, findCookie(cookies, oidcAppChallengeCookie))

	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Empty(t, loc.Query().Get("client"), "the client marker must not be forwarded to the provider")
}

func TestOIDCLoginHandler_NativeClientRequiresBindingAndS256(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC login: native client without native state/PKCE binding")
	provider := newFakeOIDCProviderForLogout(t, "")
	cfg := &config.Config{CookieDomain: "", CookieSecure: false}

	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, cfg))

	for name, target := range map[string]string{
		"no binding":      "/login?client=native",
		"no state":        "/login?client=native&code_challenge=c",
		"no challenge":    "/login?client=native&state=s",
		"plain challenge": "/login?client=native&state=s&code_challenge=c&code_challenge_method=plain",
	} {
		t.Run(name, func(t *testing.T) {
			req, _ := http.NewRequest("GET", target, nil)
			w := httptest.NewRecorder()
			router.ServeHTTP(w, req)

			loc, err := url.Parse(w.Header().Get("Location"))
			require.NoError(t, err)
			assert.Equal(t, "mycorrhizal", loc.Scheme)
			assert.Equal(t, "oidc_error", loc.Query().Get("error"))
			assert.Nil(t, findCookie(w.Result().Cookies(), "oidc_client"))
		})
	}
}

func TestOIDCCallbackHandler_NativeSuccessDeepLinkAndMissingBinding(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: OIDC callback: android flow missing native state/PKCE binding")
	idp := newFakeCallbackIDP(t, "test-client")
	idp.IDTokenClaims["nonce"] = "matching-nonce"
	idp.IDTokenClaims["sub"] = "native-subject"
	provider, cfg := newCallbackTestSetup(t, idp)

	db, router := setupRouter(t)
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))

	subject := "native-subject"
	providerURL := idp.Server.URL
	require.NoError(t, db.Create(&models.User{
		Username: "native-linked", Email: "native-linked@example.com",
		OIDCSubject: &subject, OIDCProvider: &providerURL,
	}).Error)

	// Success: deep link with code + the app's state, and no cookies.
	cookies := androidCookieSet("good-state", "matching-nonce", "good-pkce")
	cookies["oidc_client"] = "native"
	req := callbackRequest(cookies, url.Values{"state": {"good-state"}, "code": {"auth-code"}})
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	loc, err := url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "/callback", loc.Path)
	assert.NotEmpty(t, loc.Query().Get("code"))
	assert.Equal(t, "app-state", loc.Query().Get("state"))
	assert.Nil(t, findCookie(w.Result().Cookies(), "auth_token"))

	// Missing app binding fails closed to the deep-link error target.
	req = callbackRequest(
		map[string]string{"oidc_state": "s", "oidc_nonce": "n", "oidc_pkce": "p", "oidc_client": "native"},
		url.Values{"state": {"s"}, "code": {"c"}})
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	loc, err = url.Parse(w.Header().Get("Location"))
	require.NoError(t, err)
	assert.Equal(t, "mycorrhizal", loc.Scheme)
	assert.Equal(t, "oidc_error", loc.Query().Get("error"))
}

// An unknown oidc_client value must not be treated as native.
func TestOIDCLoginHandler_UnknownClientValueStaysWeb(t *testing.T) {
	provider := newFakeOIDCProviderForLogout(t, "")
	_, router := setupRouter(t)
	router.GET("/login", OIDCLoginHandler(provider, &config.Config{}))
	req, _ := http.NewRequest("GET", "/login?client=ios&state=s&code_challenge=c", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Nil(t, findCookie(w.Result().Cookies(), "oidc_client"))
}

// Issue #3840 (mirrors the #412 matrix) for the generic native client value:
// the callback must fail closed on a state mismatch, treat an unrecognised
// oidc_client cookie as the web flow, and hand back a code that only the app's
// PKCE verifier can redeem — for "native" exactly as for "android".
func TestOIDCCallbackHandler_NativeClientBindingMatrix(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test legitimately logs: OIDC callback state mismatch / PKCE verifier mismatch")

	for _, client := range []string{"native", "android"} {
		t.Run(client, func(t *testing.T) {
			idp := newFakeCallbackIDP(t, "test-client")
			idp.IDTokenClaims["nonce"] = "matching-nonce"
			idp.IDTokenClaims["sub"] = "matrix-subject"
			provider, cfg := newCallbackTestSetup(t, idp)
			db, router := setupRouter(t)
			router.GET("/callback", OIDCCallbackHandler(provider, cfg))
			router.POST("/exchange",
				middleware.ValidateJSONMiddleware(&models.OIDCNativeExchangeInput{}),
				OIDCNativeExchangeHandler(cfg),
			)
			subject, providerURL := "matrix-subject", idp.Server.URL
			require.NoError(t, db.Create(&models.User{
				Username: "matrix-user", Email: "matrix@example.com",
				OIDCSubject: &subject, OIDCProvider: &providerURL,
			}).Error)

			cookies := func() map[string]string {
				c := androidCookieSet("good-state", "matching-nonce", "good-pkce")
				c["oidc_client"] = client
				c["oidc_app_challenge"] = nativeTestChallenge
				return c
			}
			run := func(c map[string]string, state string) *httptest.ResponseRecorder {
				w := httptest.NewRecorder()
				router.ServeHTTP(w, callbackRequest(c, url.Values{"state": {state}, "code": {"auth-code"}}))
				return w
			}

			t.Run("wrong state yields the deep-link error, no code", func(t *testing.T) {
				loc, err := url.Parse(run(cookies(), "forged-state").Header().Get("Location"))
				require.NoError(t, err)
				assert.Equal(t, "mycorrhizal", loc.Scheme)
				assert.Equal(t, "oidc_error", loc.Query().Get("error"))
				assert.Empty(t, loc.Query().Get("code"))
			})

			t.Run("unrecognised client cookie stays on the web flow", func(t *testing.T) {
				c := cookies()
				c["oidc_client"] = "ios"
				w := run(c, "good-state")
				loc, err := url.Parse(w.Header().Get("Location"))
				require.NoError(t, err)
				assert.NotEqual(t, "mycorrhizal", loc.Scheme, "must never deep-link for an unknown client value")
				assert.Empty(t, loc.Query().Get("code"))
			})

			t.Run("code redeems only with the matching verifier", func(t *testing.T) {
				w := run(cookies(), "good-state")
				loc, err := url.Parse(w.Header().Get("Location"))
				require.NoError(t, err)
				require.Equal(t, "mycorrhizal", loc.Scheme)
				code := loc.Query().Get("code")
				require.NotEmpty(t, code)

				bad := postExchange(t, router, models.OIDCNativeExchangeInput{Code: code, CodeVerifier: "wrong-verifier"})
				assert.Equal(t, http.StatusUnauthorized, bad.Code)

				ok := postExchange(t, router, models.OIDCNativeExchangeInput{Code: code, CodeVerifier: nativeTestVerifier})
				assert.Equal(t, http.StatusOK, ok.Code)
			})
		})
	}
}
