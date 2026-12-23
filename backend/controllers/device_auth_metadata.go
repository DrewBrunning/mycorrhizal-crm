package controllers

import (
	"encoding/json"
	"net/http"
	"net/url"
	"strings"

	"mycorrhizal/config"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
)

// DeviceAuthMetadataPath is where RFC 8414 Authorization Server Metadata lives
// for an issuer without a path component.
const DeviceAuthMetadataPath = "/.well-known/oauth-authorization-server"

// deviceAuthMetadata is the RFC 8414 Authorization Server Metadata document,
// advertising the RFC 8628 device authorization endpoints (RFC 8628 §4).
// There is no authorization endpoint (no grant here uses one), so
// authorization_endpoint is omitted (RFC 8414 §2 "REQUIRED unless no grant
// types are supported that use the authorization endpoint") and the REQUIRED
// response_types_supported is empty. Every client is an unregistered public
// client, so there is no registration endpoint and the only token-endpoint
// authentication method is "none".
type deviceAuthMetadata struct {
	Issuer                            string   `json:"issuer"`
	DeviceAuthorizationEndpoint       string   `json:"device_authorization_endpoint"`
	TokenEndpoint                     string   `json:"token_endpoint"`
	GrantTypesSupported               []string `json:"grant_types_supported"`
	ResponseTypesSupported            []string `json:"response_types_supported"`
	TokenEndpointAuthMethodsSupported []string `json:"token_endpoint_auth_methods_supported"`
	ScopesSupported                   []string `json:"scopes_supported"`
}

// deviceAuthIssuer returns the RFC 8414 issuer identifier for this instance:
// FRONTEND_URL when it is an https URL with no path, query or fragment (RFC
// 8414 §2, and §3 for a document served at the root well-known path), else
// "". It is read from configuration only, never from the request, so a
// spoofed Host header cannot point a client's token request elsewhere.
func deviceAuthIssuer(frontendURL string) string {
	u, err := url.Parse(strings.TrimSpace(frontendURL))
	if err != nil || u.Scheme != "https" || u.Host == "" || u.User != nil ||
		u.RawQuery != "" || u.Fragment != "" || u.ForceQuery || strings.Trim(u.Path, "/") != "" {
		return ""
	}
	return "https://" + u.Host
}

// DeviceAuthMetadataHandler serves GET /.well-known/oauth-authorization-server
// (issue #3440). The document is built once from configuration; without an
// https FRONTEND_URL there is no conformant issuer and the route answers a
// bare 404, like /.well-known/assetlinks.json when its feature is off.
func DeviceAuthMetadataHandler(cfg *config.Config) gin.HandlerFunc {
	var body []byte
	if issuer := deviceAuthIssuer(cfg.FrontendURL); issuer != "" {
		body, _ = json.Marshal(deviceAuthMetadata{ // a struct of strings and string slices always marshals
			Issuer:                            issuer,
			DeviceAuthorizationEndpoint:       issuer + "/api/v1/device-auth",
			TokenEndpoint:                     issuer + "/api/v1/device-auth/token",
			GrantTypesSupported:               []string{models.DeviceAuthGrantType},
			ResponseTypesSupported:            []string{},
			TokenEndpointAuthMethodsSupported: []string{"none"},
			ScopesSupported:                   models.AllTokenScopes,
		})
	}
	return func(c *gin.Context) {
		if body == nil {
			c.Status(http.StatusNotFound)
			return
		}
		c.Header("Cache-Control", "no-cache")
		c.Data(http.StatusOK, "application/json; charset=utf-8", body)
	}
}
