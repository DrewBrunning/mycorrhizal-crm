package vcard3

import (
	"testing"

	vcard "github.com/emersion/go-vcard"
	"github.com/stretchr/testify/require"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"
)

// TestExport_OrgProjectionFirstStillEmitted pins the first-ORG path: the
// projected-primary-entity rule suppresses a projected ORG only after the
// contact's own ORG has already been emitted. A card whose only ORG is the
// projection must still emit it (nothing else would carry the organisation).
func TestExport_OrgProjectionFirstStillEmitted(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Organizations: []contactmodel.Organization{{
			ID:   contactmodel.EntityProjectionIDPrefix + "1",
			Name: "Projected Co",
		}},
	}}
	out, _, err := (Adapter{}).Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, PropOrg, nil, "Projected Co")
}

// TestExport_ImppServiceOrUserAlone pins the grouped companion emission:
// SERVICE-TYPE and USERNAME are independent optional params, so either one
// alone must produce its X-SERVICE-TYPE/X-USERNAME companion.
func TestExport_ImppServiceOrUserAlone(t *testing.T) {
	t.Parallel()
	t.Run("service_only", func(t *testing.T) {
		t.Parallel()
		rec := &contactmodel.Record{Card: contactmodel.Card{
			ImppAddresses: []contactmodel.OnlineService{{URI: "xmpp:frank@example.com", Service: "Jabber"}},
		}}
		out, _, err := (Adapter{}).Export(rec)
		if err != nil {
			t.Fatalf("Export: %v", err)
		}
		rfctest.AssertVCardLine(t, out, PropXServiceType, nil, "Jabber")
		require.False(t, hasProp(t, out, PropXUsername), "service-only IMPP must not emit X-USERNAME")
	})
	t.Run("user_only", func(t *testing.T) {
		t.Parallel()
		rec := &contactmodel.Record{Card: contactmodel.Card{
			ImppAddresses: []contactmodel.OnlineService{{URI: "xmpp:frank@example.com", User: "frank94"}},
		}}
		out, _, err := (Adapter{}).Export(rec)
		if err != nil {
			t.Fatalf("Export: %v", err)
		}
		rfctest.AssertVCardLine(t, out, PropXUsername, nil, "frank94")
		require.False(t, hasProp(t, out, PropXServiceType), "user-only IMPP must not emit X-SERVICE-TYPE")
	})
}

// TestExport_NameEachComponentAlone pins that any one of the five vCard 3.0 N
// components is enough to emit N (the line would be omitted only when every
// slot is empty).
func TestExport_NameEachComponentAlone(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name  string
		kind  string
		value string
		want  string
	}{
		{"family", "surname", "Public", "Public;;;;"},
		{"given", "given", "John", ";John;;;"},
		{"additional", "given2", "Quinlan", ";;Quinlan;;"},
		{"prefix", "title", "Mr.", ";;;Mr.;"},
		{"suffix", "credential", "Esq.", ";;;;Esq."},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			rec := &contactmodel.Record{Card: contactmodel.Card{Name: &contactmodel.Name{
				Components: []contactmodel.NameComponent{{Kind: tc.kind, Value: tc.value}},
			}}}
			out, _, err := (Adapter{}).Export(rec)
			if err != nil {
				t.Fatalf("Export: %v", err)
			}
			rfctest.AssertVCardLine(t, out, PropN, nil, tc.want)
		})
	}
}

// TestImport_AdrLabelCountMismatchDropped pins the LABEL association guard:
// pairing by TYPE is safe only when there is exactly one ADR *and* exactly one
// LABEL for that TYPE. One ADR with two LABELs is ambiguous, so both labels
// must be dropped rather than attached to the only address.
func TestImport_AdrLabelCountMismatchDropped(t *testing.T) {
	t.Parallel()
	const raw = "BEGIN:VCARD\n" +
		"VERSION:3.0\n" +
		"FN:Ada Lovelace\n" +
		"ADR;TYPE=HOME:;;A Street\n" +
		"LABEL;TYPE=HOME:Alpha\n" +
		"LABEL;TYPE=HOME:Beta\n" +
		"END:VCARD\n"
	rec, diags, err := (Adapter{}).Import([]byte(raw))
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	require.Len(t, rec.Card.Addresses, 1)
	require.Empty(t, rec.Card.Addresses[0].Full, "ambiguous LABEL must not be assigned to the only ADR")
	require.True(t, hasWarn(diags, "adr.full"), "dropping an ambiguous LABEL must warn, diags = %+v", diags)
}

func TestGroupFieldsSkipsNilAndUngrouped(t *testing.T) {
	t.Parallel()
	fields := []*vcard.Field{
		nil,
		{Value: "plain"},
		{Value: "grouped", Group: "item1"},
	}
	grouped := groupFields(fields)
	require.Len(t, grouped, 1)
	require.Contains(t, grouped, "item1")
	require.Equal(t, "grouped", grouped["item1"].Value)
}

func TestUngroupedFieldsSkipsNilAndGrouped(t *testing.T) {
	t.Parallel()
	fields := []*vcard.Field{
		nil,
		{Value: "plain"},
		{Value: "grouped", Group: "item1"},
	}
	ungrouped := ungroupedFields(fields)
	require.Len(t, ungrouped, 1)
	require.Equal(t, "plain", ungrouped[0].Value)
}

func TestTypeTokensNilSafe(t *testing.T) {
	t.Parallel()
	require.Nil(t, typeTokens(nil))
	require.Nil(t, typeTokens(&vcard.Field{}))
	require.Equal(t, []string{"WORK"}, typeTokens(&vcard.Field{
		Params: vcard.Params{ParamType: []string{"WORK"}},
	}))
}

func TestLooksLikeURI(t *testing.T) {
	t.Parallel()
	cases := []struct {
		in   string
		want bool
	}{
		{"https://example.com/a", true},
		{"urn:isbn:0451450523", true},
		{"mailto:alice@example.com", true},
		{"example.com/a", false},
		{"", false},
	}
	for _, tc := range cases {
		require.Equalf(t, tc.want, looksLikeURI(tc.in), "looksLikeURI(%q)", tc.in)
	}
}

func TestLabelFromGroupSkipsNil(t *testing.T) {
	t.Parallel()
	fields := []*vcard.Field{nil, {Value: "found", Group: "item1"}}
	require.Equal(t, "found", labelFromGroup(fields, "item1"))
	require.Empty(t, labelFromGroup(fields, "missing"))
	require.Empty(t, labelFromGroup(fields, ""))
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
