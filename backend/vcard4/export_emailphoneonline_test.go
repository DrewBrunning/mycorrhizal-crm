package vcard4

import (
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"

	"github.com/stretchr/testify/require"
)

func init() {
	registerExportCoverage("email", "phone", "impp", "social")
}

func TestExport_Email(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Emails: []contactmodel.Email{{Address: "ada@example.com", Contexts: []string{"work"}, Pref: intPtr(1)}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "EMAIL", map[string]string{"PREF": "1", "TYPE": "work"}, "ada@example.com")
}

func TestExport_Phone(t *testing.T) {
	t.Parallel()
	// docs/adrs/0003-golden-fixtures-external-test-oracle.md worked example: feat2type/pref transforms.
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Phones: []contactmodel.Phone{{Number: "+15551234567", Features: []string{"cell"}, Pref: intPtr(1)}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "TEL", map[string]string{"PREF": "1", "TYPE": "cell"}, "+15551234567")
}

func TestExport_Impp(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		ImppAddresses: []contactmodel.OnlineService{{URI: "xmpp:alice@example.com"}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "IMPP", nil, "xmpp:alice@example.com")
}

// TestExport_OnlineServiceServiceTypeUsername covers the bug fix's export
// side: SERVICE-TYPE/USERNAME must not be lost when an OnlineService that
// came from IMPP carries them. Per docs/adrs/0002-correspondence-table-locked-oracle.md three-array
// design, which array an entry lives in IS the provenance decision — an
// ImppAddresses entry always emits as IMPP (never SOCIALPROFILE), carrying
// its SERVICE-TYPE/USERNAME params (RFC 9554 §4.9/§4.10 allows both on
// either property).
func TestExport_OnlineServiceServiceTypeUsername(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		ImppAddresses: []contactmodel.OnlineService{{
			URI: "xmpp:alice@example.com", Service: "xmpp", User: "alice@example.com",
		}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "IMPP",
		map[string]string{"SERVICE-TYPE": "xmpp", "USERNAME": "alice@example.com"}, "xmpp:alice@example.com")
}

func TestExport_SocialProfile(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Mastodon", URI: "https://example.com/@foo", User: "foo"}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "SOCIALPROFILE",
		map[string]string{"SERVICE-TYPE": "Mastodon", "USERNAME": "foo"}, "https://example.com/@foo")
}

func TestExport_SocialProfileTextValue(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "SomeSite", User: "peter94"}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "SOCIALPROFILE",
		map[string]string{"SERVICE-TYPE": "SomeSite", "VALUE": "text"}, "peter94")
}

// assertOnlineServiceEqual checks the semantic fields owned by the vCard
// online-service mapping. IDs and labels are deliberately excluded: they are
// identity/presentation fields rather than correspondence data.
func assertOnlineServiceEqual(t *testing.T, got, want contactmodel.OnlineService) {
	t.Helper()
	require.Equal(t, want.Service, got.Service)
	require.Equal(t, want.URI, got.URI)
	require.Equal(t, want.User, got.User)
	require.Equal(t, want.Contexts, got.Contexts)
	if want.Pref == nil {
		require.Nil(t, got.Pref)
		return
	}
	require.NotNil(t, got.Pref)
	require.Equal(t, *want.Pref, *got.Pref)
}

func roundTripOnlineService(t *testing.T, rec *contactmodel.Record, want contactmodel.OnlineService, collection string) {
	t.Helper()
	out, _, err := Adapter{}.Export(rec)
	require.NoError(t, err)
	roundTripped, _, err := Adapter{}.Import(out)
	require.NoError(t, err)
	switch collection {
	case "impp":
		require.Len(t, roundTripped.Card.ImppAddresses, 1)
		require.Empty(t, roundTripped.Card.SocialProfiles)
		assertOnlineServiceEqual(t, roundTripped.Card.ImppAddresses[0], want)
	case "social":
		require.Len(t, roundTripped.Card.SocialProfiles, 1)
		require.Empty(t, roundTripped.Card.ImppAddresses)
		assertOnlineServiceEqual(t, roundTripped.Card.SocialProfiles[0], want)
	default:
		t.Fatalf("unknown online-service collection %q", collection)
	}
}

// Given a canonical handle-only IMPP row, vCard 4.0 export must use the handle
// as a text value and keep SERVICE-TYPE rather than emitting an empty URI.
func TestRoundTrip_ImppHandleOnly(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Instagram", User: "alice", Contexts: []string{"work"}, Pref: intPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{ImppAddresses: []contactmodel.OnlineService{want}}}

	out, _, err := Adapter{}.Export(rec)
	require.NoError(t, err)
	card, err := parseVCardForTest(out)
	require.NoError(t, err)
	impp := card["IMPP"]
	require.Len(t, impp, 1, "handle-only export must not emit an additional empty IMPP")
	require.Equal(t, "alice", impp[0].Value)
	require.Equal(t, "text", impp[0].Params.Get("VALUE"))
	require.Equal(t, "Instagram", impp[0].Params.Get("SERVICE-TYPE"))

	roundTripOnlineService(t, rec, want, "impp")
}

// Given a canonical handle-only SOCIALPROFILE row, vCard 4.0 export/import
// must preserve the handle as a text value.
func TestRoundTrip_SocialHandleOnly(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Instagram", User: "alice", Contexts: []string{"work"}, Pref: intPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "social")
}

// Given an IMPP row with both a URI and a user, vCard 4.0 export/import must
// preserve both fields rather than mistaking the URI for a handle.
func TestRoundTrip_ImppURIAndUser(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Signal", URI: "signal:+15551234567", User: "alice", Contexts: []string{"work"}, Pref: intPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{ImppAddresses: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "impp")
}

// Given a SOCIALPROFILE row with both a URI and a user, vCard 4.0
// export/import must preserve both fields rather than mistaking the URI for a handle.
func TestRoundTrip_SocialURIAndUser(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Signal", URI: "signal:+15551234567", User: "alice", Contexts: []string{"work"}, Pref: intPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "social")
}

// TestExport_OtherOnlineServicesWarnDrop covers Card.OtherOnlineServices
// (unclassified online services, e.g. GUI-added or JSContact-imported with
// no vCardName hint): per docs/adrs/0002-correspondence-table-locked-oracle.md, neither IMPP nor
// SOCIALPROFILE is a safe default guess, so these entries are dropped from
// vCard export entirely and reported via a warn Diagnostic.
func TestExport_OtherOnlineServicesWarnDrop(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		OtherOnlineServices: []contactmodel.OnlineService{{URI: "https://example.com/unclassified"}},
	}}
	out, diags, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	if strings.Contains(string(out), "example.com/unclassified") {
		t.Errorf("OtherOnlineServices entry was emitted into vCard output, want dropped: %s", out)
	}
	var found bool
	for _, d := range diags {
		if d.Concept == "onlineservice.other" && d.Severity == "warn" {
			found = true
		}
	}
	if !found {
		t.Errorf("no warn Diagnostic emitted for dropped OtherOnlineServices entry (concept onlineservice.other); diags = %+v", diags)
	}
}

// TestExport_EmailLabelWarnDrop covers Card.Emails[].Label (issue #968): a
// sibling field of the `email` concept (anchored on .Address only) with no
// vCard EMAIL carrier in either version. It must be dropped from export with
// a warn Diagnostic, not silently.
func TestExport_EmailLabelWarnDrop(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Emails: []contactmodel.Email{{Address: "ada@example.com", Label: "Work Email"}},
	}}
	out, diags, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	if strings.Contains(string(out), "Work Email") {
		t.Errorf("Email.Label leaked into vCard output, want dropped: %s", out)
	}
	var found bool
	for _, d := range diags {
		if d.Concept == "email.label" && d.Severity == "warn" {
			found = true
		}
	}
	if !found {
		t.Errorf("no warn Diagnostic emitted for dropped Email.Label; diags = %+v", diags)
	}
}

// TestExport_PhoneLabelWarnDrop covers Card.Phones[].Label (issue #968): a
// sibling field of the `phone` concept (anchored on .Number only) with no
// vCard TEL carrier in either version. It must be dropped from export with a
// warn Diagnostic, not silently.
func TestExport_PhoneLabelWarnDrop(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Phones: []contactmodel.Phone{{Number: "+15551234567", Label: "Mobile"}},
	}}
	out, diags, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	if strings.Contains(string(out), "Mobile") {
		t.Errorf("Phone.Label leaked into vCard output, want dropped: %s", out)
	}
	var found bool
	for _, d := range diags {
		if d.Concept == "phone.label" && d.Severity == "warn" {
			found = true
		}
	}
	if !found {
		t.Errorf("no warn Diagnostic emitted for dropped Phone.Label; diags = %+v", diags)
	}
}
