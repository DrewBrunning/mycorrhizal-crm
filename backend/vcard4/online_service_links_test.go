package vcard4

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

func exportV4(t *testing.T, rec *contactmodel.Record) ([]byte, []contactmodel.Diagnostic) {
	t.Helper()
	models.ApplyLinkTypesToVCardRecord(rec, models.LinkFieldTypeDefaults)
	out, diags, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	return out, diags
}

func decodeV4Card(t *testing.T, raw []byte) vcard.Card {
	t.Helper()
	card, err := vcard.NewDecoder(bytes.NewReader(raw)).Decode()
	if err != nil {
		t.Fatalf("decode exported vCard: %v\n%s", err, raw)
	}
	return card
}

func linkUnresolvedDiags(diags []contactmodel.Diagnostic) []contactmodel.Diagnostic {
	var out []contactmodel.Diagnostic
	for _, d := range diags {
		if d.Concept == "onlineservice.link-unresolved" {
			out = append(out, d)
		}
	}
	return out
}

func TestExport_OnlineServiceLinkTypesSynthesizeURLs(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{ID: "ig-1", Service: "Instagram", User: "alice"}},
		ImppAddresses:  []contactmodel.OnlineService{{ID: "sig-1", Service: "Signal", User: "alice"}},
	}}
	out, diags := exportV4(t, rec)
	if got := linkUnresolvedDiags(diags); len(got) != 0 {
		t.Fatalf("resolved rows must not warn: %+v", got)
	}
	card := decodeV4Card(t, out)
	social := card[PropSocialprofile]
	if len(social) != 1 {
		t.Fatalf("SOCIALPROFILE count = %d, want 1\n%s", len(social), out)
	}
	if social[0].Value != "https://instagram.com/alice" ||
		paramValue(social[0], ParamServiceType) != "Instagram" ||
		paramValue(social[0], ParamUsername) != "alice" {
		t.Errorf("SOCIALPROFILE = value %q service %q username %q", social[0].Value,
			paramValue(social[0], ParamServiceType), paramValue(social[0], ParamUsername))
	}
	impp := card[PropImpp]
	if len(impp) != 1 {
		t.Fatalf("IMPP count = %d, want 1\n%s", len(impp), out)
	}
	if impp[0].Value != "https://signal.me/#p/alice" ||
		paramValue(impp[0], ParamServiceType) != "Signal" ||
		paramValue(impp[0], ParamUsername) != "alice" {
		t.Errorf("IMPP = value %q service %q username %q", impp[0].Value,
			paramValue(impp[0], ParamServiceType), paramValue(impp[0], ParamUsername))
	}
}

func TestExport_OnlineServiceBareURIResolvesWithUsername(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", URI: "@alice"}},
	}}
	out, diags := exportV4(t, rec)
	if got := linkUnresolvedDiags(diags); len(got) != 0 {
		t.Fatalf("resolved bare-handle row must not warn: %+v", got)
	}
	card := decodeV4Card(t, out)
	social := card[PropSocialprofile]
	if len(social) != 1 {
		t.Fatalf("SOCIALPROFILE count = %d, want 1\n%s", len(social), out)
	}
	if social[0].Value != "https://instagram.com/alice" {
		t.Errorf("value = %q, want https://instagram.com/alice", social[0].Value)
	}
	if got := paramValue(social[0], ParamUsername); got != "@alice" {
		t.Errorf("USERNAME = %q, want @alice", got)
	}
}

func TestExport_UnresolvedOnlineServiceFallsBackToTextWithWarning(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Discord", User: "alice#1234"}},
	}}
	out, diags := exportV4(t, rec)
	card := decodeV4Card(t, out)
	social := card[PropSocialprofile]
	if len(social) != 1 {
		t.Fatalf("SOCIALPROFILE count = %d, want fallback row present\n%s", len(social), out)
	}
	if social[0].Value != "alice#1234" || paramValue(social[0], ParamValue) != "text" ||
		paramValue(social[0], ParamServiceType) != "Discord" {
		t.Errorf("fallback SOCIALPROFILE = value %q params %v", social[0].Value, social[0].Params)
	}
	got := linkUnresolvedDiags(diags)
	if len(got) != 1 {
		t.Fatalf("onlineservice.link-unresolved diagnostics = %+v, want exactly one", got)
	}
	if got[0].Severity != "warn" {
		t.Errorf("severity = %q, want warn", got[0].Severity)
	}
	wantMsg := `Discord "alice#1234" has no usable link template; exported as plain text, other apps may ignore it`
	if got[0].Message != wantMsg {
		t.Errorf("message = %q, want %q", got[0].Message, wantMsg)
	}
}

func TestExport_ImppUserOnlyFallsBackToText(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		ImppAddresses: []contactmodel.OnlineService{{Service: "SomeSite", User: "alice"}},
	}}
	out, diags := exportV4(t, rec)
	card := decodeV4Card(t, out)
	impp := card[PropImpp]
	if len(impp) != 1 || impp[0].Value == "" {
		t.Fatalf("IMPP = %+v, want one text fallback with non-empty value\n%s", impp, out)
	}
	if impp[0].Value != "alice" || paramValue(impp[0], ParamValue) != "text" {
		t.Errorf("IMPP = value %q params %v", impp[0].Value, impp[0].Params)
	}
	got := linkUnresolvedDiags(diags)
	if len(got) != 1 {
		t.Fatalf("warnings = %+v, want one", got)
	}
	wantMsg := `SomeSite "alice" has no usable link template; exported as plain text, other apps may ignore it`
	if got[0].Message != wantMsg {
		t.Errorf("message = %q, want %q", got[0].Message, wantMsg)
	}
}

func TestExport_DisallowedSchemeOnlineServiceOmitted(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", URI: "javascript:alert(1)"}},
	}}
	out, diags := exportV4(t, rec)
	card := decodeV4Card(t, out)
	if len(card[PropSocialprofile]) != 0 {
		t.Fatalf("disallowed-scheme row must not be exported: %s", out)
	}
	if strings.Contains(strings.ToLower(string(out)), "javascript") || strings.Contains(string(out), "alert(1)") {
		t.Errorf("exported output leaked the disallowed URI: %s", out)
	}
	got := linkUnresolvedDiags(diags)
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

func TestExport_DisallowedSchemeUnknownServiceOmitted(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		ImppAddresses: []contactmodel.OnlineService{{URI: "java\tscript:alert(1)"}},
	}}
	out, diags := exportV4(t, rec)
	card := decodeV4Card(t, out)
	if len(card[PropImpp]) != 0 {
		t.Fatalf("disallowed-scheme row must not be exported: %s", out)
	}
	got := linkUnresolvedDiags(diags)
	if len(got) != 1 {
		t.Fatalf("warnings = %+v, want one", got)
	}
	wantMsg := "Unknown service link was not exported: its address uses a disallowed scheme"
	if got[0].Message != wantMsg {
		t.Errorf("message = %q, want %q", got[0].Message, wantMsg)
	}
}

func TestExport_UnresolvedBareURIFallsBackToRawURIValue(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "SomeSite", URI: "barehandle"}},
	}}
	out, diags := exportV4(t, rec)
	card := decodeV4Card(t, out)
	social := card[PropSocialprofile]
	if len(social) != 1 || social[0].Value != "barehandle" || paramValue(social[0], ParamValue) != "text" {
		t.Fatalf("SOCIALPROFILE = %+v, want barehandle text fallback\n%s", social, out)
	}
	got := linkUnresolvedDiags(diags)
	if len(got) != 1 {
		t.Fatalf("warnings = %+v, want one", got)
	}
	wantMsg := `SomeSite "barehandle" has no usable link template; exported as plain text, other apps may ignore it`
	if got[0].Message != wantMsg {
		t.Errorf("message = %q, want %q", got[0].Message, wantMsg)
	}
}

func TestExport_OnlineServiceParamsThatCorruptTheLineAreOmitted(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{
			ID: "ig-1", Service: "Instagram", User: "alice,bob:weird",
			Contexts: []string{"", "bad:context"},
		}},
	}}
	out, diags := exportV4(t, rec)
	if got := linkUnresolvedDiags(diags); len(got) != 0 {
		t.Fatalf("resolved row must not warn: %+v", got)
	}
	card := decodeV4Card(t, out)
	social := card[PropSocialprofile]
	if len(social) != 1 {
		t.Fatalf("SOCIALPROFILE count = %d, want 1\n%s", len(social), out)
	}
	if social[0].Value != "https://instagram.com/alice%2Cbob%3Aweird" {
		t.Errorf("value = %q", social[0].Value)
	}
	if got := paramValue(social[0], ParamUsername); got != "" {
		t.Errorf("unrepresentable USERNAME should be omitted, got %q", got)
	}
}

// A scheme-prefixed URI that is merely not a *parseable* absolute URL (the
// shrunk counterexample the nightly TestRoundTrip_Property search found: an
// invalid port) is still address data — export must carry it verbatim as the
// property value, not fall back to the handle-only text form, which drops the
// URI with no diagnostic to explain the loss (#3922).
func TestRoundTrip_UnparseableSchemeURIKeptVerbatim(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "SomeSite", URI: "https://:-", User: "alice"}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "social")
}

func TestRoundTrip_UnparseableSchemeURIKeptVerbatimImpp(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "SomeSite", URI: "https://:-", User: "alice"}
	rec := &contactmodel.Record{Card: contactmodel.Card{ImppAddresses: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "impp")
}

// Same rule with no handle at all: the URI is the only data and must land as
// the URI, not drift into the user field through VALUE=text.
func TestRoundTrip_UnparseableSchemeURIWithoutHandle(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "SomeSite", URI: "https://:-"}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "social")
}

func TestImport_ImppTextFallbackBecomesUserOnly(t *testing.T) {
	t.Parallel()
	raw := []byte("BEGIN:VCARD\r\nVERSION:4.0\r\nUID:impp-text\r\nFN:Test\r\n" +
		"IMPP;VALUE=text;SERVICE-TYPE=Discord:alice\r\nEND:VCARD\r\n")
	rec, _, err := Adapter{}.Import(raw)
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	if len(rec.Card.ImppAddresses) != 1 {
		t.Fatalf("ImppAddresses = %+v, want 1", rec.Card.ImppAddresses)
	}
	got := rec.Card.ImppAddresses[0]
	if got.Service != "Discord" || got.User != "alice" || got.URI != "" {
		t.Errorf("ImppAddresses[0] = %+v, want service Discord user alice uri empty", got)
	}
}

func TestExport_OnlineServiceBothEmptyNotExportedNoDiag(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram"}},
		ImppAddresses:  []contactmodel.OnlineService{{Service: "Signal"}},
	}}
	out, diags := exportV4(t, rec)
	card := decodeV4Card(t, out)
	if len(card[PropSocialprofile]) != 0 || len(card[PropImpp]) != 0 {
		t.Fatalf("empty rows must not export: %s", out)
	}
	if got := linkUnresolvedDiags(diags); len(got) != 0 {
		t.Fatalf("empty rows must not warn: %+v", got)
	}
}

func TestExport_SchemelessURLWithoutUsernameBecomesHTTPSV4(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{ID: "li-1", Service: "LinkedIn", URI: "linkedin.com/in/alice"}},
	}}
	out, diags := exportV4(t, rec)
	if got := linkUnresolvedDiags(diags); len(got) != 0 {
		t.Fatalf("scheme-less URL must not warn: %+v", got)
	}
	card := decodeV4Card(t, out)
	social := card[PropSocialprofile]
	if len(social) != 1 || social[0].Value != "https://linkedin.com/in/alice" {
		t.Fatalf("SOCIALPROFILE = %+v, want https://linkedin.com/in/alice\n%s", social, out)
	}
	if got := paramValue(social[0], ParamUsername); got != "" {
		t.Errorf("USERNAME = %q, want empty", got)
	}
}

func TestRoundTrip_SchemelessURLWithUsernamePreservesURIAndUserV4(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Facebook", URI: "facebook.com/alice", User: "alice"}},
	}}
	out, diags := exportV4(t, rec)
	if got := linkUnresolvedDiags(diags); len(got) != 0 {
		t.Fatalf("scheme-less URL must not warn: %+v", got)
	}
	roundTripped, _, err := Adapter{}.Import(out)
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

func TestRoundTrip_UnresolvableURIWithUsernameKeepsBothV4(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", URI: "foo bar", User: "alice"}},
	}}
	out, diags := exportV4(t, rec)
	card := decodeV4Card(t, out)
	social := card[PropSocialprofile]
	if len(social) != 1 || social[0].Value != "foo bar" {
		t.Fatalf("SOCIALPROFILE = %+v, want foo bar\n%s", social, out)
	}
	if paramValue(social[0], ParamValue) != "text" || paramValue(social[0], ParamUsername) != "alice" {
		t.Errorf("params = %v, want VALUE=text USERNAME=alice", social[0].Params)
	}
	gotDiags := linkUnresolvedDiags(diags)
	if len(gotDiags) != 1 {
		t.Fatalf("warnings = %+v, want one", gotDiags)
	}
	wantMsg := `Instagram "foo bar" has no usable link template; exported as plain text, other apps may ignore it`
	if gotDiags[0].Message != wantMsg {
		t.Errorf("message = %q, want %q", gotDiags[0].Message, wantMsg)
	}
	roundTripped, _, err := Adapter{}.Import(out)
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

func TestExport_BlockedSchemeWithUsernameNeverLeaksURIV4(t *testing.T) {
	t.Parallel()
	for _, service := range []string{"Instagram", "Unknown"} {
		t.Run(service, func(t *testing.T) {
			rec := &contactmodel.Record{Card: contactmodel.Card{
				SocialProfiles: []contactmodel.OnlineService{{
					Service: service, URI: "javascript:alert(1)", User: "alice",
				}},
			}}
			out, diags := exportV4(t, rec)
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

func TestRoundTrip_SchemelessURLWithStrayPercentV4(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", URI: "instagram.com/100%real"}},
	}}
	out, diags := exportV4(t, rec)
	if got := linkUnresolvedDiags(diags); len(got) != 0 {
		t.Fatalf("scheme-less URL must not warn: %+v", got)
	}
	roundTripped, _, err := Adapter{}.Import(out)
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

func TestRoundTrip_UnrepresentableUsernameKeepsUsernameAndDropsURIV4(t *testing.T) {
	t.Parallel()
	usernames := []string{"al\"ice", "a,b:c", "a,b", "a\nb"}
	for _, collection := range []string{"social", "impp"} {
		for _, username := range usernames {
			t.Run(collection+"/"+username, func(t *testing.T) {
				rec := &contactmodel.Record{Card: contactmodel.Card{}}
				row := contactmodel.OnlineService{Service: "Instagram", URI: "foo bar", User: username}
				if collection == "impp" {
					rec.Card.ImppAddresses = []contactmodel.OnlineService{row}
				} else {
					rec.Card.SocialProfiles = []contactmodel.OnlineService{row}
				}
				out, diags := exportV4(t, rec)
				roundTripped, _, err := Adapter{}.Import(out)
				if err != nil {
					t.Fatalf("Import: %v\n%s", err, out)
				}
				var got contactmodel.OnlineService
				if collection == "impp" {
					if len(roundTripped.Card.ImppAddresses) != 1 {
						t.Fatalf("ImppAddresses = %+v, want 1", roundTripped.Card.ImppAddresses)
					}
					got = roundTripped.Card.ImppAddresses[0]
				} else {
					if len(roundTripped.Card.SocialProfiles) != 1 {
						t.Fatalf("SocialProfiles = %+v, want 1", roundTripped.Card.SocialProfiles)
					}
					got = roundTripped.Card.SocialProfiles[0]
				}
				if got.User != username || got.URI != "" || got.Service != "Instagram" {
					t.Errorf("row = %+v, want user %q, empty uri, service Instagram\n%s", got, username, out)
				}
				gotDiags := linkUnresolvedDiags(diags)
				if len(gotDiags) != 1 {
					t.Fatalf("warnings = %+v, want one", gotDiags)
				}
				wantMsg := `Instagram "foo bar" was not exported: vCard 4.0 cannot store it together with this username`
				if gotDiags[0].Message != wantMsg {
					t.Errorf("message = %q, want %q", gotDiags[0].Message, wantMsg)
				}
			})
		}
	}
}

func TestRoundTrip_RepresentableUsernameStillKeepsURIV4(t *testing.T) {
	t.Parallel()
	for _, collection := range []string{"social", "impp"} {
		for _, username := range []string{"alice", "a:b", "a;b"} {
			t.Run(collection+"/"+username, func(t *testing.T) {
				rec := &contactmodel.Record{Card: contactmodel.Card{}}
				row := contactmodel.OnlineService{Service: "Instagram", URI: "foo bar", User: username}
				if collection == "impp" {
					rec.Card.ImppAddresses = []contactmodel.OnlineService{row}
				} else {
					rec.Card.SocialProfiles = []contactmodel.OnlineService{row}
				}
				out, diags := exportV4(t, rec)
				roundTripped, _, err := Adapter{}.Import(out)
				if err != nil {
					t.Fatalf("Import: %v\n%s", err, out)
				}
				var got contactmodel.OnlineService
				if collection == "impp" {
					if len(roundTripped.Card.ImppAddresses) != 1 {
						t.Fatalf("ImppAddresses = %+v, want 1", roundTripped.Card.ImppAddresses)
					}
					got = roundTripped.Card.ImppAddresses[0]
				} else {
					if len(roundTripped.Card.SocialProfiles) != 1 {
						t.Fatalf("SocialProfiles = %+v, want 1", roundTripped.Card.SocialProfiles)
					}
					got = roundTripped.Card.SocialProfiles[0]
				}
				if got.URI != "foo bar" || got.User != username || got.Service != "Instagram" {
					t.Errorf("row = %+v, want uri foo bar, user %q, service Instagram\n%s", got, username, out)
				}
				gotDiags := linkUnresolvedDiags(diags)
				if len(gotDiags) != 1 {
					t.Fatalf("warnings = %+v, want one", gotDiags)
				}
				wantMsg := `Instagram "foo bar" has no usable link template; exported as plain text, other apps may ignore it`
				if gotDiags[0].Message != wantMsg {
					t.Errorf("message = %q, want %q", gotDiags[0].Message, wantMsg)
				}
			})
		}
	}
}

func TestExport_BlockedSchemeWithUnrepresentableUsernameNeverLeaksURIV4(t *testing.T) {
	t.Parallel()
	for _, collection := range []string{"social", "impp"} {
		t.Run(collection, func(t *testing.T) {
			rec := &contactmodel.Record{Card: contactmodel.Card{}}
			row := contactmodel.OnlineService{Service: "Instagram", URI: "javascript:alert(1)", User: "a,b"}
			if collection == "impp" {
				rec.Card.ImppAddresses = []contactmodel.OnlineService{row}
			} else {
				rec.Card.SocialProfiles = []contactmodel.OnlineService{row}
			}
			out, diags := exportV4(t, rec)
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

// A uri/user made only of whitespace or control characters carries no address.
// A lone "\r" used to be written raw and read back as an empty IMPP value.
func TestExport_BlankOnlineServiceRowOmittedWithDiagnostic(t *testing.T) {
	for _, blank := range []string{"\r", "\r\r", "\n", "\r\n", " ", "\t", "\x00", "\x01", "\u00a0", "\u2028"} {
		for name, row := range map[string]contactmodel.OnlineService{
			"user": {ID: "svc1", User: blank},
			"uri":  {ID: "svc1", URI: blank},
			"both": {ID: "svc1", URI: blank, User: blank},
		} {
			rec := &contactmodel.Record{}
			rec.Card.ImppAddresses = []contactmodel.OnlineService{row}
			rec.Card.SocialProfiles = []contactmodel.OnlineService{row}
			out, diags := exportV4(t, rec)
			card := decodeV4Card(t, out)
			if n := len(card[PropImpp]) + len(card[PropSocialprofile]); n != 0 {
				t.Errorf("%s=%q: emitted %d online service properties\n%q", name, blank, n, out)
			}
			if got := linkUnresolvedDiags(diags); len(got) != 2 {
				t.Errorf("%s=%q: want one diagnostic per row, got %+v", name, blank, got)
			}
		}
	}
}

// A blank half must not be emitted alongside a real one.
func TestExport_BlankOnlineServiceHalfIgnored(t *testing.T) {
	for name, row := range map[string]contactmodel.OnlineService{
		"blank uri":  {ID: "svc1", URI: "\x01", User: "alice"},
		"blank user": {ID: "svc1", URI: "https://example.com/alice", User: "\x01"},
	} {
		rec := &contactmodel.Record{}
		rec.Card.ImppAddresses = []contactmodel.OnlineService{row}
		out, _ := exportV4(t, rec)
		fields := decodeV4Card(t, out)[PropImpp]
		if len(fields) != 1 {
			t.Fatalf("%s: want one IMPP, got %d\n%q", name, len(fields), out)
		}
		if u := paramValue(fields[0], ParamUsername); u != "" {
			t.Errorf("%s: unexpected USERNAME %q\n%q", name, u, out)
		}
		want := "alice"
		if name == "blank user" {
			want = "https://example.com/alice"
		}
		if fields[0].Value != want {
			t.Errorf("%s: value = %q, want %q", name, fields[0].Value, want)
		}
	}
}
