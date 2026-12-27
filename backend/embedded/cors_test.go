package embedded

import (
	"io/fs"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

const corsTestFrontendOrigin = "https://frontend.example"

func newCORSRealRouter(t *testing.T) (*gin.Engine, *config.Config) {
	t.Helper()
	gin.SetMode(gin.TestMode)
	cfg := newTestConfig(t, config.DeploymentServer)
	cfg.FrontendURL = corsTestFrontendOrigin
	db := dbtest.New(t)
	router, _, err := buildRouter(cfg, db)
	require.NoError(t, err)
	return router, cfg
}

func parseHeaderList(value string) map[string]bool {
	out := map[string]bool{}
	for _, part := range strings.Split(value, ",") {
		name := strings.ToLower(strings.TrimSpace(part))
		if name != "" {
			out[name] = true
		}
	}
	return out
}

func assertHeaderListContainsAll(t *testing.T, headerName, value string, expected []string) {
	t.Helper()
	got := parseHeaderList(value)
	for _, want := range expected {
		assert.True(t, got[strings.ToLower(want)], "%s must include %q; got %q", headerName, want, value)
	}
}

// TestCORSAllowHeaders_PreflightAllowsAPIRequestHeaders is the #4100 preflight
// scenario: from FRONTEND_URL, a preflight asking for the API's request headers
// — including Idempotency-Key, X-Client-Version and X-Request-ID — must be
// allowed, while the unused conditional-date headers stay out of the allowlist.
func TestCORSAllowHeaders_PreflightAllowsAPIRequestHeaders(t *testing.T) {
	router, _ := newCORSRealRouter(t)

	req := httptest.NewRequest(http.MethodOptions, "/api/v1/share-grants", nil)
	req.Header.Set("Origin", corsTestFrontendOrigin)
	req.Header.Set("Access-Control-Request-Method", http.MethodPost)
	req.Header.Set("Access-Control-Request-Headers", "authorization, content-type, idempotency-key, x-client-version, x-request-id")
	req.RemoteAddr = "127.0.0.1:1234"
	rec := httptest.NewRecorder()
	router.ServeHTTP(rec, req)

	assert.Equal(t, http.StatusNoContent, rec.Code)
	assert.Equal(t, corsTestFrontendOrigin, rec.Header().Get("Access-Control-Allow-Origin"))
	assert.Equal(t, "true", rec.Header().Get("Access-Control-Allow-Credentials"))

	allowed := rec.Header().Get("Access-Control-Allow-Headers")
	assertHeaderListContainsAll(t, "Access-Control-Allow-Headers", allowed, []string{
		"Origin",
		"Content-Type",
		"Authorization",
		"Depth",
		"If-Match",
		"If-None-Match",
		"Idempotency-Key",
		"X-Client-Version",
		"X-Request-ID",
	})
	allowedSet := parseHeaderList(allowed)
	assert.False(t, allowedSet["if-modified-since"], "If-Modified-Since is not used by the API and must not be added")
	assert.False(t, allowedSet["if-unmodified-since"], "If-Unmodified-Since is not used by the API and must not be added")
}

// TestCORSExposeHeaders_SuccessfulAPIResponseReadable is the #4100 response
// scenario: a successful cross-origin API request must expose every response
// header the web client reads, including the custom X-Mycorrhizal-* headers.
func TestCORSExposeHeaders_SuccessfulAPIResponseReadable(t *testing.T) {
	gin.SetMode(gin.TestMode)
	cfg := newTestConfig(t, config.DeploymentServer)
	cfg.FrontendURL = corsTestFrontendOrigin
	db := dbtest.New(t)
	router, _, err := buildRouter(cfg, db)
	require.NoError(t, err)

	user := models.User{
		Username: "cors-owner",
		Email:    "cors-owner@example.com",
		Password: "password123!A",
	}
	require.NoError(t, db.Create(&user).Error)
	token, err := services.IssueSession(db, user, cfg, "", "")
	require.NoError(t, err)

	req := httptest.NewRequest(http.MethodGet, "/api/v1/contacts", nil)
	req.Header.Set("Origin", corsTestFrontendOrigin)
	req.Header.Set("Authorization", "Bearer "+token)
	req.RemoteAddr = "127.0.0.1:1234"
	rec := httptest.NewRecorder()
	router.ServeHTTP(rec, req)

	require.Equal(t, http.StatusOK, rec.Code, rec.Body.String())
	assert.Equal(t, corsTestFrontendOrigin, rec.Header().Get("Access-Control-Allow-Origin"))
	assertHeaderListContainsAll(t, "Access-Control-Expose-Headers", rec.Header().Get("Access-Control-Expose-Headers"), []string{
		"Content-Length",
		"Content-Disposition",
		"ETag",
		"Retry-After",
		"X-Request-ID",
		"X-Mycorrhizal-Auth-Error",
		"X-Mycorrhizal-Export-Loss-Report",
		"X-Mycorrhizal-Bundle-Version",
		"X-Mycorrhizal-Bundle-Contacts",
		"X-Mycorrhizal-Bundle-Photos",
		"X-Mycorrhizal-Bundle-Photos-Omitted",
		"X-Mycorrhizal-Bundle-Images",
		"X-Mycorrhizal-Bundle-Images-Omitted",
		"X-Mycorrhizal-Bundle-Attachments-Omitted",
		"X-Mycorrhizal-Bundle-Max-Bytes",
		"Idempotency-Replayed",
		"Deprecation",
		"Sunset",
		"Link",
	})
}

// TestCORSAllowHeaders_OtherOriginsRefused pins that widening the header
// allow/expose lists did not widen the origin allowlist.
func TestCORSAllowHeaders_OtherOriginsRefused(t *testing.T) {
	router, _ := newCORSRealRouter(t)

	req := httptest.NewRequest(http.MethodOptions, "/api/v1/share-grants", nil)
	req.Header.Set("Origin", "https://evil.example")
	req.Header.Set("Access-Control-Request-Method", http.MethodPost)
	req.Header.Set("Access-Control-Request-Headers", "authorization, content-type, idempotency-key")
	req.RemoteAddr = "127.0.0.1:1234"
	rec := httptest.NewRecorder()
	router.ServeHTTP(rec, req)

	assert.Empty(t, rec.Header().Get("Access-Control-Allow-Origin"), "an origin other than FRONTEND_URL must not be allowed")
	assert.Empty(t, rec.Header().Get("Access-Control-Allow-Headers"), "a refused origin must not receive an allowed-headers list")
}

// TestCORSExposeHeaders_CoversEveryCustomResponseHeader is the #4100 drift
// guard: every quoted X-Mycorrhizal-* header literal in non-test backend Go
// source must be exposed by CORS unless it is explicitly an outbound-request
// header (not a response header).
func TestCORSExposeHeaders_CoversEveryCustomResponseHeader(t *testing.T) {
	router, _ := newCORSRealRouter(t)

	req := httptest.NewRequest(http.MethodGet, "/health", nil)
	req.Header.Set("Origin", corsTestFrontendOrigin)
	req.RemoteAddr = "127.0.0.1:1234"
	rec := httptest.NewRecorder()
	router.ServeHTTP(rec, req)
	require.Equal(t, http.StatusOK, rec.Code, rec.Body.String())
	exposed := parseHeaderList(rec.Header().Get("Access-Control-Expose-Headers"))

	// X-Mycorrhizal-Event is sent on outbound webhook deliveries
	// (services/webhook_service.go), never emitted as an API response header.
	outboundRequestOnly := map[string]bool{
		"x-mycorrhizal-event": true,
	}
	headerLiteral := regexp.MustCompile(`"(X-Mycorrhizal-[A-Za-z0-9-]+)"`)

	backendRoot, err := filepath.Abs("..")
	require.NoError(t, err)
	found := map[string]string{} // lower-case header -> first file where seen
	err = filepath.WalkDir(backendRoot, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.IsDir() {
			if d.Name() == "testdata" {
				return filepath.SkipDir
			}
			return nil
		}
		if !strings.HasSuffix(path, ".go") || strings.HasSuffix(path, "_test.go") {
			return nil
		}
		data, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		for _, match := range headerLiteral.FindAllSubmatch(data, -1) {
			name := string(match[1])
			found[strings.ToLower(name)] = path
		}
		return nil
	})
	require.NoError(t, err)
	require.NotEmpty(t, found, "the drift scan must find the backend's custom X-Mycorrhizal-* headers")

	for header, file := range found {
		if outboundRequestOnly[header] {
			continue
		}
		assert.True(t, exposed[header],
			"custom response header %q (found in %s) is not listed in CORS Access-Control-Expose-Headers (%q)",
			header, file, rec.Header().Get("Access-Control-Expose-Headers"))
	}
}
