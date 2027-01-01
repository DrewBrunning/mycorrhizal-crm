package vcard4

import (
	"bytes"
	"encoding/json"
	"net/url"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/onlineurl"
	"mycorrhizal/models"

	vcard "github.com/emersion/go-vcard"
)

// FuzzOnlineServiceExport guards the vCard 4.0 online-service export contract
// (issue #3904): never panic on any generated OnlineService, never emit an
// empty IMPP/SOCIALPROFILE value, emit only absolute safe URLs unless the row
// is the explicit VALUE=text fallback, and never let a non-empty input row
// vanish without a diagnostic.
func FuzzOnlineServiceExport(f *testing.F) {
	seeds := []contactmodel.OnlineService{
		{ID: "s1", Service: "Instagram", User: "alice"},
		{ID: "s2", Service: "Instagram", URI: "@alice"},
		{ID: "s3", Service: "Signal", User: "alice"},
		{ID: "s4", Service: "Element", User: "@alice:matrix.org"},
		{ID: "s5", Service: "Discord", User: "alice#1234"},
		{ID: "s6", URI: "javascript:alert(1)"},
		{ID: "s7", URI: "java\tscript:alert(1)", User: ""},
		{ID: "s8"},
		{ID: "svc1", User: "\r"},
		{ID: "s10", URI: "\r"},
		{ID: "s11", URI: "\x01", User: " "},
	}
	for _, seed := range seeds {
		data, err := json.Marshal(seed)
		if err != nil {
			f.Fatalf("marshal seed: %v", err)
		}
		f.Add(data)
	}

	disallowed := map[string]bool{"javascript": true, "data": true, "vbscript": true, "file": true}

	f.Fuzz(func(t *testing.T, data []byte) {
		var row contactmodel.OnlineService
		if err := json.Unmarshal(data, &row); err != nil {
			return
		}
		for _, kind := range []string{"impp", "social"} {
			rec := &contactmodel.Record{}
			if kind == "impp" {
				rec.Card.ImppAddresses = []contactmodel.OnlineService{row}
			} else {
				rec.Card.SocialProfiles = []contactmodel.OnlineService{row}
			}
			models.ApplyLinkTypesToVCardRecord(rec, models.LinkFieldTypeDefaults)
			out, diags, err := Adapter{}.Export(rec)
			if err != nil {
				t.Fatalf("Export(%s) returned error: %v", kind, err)
			}
			card, err := vcard.NewDecoder(bytes.NewReader(out)).Decode()
			if err != nil {
				t.Fatalf("decode own export: %v\n%s", err, out)
			}
			prop := PropSocialprofile
			if kind == "impp" {
				prop = PropImpp
			}
			fields := card[prop]
			if len(fields) > 1 {
				t.Fatalf("%s emitted %d fields for one input row\n%s", kind, len(fields), out)
			}
			for _, fld := range fields {
				if onlineurl.IsBlank(fld.Value) {
					t.Fatalf("%s emitted a blank value: %v\n%s", kind, fld.Params, out)
				}
				if strings.EqualFold(paramValue(fld, ParamValue), "text") {
					continue
				}
				u, err := url.Parse(fld.Value)
				if err != nil || !u.IsAbs() {
					t.Fatalf("%s value %q is not an absolute URL: err=%v\n%s", kind, fld.Value, err, out)
				}
				scheme := strings.ToLower(u.Scheme)
				if disallowed[scheme] {
					t.Fatalf("%s value %q uses disallowed scheme %q", kind, fld.Value, scheme)
				}
			}

			diagCount := 0
			for _, d := range diags {
				if d.Concept == "onlineservice.link-unresolved" {
					diagCount++
				}
			}
			inputPresent := row.URI != "" || row.User != ""
			emitted := len(fields)
			omittedWithDiag := 0
			if emitted == 0 && diagCount > 0 {
				omittedWithDiag = 1
			}
			want := 0
			if inputPresent {
				want = 1
			}
			if emitted+omittedWithDiag != want {
				t.Fatalf("%s: exported(%d)+omittedWithDiag(%d) != input rows with uri/user(%d); row=%+v diags=%+v\n%s",
					kind, emitted, omittedWithDiag, want, row, diags, out)
			}
			if emitted == 0 && inputPresent && diagCount == 0 {
				t.Fatalf("%s row vanished without a diagnostic: %+v", kind, row)
			}
			if emitted == 1 && diagCount > 1 {
				t.Fatalf("%s emitted %d diagnostics for one row: %+v", kind, diagCount, diags)
			}
		}
	})
}
