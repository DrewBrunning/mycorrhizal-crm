package carddav

// Issue #3438 (standards hardening): per-card current-user-privilege-set in
// PROPFIND/REPORT and 204 vs 201 on PUT. go-webdav v0.7.0 reports the privilege
// set only for the collection (the object response lists it under 404) and
// always answers a PUT with 201, so the handler post-processes both. This does
// not claim to fix the macOS duplicate-contact report (upstream #345), which
// needs a macOS client to confirm.

import (
	"encoding/xml"
	"net/http"
	"net/http/httptest"
	"regexp"
	"strconv"
	"strings"
	"testing"

	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func serveDAV(t *testing.T, f *scopeReadFixture, method, target, body string, headers map[string]string) *httptest.ResponseRecorder {
	t.Helper()
	gin.SetMode(gin.TestMode)
	h := NewHandler(f.backend.db, f.backend.photoDir).GinHandler()
	w := httptest.NewRecorder()
	req, _ := http.NewRequest(method, target, strings.NewReader(body))
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	c, _ := gin.CreateTestContext(w)
	c.Request = req
	c.Set("userID", f.user.ID)
	c.Set("username", f.user.Username)
	h(c)
	c.Writer.WriteHeaderNow() // the engine does this in production
	return w
}

const privilegePropfind = `<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:current-user-privilege-set/><d:getetag/></d:prop></d:propfind>`

var xmlHeaders = func(depth string) map[string]string {
	return map[string]string{"Content-Type": "application/xml", "Depth": depth}
}

// responseFor returns the <response> element text for an href.
func responseFor(t *testing.T, body, href string) string {
	t.Helper()
	m := regexp.MustCompile(`<href[^>]*>` + regexp.QuoteMeta(href) + `</href>`).FindStringIndex(body)
	require.NotNil(t, m, "no response for %s in %s", href, body)
	i := m[0]
	start := strings.LastIndex(body[:i], "<response")
	end := strings.Index(body[i:], "</response>")
	require.True(t, start >= 0 && end >= 0)
	return body[start : i+end]
}

func TestPropfind_CardAdvertisesReadWritePrivileges(t *testing.T) {
	f := newScopeReadFixture(t)
	base := "/carddav/addressbooks/" + f.user.Username + "/contacts/"
	card := base + f.c1.VCardUID + ".vcf"

	for _, depth := range []string{"1", "0"} {
		target := base
		if depth == "0" {
			target = card
		}
		w := serveDAV(t, f, "PROPFIND", target, privilegePropfind, xmlHeaders(depth))
		require.Equal(t, http.StatusMultiStatus, w.Code, w.Body.String())
		resp := responseFor(t, w.Body.String(), card)
		assert.Contains(t, resp, "<current-user-privilege-set", "depth %s", depth)
		assert.Contains(t, resp, "<read", "depth %s", depth)
		assert.Contains(t, resp, "<write", "depth %s", depth)
		assert.NotContains(t, resp, "404 Not Found", "the privilege set must not be reported as missing (depth %s)", depth)
		assert.Contains(t, resp, "<getetag", "other props are preserved (depth %s)", depth)
	}
}

func TestReport_CardAdvertisesReadWritePrivileges(t *testing.T) {
	f := newScopeReadFixture(t)
	base := "/carddav/addressbooks/" + f.user.Username + "/contacts/"
	body := `<?xml version="1.0" encoding="utf-8"?>
<card:addressbook-multiget xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">
  <d:prop><d:getetag/><d:current-user-privilege-set/></d:prop>
  <d:href>` + base + f.c1.VCardUID + `.vcf</d:href>
</card:addressbook-multiget>`
	w := serveDAV(t, f, "REPORT", base, body, xmlHeaders("1"))
	require.Equal(t, http.StatusMultiStatus, w.Code, w.Body.String())
	resp := responseFor(t, w.Body.String(), base+f.c1.VCardUID+".vcf")
	assert.Contains(t, resp, "<write")
	assert.NotContains(t, resp, "404 Not Found")
}

// ADR 0041: an out-of-scope card is invisible, so it can claim nothing; the
// in-scope card still does.
func TestPropfind_OutOfScopeCardClaimsNoPrivileges(t *testing.T) {
	f := newScopeReadFixture(t)
	f.setScope(t, models.CardDAVSyncScopeModeInclude, []string{f.a.ID})
	base := "/carddav/addressbooks/" + f.user.Username + "/contacts/"

	w := serveDAV(t, f, "PROPFIND", base, privilegePropfind, xmlHeaders("1"))
	require.Equal(t, http.StatusMultiStatus, w.Code)
	assert.Contains(t, responseFor(t, w.Body.String(), base+f.c1.VCardUID+".vcf"), "<write")
	assert.NotContains(t, w.Body.String(), f.c3.VCardUID, "an out-of-scope card must not be listed")

	// Depth 0 on the out-of-scope card is a 404, never a privilege claim.
	w = serveDAV(t, f, "PROPFIND", base+f.c3.VCardUID+".vcf", privilegePropfind, xmlHeaders("0"))
	assert.Equal(t, http.StatusNotFound, w.Code)
	assert.NotContains(t, w.Body.String(), "<write")

	// A multiget naming it gets a per-href 404 with no privilege claim.
	body := `<?xml version="1.0" encoding="utf-8"?>
<card:addressbook-multiget xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">
  <d:prop><d:getetag/><d:current-user-privilege-set/></d:prop>
  <d:href>` + base + f.c3.VCardUID + `.vcf</d:href>
</card:addressbook-multiget>`
	w = serveDAV(t, f, "REPORT", base, body, xmlHeaders("1"))
	assert.NotContains(t, responseFor(t, w.Body.String(), base+f.c3.VCardUID+".vcf"), "<write")
}

// #3280: another principal's collection is a 404 that claims nothing.
func TestPropfind_ForeignPrincipalClaimsNoPrivileges(t *testing.T) {
	f := newScopeReadFixture(t)
	w := serveDAV(t, f, "PROPFIND", "/carddav/addressbooks/someone-else/contacts/", privilegePropfind, xmlHeaders("1"))
	assert.Equal(t, http.StatusNotFound, w.Code)
	assert.NotContains(t, w.Body.String(), "<write")
}

func TestPut_CreateIs201ReplaceIs204(t *testing.T) {
	f := newScopeReadFixture(t)
	base := "/carddav/addressbooks/" + f.user.Username + "/contacts/"
	hdr := map[string]string{"Content-Type": "text/vcard"}
	const uid = "put-status-uid"

	w := serveDAV(t, f, "PUT", base+uid+".vcf", simpleVCard4(uid, "First"), hdr)
	require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
	etag := w.Header().Get("ETag")
	require.NotEmpty(t, etag)

	w = serveDAV(t, f, "PUT", base+uid+".vcf", simpleVCard4(uid, "Second"),
		map[string]string{"Content-Type": "text/vcard", "If-Match": etag})
	assert.Equal(t, http.StatusNoContent, w.Code, "replacing an existing resource answers 204")
	assert.Empty(t, w.Body.String())
	assert.NotEmpty(t, w.Header().Get("ETag"), "the new ETag is still returned")

	// An echo of the current card is also a replace of an existing resource.
	w = serveDAV(t, f, "PUT", base+uid+".vcf", simpleVCard4(uid, "Second"), hdr)
	assert.Equal(t, http.StatusNoContent, w.Code)

	// A failed conditional PUT keeps its error status.
	w = serveDAV(t, f, "PUT", base+uid+".vcf", simpleVCard4(uid, "Third"),
		map[string]string{"Content-Type": "text/vcard", "If-Match": `"stale"`})
	assert.Equal(t, http.StatusPreconditionFailed, w.Code)
}

// The rewritten body is still well-formed multistatus with the same hrefs.
func TestPropfind_RewrittenBodyIsWellFormed(t *testing.T) {
	f := newScopeReadFixture(t)
	base := "/carddav/addressbooks/" + f.user.Username + "/contacts/"
	w := serveDAV(t, f, "PROPFIND", base, privilegePropfind, xmlHeaders("1"))
	require.Equal(t, http.StatusMultiStatus, w.Code)
	var ms struct {
		Responses []struct {
			Href string `xml:"href"`
		} `xml:"response"`
	}
	require.NoError(t, xml.Unmarshal(w.Body.Bytes(), &ms))
	assert.Len(t, ms.Responses, 1+3, "the collection and its three cards")
	assert.Equal(t, strconv.Itoa(w.Body.Len()), w.Header().Get("Content-Length"))
}

// A body that does not mention the property is passed through byte for byte.
func TestRewritePrivilegeSets_UnrelatedBodyUntouched(t *testing.T) {
	_, ok := rewritePrivilegeSets([]byte(`<multistatus xmlns="DAV:"></multistatus>`), "/c/")
	assert.False(t, ok)
	_, ok = rewritePrivilegeSets([]byte(`not xml current-user-privilege-set`), "/c/")
	assert.False(t, ok)
	_, ok = rewritePrivilegeSets([]byte(`<other xmlns="x">current-user-privilege-set</other>`), "/c/")
	assert.False(t, ok)
}
