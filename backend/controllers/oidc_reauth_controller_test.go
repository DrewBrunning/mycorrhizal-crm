package controllers

import (
	"context"
	"crypto/rand"
	"crypto/rsa"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"golang.org/x/oauth2"
	"gorm.io/gorm"
)

// Issue #4028: an account created by OIDC sign-in has no password, so
// DELETE /account takes a fresh provider re-authentication instead. These
// tests run the whole round trip against a fake IdP.

const reauthSubject = "reauth-subject"

type reauthEnv struct {
	t      *testing.T
	db     *gorm.DB
	cfg    *config.Config
	idp    *fakeCallbackIDP
	router *gin.Engine
}

func newReauthEnv(t *testing.T) *reauthEnv {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	isolateAccountLimiter(t)

	idp := newFakeCallbackIDP(t, "test-client")
	provider, cfg := newCallbackTestSetup(t, idp)
	cfg.JWTSecretKey = testJWTSecret
	db := dbtest.New(t)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	router.GET("/callback", OIDCCallbackHandler(provider, cfg))
	protected := router.Group("/")
	protected.Use(middleware.AuthMiddleware(cfg))
	protected.POST("/account/reauth/oidc", middleware.ValidateJSONMiddleware(&models.OIDCReauthStartInput{}), OIDCReauthStartHandler(provider, cfg))
	protected.GET("/users/me", GetCurrentUser)
	protected.DELETE("/account", func(c *gin.Context) { DeleteOwnAccount(c, cfg) })

	return &reauthEnv{t: t, db: db, cfg: cfg, idp: idp, router: router}
}

func (e *reauthEnv) user(name, subject string, isAdmin bool) models.User {
	e.t.Helper()
	providerURL := e.cfg.OIDC.ProviderURL
	u := models.User{
		Username: name, Email: name + "@example.com", IsAdmin: isAdmin,
		OIDCSubject: &subject, OIDCProvider: &providerURL,
	}
	require.NoError(e.t, e.db.Create(&u).Error)
	return u
}

func (e *reauthEnv) session(u models.User) string {
	e.t.Helper()
	tok, err := services.IssueSession(e.db, u, e.cfg, "test", "127.0.0.1")
	require.NoError(e.t, err)
	return tok
}

func (e *reauthEnv) exists(u models.User) bool {
	e.t.Helper()
	var n int64
	require.NoError(e.t, e.db.Unscoped().Model(&models.User{}).Where("id = ?", u.ID).Count(&n).Error)
	return n == 1
}

// started is one begun re-authentication as the browser sees it.
type started struct {
	authURL *url.URL
	cookies map[string]*http.Cookie
}

func (e *reauthEnv) start(token string, body map[string]string) started {
	e.t.Helper()
	w, cookies := doRequest(e.router, sessionRequest("POST", "/account/reauth/oidc", body, token))
	require.Equal(e.t, http.StatusOK, w.Code, w.Body.String())
	var resp models.OIDCReauthStartResponse
	require.NoError(e.t, json.Unmarshal(w.Body.Bytes(), &resp))
	u, err := url.Parse(resp.AuthorizationURL)
	require.NoError(e.t, err)
	return started{authURL: u, cookies: cookies}
}

// idpSignsIn makes the fake provider answer as subject, having just
// authenticated the user for this request.
func (e *reauthEnv) idpSignsIn(s started, subject string) {
	e.idp.IDTokenClaims["sub"] = subject
	e.idp.IDTokenClaims["nonce"] = s.authURL.Query().Get("nonce")
	e.idp.IDTokenClaims["auth_time"] = time.Now().Unix()
}

func (e *reauthEnv) callback(s started, extra url.Values) (*httptest.ResponseRecorder, map[string]*http.Cookie) {
	q := url.Values{"state": {s.authURL.Query().Get("state")}, "code": {"auth-code"}}
	for k, v := range extra {
		q[k] = v
	}
	req, _ := http.NewRequest("GET", "/callback?"+q.Encode(), nil)
	for _, c := range s.cookies {
		req.AddCookie(c)
	}
	return doRequest(e.router, req)
}

// webProof runs start + provider sign-in + callback and returns the proof cookie.
func (e *reauthEnv) webProof(token, subject string) *http.Cookie {
	e.t.Helper()
	s := e.start(token, map[string]string{})
	e.idpSignsIn(s, subject)
	w, cookies := e.callback(s, nil)
	require.Equal(e.t, http.StatusFound, w.Code)
	require.Equal(e.t, "/settings/account?oidc_reauth=ok", w.Header().Get("Location"))
	require.NotNil(e.t, cookies["oidc_reauth_proof"])
	return cookies["oidc_reauth_proof"]
}

func (e *reauthEnv) delete(token string, body any, proof *http.Cookie) *httptest.ResponseRecorder {
	req := sessionRequest("DELETE", "/account", body, token)
	if proof != nil {
		req.AddCookie(proof)
	}
	w, _ := doRequest(e.router, req)
	return w
}

func assertNeedsReauth(t *testing.T, w *httptest.ResponseRecorder) {
	t.Helper()
	assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "oidc_reauth_proof")
}

func TestOIDCReauth_WebDeletesPasswordlessAccount(t *testing.T) {
	e := newReauthEnv(t)
	u := e.user("web-ok", reauthSubject, false)
	token := e.session(u)

	s := e.start(token, map[string]string{})
	q := s.authURL.Query()
	assert.Equal(t, "login", q.Get("prompt"), "the provider must re-authenticate")
	assert.Equal(t, "0", q.Get("max_age"))
	assert.NotEmpty(t, q.Get("nonce"))
	assert.NotEmpty(t, q.Get("code_challenge"))
	stateCookie := s.cookies["oidc_reauth_state"]
	require.NotNil(t, stateCookie)
	assert.True(t, stateCookie.HttpOnly)
	assert.Equal(t, http.SameSiteLaxMode, stateCookie.SameSite)
	assert.Equal(t, oidcCallbackPath, stateCookie.Path)

	e.idpSignsIn(s, reauthSubject)
	w, cookies := e.callback(s, nil)
	require.Equal(t, http.StatusFound, w.Code)
	assert.Equal(t, "/settings/account?oidc_reauth=ok", w.Header().Get("Location"))
	assert.Nil(t, cookies["auth_token"], "re-authentication never mints a session")
	proof := cookies["oidc_reauth_proof"]
	require.NotNil(t, proof)
	assert.True(t, proof.HttpOnly)
	assert.Equal(t, http.SameSiteStrictMode, proof.SameSite)
	assert.Equal(t, "/api/v1/account", proof.Path)

	res := e.delete(token, map[string]any{}, proof)
	require.Equal(t, http.StatusOK, res.Code, res.Body.String())
	assert.False(t, e.exists(u))
}

func TestOIDCReauth_PasswordlessNeedsAProof(t *testing.T) {
	e := newReauthEnv(t)
	u := e.user("no-proof", reauthSubject, false)
	token := e.session(u)

	assertNeedsReauth(t, e.delete(token, map[string]any{}, nil))
	assertNeedsReauth(t, e.delete(token, map[string]any{"current_password": "anything"}, nil))
	assertNeedsReauth(t, e.delete(token, map[string]any{"oidc_reauth_proof": "made-up"}, nil))
	assert.True(t, e.exists(u))
}

func TestOIDCReauth_CallbackRejects(t *testing.T) {
	logtest.Capture(t)
	for name, tc := range map[string]struct {
		claims func(e *reauthEnv)
		query  url.Values
		mutate func(s *started)
	}{
		"no auth_time":          {claims: func(e *reauthEnv) { delete(e.idp.IDTokenClaims, "auth_time") }},
		"stale auth_time":       {claims: func(e *reauthEnv) { e.idp.IDTokenClaims["auth_time"] = time.Now().Add(-time.Hour).Unix() }},
		"non-numeric auth_time": {claims: func(e *reauthEnv) { e.idp.IDTokenClaims["auth_time"] = "now" }},
		"another subject":       {claims: func(e *reauthEnv) { e.idp.IDTokenClaims["sub"] = "somebody-else" }},
		"nonce mismatch":        {claims: func(e *reauthEnv) { e.idp.IDTokenClaims["nonce"] = "other" }},
		"foreign azp":           {claims: func(e *reauthEnv) { e.idp.IDTokenClaims["azp"] = "other-client" }},
		"forged signature": {claims: func(e *reauthEnv) {
			key, err := rsa.GenerateKey(rand.Reader, 2048)
			require.NoError(e.t, err)
			e.idp.SigningKey = key
		}},
		"provider error":  {query: url.Values{"error": {"access_denied"}}},
		"missing code":    {query: url.Values{"code": {""}}},
		"another browser": {mutate: func(s *started) { s.cookies = nil }},
	} {
		t.Run(name, func(t *testing.T) {
			e := newReauthEnv(t)
			u := e.user("cb-reject", reauthSubject, false)
			s := e.start(e.session(u), map[string]string{})
			e.idpSignsIn(s, reauthSubject)
			if tc.claims != nil {
				tc.claims(e)
			}
			if tc.mutate != nil {
				tc.mutate(&s)
			}
			w, cookies := e.callback(s, tc.query)
			require.Equal(t, http.StatusFound, w.Code)
			assert.Equal(t, "/settings/account?oidc_reauth=failed", w.Header().Get("Location"))
			assert.Nil(t, cookies["oidc_reauth_proof"])
			assert.Nil(t, cookies["auth_token"])
			var users int64
			require.NoError(t, e.db.Model(&models.User{}).Count(&users).Error)
			assert.EqualValues(t, 1, users, "re-authentication never provisions an account")
		})
	}
}

func TestOIDCReauth_AnotherBrowserDoesNotSpendThePendingRequest(t *testing.T) {
	logtest.Capture(t)
	e := newReauthEnv(t)
	u := e.user("pending-kept", reauthSubject, false)
	s := e.start(e.session(u), map[string]string{})
	e.idpSignsIn(s, reauthSubject)

	stranger := started{authURL: s.authURL}
	w, _ := e.callback(stranger, nil)
	assert.Equal(t, "/settings/account?oidc_reauth=failed", w.Header().Get("Location"))

	w, _ = e.callback(s, nil)
	assert.Equal(t, "/settings/account?oidc_reauth=ok", w.Header().Get("Location"))
	w, _ = e.callback(s, nil)
	assert.NotEqual(t, "/settings/account?oidc_reauth=ok", w.Header().Get("Location"), "the callback is single-use")
}

func TestOIDCReauth_ProofIsBoundToSessionUserAndTime(t *testing.T) {
	t.Run("another session of the same user", func(t *testing.T) {
		e := newReauthEnv(t)
		u := e.user("bound-session", reauthSubject, false)
		proof := e.webProof(e.session(u), reauthSubject)
		assertNeedsReauth(t, e.delete(e.session(u), map[string]any{}, proof))
		assert.True(t, e.exists(u))
	})
	t.Run("another user", func(t *testing.T) {
		e := newReauthEnv(t)
		a := e.user("bound-a", reauthSubject, false)
		b := e.user("bound-b", "subject-b", false)
		proof := e.webProof(e.session(a), reauthSubject)
		assertNeedsReauth(t, e.delete(e.session(b), map[string]any{}, proof))
		assert.True(t, e.exists(b))
	})
	t.Run("the account was relinked afterwards", func(t *testing.T) {
		e := newReauthEnv(t)
		u := e.user("relinked", reauthSubject, false)
		token := e.session(u)
		proof := e.webProof(token, reauthSubject)
		require.NoError(t, e.db.Model(&models.User{}).Where("id = ?", u.ID).Update("oidc_subject", "new-subject").Error)
		assertNeedsReauth(t, e.delete(token, map[string]any{}, proof))
		assert.True(t, e.exists(u))
	})
	t.Run("expired", func(t *testing.T) {
		e := newReauthEnv(t)
		u := e.user("expired", reauthSubject, false)
		token := e.session(u)
		proof := e.webProof(token, reauthSubject)
		defer services.SetClock(clock.NewFake(time.Now().Add(services.OIDCReauthProofTTL)))()
		assertNeedsReauth(t, e.delete(token, map[string]any{}, proof))
		assert.True(t, e.exists(u))
	})
}

func TestOIDCReauth_ExistingGuardsStillApply(t *testing.T) {
	t.Run("sole admin must promote, and the proof survives the retry", func(t *testing.T) {
		e := newReauthEnv(t)
		admin := e.user("sole-admin", reauthSubject, true)
		other := e.user("member", "subject-member", false)
		token := e.session(admin)
		proof := e.webProof(token, reauthSubject)

		w := e.delete(token, map[string]any{}, proof)
		require.Equal(t, http.StatusConflict, w.Code, w.Body.String())
		assert.True(t, e.exists(admin))

		w = e.delete(token, map[string]any{"promote_user_id": other.ID}, proof)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		assert.False(t, e.exists(admin))
		var promoted models.User
		require.NoError(t, e.db.First(&promoted, other.ID).Error)
		assert.True(t, promoted.IsAdmin)
	})
	t.Run("TOTP is still required", func(t *testing.T) {
		e := newReauthEnv(t)
		u := e.user("with-totp", reauthSubject, false)
		require.NoError(t, e.db.Model(&models.User{}).Where("id = ?", u.ID).Update("totp_enabled", true).Error)
		token := e.session(u)
		s := e.start(token, map[string]string{})
		e.idpSignsIn(s, reauthSubject)
		w, cookies := e.callback(s, nil)
		require.Equal(t, "/settings/account?oidc_reauth=ok", w.Header().Get("Location"))

		res := e.delete(token, map[string]any{}, cookies["oidc_reauth_proof"])
		assert.Equal(t, http.StatusBadRequest, res.Code)
		assert.Contains(t, res.Body.String(), "totp_code")
		assert.True(t, e.exists(u))
	})
}

func TestOIDCReauth_AccountsWithAPasswordAreUnchanged(t *testing.T) {
	e := newReauthEnv(t)
	u := e.user("has-password", reauthSubject, false)
	hash, err := services.HashPassword(strongPassword)
	require.NoError(t, err)
	require.NoError(t, e.db.Model(&models.User{}).Where("id = ?", u.ID).Update("password", hash).Error)
	token := e.session(u)

	w, _ := doRequest(e.router, sessionRequest("POST", "/account/reauth/oidc", map[string]string{}, token))
	assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "current_password")

	res := e.delete(token, map[string]any{"oidc_reauth_proof": "x"}, nil)
	assert.Equal(t, http.StatusBadRequest, res.Code)
	assert.Contains(t, res.Body.String(), "current_password")

	res = e.delete(token, map[string]any{"current_password": strongPassword}, nil)
	assert.Equal(t, http.StatusOK, res.Code, res.Body.String())
}

func TestOIDCReauth_StartRefusals(t *testing.T) {
	t.Run("demo mode", func(t *testing.T) {
		e := newReauthEnv(t)
		u := e.user("demo", reauthSubject, false)
		e.cfg.DemoMode = true
		w, _ := doRequest(e.router, sessionRequest("POST", "/account/reauth/oidc", map[string]string{}, e.session(u)))
		assert.Equal(t, http.StatusForbidden, w.Code, w.Body.String())
	})
	t.Run("account without a provider identity", func(t *testing.T) {
		e := newReauthEnv(t)
		u := models.User{Username: "no-identity", Email: "no-identity@example.com"}
		require.NoError(t, e.db.Create(&u).Error)
		w, _ := doRequest(e.router, sessionRequest("POST", "/account/reauth/oidc", map[string]string{}, e.session(u)))
		assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	})
	t.Run("native without PKCE binding", func(t *testing.T) {
		e := newReauthEnv(t)
		u := e.user("native-bad", reauthSubject, false)
		token := e.session(u)
		for _, body := range []map[string]string{
			{"client": "native"},
			{"client": "native", "state": "s"},
			{"client": "android", "code_challenge": "c"},
			{"client": "native", "state": "s", "code_challenge": "c", "code_challenge_method": "plain"},
		} {
			w, _ := doRequest(e.router, sessionRequest("POST", "/account/reauth/oidc", body, token))
			assert.Equal(t, http.StatusBadRequest, w.Code, "%v: %s", body, w.Body.String())
		}
	})
}

func TestOIDCReauth_Native(t *testing.T) {
	verifier := oauth2.GenerateVerifier()
	body := map[string]string{
		"client": "android", "state": "app-state",
		"code_challenge": oauth2.S256ChallengeFromVerifier(verifier),
	}

	t.Run("deep link proof plus verifier deletes the account", func(t *testing.T) {
		e := newReauthEnv(t)
		u := e.user("native-ok", reauthSubject, false)
		token := e.session(u)
		s := e.start(token, body)
		assert.Empty(t, s.cookies, "a Custom Tab cannot receive cookies from the app's own request")
		e.idpSignsIn(s, reauthSubject)

		w, cookies := e.callback(s, nil)
		require.Equal(t, http.StatusFound, w.Code)
		loc, err := url.Parse(w.Header().Get("Location"))
		require.NoError(t, err)
		assert.Equal(t, "mycorrhizal", loc.Scheme)
		assert.Equal(t, "app-state", loc.Query().Get("state"))
		assert.Empty(t, loc.Query().Get("code"), "not mistaken for a sign-in")
		assert.Empty(t, cookies)
		proof := loc.Query().Get("reauth_code")
		require.NotEmpty(t, proof)

		assertNeedsReauth(t, e.delete(token, map[string]any{"oidc_reauth_proof": proof}, nil))
		assertNeedsReauth(t, e.delete(token, map[string]any{"oidc_reauth_proof": proof, "oidc_reauth_code_verifier": oauth2.GenerateVerifier()}, nil))
		res := e.delete(token, map[string]any{"oidc_reauth_proof": proof, "oidc_reauth_code_verifier": verifier}, nil)
		require.Equal(t, http.StatusOK, res.Code, res.Body.String())
		assert.False(t, e.exists(u))
	})
	t.Run("failure returns to the app", func(t *testing.T) {
		logtest.Capture(t)
		e := newReauthEnv(t)
		u := e.user("native-fail", reauthSubject, false)
		s := e.start(e.session(u), body)
		e.idpSignsIn(s, "somebody-else")
		w, _ := e.callback(s, nil)
		loc, err := url.Parse(w.Header().Get("Location"))
		require.NoError(t, err)
		assert.Equal(t, "mycorrhizal", loc.Scheme)
		assert.Equal(t, "oidc_reauth_failed", loc.Query().Get("reauth_error"))
		assert.Equal(t, "app-state", loc.Query().Get("state"))
		assert.Empty(t, loc.Query().Get("error"))
	})
}

func TestOIDCReauth_CurrentUserSaysWhetherThereIsAPassword(t *testing.T) {
	e := newReauthEnv(t)
	u := e.user("me-flag", reauthSubject, false)
	token := e.session(u)
	get := func() string {
		w, _ := doRequest(e.router, sessionRequest("GET", "/users/me", nil, token))
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		return w.Body.String()
	}
	assert.Contains(t, get(), `"has_password":false`)
	require.NoError(t, e.db.Model(&models.User{}).Where("id = ?", u.ID).Update("password", "hash").Error)
	assert.Contains(t, get(), `"has_password":true`)
}

// The handler's own guards, mounted without the middleware that normally
// satisfies them.
func TestOIDCReauthStartHandler_Guards(t *testing.T) {
	logtest.Capture(t)
	e := newReauthEnv(t)
	provider, err := services.InitOIDCProvider(context.Background(), e.cfg)
	require.NoError(t, err)

	for name, tc := range map[string]struct {
		set  map[string]any
		code int
	}{
		"no validated input": {set: map[string]any{}, code: http.StatusBadRequest},
		"no caller":          {set: map[string]any{"validated": &models.OIDCReauthStartInput{}}, code: http.StatusUnauthorized},
		"unknown caller":     {set: map[string]any{"validated": &models.OIDCReauthStartInput{}, "userID": uint(9999)}, code: http.StatusInternalServerError},
	} {
		t.Run(name, func(t *testing.T) {
			r := gin.New()
			r.POST("/start", func(c *gin.Context) {
				c.Set("db", e.db)
				for k, v := range tc.set {
					c.Set(k, v)
				}
				c.Next()
			}, OIDCReauthStartHandler(provider, e.cfg))
			w, _ := doRequest(r, sessionRequest("POST", "/start", map[string]string{}, ""))
			assert.Equal(t, tc.code, w.Code, w.Body.String())
		})
	}
}
