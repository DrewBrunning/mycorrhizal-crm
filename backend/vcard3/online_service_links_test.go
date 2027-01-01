package vcard3

import (
	"bytes"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	vcard "github.com/emersion/go-vcard"
)

func init() {
	// Diagnostic-only concept for rows the link-type registry cannot resolve
	// to a safe absolute URL (#3904); it is exercised by the tests in this file.
	registerExportCoverage("onlineservice.link-unresolved")
	registerImportCoverage("onlineservice.link-unresolved")
}

func exportV3(t *testing.T, rec *contactmodel.Record) ([]byte, []contactmodel.Diagnostic) {
	t.Helper()
	models.ApplyLinkTypesToVCardRecord(rec, models.LinkFieldTypeDefaults)
	out, diags, err := (Adapter{}).Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	return out, diags
}

func decodeV3Card(t *testing.T, raw []byte) vcard.Card {
	t.Helper()
	card, err := vcard.NewDecoder(bytes.NewReader(raw)).Decode()
	if err != nil {
		t.Fatalf("decode exported vCard: %v\n%s", err, raw)
	}
	return card
}

func linkUnresolvedDiags3(diags []contactmodel.Diagnostic) []contactmodel.Diagnostic {
	var out []contactmodel.Diagnostic
	for _, d := range diags {
		if d.Concept == "onlineservice.link-unresolved" {
			out = append(out, d)
		}
	}
	return out
}

func companionForGroup(card vcard.Card, prop, group string) string {
	if group == "" {
		return ""
	}
	for _, f := range card[prop] {
		if strings.EqualFold(f.Group, group) {
			return f.Value
		}
	}
	return ""
}

func TestExport_OnlineServiceLinkTypesSynthesizeURLsV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", User: "alice"}},
		ImppAddresses:  []contactmodel.OnlineService{{Service: "Signal", User: "alice"}},
	}}
	out, diags := exportV3(t, rec)
	if got := linkUnresolvedDiags3(diags); len(got) != 0 {
		t.Fatalf("resolved rows must not warn: %+v", got)
	}
	card := decodeV3Card(t, out)
	social := card[PropXSocialProfile]
	if len(social) != 1 || social[0].Value != "https://instagram.com/alice" {
		t.Fatalf("X-SOCIALPROFILE = %+v, want URL\n%s", social, out)
	}
	if got := companionForGroup(card, PropXUsername, social[0].Group); got != "alice" {
		t.Errorf("X-USERNAME = %q, want alice", got)
	}
	if got := companionForGroup(card, PropXServiceType, social[0].Group); got != "Instagram" {
		t.Errorf("X-SERVICE-TYPE = %q, want Instagram", got)
	}
	impp := card[PropImpp]
	if len(impp) != 1 || impp[0].Value != "https://signal.me/#p/alice" {
		t.Fatalf("IMPP = %+v, want URL\n%s", impp, out)
	}
	if got := companionForGroup(card, PropXUsername, impp[0].Group); got != "alice" {
		t.Errorf("IMPP X-USERNAME = %q, want alice", got)
	}
	if got := companionForGroup(card, PropXServiceType, impp[0].Group); got != "Signal" {
		t.Errorf("IMPP X-SERVICE-TYPE = %q, want Signal", got)
	}
}

func TestExport_UnresolvedOnlineServiceTextFallbackV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Discord", User: "alice#1234"}},
	}}
	out, diags := exportV3(t, rec)
	card := decodeV3Card(t, out)
	social := card[PropXSocialProfile]
	if len(social) != 1 {
		t.Fatalf("X-SOCIALPROFILE count = %d, want fallback row present\n%s", len(social), out)
	}
	if social[0].Value != "alice#1234" {
		t.Errorf("value = %q, want alice#1234", social[0].Value)
	}
	if got := companionForGroup(card, PropXUsername, social[0].Group); got != "alice#1234" {
		t.Errorf("X-USERNAME = %q, want alice#1234", got)
	}
	if got := companionForGroup(card, PropXServiceType, social[0].Group); got != "Discord" {
		t.Errorf("X-SERVICE-TYPE = %q, want Discord", got)
	}
	got := linkUnresolvedDiags3(diags)
	if len(got) != 1 {
		t.Fatalf("warnings = %+v, want exactly one", got)
	}
	wantMsg := `Discord "alice#1234" has no usable link template; exported as plain text, other apps may ignore it`
	if got[0].Message != wantMsg || got[0].Severity != "warn" {
		t.Errorf("diag = %+v, want warn %q", got[0], wantMsg)
	}
}

func TestExport_DisallowedSchemeOnlineServiceOmittedV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", URI: "javascript:alert(1)"}},
	}}
	out, diags := exportV3(t, rec)
	card := decodeV3Card(t, out)
	if len(card[PropXSocialProfile]) != 0 {
		t.Fatalf("disallowed-scheme row must not be exported: %s", out)
	}
	if strings.Contains(strings.ToLower(string(out)), "javascript") || strings.Contains(string(out), "alert(1)") {
		t.Errorf("exported output leaked the disallowed URI: %s", out)
	}
	got := linkUnresolvedDiags3(diags)
	if len(got) != 1 {
		t.Fatalf("warnings = %+v, want exactly one", got)
	}
	wantMsg := "Instagram link was not exported: its address uses a disallowed scheme"
	if got[0].Message != wantMsg {
		t.Errorf("message = %q, want %q", got[0].Message, wantMsg)
	}
	if strings.Contains(got[0].Message, "javascript") || strings.Contains(got[0].Message, "alert(1)") {
		t.Errorf("diagnostic echoed the URI: %q", got[0].Message)
	}
}

func TestExport_DisallowedSchemeUnknownServiceOmittedV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{URI: "javascript:alert(1)"}},
	}}
	out, diags := exportV3(t, rec)
	card := decodeV3Card(t, out)
	if len(card[PropXSocialProfile]) != 0 {
		t.Fatalf("disallowed-scheme row must not be exported: %s", out)
	}
	got := linkUnresolvedDiags3(diags)
	if len(got) != 1 {
		t.Fatalf("warnings = %+v, want one", got)
	}
	wantMsg := "Unknown service link was not exported: its address uses a disallowed scheme"
	if got[0].Message != wantMsg {
		t.Errorf("message = %q, want %q", got[0].Message, wantMsg)
	}
}

func TestExport_OnlineServiceBothEmptyNotExportedV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram"}},
		ImppAddresses:  []contactmodel.OnlineService{{Service: "Signal"}},
	}}
	out, diags := exportV3(t, rec)
	card := decodeV3Card(t, out)
	if len(card[PropXSocialProfile]) != 0 || len(card[PropImpp]) != 0 {
		t.Fatalf("empty rows must not export: %s", out)
	}
	if got := linkUnresolvedDiags3(diags); len(got) != 0 {
		t.Fatalf("empty rows must not warn: %+v", got)
	}
}

func TestExport_UnresolvedBareURIFallsBackToRawURIValueV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "SomeSite", URI: "barehandle"}},
	}}
	out, diags := exportV3(t, rec)
	card := decodeV3Card(t, out)
	social := card[PropXSocialProfile]
	if len(social) != 1 || social[0].Value != "barehandle" {
		t.Fatalf("X-SOCIALPROFILE = %+v, want barehandle fallback\n%s", social, out)
	}
	if got := companionForGroup(card, PropXUsername, social[0].Group); got != "barehandle" {
		t.Errorf("X-USERNAME = %q, want barehandle", got)
	}
	got := linkUnresolvedDiags3(diags)
	if len(got) != 1 {
		t.Fatalf("warnings = %+v, want one", got)
	}
	wantMsg := `SomeSite "barehandle" has no usable link template; exported as plain text, other apps may ignore it`
	if got[0].Message != wantMsg {
		t.Errorf("message = %q, want %q", got[0].Message, wantMsg)
	}
}

func TestExport_SchemelessURLWithoutUsernameBecomesHTTPSV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{ID: "li-1", Service: "LinkedIn", URI: "linkedin.com/in/alice"}},
	}}
	out, diags := exportV3(t, rec)
	if got := linkUnresolvedDiags3(diags); len(got) != 0 {
		t.Fatalf("scheme-less URL must not warn: %+v", got)
	}
	card := decodeV3Card(t, out)
	social := card[PropXSocialProfile]
	if len(social) != 1 || social[0].Value != "https://linkedin.com/in/alice" {
		t.Fatalf("X-SOCIALPROFILE = %+v, want https://linkedin.com/in/alice\n%s", social, out)
	}
	if got := companionForGroup(card, PropXUsername, social[0].Group); got != "" {
		t.Errorf("X-USERNAME = %q, want empty", got)
	}
}

func TestRoundTrip_SchemelessURLWithUsernamePreservesURIAndUserV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Facebook", URI: "facebook.com/alice", User: "alice"}},
	}}
	out, diags := exportV3(t, rec)
	if got := linkUnresolvedDiags3(diags); len(got) != 0 {
		t.Fatalf("scheme-less URL must not warn: %+v", got)
	}
	roundTripped, _, err := (Adapter{}).Import(out)
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	if len(roundTripped.Card.SocialProfiles) != 1 {
		t.Fatalf("SocialProfiles = %+v, want 1\n%s", roundTripped.Card.SocialProfiles, out)
	}
	got := roundTripped.Card.SocialProfiles[0]
	if got.URI != "https://facebook.com/alice" || got.User != "alice" || got.Service != "Facebook" {
		t.Errorf("row = %+v, want URI https://facebook.com/alice user alice service Facebook", got)
	}
}

func TestRoundTrip_UnresolvableURIWithUsernameKeepsBothV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", URI: "foo bar", User: "alice"}},
	}}
	out, diags := exportV3(t, rec)
	card := decodeV3Card(t, out)
	social := card[PropXSocialProfile]
	if len(social) != 1 || social[0].Value != "foo bar" {
		t.Fatalf("X-SOCIALPROFILE = %+v, want foo bar\n%s", social, out)
	}
	if got := companionForGroup(card, PropXUsername, social[0].Group); got != "alice" {
		t.Errorf("X-USERNAME = %q, want alice", got)
	}
	gotDiags := linkUnresolvedDiags3(diags)
	if len(gotDiags) != 1 {
		t.Fatalf("warnings = %+v, want one", gotDiags)
	}
	wantMsg := `Instagram "foo bar" has no usable link template; exported as plain text, other apps may ignore it`
	if gotDiags[0].Message != wantMsg {
		t.Errorf("message = %q, want %q", gotDiags[0].Message, wantMsg)
	}
	roundTripped, _, err := (Adapter{}).Import(out)
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	if len(roundTripped.Card.SocialProfiles) != 1 {
		t.Fatalf("SocialProfiles = %+v, want 1", roundTripped.Card.SocialProfiles)
	}
	got := roundTripped.Card.SocialProfiles[0]
	if got.URI != "foo bar" || got.User != "alice" || got.Service != "Instagram" {
		t.Errorf("row = %+v, want URI foo bar user alice service Instagram", got)
	}
}

func TestExport_BlockedSchemeWithUsernameNeverLeaksURIV3(t *testing.T) {
	t.Parallel()
	for _, service := range []string{"Instagram", "Unknown"} {
		t.Run(service, func(t *testing.T) {
			rec := &contactmodel.Record{Card: contactmodel.Card{
				SocialProfiles: []contactmodel.OnlineService{{
					Service: service, URI: "javascript:alert(1)", User: "alice",
				}},
			}}
			out, diags := exportV3(t, rec)
			combined := string(out)
			for _, d := range diags {
				combined += "\n" + d.Message
			}
			if strings.Contains(strings.ToLower(combined), "javascript") || strings.Contains(combined, "alert(1)") {
				t.Fatalf("blocked-scheme URI leaked into output or diagnostics:\n%s\ndiags=%+v", out, diags)
			}
		})
	}
}

func TestImport_OnlineServiceTextFallbackV3(t *testing.T) {
	t.Parallel()
	for _, tc := range []struct {
		name string
		prop string
	}{
		{name: "impp", prop: PropImpp},
		{name: "social", prop: PropXSocialProfile},
	} {
		t.Run(tc.name, func(t *testing.T) {
			raw := "BEGIN:VCARD\nVERSION:3.0\nFN:Test\n" +
				"item1." + tc.prop + ":alice\n" +
				"item1.X-SERVICE-TYPE:Discord\n" +
				"item1.X-USERNAME:alice\n" +
				"END:VCARD\n"
			rec, _, err := (Adapter{}).Import([]byte(raw))
			if err != nil {
				t.Fatalf("Import: %v", err)
			}
			var rows []contactmodel.OnlineService
			if tc.prop == PropImpp {
				rows = rec.Card.ImppAddresses
			} else {
				rows = rec.Card.SocialProfiles
			}
			if len(rows) != 1 {
				t.Fatalf("rows = %+v, want 1", rows)
			}
			got := rows[0]
			if got.Service != "Discord" || got.User != "alice" || got.URI != "" {
				t.Errorf("row = %+v, want service Discord user alice uri empty", got)
			}
		})
	}
}

func TestImport_ImppWithURIAndDifferentUsernameKeepsURIAndUser(t *testing.T) {
	t.Parallel()
	raw := "BEGIN:VCARD\nVERSION:3.0\nFN:Test\n" +
		"item1.IMPP:xmpp:a@b\n" +
		"item1.X-USERNAME:a\n" +
		"END:VCARD\n"
	rec, _, err := (Adapter{}).Import([]byte(raw))
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	if len(rec.Card.ImppAddresses) != 1 {
		t.Fatalf("ImppAddresses = %+v, want 1", rec.Card.ImppAddresses)
	}
	got := rec.Card.ImppAddresses[0]
	if got.URI != "xmpp:a@b" || got.User != "a" {
		t.Errorf("row = %+v, want uri xmpp:a@b user a", got)
	}
}

// A scheme-prefixed URI that is merely not a *parseable* absolute URL (the
// shrunk counterexample the nightly TestRoundTrip_Property search found: an
// invalid port) is still address data — export must carry it verbatim as the
// property value, not fall back to the handle-only text form, which drops the
// URI with no diagnostic to explain the loss (#3922).
func TestRoundTrip_UnparseableSchemeURIKeptVerbatimV3(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "SomeSite", URI: "https://:-", User: "alice"}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "social")
}

func TestRoundTrip_UnparseableSchemeURIKeptVerbatimImppV3(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "SomeSite", URI: "https://:-", User: "alice"}
	rec := &contactmodel.Record{Card: contactmodel.Card{ImppAddresses: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "impp")
}

// Same rule with no handle at all: the URI is the only data and must land as
// the URI, not drift into the user field through the handle fallback.
func TestRoundTrip_UnparseableSchemeURIWithoutHandleV3(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "SomeSite", URI: "https://:-"}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "social")
}

func TestRoundTrip_SchemelessURLWithStrayPercentV3(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", URI: "instagram.com/100%real"}},
	}}
	out, diags := exportV3(t, rec)
	if got := linkUnresolvedDiags3(diags); len(got) != 0 {
		t.Fatalf("scheme-less URL must not warn: %+v", got)
	}
	roundTripped, _, err := (Adapter{}).Import(out)
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	if len(roundTripped.Card.SocialProfiles) != 1 {
		t.Fatalf("SocialProfiles = %+v, want 1\n%s", roundTripped.Card.SocialProfiles, out)
	}
	got := roundTripped.Card.SocialProfiles[0]
	if got.URI != "https://instagram.com/100%25real" || got.User != "" || got.Service != "Instagram" {
		t.Errorf("row = %+v, want URI https://instagram.com/100%%25real, empty user, service Instagram", got)
	}
}

// A uri/user made only of whitespace or control characters carries no address.
// A lone "\r" used to be written raw and read back as an empty IMPP value.
func TestExport_BlankOnlineServiceRowOmittedWithDiagnostic(t *testing.T) {
	for _, blank := range []string{"\r", "\r\r", "\n", "\r\n", " ", "\t", "\x00", "\x01", "\u00a0", "\u2028"} {
		for name, row := range map[string]contactmodel.OnlineService{
			"user": {Service: "Signal", User: blank},
			"uri":  {Service: "Signal", URI: blank},
			"both": {Service: "Signal", URI: blank, User: blank},
		} {
			rec := &contactmodel.Record{}
			rec.Card.ImppAddresses = []contactmodel.OnlineService{row}
			rec.Card.SocialProfiles = []contactmodel.OnlineService{row}
			out, diags := exportV3(t, rec)
			card := decodeV3Card(t, out)
			for _, prop := range []string{PropImpp, PropXSocialProfile, PropXServiceType, PropXUsername} {
				if n := len(card[prop]); n != 0 {
					t.Errorf("%s=%q: emitted %d %s\n%q", name, blank, n, prop, out)
				}
			}
			if got := linkUnresolvedDiags3(diags); len(got) != 2 {
				t.Errorf("%s=%q: want one diagnostic per row, got %+v", name, blank, got)
			}
		}
	}
}

// A blank half or service name must not produce a blank property.
func TestExport_BlankOnlineServiceHalfIgnored(t *testing.T) {
	for name, row := range map[string]contactmodel.OnlineService{
		"blank uri":     {URI: "\x01", User: "alice"},
		"blank user":    {URI: "https://example.com/alice", User: "\r"},
		"blank service": {Service: "\r", URI: "https://example.com/alice"},
	} {
		rec := &contactmodel.Record{}
		rec.Card.ImppAddresses = []contactmodel.OnlineService{row}
		rec.Card.SocialProfiles = []contactmodel.OnlineService{row}
		out, _ := exportV3(t, rec)
		card := decodeV3Card(t, out)
		if len(card[PropImpp]) != 1 || len(card[PropXSocialProfile]) != 1 {
			t.Fatalf("%s: want one IMPP and X-SOCIALPROFILE\n%q", name, out)
		}
		for _, prop := range []string{PropImpp, PropXSocialProfile, PropXServiceType, PropXUsername} {
			for _, f := range card[prop] {
				if strings.TrimSpace(strings.Trim(f.Value, "\x01")) == "" {
					t.Errorf("%s: blank %s value %q\n%q", name, prop, f.Value, out)
				}
			}
		}
	}
}
