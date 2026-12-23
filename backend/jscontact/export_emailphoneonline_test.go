package jscontact

import (
	"encoding/json"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"

	"github.com/stretchr/testify/require"
)

func init() {
	registerExportCoverage("email", "phone", "impp", "social", "email.label", "phone.label", "onlineservice.other", "onlineservice.link-unresolved")
}

func TestExport_Email(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		UID:    "email-example",
		Emails: []contactmodel.Email{{ID: "k1", Address: "alice@example.com"}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/emails/k1/address", "alice@example.com")
}

func TestExport_Phone(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		UID:    "phone-example",
		Phones: []contactmodel.Phone{{ID: "k1", Number: "+15551234567", Features: []string{"voice"}}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/phones/k1/number", "+15551234567")
}

// TestExport_EmailLabel pins issue #968's email.label concept on export: the
// neutral Card.Emails[].Label lands at the RFC 9553 §2.3.1 EmailAddress
// `label` member, unlike the vCard formats which drop it with a warn.
func TestExport_EmailLabel(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		UID:    "email-label-example",
		Emails: []contactmodel.Email{{ID: "k1", Address: "alice@example.com", Label: "Work Email"}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/emails/k1/label", "Work Email")
}

// TestExport_PhoneLabel pins issue #968's phone.label concept on export: the
// neutral Card.Phones[].Label lands at the RFC 9553 §2.3.3 Phone `label`
// member, unlike the vCard formats which drop it with a warn.
func TestExport_PhoneLabel(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		UID:    "phone-label-example",
		Phones: []contactmodel.Phone{{ID: "k1", Number: "+15551234567", Label: "Mobile"}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/phones/k1/label", "Mobile")
}

func TestExport_IMPP(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		UID: "impp-example",
		ImppAddresses: []contactmodel.OnlineService{
			{ID: "OS-1", URI: "xmpp:alice@example.com", Pref: intPtr(1)},
		},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/onlineServices/OS-1/uri", "xmpp:alice@example.com")
	// re-tagged with vCardName="impp" (RFC 9555 §2.7.2/§2.15.3) so a later
	// re-import is fully faithful, not just heuristic.
	rfctest.AssertJSONPointer(t, out, "/onlineServices/OS-1/vCardName", "impp")
}

func TestExport_SocialProfile(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		UID: "social-example",
		SocialProfiles: []contactmodel.OnlineService{
			{ID: "OS-1", Service: "Mastodon", User: "alice", URI: "https://example.social/@alice"},
		},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/onlineServices/OS-1/service", "Mastodon")
	rfctest.AssertJSONPointer(t, out, "/onlineServices/OS-1/user", "alice")
	rfctest.AssertJSONPointer(t, out, "/onlineServices/OS-1/vCardName", "socialprofile")
}

// assertOnlineServiceEqual checks the semantic fields owned by the JSContact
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

// Given a canonical handle-only IMPP row, JSContact export/import must keep
// the service and user even when no URI exists.
func TestRoundTrip_ImppHandleOnly(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Instagram", User: "alice", Contexts: []string{"work"}, Pref: intPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{ImppAddresses: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "impp")
}

// Given a canonical handle-only SOCIALPROFILE row, JSContact export/import
// must keep the service and user even when no URI exists.
func TestRoundTrip_SocialHandleOnly(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Instagram", User: "alice", Contexts: []string{"work"}, Pref: intPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "social")
}

// Given an IMPP row with both a URI and a user, JSContact export/import must
// preserve both fields.
func TestRoundTrip_ImppURIAndUser(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Signal", URI: "signal:+15551234567", User: "alice", Contexts: []string{"work"}, Pref: intPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{ImppAddresses: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "impp")
}

// Given a SOCIALPROFILE row with both a URI and a user, JSContact
// export/import must preserve both fields.
func TestRoundTrip_SocialURIAndUser(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Signal", URI: "signal:+15551234567", User: "alice", Contexts: []string{"work"}, Pref: intPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "social")
}

// TestExport_HandleOnlyOnlineServiceVerbatim pins issue #3904's deliberate
// non-change: JSContact (like the account bundle and neutral Card) keeps a
// handle-only row as user-only; it never synthesizes a URI from the link-type
// registry, so a re-import sees exactly what was stored.
func TestExport_HandleOnlyOnlineServiceVerbatim(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		UID: "handle-only-example",
		SocialProfiles: []contactmodel.OnlineService{
			{ID: "ig-1", Service: "Instagram", User: "alice"},
		},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/onlineServices/ig-1/service", "Instagram")
	rfctest.AssertJSONPointer(t, out, "/onlineServices/ig-1/user", "alice")
	var doc struct {
		OnlineServices map[string]map[string]any `json:"onlineServices"`
	}
	if err := json.Unmarshal(out, &doc); err != nil {
		t.Fatalf("output is not valid JSON: %v", err)
	}
	if _, hasURI := doc.OnlineServices["ig-1"]["uri"]; hasURI {
		t.Errorf("JSContact export synthesized a uri for a handle-only row: %+v", doc.OnlineServices["ig-1"])
	}
}

func TestExport_OtherOnlineServiceNoVCardNameTag(t *testing.T) {
	t.Parallel()
	// OtherOnlineServices entries have genuinely unknown origin, so export
	// must NOT fabricate a vCardName tag (docs/adrs/0002-correspondence-table-locked-oracle.md).
	rec := &contactmodel.Record{Card: contactmodel.Card{
		UID: "unclassified-example",
		OtherOnlineServices: []contactmodel.OnlineService{
			{ID: "OS-1", Service: "Mastodon", User: "alice", URI: "https://example.social/@alice"},
		},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/onlineServices/OS-1/service", "Mastodon")

	var doc map[string]any
	if err := json.Unmarshal(out, &doc); err != nil {
		t.Fatalf("output is not valid JSON: %v", err)
	}
	os1 := doc["onlineServices"].(map[string]any)["OS-1"].(map[string]any)
	if _, present := os1["vCardName"]; present {
		t.Errorf("expected no vCardName key for an OtherOnlineServices entry, got %+v", os1)
	}
}
