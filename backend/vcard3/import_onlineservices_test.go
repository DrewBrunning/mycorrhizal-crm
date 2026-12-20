package vcard3

import (
	"strings"
	"testing"

	"github.com/stretchr/testify/require"
)

// Concepts covered: impp, social.
func init() {
	registerImportCoverage("impp", "social")
}

const imppImportVCF = "BEGIN:VCARD\n" +
	"VERSION:3.0\n" +
	"FN:Frank Dawson\n" +
	"IMPP;TYPE=WORK:xmpp:frank@example.com\n" +
	"END:VCARD\n"

func TestImport_Impp(t *testing.T) {
	t.Parallel()
	rec, _, err := (Adapter{}).Import([]byte(imppImportVCF))
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	if len(rec.Card.ImppAddresses) != 1 {
		t.Fatalf("ImppAddresses = %+v, want 1 entry", rec.Card.ImppAddresses)
	}
	os := rec.Card.ImppAddresses[0]
	if os.URI != "xmpp:frank@example.com" {
		t.Errorf("URI = %q, want %q", os.URI, "xmpp:frank@example.com")
	}
	if os.Service != "" {
		t.Errorf("Service = %q, want empty", os.Service)
	}
	if len(rec.Card.SocialProfiles) != 0 {
		t.Errorf("SocialProfiles = %+v, want none", rec.Card.SocialProfiles)
	}
}

// RFC 9554 SS4.9/4.10: SERVICE-TYPE/USERNAME "MAY be specified on an IMPP or
// a SOCIALPROFILE property" — vCard 3.0 has no real custom parameters, so
// this adapter emulates them as grouped X-SERVICE-TYPE/X-USERNAME companion
// properties sharing IMPP's GROUP token (the same convention already used for
// X-SOCIALPROFILE/X-SERVICE-TYPE). A service-type/username-tagged IMPP field
// MUST populate Service/User on import — it must not be silently dropped.
const imppImportWithServiceAndUsernameVCF = "BEGIN:VCARD\n" +
	"VERSION:3.0\n" +
	"FN:Frank Dawson\n" +
	"item1.IMPP;TYPE=WORK:xmpp:frank@example.com\n" +
	"item1.X-SERVICE-TYPE:Jabber\n" +
	"item1.X-USERNAME:frank94\n" +
	"END:VCARD\n"

func TestImport_ImppWithServiceAndUsername(t *testing.T) {
	t.Parallel()
	rec, _, err := (Adapter{}).Import([]byte(imppImportWithServiceAndUsernameVCF))
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	if len(rec.Card.ImppAddresses) != 1 {
		t.Fatalf("ImppAddresses = %+v, want 1 entry", rec.Card.ImppAddresses)
	}
	os := rec.Card.ImppAddresses[0]
	if os.URI != "xmpp:frank@example.com" {
		t.Errorf("URI = %q, want %q", os.URI, "xmpp:frank@example.com")
	}
	if os.Service != "Jabber" {
		t.Errorf("Service = %q, want %q", os.Service, "Jabber")
	}
	if os.User != "frank94" {
		t.Errorf("User = %q, want %q", os.User, "frank94")
	}
}

// A foreign vCard 3.0 IMPP value is still a URI even when its grouped
// X-USERNAME companion happens to contain a shorter handle.
func TestImport_ImppURIWithMatchingUsernameRemainsURI(t *testing.T) {
	t.Parallel()
	raw := []byte("BEGIN:VCARD\n" +
		"VERSION:3.0\n" +
		"FN:Frank Dawson\n" +
		"item1.IMPP:xmpp:a@b\n" +
		"item1.X-USERNAME:a\n" +
		"END:VCARD\n")
	rec, _, err := (Adapter{}).Import(raw)
	require.NoError(t, err)
	require.Len(t, rec.Card.ImppAddresses, 1)
	require.Equal(t, "xmpp:a@b", rec.Card.ImppAddresses[0].URI)
	require.Equal(t, "a", rec.Card.ImppAddresses[0].User)
}

// A handle-only IMPP imported from another client is recognized only when the
// text value matches the X-USERNAME companion in the same property group.
func TestImport_ImppHandleOnly(t *testing.T) {
	t.Parallel()
	raw := []byte("BEGIN:VCARD\n" +
		"VERSION:3.0\n" +
		"FN:Frank Dawson\n" +
		"item1.IMPP:alice\n" +
		"item1.X-SERVICE-TYPE:Instagram\n" +
		"item1.X-USERNAME:alice\n" +
		"END:VCARD\n")
	rec, _, err := (Adapter{}).Import(raw)
	require.NoError(t, err)
	require.Len(t, rec.Card.ImppAddresses, 1)
	require.Empty(t, rec.Card.ImppAddresses[0].URI)
	require.Equal(t, "alice", rec.Card.ImppAddresses[0].User)
	require.Equal(t, "Instagram", rec.Card.ImppAddresses[0].Service)
}

// The same URI/username distinction applies to X-SOCIALPROFILE.
func TestImport_SocialURIWithMatchingUsernameRemainsURI(t *testing.T) {
	t.Parallel()
	raw := []byte("BEGIN:VCARD\n" +
		"VERSION:3.0\n" +
		"FN:Frank Dawson\n" +
		"item1.X-SOCIALPROFILE:xmpp:a@b\n" +
		"item1.X-USERNAME:a\n" +
		"END:VCARD\n")
	rec, _, err := (Adapter{}).Import(raw)
	require.NoError(t, err)
	require.Len(t, rec.Card.SocialProfiles, 1)
	require.Equal(t, "xmpp:a@b", rec.Card.SocialProfiles[0].URI)
	require.Equal(t, "a", rec.Card.SocialProfiles[0].User)
}

// A non-URI value without a matching grouped X-USERNAME remains unchanged;
// there is no safe basis for guessing that it is a handle.
func TestImport_ImppRelativeValueWithoutMatchingUsernameRemainsURI(t *testing.T) {
	t.Parallel()
	raw := []byte("BEGIN:VCARD\n" +
		"VERSION:3.0\n" +
		"FN:Frank Dawson\n" +
		"item1.IMPP:alice\n" +
		"item1.X-USERNAME:bob\n" +
		"END:VCARD\n")
	rec, _, err := (Adapter{}).Import(raw)
	require.NoError(t, err)
	require.Len(t, rec.Card.ImppAddresses, 1)
	require.Equal(t, "alice", rec.Card.ImppAddresses[0].URI)
	require.Equal(t, "bob", rec.Card.ImppAddresses[0].User)
}

const socialImportVCF = "BEGIN:VCARD\n" +
	"VERSION:3.0\n" +
	"FN:Frank Dawson\n" +
	"item1.X-SOCIALPROFILE;TYPE=WORK:https://example.com/@frank\n" +
	"item1.X-SERVICE-TYPE:Mastodon\n" +
	"END:VCARD\n"

func TestImport_Social(t *testing.T) {
	t.Parallel()
	rec, _, err := (Adapter{}).Import([]byte(socialImportVCF))
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	if len(rec.Card.SocialProfiles) != 1 {
		t.Fatalf("SocialProfiles = %+v, want 1 entry", rec.Card.SocialProfiles)
	}
	os := rec.Card.SocialProfiles[0]
	if os.URI != "https://example.com/@frank" {
		t.Errorf("URI = %q, want %q", os.URI, "https://example.com/@frank")
	}
	if os.Service != "Mastodon" {
		t.Errorf("Service = %q, want %q", os.Service, "Mastodon")
	}
	if len(rec.Card.ImppAddresses) != 0 {
		t.Errorf("ImppAddresses = %+v, want none", rec.Card.ImppAddresses)
	}
}

// Mirrors TestImport_ImppWithServiceAndUsername: RFC 9554 SS4.9/4.10 also
// allows SERVICE-TYPE/USERNAME on SOCIALPROFILE, so a grouped X-USERNAME
// companion field alongside X-SOCIALPROFILE/X-SERVICE-TYPE must populate User
// (previously never read at all for SOCIALPROFILE).
const socialImportWithUsernameVCF = "BEGIN:VCARD\n" +
	"VERSION:3.0\n" +
	"FN:Frank Dawson\n" +
	"item1.X-SOCIALPROFILE;TYPE=WORK:https://example.com/@frank\n" +
	"item1.X-SERVICE-TYPE:Mastodon\n" +
	"item1.X-USERNAME:frank94\n" +
	"END:VCARD\n"

func TestImport_SocialWithUsername(t *testing.T) {
	t.Parallel()
	rec, _, err := (Adapter{}).Import([]byte(socialImportWithUsernameVCF))
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	if len(rec.Card.SocialProfiles) != 1 {
		t.Fatalf("SocialProfiles = %+v, want 1 entry", rec.Card.SocialProfiles)
	}
	os := rec.Card.SocialProfiles[0]
	if os.URI != "https://example.com/@frank" {
		t.Errorf("URI = %q, want %q", os.URI, "https://example.com/@frank")
	}
	if os.Service != "Mastodon" {
		t.Errorf("Service = %q, want %q", os.Service, "Mastodon")
	}
	if os.User != "frank94" {
		t.Errorf("User = %q, want %q", os.User, "frank94")
	}
	// X-USERNAME is a known companion of X-SOCIALPROFILE/X-SERVICE-TYPE (the
	// vCard-3.0 emulation of RFC 9554 §4.9/4.10 USERNAME), so it must NOT be
	// captured into Passthrough.VCard as an unknown property — otherwise the
	// value is double-represented and a second export round-trips it twice.
	for _, p := range rec.Passthrough.VCard {
		if strings.EqualFold(p.Name, "x-username") {
			t.Errorf("X-USERNAME leaked into Passthrough.VCard: %+v", p)
		}
	}
}
