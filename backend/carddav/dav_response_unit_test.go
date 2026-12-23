package carddav

import (
	"encoding/xml"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

const unitCollection = "/carddav/addressbooks/u/contacts/"

func ms(responses ...string) []byte {
	return []byte(`<multistatus xmlns="DAV:">` + strings.Join(responses, "") + `</multistatus>`)
}

func TestRewritePrivilegeSets_OnlyMissingPropGetsA200Propstat(t *testing.T) {
	// The card's only requested property is the privilege set (no 200 propstat
	// exists): one is created and the empty 404 propstat is dropped.
	out, ok := rewritePrivilegeSets(ms(
		`<response><href>`+unitCollection+`a.vcf</href><propstat><prop><current-user-privilege-set/></prop><status>HTTP/1.1 404 Not Found</status></propstat></response>`,
	), unitCollection)
	require.True(t, ok)
	s := string(out)
	assert.Contains(t, s, "200 OK")
	assert.Contains(t, s, "<write")
	assert.NotContains(t, s, "404")
}

func TestRewritePrivilegeSets_SkipsWhatItDoesNotOwn(t *testing.T) {
	cases := map[string]string{
		"card outside the caller's collection": `<response><href>/carddav/addressbooks/other/contacts/a.vcf</href><propstat><prop><current-user-privilege-set/></prop><status>HTTP/1.1 404 Not Found</status></propstat></response>`,
		"the collection itself":                `<response><href>` + unitCollection + `</href><propstat><prop><current-user-privilege-set/></prop><status>HTTP/1.1 404 Not Found</status></propstat></response>`,
		"response without href":                `<response><propstat><prop><current-user-privilege-set/></prop><status>HTTP/1.1 404 Not Found</status></propstat></response>`,
		"propstat without status":              `<response><href>` + unitCollection + `a.vcf</href><propstat><prop><current-user-privilege-set/></prop></propstat></response>`,
		"a non-response child":                 `<note>current-user-privilege-set</note>`,
		"a non-propstat child":                 `<response><href>` + unitCollection + `a.vcf</href><extra/></response>`,
		"a 404 for some other property":        `<response><href>` + unitCollection + `a.vcf</href><propstat><prop><getetag/></prop><status>HTTP/1.1 404 Not Found</status></propstat></response>`,
	}
	for name, resp := range cases {
		t.Run(name, func(t *testing.T) {
			_, ok := rewritePrivilegeSets(ms(resp+`<!-- current-user-privilege-set -->`), unitCollection)
			assert.False(t, ok, "nothing to move: the body is left alone")
		})
	}
}

func TestRewritePrivilegeSets_KeepsOtherMissingPropsAndAttributes(t *testing.T) {
	out, ok := rewritePrivilegeSets(ms(
		`<response foo="bar"><href>`+unitCollection+`a.vcf</href><propstat><prop><current-user-privilege-set/><displayname/></prop><status>HTTP/1.1 404 Not Found</status></propstat></response>`,
	), unitCollection)
	require.True(t, ok)
	s := string(out)
	assert.Contains(t, s, `foo="bar"`)
	assert.Contains(t, s, "<displayname", "other missing properties stay missing")
	assert.Contains(t, s, "404 Not Found")
	assert.Contains(t, s, "<write")
}

func TestParseXML_RejectsMalformed(t *testing.T) {
	_, ok := parseXML([]byte(`<a><b></a>`))
	assert.False(t, ok)
	_, ok = parseXML(nil)
	assert.False(t, ok)
}

func TestXMLNodeEncode_PropagatesErrors(t *testing.T) {
	var sb strings.Builder
	enc := xml.NewEncoder(&sb)
	bad := &xmlNode{name: xml.Name{}} // a start tag with no name
	assert.Error(t, bad.encode(enc))
	parentOfBad := &xmlNode{name: xml.Name{Space: davNS, Local: "ok"}, children: []*xmlNode{bad}}
	assert.Error(t, parentOfBad.encode(xml.NewEncoder(&sb)))
}

func TestDavResponseWriter_WriteBeforeHeaderAndDoubleHeader(t *testing.T) {
	rec := httptest.NewRecorder()
	r := httptest.NewRequest("PROPFIND", unitCollection, nil)
	w, _ := wrapDAVResponse(rec, r, unitCollection)
	_, err := w.Write([]byte("<x/>")) // implicit 200
	require.NoError(t, err)
	w.WriteHeader(http.StatusTeapot) // ignored: the status is already set
	w.finish(unitCollection)
	assert.Equal(t, http.StatusOK, rec.Code)
	assert.Equal(t, "<x/>", rec.Body.String())

	// A passthrough method writes straight through.
	rec = httptest.NewRecorder()
	w, _ = wrapDAVResponse(rec, httptest.NewRequest(http.MethodGet, unitCollection, nil), unitCollection)
	_, err = w.Write([]byte("hi"))
	require.NoError(t, err)
	w.finish(unitCollection)
	assert.Equal(t, "hi", rec.Body.String())
}

func TestDavResponseWriter_UnrewritableMultistatusPassesThrough(t *testing.T) {
	rec := httptest.NewRecorder()
	r := httptest.NewRequest("PROPFIND", unitCollection, nil)
	w, _ := wrapDAVResponse(rec, r, unitCollection)
	w.WriteHeader(http.StatusMultiStatus)
	_, _ = w.Write(ms())
	w.finish(unitCollection)
	assert.Equal(t, http.StatusMultiStatus, rec.Code)
	assert.Equal(t, string(ms()), rec.Body.String())
}
