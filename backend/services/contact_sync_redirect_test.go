package services

import (
	"context"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync"
	"testing"

	"mycorrhizal/internal/logtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3451: Go's default redirect policy turns a redirected REPORT or
// PROPFIND into a GET, which then fails as a misleading "unreachable". A
// method-changing redirect (301/302/303) on a DAV request must be reported as
// a typed ErrDAVRedirect; 307/308 keep the method and are followed.

// davRequestLog records the requests a handler saw (method + credentials).
type davRequestLog struct {
	mu   sync.Mutex
	reqs []davLoggedRequest
}

type davLoggedRequest struct {
	method, auth string
}

func (l *davRequestLog) wrap(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		l.mu.Lock()
		l.reqs = append(l.reqs, davLoggedRequest{method: r.Method, auth: r.Header.Get("Authorization")})
		l.mu.Unlock()
		next.ServeHTTP(w, r)
	})
}

func (l *davRequestLog) snapshot() []davLoggedRequest {
	l.mu.Lock()
	defer l.mu.Unlock()
	return append([]davLoggedRequest(nil), l.reqs...)
}

// newRedirectServer answers every request with status and a Location that
// swaps in the target origin, keeping the request path.
func newRedirectServer(t *testing.T, status int, targetOrigin string) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Location", targetOrigin+r.URL.RequestURI())
		w.WriteHeader(status)
	}))
	t.Cleanup(srv.Close)
	return srv
}

// localhostAlias rewrites a 127.0.0.1 URL to the hostname "localhost": the same
// listener, but a different host as far as credential forwarding is concerned.
func localhostAlias(t *testing.T, raw string) string {
	t.Helper()
	u, err := url.Parse(raw)
	require.NoError(t, err)
	u.Host = "localhost:" + u.Port()
	return u.String()
}

func TestContactSync_MethodChangingRedirectIsTypedAndNeverFollowed(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test legitimately logs: subscription sync failed")
	for _, status := range []int{http.StatusMovedPermanently, http.StatusFound, http.StatusSeeOther} {
		t.Run(http.StatusText(status), func(t *testing.T) {
			db, cfg, user := setupCardDAVLifecycle(t)
			fake := newFakeCardDAVServer(t, "/addressbooks/test/contacts/")
			defer fake.Close()
			log := &davRequestLog{}
			fake.Server.Config.Handler = log.wrap(fake.Server.Config.Handler)

			redirector := newRedirectServer(t, status, strings.TrimSuffix(fake.bookURL(), "/addressbooks/test/contacts/"))
			sub := newFakeSubscription(t, db, cfg, user.ID, redirector.URL+"/addressbooks/test/contacts/")

			_, err := NewContactSyncService(false).SyncSubscription(context.Background(), db, cfg, sub)
			var redirect *ErrDAVRedirect
			require.ErrorAs(t, err, &redirect)
			assert.Equal(t, fake.bookURL(), redirect.Location)
			assert.Equal(t, status, redirect.Status)
			assert.Empty(t, log.snapshot(), "the redirect target must not be contacted at all, least of all with a GET")

			require.NoError(t, db.First(sub, sub.ID).Error)
			assert.Equal(t, "redirected", sub.TerminalReason)
			assert.JSONEq(t, `{"url":"`+fake.bookURL()+`"}`, sub.TerminalReasonParams)
		})
	}
}

func TestContactSync_MethodPreservingRedirectIsFollowed(t *testing.T) {
	for _, status := range []int{http.StatusTemporaryRedirect, http.StatusPermanentRedirect} {
		t.Run(http.StatusText(status), func(t *testing.T) {
			db, cfg, user := setupCardDAVLifecycle(t)
			fake := newFakeCardDAVServer(t, "/addressbooks/test/contacts/")
			defer fake.Close()
			fake.seedCard("/addressbooks/test/contacts/alice.vcf", lifecycleCard(t, "alice-uid", "Alice", "Wonderland", "alice@example.com"))
			log := &davRequestLog{}
			fake.Server.Config.Handler = log.wrap(fake.Server.Config.Handler)

			redirector := newRedirectServer(t, status, strings.TrimSuffix(fake.bookURL(), "/addressbooks/test/contacts/"))
			sub := newFakeSubscription(t, db, cfg, user.ID, redirector.URL+"/addressbooks/test/contacts/")

			stats := syncFake(t, db, cfg, sub)
			assert.Equal(t, 1, stats.Created)
			assert.Equal(t, 1, fake.counts.SyncCollection, "the REPORT itself must reach the target")
			for _, r := range log.snapshot() {
				assert.NotEqual(t, http.MethodGet, r.method, "a redirect must never downgrade a DAV request to GET")
			}
		})
	}
}

func TestContactSync_CrossHostRedirectNeverReceivesCredentials(t *testing.T) {
	db, cfg, user := setupCardDAVLifecycle(t)
	fake := newFakeCardDAVServer(t, "/addressbooks/test/contacts/")
	defer fake.Close()
	log := &davRequestLog{}
	fake.Server.Config.Handler = log.wrap(fake.Server.Config.Handler)

	other := strings.TrimSuffix(localhostAlias(t, fake.bookURL()), "/addressbooks/test/contacts/")
	redirector := newRedirectServer(t, http.StatusTemporaryRedirect, other)
	sub := newContactTestSubscription(t, db, cfg, user.ID, redirector.URL+"/addressbooks/test/contacts/", "alice", "s3cret")

	_, err := NewContactSyncService(false).SyncSubscription(context.Background(), db, cfg, sub)
	require.NoError(t, err)
	seen := log.snapshot()
	require.NotEmpty(t, seen, "the redirect must be followed for the test to mean anything")
	for _, r := range seen {
		assert.Empty(t, r.auth, "credentials must never be sent to a different host")
	}
}

func TestDAVCheckRedirect(t *testing.T) {
	mk := func(raw, auth string) *http.Request {
		r, err := http.NewRequest("REPORT", raw, nil)
		require.NoError(t, err)
		if auth != "" {
			r.Header.Set("Authorization", auth)
		}
		return r
	}
	first := mk("https://dav.example.com/a/", "Basic abc")

	t.Run("same host keeps credentials (http to https upgrade)", func(t *testing.T) {
		next := mk("https://dav.example.com/b/", "Basic abc")
		require.NoError(t, davCheckRedirect(next, []*http.Request{first}))
		assert.Equal(t, "Basic abc", next.Header.Get("Authorization"))
	})
	t.Run("a subdomain is a different host", func(t *testing.T) {
		next := mk("https://sub.dav.example.com/b/", "Basic abc")
		require.NoError(t, davCheckRedirect(next, []*http.Request{first}))
		assert.Empty(t, next.Header.Get("Authorization"))
	})
	t.Run("an unrelated host loses credentials", func(t *testing.T) {
		next := mk("https://evil.example.net/b/", "Basic abc")
		require.NoError(t, davCheckRedirect(next, []*http.Request{first}))
		assert.Empty(t, next.Header.Get("Authorization"))
	})
	t.Run("redirect loops stop at ten hops", func(t *testing.T) {
		via := make([]*http.Request, 10)
		for i := range via {
			via[i] = first
		}
		assert.Error(t, davCheckRedirect(mk("https://dav.example.com/z/", ""), via))
	})
}

func TestNewDAVRedirectError(t *testing.T) {
	req, err := http.NewRequest("PROPFIND", "https://dav.example.com/a/b/", nil)
	require.NoError(t, err)
	resp := func(status int, loc string) *http.Response {
		h := http.Header{}
		if loc != "" {
			h.Set("Location", loc)
		}
		return &http.Response{StatusCode: status, Header: h}
	}

	t.Run("relative Location resolves against the request and drops userinfo", func(t *testing.T) {
		got := newDAVRedirectError(req, resp(http.StatusMovedPermanently, "/dav/b/"))
		require.NotNil(t, got)
		assert.Equal(t, "https://dav.example.com/dav/b/", got.Location)
		got = newDAVRedirectError(req, resp(http.StatusFound, "https://user:pw@other.example.org/x/"))
		require.NotNil(t, got)
		assert.Equal(t, "https://other.example.org/x/", got.Location)
	})
	t.Run("GET and HEAD are left to the client", func(t *testing.T) {
		get, _ := http.NewRequest(http.MethodGet, "https://dav.example.com/a", nil)
		assert.Nil(t, newDAVRedirectError(get, resp(http.StatusMovedPermanently, "/b")))
	})
	t.Run("method-preserving and non-redirect statuses are not errors", func(t *testing.T) {
		assert.Nil(t, newDAVRedirectError(req, resp(http.StatusTemporaryRedirect, "/b")))
		assert.Nil(t, newDAVRedirectError(req, resp(http.StatusOK, "")))
	})
	t.Run("an unparseable or oversized Location carries no URL", func(t *testing.T) {
		got := newDAVRedirectError(req, resp(http.StatusFound, "http://[::1"))
		require.NotNil(t, got)
		assert.Empty(t, got.Location)
		got = newDAVRedirectError(req, resp(http.StatusFound, "https://dav.example.com/"+strings.Repeat("a", maxDAVRedirectLocation)))
		require.NotNil(t, got)
		assert.Empty(t, got.Location)
	})
	t.Run("the error text names the target, or says there was none", func(t *testing.T) {
		assert.Contains(t, (&ErrDAVRedirect{Status: 301, Location: "https://x.example/"}).Error(), "https://x.example/")
		assert.Contains(t, (&ErrDAVRedirect{Status: 302}).Error(), "without a usable location")
	})
	t.Run("a missing or non-http Location carries no URL", func(t *testing.T) {
		got := newDAVRedirectError(req, resp(http.StatusMovedPermanently, ""))
		require.NotNil(t, got)
		assert.Empty(t, got.Location)
		got = newDAVRedirectError(req, resp(http.StatusMovedPermanently, "javascript:alert(1)"))
		require.NotNil(t, got)
		assert.Empty(t, got.Location)
	})
}
