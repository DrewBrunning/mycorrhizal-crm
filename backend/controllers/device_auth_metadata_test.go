package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3440 follow-up: RFC 8414 Authorization Server Metadata advertising
// the RFC 8628 device authorization endpoints (RFC 8628 §4).

func getMetadata(t *testing.T, frontendURL, host string) *httptest.ResponseRecorder {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	r := gin.New()
	r.GET("/.well-known/oauth-authorization-server", DeviceAuthMetadataHandler(&config.Config{FrontendURL: frontendURL}))
	req := httptest.NewRequest(http.MethodGet, "/.well-known/oauth-authorization-server", nil)
	if host != "" {
		req.Host = host
	}
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)
	return w
}

// RFC 8414 §2/§3 + RFC 8628 §4: an https issuer publishes its metadata with
// the device and token endpoints, the device_code grant, public clients only,
// the API-token scopes, and no authorization or registration endpoint (no
// grant here uses them).
func TestDeviceAuthMetadata_PublishedForHTTPSIssuer(t *testing.T) {
	w := getMetadata(t, "https://crm.example.com/", "")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Equal(t, "application/json; charset=utf-8", w.Header().Get("Content-Type"))
	assert.Equal(t, "no-cache", w.Header().Get("Cache-Control"))

	var raw map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))
	assert.Equal(t, "https://crm.example.com", raw["issuer"], "RFC 8414 §3.3: identical to the issuer the well-known URL was built from")
	assert.Equal(t, "https://crm.example.com/api/v1/device-auth", raw["device_authorization_endpoint"])
	assert.Equal(t, "https://crm.example.com/api/v1/device-auth/token", raw["token_endpoint"])
	assert.Equal(t, []any{models.DeviceAuthGrantType}, raw["grant_types_supported"])
	assert.Equal(t, []any{"none"}, raw["token_endpoint_auth_methods_supported"])
	assert.Equal(t, []any{}, raw["response_types_supported"], "REQUIRED by RFC 8414; empty because there is no authorization endpoint")
	scopes := make([]any, 0, len(models.AllTokenScopes))
	for _, s := range models.AllTokenScopes {
		scopes = append(scopes, s)
	}
	assert.Equal(t, scopes, raw["scopes_supported"])
	for _, absent := range []string{"authorization_endpoint", "registration_endpoint", "code_challenge_methods_supported"} {
		assert.NotContains(t, raw, absent)
	}
}

// A non-default port and a private host are fine: RFC 8414 only needs https.
func TestDeviceAuthMetadata_AllowsPortAndPrivateHost(t *testing.T) {
	w := getMetadata(t, "https://crm.lan:8443", "")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var md struct {
		Issuer string `json:"issuer"`
		Token  string `json:"token_endpoint"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &md))
	assert.Equal(t, "https://crm.lan:8443", md.Issuer)
	assert.Equal(t, "https://crm.lan:8443/api/v1/device-auth/token", md.Token)
}

// The issuer comes only from FRONTEND_URL: a spoofed Host header cannot
// redirect a client's token request (RFC 8414 §6 / §3.3 issuer validation).
func TestDeviceAuthMetadata_IgnoresRequestHost(t *testing.T) {
	w := getMetadata(t, "https://crm.example.com", "evil.example.net")
	require.Equal(t, http.StatusOK, w.Code)
	assert.NotContains(t, w.Body.String(), "evil.example.net")
}

// RFC 8414 §2: the issuer MUST be an https URL with no query or fragment,
// and a root-served document needs an issuer without a path (§3). Without
// such a FRONTEND_URL there is no conformant document to serve: bare 404.
func TestDeviceAuthMetadata_NotPublishedWithoutHTTPSRootIssuer(t *testing.T) {
	for _, fu := range []string{"", "*", "http://crm.example.com", "https://crm.example.com/crm", "https://crm.example.com/?a=b", "https://crm.example.com/#x", "https://", "not a url"} {
		t.Run(fu, func(t *testing.T) {
			w := getMetadata(t, fu, "crm.example.com")
			assert.Equal(t, http.StatusNotFound, w.Code)
			assert.Empty(t, w.Body.String())
		})
	}
}
