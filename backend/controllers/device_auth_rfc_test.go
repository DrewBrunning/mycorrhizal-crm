package controllers

import (
	"encoding/json"
	"net/http"
	"net/url"
	"strings"
	"testing"
	"time"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3440: the RFC 8628 / RFC 6749 wire contract of the two public
// device-authorization endpoints, one test per normative requirement. The
// section each test pins is in its name's comment.

func tokenForm(deviceCode string) url.Values {
	return url.Values{
		"grant_type":  {models.DeviceAuthGrantType},
		"device_code": {deviceCode},
		"client_id":   {deviceAuthTestClient},
	}
}

func without(v url.Values, key string) url.Values {
	out := url.Values{}
	for k, vs := range v {
		if k != key {
			out[k] = vs
		}
	}
	return out
}

// RFC 8628 §3.4: grant_type, device_code and client_id are each REQUIRED; a
// request missing one is invalid_request naming it (RFC 6749 §5.2).
func TestDeviceAuthRFC_TokenRequestRequiresEveryParameter(t *testing.T) {
	e := newDeviceAuthEnv(t)
	resp := e.start("Pixel 8a")
	for _, field := range []string{"grant_type", "device_code", "client_id"} {
		t.Run(field, func(t *testing.T) {
			got := assertOAuthError(t, e.form("/device-auth/token", without(tokenForm(resp.DeviceCode), field), nil),
				http.StatusBadRequest, "invalid_request", "auth_device_auth_invalid_request")
			assert.Equal(t, field, got.ReasonParams["field"])
		})
	}
}

// RFC 6749 §5.2: a grant_type the server does not support is
// unsupported_grant_type.
func TestDeviceAuthRFC_OtherGrantTypeIsUnsupported(t *testing.T) {
	e := newDeviceAuthEnv(t)
	resp := e.start("Pixel 8a")
	f := tokenForm(resp.DeviceCode)
	f.Set("grant_type", "authorization_code")
	assertOAuthError(t, e.form("/device-auth/token", f, nil), http.StatusBadRequest, "unsupported_grant_type", "auth_device_auth_unsupported_grant_type")
}

// RFC 6749 §3.1/§3.2: a parameter sent more than once is invalid_request, on
// both endpoints.
func TestDeviceAuthRFC_RepeatedParameterIsInvalidRequest(t *testing.T) {
	e := newDeviceAuthEnv(t)
	got := assertOAuthError(t, e.form("/device-auth", url.Values{"client_id": {"a", "b"}}, nil),
		http.StatusBadRequest, "invalid_request", "auth_device_auth_invalid_request")
	assert.Equal(t, "client_id", got.ReasonParams["field"])

	resp := e.start("Pixel 8a")
	f := tokenForm(resp.DeviceCode)
	f.Add("device_code", resp.DeviceCode)
	assertOAuthError(t, e.form("/device-auth/token", f, nil), http.StatusBadRequest, "invalid_request", "auth_device_auth_invalid_request")
}

// RFC 6749 §3.1: parameters sent without a value are treated as omitted, and
// unrecognized parameters are ignored.
func TestDeviceAuthRFC_EmptyParametersAreOmittedAndUnknownOnesIgnored(t *testing.T) {
	e := newDeviceAuthEnv(t)
	w := e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}, "scope": {""}, "audience": {"x"}, "name": {""}}, nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var row models.DeviceAuthorization
	require.NoError(t, e.db.First(&row).Error)
	assert.Equal(t, models.FullTokenScopes, row.ScopeList(), "an empty scope is no scope: the default set")
	assert.Equal(t, deviceAuthTestClient, row.ClientName, "an empty name falls back to the client_id")

	var resp models.DeviceAuthStartResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	f := tokenForm(resp.DeviceCode)
	f.Set("resource", "https://example.test")
	assertPollError(t, e.form("/device-auth/token", f, nil), "authorization_pending", "auth_device_auth_pending")

	// An empty client_id is a missing client_id.
	assertOAuthError(t, e.form("/device-auth", url.Values{"client_id": {""}}, nil), http.StatusBadRequest, "invalid_request", "auth_device_auth_invalid_request")
}

// RFC 8628 §3.1/§3.4: the client uses application/x-www-form-urlencoded. JSON
// is accepted as an equivalent; anything else is invalid_request.
func TestDeviceAuthRFC_UnsupportedContentTypeIsInvalidRequest(t *testing.T) {
	e := newDeviceAuthEnv(t)
	req := url.Values{"client_id": {deviceAuthTestClient}}.Encode()
	w := e.raw("/device-auth", "text/plain", req, nil)
	assertOAuthError(t, w, http.StatusBadRequest, "invalid_request", "auth_device_auth_invalid_request")

	ok := e.raw("/device-auth", "application/json", `{"client_id":"`+deviceAuthTestClient+`","scope":"api:read"}`, nil)
	require.Equal(t, http.StatusOK, ok.Code, ok.Body.String())

	bad := e.raw("/device-auth", "application/json", `{"client_id":`, nil)
	assertOAuthError(t, bad, http.StatusBadRequest, "invalid_request", "auth_device_auth_invalid_request")
}

// Form parameters belong in the body (RFC 6749 §3.2 "MUST use POST", RFC 8628
// §3.1): a client_id smuggled in the query string is not read.
func TestDeviceAuthRFC_QueryParametersAreNotRead(t *testing.T) {
	e := newDeviceAuthEnv(t)
	got := assertOAuthError(t, e.form("/device-auth?client_id=sneaky", url.Values{}, nil),
		http.StatusBadRequest, "invalid_request", "auth_device_auth_invalid_request")
	assert.Equal(t, "client_id", got.ReasonParams["field"])
}

// RFC 6749 §3.2.1/§5.2: these are public clients. An attempt at client
// authentication — an Authorization header or a client_secret — is
// invalid_client: 401, with WWW-Authenticate when the header was used.
func TestDeviceAuthRFC_ClientAuthenticationIsInvalidClient(t *testing.T) {
	e := newDeviceAuthEnv(t)
	basic := http.Header{"Authorization": {"Basic bXljb3JyaGl6YWwtdGVzdC1jbGk6c2VjcmV0"}}
	w := e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}}, basic)
	assertOAuthError(t, w, http.StatusUnauthorized, "invalid_client", "auth_device_auth_invalid_client")
	assert.Equal(t, `Basic realm="device-auth"`, w.Header().Get("WWW-Authenticate"))

	secret := e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}, "client_secret": {"s3cret"}}, nil)
	assertOAuthError(t, secret, http.StatusUnauthorized, "invalid_client", "auth_device_auth_invalid_client")
	assert.Empty(t, secret.Header().Get("WWW-Authenticate"))

	resp := e.start("Pixel 8a")
	assertOAuthError(t, e.form("/device-auth/token", tokenForm(resp.DeviceCode), basic), http.StatusUnauthorized, "invalid_client", "auth_device_auth_invalid_client")
	f := tokenForm(resp.DeviceCode)
	f.Set("client_secret", "s3cret")
	assertOAuthError(t, e.form("/device-auth/token", f, nil), http.StatusUnauthorized, "invalid_client", "auth_device_auth_invalid_client")
}

// A Bearer header is a user credential, not RFC 6749 §2.3.1 client
// authentication: a signed-in app starting a flow is not refused for it.
func TestDeviceAuthRFC_BearerHeaderIsNotClientAuthentication(t *testing.T) {
	e := newDeviceAuthEnv(t)
	bearer := http.Header{"Authorization": {"Bearer mycorrhizal_whatever"}}
	w := e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}}, bearer)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var resp models.DeviceAuthStartResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assertPollError(t, e.form("/device-auth/token", tokenForm(resp.DeviceCode), bearer), "authorization_pending", "auth_device_auth_pending")
}

// RFC 6749 Appendix A.1: client_id is VSCHAR (printable ASCII).
func TestDeviceAuthRFC_ClientIDMustBePrintableASCII(t *testing.T) {
	e := newDeviceAuthEnv(t)
	got := assertOAuthError(t, e.form("/device-auth", url.Values{"client_id": {"tab\there"}}, nil),
		http.StatusBadRequest, "invalid_request", "auth_device_auth_invalid_request")
	assert.Equal(t, "client_id", got.ReasonParams["field"])
}

// RFC 6749 §5.2 (invalid_grant: "issued to another client"): the token
// request's client_id must be the one the flow was started with, and a
// mismatch mints nothing even for an approved flow.
func TestDeviceAuthRFC_TokenRequestFromAnotherClientIsInvalidGrant(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	resp := e.start("Pixel 8a")
	require.Equal(t, http.StatusOK, e.decide(alice, resp.UserCode, "approve").Code)
	e.clk.Advance(time.Minute)

	f := tokenForm(resp.DeviceCode)
	f.Set("client_id", "someone-else")
	assertPollError(t, e.form("/device-auth/token", f, nil), "invalid_grant", "auth_device_auth_invalid_grant")
	assert.Zero(t, e.apiTokenCount(alice.ID))

	// The rightful client still collects its token.
	require.Equal(t, http.StatusOK, e.poll(resp.DeviceCode).Code)
}

// RFC 8628 §3.1 + RFC 6749 §3.3: scope is a space-delimited list; the
// approver sees it and the minted token carries exactly it, echoed in the
// token response's scope.
func TestDeviceAuthRFC_RequestedScopeIsShownAndGranted(t *testing.T) {
	e := newDeviceAuthEnv(t)
	alice := e.user("alice")
	w := e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}, "scope": {"api:write api:read api:read"}, "name": {"CLI"}}, nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var resp models.DeviceAuthStartResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))

	v := e.do(http.MethodPost, "/device-auth/verify", map[string]any{"user_code": resp.UserCode}, alice.ID, "")
	require.Equal(t, http.StatusOK, v.Code, v.Body.String())
	var info models.DeviceAuthVerifyResponse
	require.NoError(t, json.Unmarshal(v.Body.Bytes(), &info))
	assert.Equal(t, []string{"api:read", "api:write"}, info.Scopes)
	assert.Equal(t, deviceAuthTestClient, info.ClientID)

	require.Equal(t, http.StatusOK, e.decide(alice, resp.UserCode, "approve").Code)
	e.clk.Advance(time.Minute)
	pw := e.poll(resp.DeviceCode)
	require.Equal(t, http.StatusOK, pw.Code, pw.Body.String())
	var tok models.DeviceAuthTokenResponse
	require.NoError(t, json.Unmarshal(pw.Body.Bytes(), &tok))
	assert.Equal(t, "api:read api:write", tok.Scope)
	assert.Equal(t, []string{"api:read", "api:write"}, tok.Scopes)

	var stored models.ApiToken
	require.NoError(t, e.db.First(&stored, tok.TokenID).Error)
	assert.Equal(t, []string{"api:read", "api:write"}, stored.EffectiveScopes())
}

// RFC 6749 §5.2: an unknown scope is invalid_scope, naming it.
func TestDeviceAuthRFC_UnknownScopeIsInvalidScope(t *testing.T) {
	e := newDeviceAuthEnv(t)
	got := assertOAuthError(t, e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}, "scope": {"api:read openid"}}, nil),
		http.StatusBadRequest, "invalid_scope", "auth_device_auth_invalid_scope")
	assert.Equal(t, "openid", got.ReasonParams["scope"])
	var n int64
	require.NoError(t, e.db.Model(&models.DeviceAuthorization{}).Count(&n).Error)
	assert.Zero(t, n)
}

// RFC 8628 §3.2: the device authorization response is JSON with every
// REQUIRED member plus verification_uri_complete, and is not cached.
func TestDeviceAuthRFC_StartResponseMembersAndHeaders(t *testing.T) {
	e := newDeviceAuthEnv(t)
	w := e.form("/device-auth", url.Values{"client_id": {deviceAuthTestClient}}, nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.True(t, strings.HasPrefix(w.Header().Get("Content-Type"), "application/json"))
	assert.Equal(t, "no-store", w.Header().Get("Cache-Control"))
	assert.Equal(t, "no-cache", w.Header().Get("Pragma"))
	var raw map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))
	for _, k := range []string{"device_code", "user_code", "verification_uri", "verification_uri_complete", "expires_in", "interval"} {
		assert.Contains(t, raw, k)
	}
	u, err := url.Parse(raw["verification_uri_complete"].(string))
	require.NoError(t, err)
	assert.Equal(t, raw["user_code"], u.Query().Get("user_code"))
}
