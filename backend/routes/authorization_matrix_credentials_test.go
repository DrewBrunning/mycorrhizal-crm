package routes

// TestAuthorizationMatrixNonJWTCredentials and TestDAVSurfaceCredentialBoundary
// extend issue #371's six-persona authorization matrix
// (authorization_matrix_test.go) to the two credential types that are NOT a
// cookie JWT yet can still reach these routes (issue #566):
//
//	7. carddav-basic  — a valid CardDAV/CalDAV HTTP Basic-auth credential (the
//	   account password). Legitimate only against the /carddav + /caldav
//	   surface, and only for its own collections. It must NEVER authenticate a
//	   request to /api/v1/* — the REST auth layer only accepts a cookie or a
//	   `Bearer` token, so a `Basic` credential there is a flat 401.
//
//	8. carddav-token  — an API token minted with Scope "carddav" (issue #413).
//	   Usable on the DAV surface exactly like the password, but explicitly
//	   rejected (403) by middleware.AuthMiddleware on the REST surface: "This
//	   token is scoped to CardDAV and cannot be used for the API".
//
// A third column, full-token (Scope "full", the default), is asserted to
// behave IDENTICALLY to the cookie-JWT "owner" persona on every /api/v1 route:
// scope enforcement must neither under-grant (a full token that should reach a
// route but 401/403s) nor over-grant (a full token that reaches an admin route
// the owner JWT can't) relative to the JWT path.
//
// The REST-surface test reuses buildTable / seedResources / the completeness
// guard from the sibling file, so a newly-added /api/v1 route with no declared
// row fails here too — a future route cannot silently skip these credential
// types. The DAV-surface test carries its own bidirectional guard over the
// registered DAV route families (a new DAV surface with no declared family
// fails; a declared family with no route fails as stale).

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/require"
	"golang.org/x/crypto/bcrypt"
	"gorm.io/gorm"
	"gorm.io/gorm/logger"
)

// apiTokenSeq makes every minted token string unique within a test run, so the
// full-token column can re-mint freely (token_hash carries a UNIQUE index).
var apiTokenSeq int

// mintAPIToken inserts an ApiToken row with the given scope and returns the
// plaintext "mycorrhizal_"-prefixed credential. Mirrors
// controllers/api_token_controller.go's generateApiToken shape and
// middleware.LookupAPIToken's hashing (sha256 hex of the raw string).
func mintAPIToken(t *testing.T, db *gorm.DB, userID uint, scope string) string {
	t.Helper()
	apiTokenSeq++
	raw := "mycorrhizal_" + scope + "_u" + strconv.FormatUint(uint64(userID), 10) +
		"_n" + strconv.Itoa(apiTokenSeq)
	sum := sha256.Sum256([]byte(raw))
	hash := hex.EncodeToString(sum[:])
	expires := time.Now().Add(90 * 24 * time.Hour)
	require.NoError(t, db.Create(&models.ApiToken{
		UserID:    userID,
		Name:      scope + "-scope",
		TokenHash: hash,
		Scope:     scope,
		ExpiresAt: &expires,
	}).Error)
	return raw
}

// mintFeedToken inserts a Feed row (issue #382) and returns the plaintext
// "mycorrhizal_feed_"-prefixed credential. Mirrors
// controllers/feed_controller.go's generateFeedToken shape and hashing.
var feedTokenSeq int

func mintFeedToken(t *testing.T, db *gorm.DB, userID uint) string {
	t.Helper()
	feedTokenSeq++
	raw := "mycorrhizal_feed_test_u" + strconv.FormatUint(uint64(userID), 10) +
		"_n" + strconv.Itoa(feedTokenSeq)
	sum := sha256.Sum256([]byte(raw))
	hash := hex.EncodeToString(sum[:])
	require.NoError(t, db.Create(&models.Feed{
		UserID:    userID,
		Name:      "cred feed",
		Kind:      models.FeedKindAggregate,
		Detail:    models.FeedDetailHeadlines,
		TokenHash: hash,
	}).Error)
	return raw
}

// dispatchBasic issues one request with an HTTP Basic credential and returns
// the status and body (body is used by the DAV cross-collection probe).
func dispatchBasic(router http.Handler, method, path, username, password string) (int, string) {
	// http.NoBody (not nil): go-webdav's PROPFIND path calls r.Body.Read and a
	// real net/http server always sets a non-nil Body; httptest does not.
	req, err := http.NewRequest(method, path, http.NoBody)
	if err != nil {
		return 0, ""
	}
	req.RemoteAddr = uniqueTestClientIP() + ":1234"
	req.SetBasicAuth(username, password)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w.Code, w.Body.String()
}

// isDAVSurface reports whether a registered route path belongs to the DAV
// surface rather than /api/v1 — used to exclude the wildcard CardDAV/CalDAV
// routes from the REST-surface completeness guard.
func isDAVSurface(path string) bool {
	if path == "/.well-known/assetlinks.json" {
		return false // Digital Asset Links (ADR 0034): public, not a DAV surface
	}
	if path == "/.well-known/oauth-authorization-server" {
		return false // RFC 8414 metadata for the RFC 8628 device flow (issue #3440): public, not a DAV surface
	}
	return strings.HasPrefix(path, "/carddav") ||
		strings.HasPrefix(path, "/caldav") ||
		strings.HasPrefix(path, "/.well-known/")
}

func TestAuthorizationMatrixNonJWTCredentials(t *testing.T) {
	gin.SetMode(gin.TestMode)

	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	cfg := &config.Config{
		JWTSecretKey:     "authz-matrix-cred-test-secret-key-that-is-long-enough",
		JWTExpiryHours:   96,
		ProfilePhotoDir:  t.TempDir(),
		FrontendURL:      "http://localhost:5173",
		Port:             "7300",
		ReminderTime:     "12:00",
		ReminderTimezone: "UTC",
	}

	// Same shared IP-keyed bucket concern as the sibling test: this issues a
	// few hundred requests. Each now carries its own source IP
	// (uniqueTestClientIP), but raise the burst anyway so a 429 never
	// masquerades as an authorization verdict.
	middleware.ConfigureAPIRateLimiter(time.Microsecond, 1_000_000)

	// owner: the account the full-token and the cookie-JWT belong to, and the
	// one every seeded resource is owned by. full-token parity is asserted
	// against this account's "owner" persona expectations.
	owner := models.User{Username: "cred-owner", Email: "cred-owner@example.com", Password: "password123"}
	require.NoError(t, db.Create(&owner).Error)

	// davUser: a *different* account holding the CardDAV credentials. Separate
	// so that a probe of POST /api/v1/api-tokens/revoke-all (which runs for the
	// full-token and revokes every token of *its* user) can't also invalidate
	// the carddav-scoped token mid-run.
	davPWHash, err := bcrypt.GenerateFromPassword([]byte("dav-user-password"), bcrypt.DefaultCost)
	require.NoError(t, err)
	davUser := models.User{Username: "cred-dav", Email: "cred-dav@example.com", Password: string(davPWHash)}
	require.NoError(t, db.Create(&davUser).Error)

	ownerJWT, err := services.IssueSession(db, owner, cfg, "", "")
	require.NoError(t, err)
	// carddav-scoped token (davUser): rejected by AuthMiddleware before any
	// handler runs, so it never mutates state — one is enough for the whole run.
	cardDAVToken := mintAPIToken(t, db, davUser.ID, "carddav")
	// full-scoped token (owner): a few probed routes (POST /api-tokens/revoke-all)
	// do run and would invalidate the running credential, so it is re-minted
	// lazily whenever a probe comes back 401 (see probeFull below).
	fullToken := mintAPIToken(t, db, owner.ID, "full")
	// A feed token (issue #382) is a credential for the feed endpoint only. It
	// shares the mycorrhizal_ prefix but lives in a different table, so
	// AuthMiddleware's LookupAPIToken (api_tokens only) must miss it → 401 on
	// every REST route.
	feedToken := mintFeedToken(t, db, davUser.ID)

	res := seedResources(t, db, owner.ID)
	table := buildTable(res)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	// DAV disabled here on purpose — this router is the REST surface only, so
	// the completeness guard below stays byte-identical to the sibling test's.
	RegisterRoutes(router, cfg, db, nil)

	registered := map[string]gin.RouteInfo{}
	for _, r := range router.Routes() {
		if isDAVSurface(r.Path) {
			continue
		}
		registered[routeKey(r.Method, r.Path)] = r
	}

	var missing, stale []string
	for key := range registered {
		if _, ok := table[key]; !ok {
			missing = append(missing, key)
		}
	}
	for key := range table {
		if _, ok := registered[key]; !ok {
			stale = append(stale, key)
		}
	}
	require.Empty(t, missing,
		"registered routes with no authorization row — add a row to buildTable:\n  %v", missing)
	require.Empty(t, stale,
		"declared authorization rows with no matching registered route:\n  %v", stale)

	failures := 0
	fail := func(persona, method, path string, status int, want string) {
		failures++
		t.Errorf("%-13s %-6s %s -> %d (want %s)", persona, method, path, status, want)
	}

	// probeFull issues a full-token request and, if the credential was
	// invalidated by an earlier destructive probe (revoke-all), re-mints once
	// and retries — so a stale credential never masquerades as an under-grant.
	probeFull := func(method, path string) int {
		got := dispatch(router, method, path, fullToken)
		if got == http.StatusUnauthorized {
			fullToken = mintAPIToken(t, db, owner.ID, "full")
			got = dispatch(router, method, path, fullToken)
		}
		return got
	}

	for _, r := range router.Routes() {
		if isDAVSurface(r.Path) {
			continue
		}
		key := routeKey(r.Method, r.Path)
		row := table[key]

		path := r.Path
		if row.probe != "" {
			path = row.probe
		}

		// --- full-token: matches the cookie-JWT owner persona on the data
		// surface, but is refused on credential/identity management (issue
		// #2010) ------------------------------------------------
		if middleware.IsCredentialManagementRoute(r.Path) {
			if got := probeFull(r.Method, path); got != http.StatusForbidden {
				failures++
				t.Errorf("full-token     %-6s %s -> %d (credential management must be 403 for API tokens)",
					r.Method, path, got)
			}
		} else {
			wantOwner := expect(row, r.Method, personaOwner)
			if got := probeFull(r.Method, path); !wantOwner(got) {
				// Cross-check what the owner JWT itself returns, so a failure
				// message points at the divergence, not just the number.
				ownerGot := dispatch(router, r.Method, path, ownerJWT)
				failures++
				t.Errorf("full-token     %-6s %s -> %d, owner-JWT -> %d (must match owner persona)",
					r.Method, path, got, ownerGot)
			}
		}

		// Public routes have no auth boundary — the DAV credentials pass
		// straight through to the handler there, which is not an authz concern.
		if row.class == classPublic {
			continue
		}

		// --- carddav-basic: a valid CardDAV Basic credential is never accepted
		// on /api/v1 — the REST auth layer only reads a cookie or a Bearer
		// token, so a Basic header is a flat 401 before the password is even
		// checked. ---
		if got, _ := dispatchBasic(router, r.Method, path, davUser.Username, "dav-user-password"); got != http.StatusUnauthorized {
			fail("carddav-basic", r.Method, path, got, "401")
		}

		// --- carddav-token: scope rejection is a hard 403 on every REST route -
		if got := dispatch(router, r.Method, path, cardDAVToken); got != http.StatusForbidden {
			fail("carddav-token", r.Method, path, got, "403")
		}

		// --- feed-token: a feed credential is never a REST bearer credential.
		// AuthMiddleware routes mycorrhizal_-prefixed tokens to
		// LookupAPIToken (api_tokens only), which misses a feed token → 401. ---
		if got := dispatch(router, r.Method, path, feedToken); got != http.StatusUnauthorized {
			fail("feed-token", r.Method, path, got, "401")
		}
	}

	// The feed serving endpoint looks up feeds.token_hash only, so a JWT, a
	// full API token and a carddav-scoped token presented as ?token= are all
	// misses (404) — the credential spaces are disjoint (ADR 0030 decision 6).
	// (The feed token itself is the one credential that *does* resolve there;
	// its 200 is covered by the feed tests.)
	for _, cred := range []struct{ name, token string }{
		{"owner-jwt", ownerJWT},
		{"full-token", fullToken},
		{"carddav-token", cardDAVToken},
	} {
		got := dispatch(router, http.MethodGet, "/api/v1/feeds/atom?token="+url.QueryEscape(cred.token), "")
		if got != http.StatusNotFound {
			fail("atom-"+cred.name, http.MethodGet, "/api/v1/feeds/atom", got, "404")
		}
	}

	if failures > 0 {
		t.Fatalf("%d non-JWT-credential authorization violation(s); see the mismatches above", failures)
	}
}

// davProbe is one request issued against the CardDAV/CalDAV surface by a named
// credential class during TestDAVSurfaceCredentialBoundary.
type davProbe struct {
	name   string
	method string
	path   string
}

// davRoutePathPrefix reduces a registered DAV route path to the family key the
// declared table below is written in terms of: the two WebDAV surfaces collapse
// their "/*path" catch-all to "/carddav/" and "/caldav/", the discovery
// redirects stay verbatim.
func davRoutePathPrefix(routePath string) string {
	if strings.HasPrefix(routePath, "/carddav") {
		return "/carddav/"
	}
	if strings.HasPrefix(routePath, "/caldav") {
		return "/caldav/"
	}
	return routePath // /.well-known/carddav, /.well-known/caldav
}

func TestDAVSurfaceCredentialBoundary(t *testing.T) {
	gin.SetMode(gin.TestMode)

	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	cfg := &config.Config{
		JWTSecretKey:     "authz-dav-cred-test-secret-key-that-is-long-enough",
		JWTExpiryHours:   96,
		ProfilePhotoDir:  t.TempDir(),
		FrontendURL:      "http://localhost:5173",
		Port:             "7300",
		ReminderTime:     "12:00",
		ReminderTimezone: "UTC",
		CardDAVEnabled:   true,
		CalDAVEnabled:    true,
	}

	middleware.ConfigureAPIRateLimiter(time.Microsecond, 1_000_000)

	// User A authenticates to the DAV surface with a password; user B holds
	// both scoped API tokens. A owns a contact whose data must never surface
	// through B's session (the "own collections only" assertion).
	pwHash, err := bcrypt.GenerateFromPassword([]byte("dav-a-password"), bcrypt.DefaultCost)
	require.NoError(t, err)
	userA := models.User{Username: "dav-alpha", Email: "dav-alpha@example.com", Password: string(pwHash), AllowDAVPassword: true}
	require.NoError(t, db.Create(&userA).Error)
	userB := models.User{Username: "dav-bravo", Email: "dav-bravo@example.com", Password: "unused-placeholder"}
	require.NoError(t, db.Create(&userB).Error)

	secretName := "AlphaOnlySecretContact"
	aContact := models.Contact{UserID: userA.ID, Firstname: secretName}
	require.NoError(t, db.Create(&aContact).Error)

	bFullToken := mintAPIToken(t, db, userB.ID, "full")
	bCardDAVToken := mintAPIToken(t, db, userB.ID, "carddav")

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	RegisterRoutes(router, cfg, db, nil)

	// --- completeness guard for the DAV surface -----------------------------
	// declaredDAVFamilies is this test's equivalent of buildTable: the exhaustive
	// set of DAV route families it knows about. The guard is bidirectional, the
	// same shape as the six-persona matrix's — a registered DAV route whose
	// family is not declared FAILS (a new surface can't silently skip these
	// credential types), and a declared family with no registered route fails as
	// stale.
	declaredDAVFamilies := map[string]bool{
		"/carddav/":            true,
		"/caldav/":             true,
		"/.well-known/carddav": true,
		"/.well-known/caldav":  true,
	}
	seenDAVFamilies := map[string]bool{}
	var undeclared []string
	for _, r := range router.Routes() {
		if !isDAVSurface(r.Path) {
			continue
		}
		fam := davRoutePathPrefix(r.Path)
		seenDAVFamilies[fam] = true
		if !declaredDAVFamilies[fam] {
			undeclared = append(undeclared, routeKey(r.Method, r.Path))
		}
	}
	require.Empty(t, undeclared,
		"registered DAV routes whose family is not declared in declaredDAVFamilies:\n  %v", undeclared)
	for fam := range declaredDAVFamilies {
		require.Truef(t, seenDAVFamilies[fam], "declared DAV family %q has no registered route (stale)", fam)
	}

	// The behavioural probes below; every one must fall under a registered DAV
	// family, so a typo'd path can't silently pass.
	probes := []davProbe{
		{name: "carddav-root", method: "PROPFIND", path: "/carddav/"},
		{name: "carddav-collection", method: "PROPFIND", path: "/carddav/addressbooks/dav-alpha/contacts/"},
		{name: "caldav-root", method: "PROPFIND", path: "/caldav/"},
		{name: "caldav-collection", method: "PROPFIND", path: "/caldav/calendars/dav-alpha/calendar/"},
		{name: "well-known-carddav", method: "GET", path: "/.well-known/carddav"},
		{name: "well-known-caldav", method: "GET", path: "/.well-known/caldav"},
	}
	for _, p := range probes {
		require.Truef(t, seenDAVFamilies[davRoutePathPrefix(p.path)],
			"probe %q targets %s, which is not a registered DAV route family", p.name, p.path)
	}

	// --- unauthenticated: the whole DAV surface is 401 ---------------------
	for _, p := range probes {
		if strings.HasPrefix(p.path, "/.well-known/") {
			continue // discovery redirect, deliberately unauthenticated
		}
		got, _ := dispatchNoAuth(router, p.method, p.path)
		require.Equal(t, http.StatusUnauthorized, got,
			"unauth %s %s should be 401", p.method, p.path)
	}

	// --- wrong password: 401, never admitted -----------------------------
	got, _ := dispatchBasic(router, "PROPFIND", "/carddav/", "dav-alpha", "not-the-password")
	require.Equal(t, http.StatusUnauthorized, got, "wrong password must be 401")

	// --- each DAV credential reaches the DAV root (not 401/403) ----------
	admittedOnDAV := func(label, method, path, user, pass string) {
		t.Helper()
		got, _ := dispatchBasic(router, method, path, user, pass)
		require.NotEqual(t, http.StatusUnauthorized, got, "%s: %s %s unexpectedly 401", label, method, path)
		require.NotEqual(t, http.StatusForbidden, got, "%s: %s %s unexpectedly 403", label, method, path)
	}
	admittedOnDAV("password", "PROPFIND", "/carddav/", "dav-alpha", "dav-a-password")
	admittedOnDAV("password", "PROPFIND", "/caldav/", "dav-alpha", "dav-a-password")
	admittedOnDAV("carddav-token", "PROPFIND", "/carddav/", "dav-bravo", bCardDAVToken)
	admittedOnDAV("carddav-token", "PROPFIND", "/caldav/", "dav-bravo", bCardDAVToken)
	admittedOnDAV("full-token", "PROPFIND", "/carddav/", "dav-bravo", bFullToken)

	// --- own collections only: B must never see A's contact --------------
	// B authenticates fine (so this is never a 401/403), but every DAV backend
	// query is scoped by the authenticated user id and every collection path is
	// derived from the authenticated username — so probing A's collection path
	// as B returns B's own (empty) view or a "not your collection" error, never
	// A's data. The security assertion is: auth succeeded AND nothing of A's
	// leaked into the response body.
	for _, probe := range []struct{ method, path string }{
		{"PROPFIND", "/carddav/addressbooks/dav-alpha/contacts/"},
		{"REPORT", "/carddav/addressbooks/dav-alpha/contacts/"},
		{"GET", "/carddav/addressbooks/dav-alpha/contacts/" + aContact.VCardUID + ".vcf"},
	} {
		status, body := dispatchBasic(router, probe.method, probe.path, "dav-bravo", bFullToken)
		require.NotEqualf(t, http.StatusUnauthorized, status, "%s %s: B is authenticated", probe.method, probe.path)
		require.NotEqualf(t, http.StatusForbidden, status, "%s %s: B is authenticated", probe.method, probe.path)
		require.NotContainsf(t, body, secretName,
			"%s %s leaked user A's contact name to user B (status %d)", probe.method, probe.path, status)
		require.NotContainsf(t, body, aContact.VCardUID,
			"%s %s leaked user A's contact UID to user B (status %d)", probe.method, probe.path, status)
	}
}

// dispatchNoAuth issues a request with no credential at all.
func dispatchNoAuth(router http.Handler, method, path string) (int, string) {
	req, err := http.NewRequest(method, path, http.NoBody)
	if err != nil {
		return 0, ""
	}
	req.RemoteAddr = uniqueTestClientIP() + ":1234"
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w.Code, w.Body.String()
}

// ── issue #3484: narrow-scope and credential-kind token matrix ────────────
//
// TestDAVSurfaceCredentialBoundary and TestAuthorizationMatrixNonJWTCredentials
// above answer "is a DAV credential accepted on REST?" and "does a full token
// match the cookie-JWT owner?". Issue #3484 asks the orthogonal question for
// every registered route: is a *valid* API token narrowed to one scope or one
// credential kind still denied, and denied for the intended typed reason rather
// than a bare 403? Four classifications:
//
//  1. api:read on every authenticated non-GET route (outside the admin group,
//     whose AdminMiddleware owns its own denial) → 403
//     auth_token_scope_required.
//  2. mcp-only on every authenticated /api/v1 route → 403 with that route's
//     typed reason: auth_token_scope_required on the protected group, or
//     admin_api_token_forbidden on the admin group (AdminMiddleware runs
//     before any method-scope guard there).
//  3. every credential-management route, for every token kind → 403. The
//     reason is auth_interactive_session_required when the token carries the
//     method's REST scope, and the typed scope/DAV reason when it does not:
//     RequireAPIScopeForMethod and AuthMiddleware deliberately run before
//     RequireInteractiveSessionForCredentials, so a narrower token is denied
//     for the first guard it fails. Either way the denial is typed and pinned.
//  4. every admin route, for every token kind → 403 admin_api_token_forbidden
//     (API-scope tokens) or the typed DAV scope reason.
//
// A route is never silently absent: each route lands in exactly one of "assert
// this reason" or "exempt, because <reason>" along each of the four axes. The
// completeness check fails in both directions — a registered route with no
// classification, or a classification for a route that no longer exists — and
// reconciles each axis's applicability against an independent predicate, so a
// route cannot be exempted by accident. Exemption reasons are carried on the
// classification and printed by the completeness failures.

type tokenAxis string

const (
	tokenAxisAPIReadOnWrite tokenAxis = "api:read on non-GET"
	tokenAxisMCPOnAPI       tokenAxis = "mcp-only on /api/v1"
	tokenAxisCredentialMgmt tokenAxis = "credential-management"
	tokenAxisAdmin          tokenAxis = "admin"
)

// tokenAxisExpectation is one route's outcome on one of the four axes. Exactly
// one shape is valid: applies=true (with wantReason, or dynamic=true when the
// expected reason depends on the credential kind), or applies=false with a
// non-empty exemption reason. Anything else fails completeness.
type tokenAxisExpectation struct {
	applies      bool
	dynamic      bool
	wantReason   string
	exemptReason string
}

func tokenAssert(reason string) tokenAxisExpectation {
	return tokenAxisExpectation{applies: true, wantReason: reason}
}

func tokenAssertByKind() tokenAxisExpectation {
	return tokenAxisExpectation{applies: true, dynamic: true}
}

func tokenExempt(reason string) tokenAxisExpectation {
	return tokenAxisExpectation{exemptReason: reason}
}

func (e tokenAxisExpectation) validate(axis tokenAxis, key string) error {
	switch {
	case e.applies && e.exemptReason != "":
		return fmt.Errorf("route %s is both asserted and exempt on the %s axis", key, axis)
	case !e.applies && e.exemptReason == "":
		return fmt.Errorf("route %s is missing from the %s classification — assert a typed reason or record why the route is exempt", key, axis)
	case e.applies && !e.dynamic && e.wantReason == "":
		return fmt.Errorf("route %s asserts on the %s axis with no pinned reason code", key, axis)
	case !e.applies && (e.dynamic || e.wantReason != ""):
		return fmt.Errorf("route %s is exempt on the %s axis (%q) but still carries an assertion", key, axis, e.exemptReason)
	}
	return nil
}

type tokenRouteClassification struct {
	readOnWrite tokenAxisExpectation
	mcpOnAPI    tokenAxisExpectation
	credMgmt    tokenAxisExpectation
	admin       tokenAxisExpectation
}

// splitRouteKey reverses routeKey's "METHOD /path" rendering.
func splitRouteKey(key string) (method, path string) {
	method, path, _ = strings.Cut(key, " ")
	return method, path
}

func classifyReadOnWrite(method string, row authzRow) tokenAxisExpectation {
	switch {
	case method == http.MethodGet || method == http.MethodHead || method == http.MethodOptions:
		return tokenExempt("safe method: api:read is exactly the scope the route requires, so the narrow-scope rule cannot apply")
	case row.class == classPublic:
		return tokenExempt("unauthenticated public route: AuthMiddleware is not installed, so no bearer token is read")
	case row.class == classAdmin:
		return tokenExempt("admin group has no RequireAPIScopeForMethod; AdminMiddleware denies every API token with admin_api_token_forbidden (the admin axis asserts that)")
	default:
		return tokenAssert(string(apperrors.ReasonAuthTokenScopeRequired))
	}
}

func classifyMCPOnAPI(path string, row authzRow) tokenAxisExpectation {
	switch {
	case !strings.HasPrefix(path, "/api/v1/"):
		return tokenExempt("outside /api/v1: health and discovery routes have no auth boundary, and /mcp is the one route where an mcp-only token is the intended credential")
	case row.class == classPublic:
		return tokenExempt("public /api/v1 route: AuthMiddleware is not installed, so no token can be denied")
	case row.class == classAdmin:
		return tokenAssert(string(apperrors.ReasonAdminAPITokenForbidden))
	default:
		return tokenAssert(string(apperrors.ReasonAuthTokenScopeRequired))
	}
}

func classifyCredentialManagement(path string) tokenAxisExpectation {
	if middleware.IsCredentialManagementRoute(path) {
		return tokenAssertByKind()
	}
	return tokenExempt("not a credential/identity-management route (middleware.IsCredentialManagementRoute is false)")
}

func classifyAdmin(row authzRow) tokenAxisExpectation {
	if row.class == classAdmin {
		return tokenAssertByKind()
	}
	return tokenExempt("not an admin route")
}

// tokenAxisApplies is the independent applicability predicate each axis is
// reconciled against. It is written separately from classify* so an accidental
// exemption (or an over-broad assertion) is caught below.
func tokenAxisApplies(axis tokenAxis, method, path string, row authzRow) bool {
	switch axis {
	case tokenAxisAPIReadOnWrite:
		return method != http.MethodGet && method != http.MethodHead && method != http.MethodOptions &&
			row.class != classPublic && row.class != classAdmin
	case tokenAxisMCPOnAPI:
		return strings.HasPrefix(path, "/api/v1/") && row.class != classPublic
	case tokenAxisCredentialMgmt:
		return middleware.IsCredentialManagementRoute(path)
	case tokenAxisAdmin:
		return strings.HasPrefix(path, "/api/v1/admin/")
	default:
		return false
	}
}

func buildTokenRouteClassifications(res seeded) map[string]tokenRouteClassification {
	table := buildTable(res)
	out := make(map[string]tokenRouteClassification, len(table))
	for key, row := range table {
		method, path := splitRouteKey(key)
		out[key] = tokenRouteClassification{
			readOnWrite: classifyReadOnWrite(method, row),
			mcpOnAPI:    classifyMCPOnAPI(path, row),
			credMgmt:    classifyCredentialManagement(path),
			admin:       classifyAdmin(row),
		}
	}
	return out
}

// mintScopedAPIToken is mintAPIToken for the explicit scope-set credential
// kinds (issue #2010). The legacy single-scope column cannot express api:read,
// api:write or caldav, so those rows need Scopes and a custom legacy marker.
func mintScopedAPIToken(t *testing.T, db *gorm.DB, userID uint, label string, scopes ...string) string {
	t.Helper()
	apiTokenSeq++
	raw := "mycorrhizal_scoped_" + label + "_u" + strconv.FormatUint(uint64(userID), 10) +
		"_n" + strconv.Itoa(apiTokenSeq)
	sum := sha256.Sum256([]byte(raw))
	expires := time.Now().Add(90 * 24 * time.Hour)
	require.NoError(t, db.Create(&models.ApiToken{
		UserID:    userID,
		Name:      label,
		TokenHash: hex.EncodeToString(sum[:]),
		Scope:     models.LegacyTokenScopeCustom,
		Scopes:    models.NormalizeTokenScopes(scopes),
		ExpiresAt: &expires,
	}).Error)
	return raw
}

// narrowTokenKind is one credential column of the four classifications.
type narrowTokenKind struct {
	name      string
	token     string
	apiRead   bool
	apiWrite  bool
	davReason string // non-empty: AuthMiddleware rejects it before any route guard
}

func (k narrowTokenKind) hasMethodScope(method string) bool {
	switch method {
	case http.MethodGet, http.MethodHead, http.MethodOptions:
		return k.apiRead
	default:
		return k.apiWrite
	}
}

// credentialRouteReason is the typed denial a credential-management route owes
// this token kind. AuthMiddleware's DAV-only rejection is first; then the
// method-scope guard; only a token that satisfies both reaches the interactive
// session gate that owns the route.
func credentialRouteReason(k narrowTokenKind, method string) string {
	if k.davReason != "" {
		return k.davReason
	}
	if k.hasMethodScope(method) {
		return string(apperrors.ReasonAuthInteractiveSessionRequired)
	}
	return string(apperrors.ReasonAuthTokenScopeRequired)
}

func adminRouteReason(k narrowTokenKind) string {
	if k.davReason != "" {
		return k.davReason
	}
	return string(apperrors.ReasonAdminAPITokenForbidden)
}

type tokenProbeResult struct {
	status int
	reason string
}

// dispatchToken issues a bearer request and decodes the error envelope's typed
// reason_code, so every assertion is on the reason rather than status alone.
func dispatchToken(router http.Handler, method, path, token string) tokenProbeResult {
	req, err := http.NewRequest(method, path, http.NoBody)
	if err != nil {
		return tokenProbeResult{status: 0}
	}
	req.RemoteAddr = uniqueTestClientIP() + ":1234"
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	var envelope struct {
		Error struct {
			ReasonCode string `json:"reason_code"`
		} `json:"error"`
	}
	_ = json.Unmarshal(w.Body.Bytes(), &envelope)
	return tokenProbeResult{status: w.Code, reason: envelope.Error.ReasonCode}
}

func TestAuthorizationMatrixNarrowScopeAndCredentialKinds(t *testing.T) {
	gin.SetMode(gin.TestMode)

	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	cfg := &config.Config{
		JWTSecretKey:     "authz-token-kind-test-secret-key-that-is-long-enough",
		JWTExpiryHours:   96,
		ProfilePhotoDir:  t.TempDir(),
		FrontendURL:      "http://localhost:5173",
		Port:             "7300",
		ReminderTime:     "12:00",
		ReminderTimezone: "UTC",
	}

	middleware.ConfigureAPIRateLimiter(time.Microsecond, 1_000_000)

	owner := models.User{Username: "token-kind-owner", Email: "token-kind-owner@example.com", Password: "password123"}
	require.NoError(t, db.Create(&owner).Error)

	// Six credential kinds. Every request below is expected to be denied before
	// a handler runs, so the tokens are never mutated mid-run (unlike the
	// revoke-all probe in the sibling test).
	fullKind := narrowTokenKind{name: "full", token: mintAPIToken(t, db, owner.ID, "full"), apiRead: true, apiWrite: true}
	apiReadKind := narrowTokenKind{name: "api:read", token: mintScopedAPIToken(t, db, owner.ID, "api-read", models.TokenScopeAPIRead), apiRead: true}
	apiWriteKind := narrowTokenKind{name: "api:write", token: mintScopedAPIToken(t, db, owner.ID, "api-write", models.TokenScopeAPIWrite), apiWrite: true}
	mcpKind := narrowTokenKind{name: "mcp", token: mintScopedAPIToken(t, db, owner.ID, "mcp", models.TokenScopeMCP)}
	cardDAVKind := narrowTokenKind{name: "carddav", token: mintScopedAPIToken(t, db, owner.ID, "carddav", models.TokenScopeCardDAV), davReason: string(apperrors.ReasonAuthTokenScopedCardDAV)}
	calDAVKind := narrowTokenKind{name: "caldav", token: mintScopedAPIToken(t, db, owner.ID, "caldav", models.TokenScopeCalDAV), davReason: string(apperrors.ReasonAuthTokenScopedCalDAV)}
	kinds := []narrowTokenKind{fullKind, apiReadKind, apiWriteKind, mcpKind, cardDAVKind, calDAVKind}

	res := seedResources(t, db, owner.ID)
	table := buildTable(res)
	classes := buildTokenRouteClassifications(res)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	// DAV disabled on purpose: this is the REST surface, exactly like the
	// sibling non-JWT credential test.
	RegisterRoutes(router, cfg, db, nil)

	registered := map[string]gin.RouteInfo{}
	for _, r := range router.Routes() {
		if isDAVSurface(r.Path) {
			continue
		}
		registered[routeKey(r.Method, r.Path)] = r
	}

	// --- completeness: every route is classified on every axis, and no
	// classification is stale ------------------------------------------------
	var missing, stale []string
	for key := range registered {
		if _, ok := classes[key]; !ok {
			missing = append(missing, key)
		}
	}
	for key := range classes {
		if _, ok := registered[key]; !ok {
			stale = append(stale, key)
		}
	}
	sort.Strings(missing)
	sort.Strings(stale)
	require.Empty(t, missing,
		"registered routes with no narrow-scope/credential-kind classification — add an assertion or a reasoned exemption:\n  %s", strings.Join(missing, "\n  "))
	require.Empty(t, stale,
		"token classifications with no matching registered route:\n  %s", strings.Join(stale, "\n  "))

	// Every axis must be exactly one of assert / exempt-with-reason, never a
	// silent zero value.
	var unclassified []string
	for _, key := range sortedRouteKeys(registered) {
		cls := classes[key]
		for _, axis := range []struct {
			name tokenAxis
			e    tokenAxisExpectation
		}{
			{tokenAxisAPIReadOnWrite, cls.readOnWrite},
			{tokenAxisMCPOnAPI, cls.mcpOnAPI},
			{tokenAxisCredentialMgmt, cls.credMgmt},
			{tokenAxisAdmin, cls.admin},
		} {
			if err := axis.e.validate(axis.name, key); err != nil {
				unclassified = append(unclassified, err.Error())
			}
		}
	}
	sort.Strings(unclassified)
	require.Empty(t, unclassified, "incomplete token classification:\n  %s", strings.Join(unclassified, "\n  "))

	// Reconcile each axis against its independent applicability predicate: a
	// route that is exempt where the predicate says the axis applies (or
	// asserted where it does not) is a mis-classification, not a pass.
	var drift []string
	for _, key := range sortedRouteKeys(registered) {
		method, path := splitRouteKey(key)
		row := table[key]
		cls := classes[key]
		for _, axis := range []struct {
			name    tokenAxis
			applies bool
		}{
			{tokenAxisAPIReadOnWrite, cls.readOnWrite.applies},
			{tokenAxisMCPOnAPI, cls.mcpOnAPI.applies},
			{tokenAxisCredentialMgmt, cls.credMgmt.applies},
			{tokenAxisAdmin, cls.admin.applies},
		} {
			want := tokenAxisApplies(axis.name, method, path, row)
			if axis.applies != want {
				drift = append(drift, fmt.Sprintf("%s: %s applies=%v, applicability predicate=%v", key, axis.name, axis.applies, want))
			}
		}
	}
	sort.Strings(drift)
	require.Empty(t, drift, "token classification disagrees with its applicability predicate:\n  %s", strings.Join(drift, "\n  "))

	// --- probe every asserted route ------------------------------------------
	failures := 0
	probe := func(kind narrowTokenKind, method, path, wantReason string) {
		got := dispatchToken(router, method, path, kind.token)
		if got.status != http.StatusForbidden || got.reason != wantReason {
			failures++
			t.Errorf("%-9s %-6s %s -> %d reason=%q (want 403 reason=%q)",
				kind.name, method, path, got.status, got.reason, wantReason)
		}
	}

	for _, r := range router.Routes() {
		if isDAVSurface(r.Path) {
			continue
		}
		key := routeKey(r.Method, r.Path)
		row := table[key]
		cls := classes[key]
		path := r.Path
		if row.probe != "" {
			path = row.probe
		}

		// 1. api:read on every asserted non-GET route.
		if cls.readOnWrite.applies {
			probe(apiReadKind, r.Method, path, cls.readOnWrite.wantReason)
		}

		// 2. mcp-only on every asserted /api/v1 route.
		if cls.mcpOnAPI.applies {
			probe(mcpKind, r.Method, path, cls.mcpOnAPI.wantReason)
		}

		// 3. every credential-management route, for every token kind.
		if cls.credMgmt.applies {
			for _, kind := range kinds {
				probe(kind, r.Method, path, credentialRouteReason(kind, r.Method))
			}
		}

		// 4. every admin route, for every token kind.
		if cls.admin.applies {
			for _, kind := range kinds {
				probe(kind, r.Method, path, adminRouteReason(kind))
			}
		}
	}

	if failures > 0 {
		t.Fatalf("%d narrow-scope/credential-kind authorization violation(s); see the mismatches above", failures)
	}
}

func sortedRouteKeys(registered map[string]gin.RouteInfo) []string {
	keys := make([]string, 0, len(registered))
	for key := range registered {
		keys = append(keys, key)
	}
	sort.Strings(keys)
	return keys
}
