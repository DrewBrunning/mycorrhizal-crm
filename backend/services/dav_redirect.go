package services

import (
	"fmt"
	"net/http"
	"net/url"
	"strings"
)

// DAV redirect policy shared by the CardDAV and CalDAV sync clients (issue
// #3451). Redirects are followed on purpose (issue #1509), but Go's default
// policy rewrites a redirected REPORT/PROPFIND/PUT into a GET for 301/302/303,
// which then fails as a misleading "unreachable". Instead:
//
//   - 301/302/303 on a method other than GET/HEAD is NOT followed: the sync
//     stops with a typed ErrDAVRedirect carrying the new location, so the user
//     can repoint the subscription.
//   - 307/308 keep the method and are followed (Go's default).
//   - Credentials are only ever sent to the host the subscription points at.

// maxDAVRedirectLocation bounds the Location URL stored for the user.
const maxDAVRedirectLocation = 500

// maxDAVRedirects mirrors net/http's default of ten.
const maxDAVRedirects = 10

// ErrDAVRedirect reports that a DAV server answered a request with a
// method-changing redirect. Location is the absolute http(s) target with any
// userinfo removed, or empty when the server sent no usable Location.
type ErrDAVRedirect struct {
	Status   int
	Location string
}

func (e *ErrDAVRedirect) Error() string {
	if e.Location == "" {
		return fmt.Sprintf("the server redirected the request (HTTP %d) without a usable location", e.Status)
	}
	return fmt.Sprintf("the server redirected the request (HTTP %d) to %s", e.Status, e.Location)
}

// newDAVRedirectError returns the typed error for a method-changing redirect
// response to req, or nil when resp is not one (GET/HEAD are left to the
// client; 307/308 keep the method and are followed).
func newDAVRedirectError(req *http.Request, resp *http.Response) *ErrDAVRedirect {
	if req.Method == http.MethodGet || req.Method == http.MethodHead {
		return nil
	}
	switch resp.StatusCode {
	case http.StatusMovedPermanently, http.StatusFound, http.StatusSeeOther:
	default:
		return nil
	}
	return &ErrDAVRedirect{Status: resp.StatusCode, Location: resolveDAVRedirectLocation(req, resp.Header.Get("Location"))}
}

// resolveDAVRedirectLocation resolves a Location header against the request
// URL. The value comes from a remote server and is shown to the user as a
// suggested subscription URL, so only absolute http(s) URLs survive, userinfo
// is dropped, and the length is capped.
func resolveDAVRedirectLocation(req *http.Request, location string) string {
	location = strings.TrimSpace(location)
	if location == "" {
		return ""
	}
	ref, err := url.Parse(location)
	if err != nil {
		return ""
	}
	target := req.URL.ResolveReference(ref)
	if (target.Scheme != "http" && target.Scheme != "https") || target.Hostname() == "" {
		return ""
	}
	target.User = nil
	target.Fragment = ""
	out := target.String()
	if len(out) > maxDAVRedirectLocation {
		return ""
	}
	return out
}

// davCheckRedirect is the http.Client.CheckRedirect for both DAV sync clients.
// Method-changing redirects never reach it (the round tripper turns them into
// ErrDAVRedirect first); what it adds is the credential rule: Authorization
// follows a redirect only to the same hostname. Go's default also forwards it
// to subdomains, which is a wider trust than the user gave.
func davCheckRedirect(req *http.Request, via []*http.Request) error {
	if len(via) >= maxDAVRedirects {
		return fmt.Errorf("stopped after %d redirects", maxDAVRedirects)
	}
	if len(via) > 0 && !strings.EqualFold(req.URL.Hostname(), via[0].URL.Hostname()) {
		req.Header.Del("Authorization")
	}
	return nil
}
