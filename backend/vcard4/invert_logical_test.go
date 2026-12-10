package vcard4

import (
	"testing"

	vcard "github.com/emersion/go-vcard"
	"github.com/stretchr/testify/require"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"
)

func TestParamHelpersNilField(t *testing.T) {
	t.Parallel()
	require.Empty(t, paramValue(nil, ParamAuthor))
	require.Nil(t, paramAll(nil, ParamAuthor))
	require.Empty(t, paramValue(&vcard.Field{}, ParamAuthor))
	require.Nil(t, paramAll(&vcard.Field{}, ParamAuthor))

	f := &vcard.Field{Params: vcard.Params{ParamAuthor: []string{"mailto:alice@example.com"}}}
	require.Equal(t, "mailto:alice@example.com", paramValue(f, ParamAuthor))
	require.Equal(t, []string{"mailto:alice@example.com"}, paramAll(f, ParamAuthor))
}

// TestExport_NamePhoneticScriptOrSystemAlone pins that either phonetic
// selector alone reaches the N PHONETIC/SCRIPT params; the presence guard is
// an OR, not an AND.
func TestExport_NamePhoneticScriptOrSystemAlone(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name     string
		system   string
		script   string
		wantPara map[string]string
	}{
		{"system_only", "jyut", "", map[string]string{"PHONETIC": "jyut"}},
		{"script_only", "", "Latn", map[string]string{"SCRIPT": "Latn"}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			rec := &contactmodel.Record{Card: contactmodel.Card{Name: &contactmodel.Name{
				PhoneticSystem: tc.system,
				PhoneticScript: tc.script,
				Components: []contactmodel.NameComponent{
					{Kind: "surname", Value: "孫", Phonetic: "syun1"},
				},
			}}}
			out, _, err := Adapter{}.Export(rec)
			if err != nil {
				t.Fatalf("Export: %v", err)
			}
			rfctest.AssertVCardLine(t, out, "N", tc.wantPara, "syun1;;;;;;")
		})
	}
}

// TestExport_OrganizationWithoutTitleHasNoGroup proves a GROUP is assigned to
// an ORG only when one of its identifiers is actually referenced by a title.
func TestExport_OrganizationWithoutTitleHasNoGroup(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Organizations: []contactmodel.Organization{{ID: "ORG-1", Name: "Acme"}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	card, err := parseVCardForTest(out)
	if err != nil {
		t.Fatalf("re-parse: %v", err)
	}
	require.Len(t, card["ORG"], 1)
	require.Empty(t, card["ORG"][0].Group, "an unreferenced ORG must not carry a synthetic GROUP")
}

// TestExport_TitleWithEmptyOrganizationIDHasNoGroup proves a title with no
// OrganizationID is not grouped even when the exported org map happens to
// contain an entry for the empty key.
func TestExport_TitleWithEmptyOrganizationIDHasNoGroup(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Organizations: []contactmodel.Organization{{ID: "", Name: "Acme"}},
		Titles: []contactmodel.Title{
			{Name: "Linked", Kind: "role", OrganizationID: "org1"},
			{Name: "Unlinked", Kind: "role", OrganizationID: ""},
		},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	card, err := parseVCardForTest(out)
	if err != nil {
		t.Fatalf("re-parse: %v", err)
	}
	require.Len(t, card["ROLE"], 2)
	require.Len(t, card["ORG"], 1)
	linkedGroup := ""
	for _, f := range card["ROLE"] {
		switch f.Value {
		case "Linked":
			linkedGroup = f.Group
		case "Unlinked":
			require.Empty(t, f.Group, "a title with an empty OrganizationID must not be grouped")
		}
	}
	require.NotEmpty(t, linkedGroup, "the title whose OrganizationID matches the org's synthetic ID must be grouped")
	require.Equal(t, linkedGroup, card["ORG"][0].Group,
		"the org and its referencing title must share one GROUP")
}

// TestExport_AnniversaryCalendarScaleKinds pins the export half of the CALSCALE
// round trip: only a non-gregorian partial date carries the param.
func TestExport_AnniversaryCalendarScaleKinds(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name  string
		scale string
		want  string
	}{
		{"chinese", "chinese", "chinese"},
		{"gregorian", "gregorian", ""},
		{"empty", "", ""},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			a := contactmodel.Anniversary{Kind: "birth", Date: partialDate(1985, 4, 12)}
			a.Date.Partial.CalendarScale = tc.scale
			out, _, err := Adapter{}.Export(&contactmodel.Record{Card: contactmodel.Card{Anniversaries: []contactmodel.Anniversary{a}}})
			if err != nil {
				t.Fatalf("Export: %v", err)
			}
			card, err := parseVCardForTest(out)
			if err != nil {
				t.Fatalf("re-parse: %v", err)
			}
			require.Len(t, card["BDAY"], 1)
			require.Equal(t, tc.want, card["BDAY"][0].Params.Get(ParamCalscale))
		})
	}
}

// TestExport_AnniversaryTimestampWithNoPartialDate proves the CALSCALE guard
// does not dereference a nil PartialDate on a timestamp-valued anniversary.
func TestExport_AnniversaryTimestampWithNoPartialDate(t *testing.T) {
	t.Parallel()
	ts := "1996-04-15T00:00:00Z"
	a := contactmodel.Anniversary{Kind: "birth", Date: contactmodel.AnniversaryDate{Timestamp: &ts}}
	out, _, err := Adapter{}.Export(&contactmodel.Record{Card: contactmodel.Card{Anniversaries: []contactmodel.Anniversary{a}}})
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "BDAY", nil, ts)
}

// TestImport_AnniversaryCalendarScaleKinds pins the import half of the CALSCALE
// round trip and the nil-PartialDate guard on a timestamp.
func TestImport_AnniversaryCalendarScaleKinds(t *testing.T) {
	t.Parallel()
	t.Run("partial_date", func(t *testing.T) {
		t.Parallel()
		const raw = "BEGIN:VCARD\nVERSION:4.0\nFN:Ada Lovelace\nBDAY;CALSCALE=chinese:--0315\nEND:VCARD\n"
		rec, _, err := Adapter{}.Import([]byte(raw))
		if err != nil {
			t.Fatalf("Import: %v", err)
		}
		require.Len(t, rec.Card.Anniversaries, 1)
		require.NotNil(t, rec.Card.Anniversaries[0].Date.Partial)
		require.Equal(t, "chinese", rec.Card.Anniversaries[0].Date.Partial.CalendarScale)
	})
	t.Run("timestamp_ignores_calscale", func(t *testing.T) {
		t.Parallel()
		const raw = "BEGIN:VCARD\nVERSION:4.0\nFN:Ada Lovelace\nBDAY;CALSCALE=chinese:19960415T000000Z\nEND:VCARD\n"
		rec, _, err := Adapter{}.Import([]byte(raw))
		if err != nil {
			t.Fatalf("Import: %v", err)
		}
		require.Len(t, rec.Card.Anniversaries, 1)
		require.NotNil(t, rec.Card.Anniversaries[0].Date.Timestamp)
	})
}

// TestImport_AnniversaryPlaceAttachesToMatchingDate proves a BIRTHPLACE is
// attached to the existing birth anniversary (rather than only creating a
// place-only extra), matching on kind while the place is still nil.
func TestImport_AnniversaryPlaceAttachesToMatchingDate(t *testing.T) {
	t.Parallel()
	const raw = "BEGIN:VCARD\nVERSION:4.0\nFN:Ada Lovelace\nBDAY:19850412\nBIRTHPLACE:City Hospital\nEND:VCARD\n"
	rec, _, err := Adapter{}.Import([]byte(raw))
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	require.Len(t, rec.Card.Anniversaries, 1)
	require.NotNil(t, rec.Card.Anniversaries[0].Place)
	require.Equal(t, "City Hospital", rec.Card.Anniversaries[0].Place.Full)
}

// TestImport_AnniversaryPlaceDoesNotAttachToDifferentKind proves a BIRTHPLACE
// is never attached to an existing death anniversary: the kind must match, so
// the place becomes its own birth anniversary instead.
func TestImport_AnniversaryPlaceDoesNotAttachToDifferentKind(t *testing.T) {
	t.Parallel()
	const raw = "BEGIN:VCARD\nVERSION:4.0\nFN:Ada Lovelace\nDEATHDATE:19960415\nBIRTHPLACE:City Hospital\nEND:VCARD\n"
	rec, _, err := Adapter{}.Import([]byte(raw))
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	require.Len(t, rec.Card.Anniversaries, 2)
	var death, birth *contactmodel.Anniversary
	for i := range rec.Card.Anniversaries {
		switch rec.Card.Anniversaries[i].Kind {
		case "death":
			death = &rec.Card.Anniversaries[i]
		case "birth":
			birth = &rec.Card.Anniversaries[i]
		}
	}
	require.NotNil(t, death)
	require.NotNil(t, birth)
	require.Nil(t, death.Place, "a birth place must not attach to a death anniversary")
	require.NotNil(t, birth.Place)
	require.Equal(t, "City Hospital", birth.Place.Full)
}

// TestExport_AnniversaryPlaceFullWithComponentsDoesNotWarn proves the lossy
// components-only diagnostic fires only when neither Full nor Coordinates is
// present; a full address with components is not lossy.
func TestExport_AnniversaryPlaceFullWithComponentsDoesNotWarn(t *testing.T) {
	t.Parallel()
	a := contactmodel.Anniversary{Kind: "birth", Place: &contactmodel.Address{
		Full:       "City Hospital",
		Components: []contactmodel.AddressComponent{{Kind: "country", Value: "UK"}},
	}}
	_, diags, err := Adapter{}.Export(&contactmodel.Record{Card: contactmodel.Card{Anniversaries: []contactmodel.Anniversary{a}}})
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	for _, d := range diags {
		require.NotEqual(t, "anniversary.place.birth", d.Concept,
			"a place with Full must not be reported as components-only, diags = %+v", diags)
	}
}

// TestImport_NoteAuthorURIOrNameAlone pins that AUTHOR and AUTHOR-NAME are
// independent optional params: either one alone creates the Author.
func TestImport_NoteAuthorURIOrNameAlone(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name string
		line string
		want *contactmodel.Author
	}{
		{"uri_only", `NOTE;AUTHOR="mailto:alice@example.com":hello`, &contactmodel.Author{URI: "mailto:alice@example.com"}},
		{"name_only", `NOTE;AUTHOR-NAME="Alice":hello`, &contactmodel.Author{Name: "Alice"}},
		{"none", `NOTE:hello`, nil},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			raw := "BEGIN:VCARD\nVERSION:4.0\nFN:Ada Lovelace\n" + tc.line + "\nEND:VCARD\n"
			rec, _, err := Adapter{}.Import([]byte(raw))
			if err != nil {
				t.Fatalf("Import: %v", err)
			}
			require.Len(t, rec.Card.Notes, 1)
			if tc.want == nil {
				require.Nil(t, rec.Card.Notes[0].Author)
				return
			}
			require.NotNil(t, rec.Card.Notes[0].Author)
			require.Equal(t, tc.want.Name, rec.Card.Notes[0].Author.Name)
			require.Equal(t, tc.want.URI, rec.Card.Notes[0].Author.URI)
		})
	}
}

// TestExport_ResourceMediaTypeRequiresFlag proves MEDIATYPE is emitted only on
// resource properties that model it (photo/logo/sound/key), never merely
// because a value happens to carry a media type.
func TestExport_ResourceMediaTypeRequiresFlag(t *testing.T) {
	t.Parallel()
	t.Run("calendar_with_media_type_omits_param", func(t *testing.T) {
		t.Parallel()
		rec := &contactmodel.Record{Card: contactmodel.Card{
			Calendars: []contactmodel.Resource{{URI: "https://example.com/calendar", MediaType: "text/calendar"}},
		}}
		out, _, err := Adapter{}.Export(rec)
		if err != nil {
			t.Fatalf("Export: %v", err)
		}
		card, err := parseVCardForTest(out)
		if err != nil {
			t.Fatalf("re-parse: %v", err)
		}
		require.Len(t, card["CALURI"], 1)
		require.Empty(t, card["CALURI"][0].Params.Get(ParamMediatype))
	})
	t.Run("photo_without_media_type_omits_param", func(t *testing.T) {
		t.Parallel()
		rec := &contactmodel.Record{Card: contactmodel.Card{
			Media: []contactmodel.Resource{{Kind: "photo", URI: "https://example.com/photo.jpg"}},
		}}
		out, _, err := Adapter{}.Export(rec)
		if err != nil {
			t.Fatalf("Export: %v", err)
		}
		card, err := parseVCardForTest(out)
		if err != nil {
			t.Fatalf("re-parse: %v", err)
		}
		require.Len(t, card["PHOTO"], 1)
		require.Empty(t, card["PHOTO"][0].Params.Get(ParamMediatype))
	})
}

// TestFixCategoryListEscapes_TrailingCRWithoutLF proves the line scanner does
// not index past the buffer when the final line is not CRLF-terminated.
func TestFixCategoryListEscapes_TrailingCRWithoutLF(t *testing.T) {
	t.Parallel()
	in := []byte("CATEGORIES:a\\,b\r")
	require.Equal(t, string(in), string(fixCategoryListEscapes(in)))
}

// TestFixCategoryListEscapes_PartialTrailingLine proves a final line without
// CRLF is copied through unchanged after the last complete CATEGORIES line.
func TestFixCategoryListEscapes_PartialTrailingLine(t *testing.T) {
	t.Parallel()
	in := []byte("CATEGORIES:a\\,b\r\nNOTE:tail")
	require.Equal(t, "CATEGORIES:a,b\r\nNOTE:tail", string(fixCategoryListEscapes(in)))
}

// TestFixCategoryListEscapes_OnlyCRLFTerminatesLines proves a bare LF inside a
// line is not treated as a property boundary (only CRLF is).
func TestFixCategoryListEscapes_OnlyCRLFTerminatesLines(t *testing.T) {
	t.Parallel()
	in := []byte("CATEGORIES:a\\,b\n\nNOTE:c\\,d\r\n")
	require.Equal(t, "CATEGORIES:a,b\n\nNOTE:c,d\r\n", string(fixCategoryListEscapes(in)))
}

func TestNormalizeAppleLabelPartialMarkers(t *testing.T) {
	t.Parallel()
	cases := []struct {
		in   string
		want string
	}{
		{"_$!<Home>!$_", "home"},
		{"_$!<Mobile>!$_", "cell"},
		{"_$!<Home>", "_$!<Home>"},
		{"Home>!$_", "Home>!$_"},
		{"home", "home"},
	}
	for _, tc := range cases {
		require.Equalf(t, tc.want, normalizeAppleLabel(tc.in), "normalizeAppleLabel(%q)", tc.in)
	}
}
