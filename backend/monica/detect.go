package monica

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
)

// Generation labels the Monica import adapter a server was matched to. The
// classic UI is Monica v1-v4 (the `4.x` branch); the rewrite ships as v6.x
// even though it was called "Monica v3" while it was built. Chandler (v5.x)
// is the abandoned beta and is recognised only so it can be refused clearly
// (it has no contacts API).
const (
	// GenerationClassic covers Monica v1-v4, the app now called "Monica
	// classic". The existing adapter and mapper are unchanged.
	GenerationClassic = "classic"
	// GenerationV6 covers the v6 rewrite (account -> vaults -> contacts and
	// profiles). A version 7+ is still reported as v6 but unsupported, so an
	// operator gets the "newer than tested" path instead of a mystery.
	GenerationV6 = "v6"
	// GenerationChandler is the abandoned v5 beta. It has no contacts API, so
	// there is nothing to import over the API and no adapter.
	GenerationChandler = "chandler"
	// GenerationUnknown means no known Monica API shape matched.
	GenerationUnknown = "unknown"
)

// Reason codes name why a server is unsupported, so clients can show a
// translated sentence. Area-prefixed ("monica_") per the error reason-code
// naming rule (ADR 0037). Renaming a shipped value is a MAINT-02 break.
const (
	// ReasonChandlerUnsupported: Monica's v5 beta has no importable contacts
	// API. There is deliberately no "try anyway" for this generation.
	ReasonChandlerUnsupported = "monica_version_chandler_unsupported"
	// ReasonNewerThanTested: a v6-shaped server reports a version later than
	// the adapter was written against.
	ReasonNewerThanTested = "monica_version_newer_than_tested"
	// ReasonUnknown: no Monica API shape matched.
	ReasonUnknown = "monica_version_unknown"
)

// VersionInfo is the result of feature detection. The shape mirrors
// meerkatapi.VersionInfo so the two source imports report versions alike.
type VersionInfo struct {
	// Generation is the matched adapter label, or GenerationUnknown.
	Generation string `json:"generation"`
	// Version is the version string the server reported (v6 status only).
	Version string `json:"version,omitempty"`
	// Supported reports whether the adapter is tested against this server.
	Supported bool `json:"supported"`
	// Reason explains an unsupported result in one user-facing sentence.
	Reason string `json:"reason,omitempty"`
	// ReasonCode is the stable, translatable form of Reason.
	ReasonCode string `json:"reason_code,omitempty"`
}

// Detect identifies which Monica generation the server is. The probes run in
// this order and the first match wins:
//
//  1. v6: GET {base}/api/v1/status without a token returns 200 with a JSON
//     version starting "6." (or later). The status endpoint is the rewrite's,
//     and asking for it before sending a credential keeps a mistyped URL from
//     leaking the token to an unrelated host that happens to answer.
//  2. classic: GET {base}/api/contacts?limit=1 with the token returns 200.
//     This is the probe the classic client already sends.
//  3. chandler: GET {base}/api/user and GET {base}/api/vaults both return 200.
//  4. Anything else: unknown.
//
// A 401/403 from a probe that carries the token means the token is wrong, not
// that the server is a different generation; Detect returns ErrUnauthorized so
// the wizard says "Monica rejected the API token" instead of guessing.
func (c *Client) Detect(ctx context.Context) (VersionInfo, error) {
	status, body, err := c.probe(ctx, http.MethodGet, "/v1/status", nil, false)
	if err != nil {
		return VersionInfo{}, err
	}
	if status >= http.StatusInternalServerError || status == http.StatusTooManyRequests {
		return VersionInfo{}, fmt.Errorf("%w: status probe returned %d", ErrUnreachable, status)
	}
	if status == http.StatusOK {
		var st struct {
			Status  string `json:"status"`
			Version string `json:"version"`
		}
		if json.Unmarshal(body, &st) == nil {
			version := strings.TrimSpace(st.Version)
			if version != "" {
				major := leadingMajor(version)
				if major >= 7 {
					return VersionInfo{
						Generation: GenerationV6,
						Version:    version,
						Reason:     "This Monica looks newer than the v6 versions the importer was tested with.",
						ReasonCode: ReasonNewerThanTested,
					}, nil
				}
				// Any 6.x (including a preview) is the v6 shape. A status
				// endpoint without a 6.x version is a different product on
				// the same path, so fall through to the classic probe.
				if major == 6 {
					return VersionInfo{Generation: GenerationV6, Version: version, Supported: true}, nil
				}
			}
		}
	}

	status, _, err = c.probe(ctx, http.MethodGet, "/contacts", url.Values{"limit": {"1"}}, true)
	if err != nil {
		return VersionInfo{}, err
	}
	switch status {
	case http.StatusOK:
		return VersionInfo{Generation: GenerationClassic, Supported: true}, nil
	case http.StatusUnauthorized, http.StatusForbidden:
		return VersionInfo{}, ErrUnauthorized
	}
	if status >= http.StatusInternalServerError || status == http.StatusTooManyRequests {
		return VersionInfo{}, fmt.Errorf("%w: classic probe returned %d", ErrUnreachable, status)
	}

	userStatus, _, err := c.probe(ctx, http.MethodGet, "/user", nil, true)
	if err != nil {
		return VersionInfo{}, err
	}
	vaultStatus, _, err := c.probe(ctx, http.MethodGet, "/vaults", nil, true)
	if err != nil {
		return VersionInfo{}, err
	}
	if userStatus == http.StatusUnauthorized || vaultStatus == http.StatusUnauthorized ||
		userStatus == http.StatusForbidden || vaultStatus == http.StatusForbidden {
		return VersionInfo{}, ErrUnauthorized
	}
	if userStatus >= http.StatusInternalServerError || vaultStatus >= http.StatusInternalServerError ||
		userStatus == http.StatusTooManyRequests || vaultStatus == http.StatusTooManyRequests {
		return VersionInfo{}, fmt.Errorf("%w: chandler probes returned %d/%d", ErrUnreachable, userStatus, vaultStatus)
	}
	if userStatus == http.StatusOK && vaultStatus == http.StatusOK {
		return VersionInfo{
			Generation: GenerationChandler,
			Reason: "Monica's v5 beta (Chandler) can't be imported directly. Export your contacts as vCards from Chandler, " +
				"or connect to it over CardDAV, and import them with the vCard or CardDAV import.",
			ReasonCode: ReasonChandlerUnsupported,
		}, nil
	}

	return VersionInfo{
		Generation: GenerationUnknown,
		Reason:     "The server did not answer like any Monica version the importer knows.",
		ReasonCode: ReasonUnknown,
	}, nil
}

// leadingMajor reads the leading integer of a version string, tolerating a
// "v" prefix and pre-release suffixes ("v6.0.0-preview.1" -> 6). It returns
// -1 when the string does not begin with a number.
func leadingMajor(version string) int {
	s := strings.TrimSpace(version)
	s = strings.TrimPrefix(strings.TrimPrefix(s, "v"), "V")
	end := 0
	for end < len(s) && s[end] >= '0' && s[end] <= '9' {
		end++
	}
	if end == 0 {
		return -1
	}
	n, err := strconv.Atoi(s[:end])
	if err != nil {
		return -1
	}
	return n
}

// probe performs one rate-limited request and returns the status and a
// bounded body without classifying non-2xx statuses. Detection needs to look
// at 404s as evidence, not errors. Transport failures are still errors.
func (c *Client) probe(ctx context.Context, method, path string, query url.Values, auth bool) (int, []byte, error) {
	if err := c.limiter.Wait(ctx); err != nil {
		return 0, nil, err
	}
	u := *c.baseURL
	u.Path = c.baseURL.Path + path
	if query != nil {
		u.RawQuery = query.Encode()
	}
	req, err := http.NewRequestWithContext(ctx, method, u.String(), nil)
	if err != nil {
		return 0, nil, fmt.Errorf("%w: %v", ErrInvalidURL, err)
	}
	if auth {
		req.Header.Set("Authorization", "Bearer "+c.token)
	}
	req.Header.Set("Accept", "application/json")

	resp, err := c.http.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return 0, nil, ctx.Err()
		}
		return 0, nil, fmt.Errorf("%w: %v", ErrUnreachable, err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return 0, nil, fmt.Errorf("%w: %v", ErrUnreachable, err)
	}
	return resp.StatusCode, body, nil
}
