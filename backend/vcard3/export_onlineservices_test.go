package vcard3

import (
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"

	"github.com/stretchr/testify/require"
)

// Concepts covered: impp, social.
func init() {
	registerExportCoverage("impp", "social")
}

func TestExport_Impp(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		ImppAddresses: []contactmodel.OnlineService{{URI: "xmpp:frank@example.com", Contexts: []string{"work"}}},
	}}
	out, _, err := (Adapter{}).Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, PropImpp, map[string]string{"TYPE": "WORK"}, "xmpp:frank@example.com")
}

// RFC 9554 SS4.9/4.10: SERVICE-TYPE/USERNAME "MAY be specified on an IMPP or
// a SOCIALPROFILE property". This adapter's vCard-3.0 emulation of those
// params emits grouped X-SERVICE-TYPE/X-USERNAME companion properties sharing
// IMPP's GROUP token (mirroring the existing X-SOCIALPROFILE/X-SERVICE-TYPE
// convention below).
func TestExport_ImppWithServiceAndUsername(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		ImppAddresses: []contactmodel.OnlineService{{
			URI: "xmpp:frank@example.com", Service: "Jabber", User: "frank94", Contexts: []string{"work"},
		}},
	}}
	out, _, err := (Adapter{}).Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, PropImpp, map[string]string{"TYPE": "WORK"}, "xmpp:frank@example.com")
	rfctest.AssertVCardLine(t, out, PropXServiceType, nil, "Jabber")
	rfctest.AssertVCardLine(t, out, PropXUsername, nil, "frank94")
}

func TestExport_Social(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{
			URI: "https://example.com/@frank", Service: "Mastodon", Contexts: []string{"work"},
		}},
	}}
	out, _, err := (Adapter{}).Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, PropXSocialProfile, map[string]string{"TYPE": "WORK"}, "https://example.com/@frank")
	rfctest.AssertVCardLine(t, out, PropXServiceType, nil, "Mastodon")
}

// Mirrors TestExport_ImppWithServiceAndUsername: SOCIALPROFILE's User field
// must round-trip through a grouped X-USERNAME companion property too
// (previously never emitted at all for SOCIALPROFILE).
func TestExport_SocialWithUsername(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{
			URI: "https://example.com/@frank", Service: "Mastodon", User: "frank94", Contexts: []string{"work"},
		}},
	}}
	out, _, err := (Adapter{}).Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, PropXSocialProfile, map[string]string{"TYPE": "WORK"}, "https://example.com/@frank")
	rfctest.AssertVCardLine(t, out, PropXServiceType, nil, "Mastodon")
	rfctest.AssertVCardLine(t, out, PropXUsername, nil, "frank94")
}

func onlineServiceIntPtr(v int) *int { return &v }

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
	out, _, err := (Adapter{}).Export(rec)
	require.NoError(t, err)
	roundTripped, _, err := (Adapter{}).Import(out)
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

// Given a canonical handle-only IMPP row, vCard 3.0 export must keep the
// handle as the property value and carry its service and username companions.
func TestRoundTrip_ImppHandleOnly(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Instagram", User: "alice", Contexts: []string{"work"}, Pref: onlineServiceIntPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{ImppAddresses: []contactmodel.OnlineService{want}}}

	out, _, err := (Adapter{}).Export(rec)
	require.NoError(t, err)
	rfctest.AssertVCardLine(t, out, PropImpp, map[string]string{"TYPE": "WORK"}, "alice")
	rfctest.AssertVCardLine(t, out, PropXServiceType, nil, "Instagram")
	rfctest.AssertVCardLine(t, out, PropXUsername, nil, "alice")

	roundTripOnlineService(t, rec, want, "impp")
}

// Given a canonical handle-only SOCIALPROFILE row, vCard 3.0 export must keep
// the handle as the property value and carry its service and username companions.
func TestRoundTrip_SocialHandleOnly(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Instagram", User: "alice", Contexts: []string{"work"}, Pref: onlineServiceIntPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}

	out, _, err := (Adapter{}).Export(rec)
	require.NoError(t, err)
	rfctest.AssertVCardLine(t, out, PropXSocialProfile, map[string]string{"TYPE": "WORK"}, "alice")
	rfctest.AssertVCardLine(t, out, PropXServiceType, nil, "Instagram")
	rfctest.AssertVCardLine(t, out, PropXUsername, nil, "alice")

	roundTripOnlineService(t, rec, want, "social")
}

// Given an IMPP row with both a URI and a user, vCard 3.0 export/import must
// preserve both fields rather than mistaking the URI for a handle.
func TestRoundTrip_ImppURIAndUser(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Signal", URI: "signal:+15551234567", User: "alice", Contexts: []string{"work"}, Pref: onlineServiceIntPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{ImppAddresses: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "impp")
}

// Given a SOCIALPROFILE row with both a URI and a user, vCard 3.0
// export/import must preserve both fields rather than mistaking the URI for a handle.
func TestRoundTrip_SocialURIAndUser(t *testing.T) {
	t.Parallel()
	want := contactmodel.OnlineService{Service: "Signal", URI: "signal:+15551234567", User: "alice", Contexts: []string{"work"}, Pref: onlineServiceIntPtr(1)}
	rec := &contactmodel.Record{Card: contactmodel.Card{SocialProfiles: []contactmodel.OnlineService{want}}}
	roundTripOnlineService(t, rec, want, "social")
}
