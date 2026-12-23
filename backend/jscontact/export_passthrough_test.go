package jscontact

import (
	"encoding/json"
	"fmt"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"

	"github.com/stretchr/testify/require"
)

func init() {
	registerExportCoverage("pt.vcard", "pt.jscontact")
}

func TestExport_PassthroughVCardProps(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		UID: "pt-vcard-example",
	}}
	rec.Passthrough.VCard = []contactmodel.JCardProp{
		{Name: "x-custom-vcard-prop", Type: "text", Value: json.RawMessage(`"hello"`)},
	}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/vCardProps/0/name", "x-custom-vcard-prop")
	rfctest.AssertJSONPointer(t, out, "/vCardProps/0/value", "hello")
}

// TestExport_PassthroughUnknownTopLevelPropertyIsTrueInverse exercises the
// review-gate requirement that passthrough be a true inverse: importing a
// fixture with an unknown top-level property and re-exporting it must
// re-emit that property unchanged (docs/adrs/0003-golden-fixtures-external-test-oracle.md).
func TestExport_PassthroughUnknownTopLevelPropertyIsTrueInverse(t *testing.T) {
	t.Parallel()
	raw := []byte(`{
		"@type": "Card", "version": "1.0", "uid": "pt-jscontact-roundtrip-example",
		"x-vendor-extension": { "foo": "bar", "n": 42 }
	}`)
	rec, _, err := Adapter{}.Import(raw)
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/x-vendor-extension/foo", "bar")
	rfctest.AssertJSONPointer(t, out, "/x-vendor-extension/n", 42)
	// The mapped uid property must still be present and correct alongside it.
	rfctest.AssertJSONPointer(t, out, "/uid", "pt-jscontact-roundtrip-example")
}

// TestExport_PassthroughDeDupGuard exercises de-dup guard: a
// passthrough entry recorded under a pointer that collides with a property
// this adapter actually maps (e.g. "/uid") must never shadow or duplicate
// the mapped value.
func TestExport_PassthroughDeDupGuard(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{UID: "mapped-uid-wins"}}
	rec.Passthrough.JSContact = map[string]json.RawMessage{
		"/uid": json.RawMessage(`"should-never-appear"`),
	}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/uid", "mapped-uid-wins")
}

// TestExport_PassthroughUnknownNestedPropertyIsTrueInverse is the regression
// test for the defect this fix addresses, on the export side: importing a
// fixture with an unknown property nested INSIDE one emails{} entry and
// re-exporting it must re-emit that property at the same nested location
// ("/emails/E1/x-custom"), alongside the mapped sibling field, not drop it
// or (as an earlier, buggy version of this adapter would have done, had it
// even recovered the value) mis-splice it at the Card's top level.
func TestExport_PassthroughUnknownNestedPropertyIsTrueInverse(t *testing.T) {
	t.Parallel()
	raw := []byte(`{
		"@type": "Card", "version": "1.0", "uid": "pt-nested-roundtrip-example",
		"emails": {
			"E1": { "@type": "EmailAddress", "address": "alice@example.com", "x-custom": "keep-me" }
		}
	}`)
	rec, _, err := Adapter{}.Import(raw)
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/emails/E1/address", "alice@example.com")
	rfctest.AssertJSONPointer(t, out, "/emails/E1/x-custom", "keep-me")
	// It must NOT have been mis-spliced at the top level.
	if _, err := jsonPointerLookup(out, "/x-custom"); err == nil {
		t.Errorf("nested passthrough entry was spliced at the Card top level instead of /emails/E1/x-custom")
	}
}

// TestExport_PassthroughUnknownDeeplyNestedPropertyIsTrueInverse mirrors
// TestImport_PassthroughUnknownDeeplyNestedProperty on the export side: a
// property nested inside an array element of a non-Id-map component list
// (addresses{}.components[]) must round-trip at its full mixed map/array
// pointer.
func TestExport_PassthroughUnknownDeeplyNestedPropertyIsTrueInverse(t *testing.T) {
	t.Parallel()
	raw := []byte(`{
		"@type": "Card", "version": "1.0", "uid": "pt-deep-nested-roundtrip-example",
		"addresses": {
			"A1": { "@type": "Address", "components": [
				{ "@type": "AddressComponent", "kind": "locality", "value": "Springfield", "x-phonetic-hint": "SPRING-field" }
			]}
		}
	}`)
	rec, _, err := Adapter{}.Import(raw)
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/addresses/A1/components/0/value", "Springfield")
	rfctest.AssertJSONPointer(t, out, "/addresses/A1/components/0/x-phonetic-hint", "SPRING-field")
}

// TestExport_PassthroughNoteAuthorExtraIsTrueInverse
// (TestImport_PassthroughNoteAuthorExtra is the import mirror) pins that an
// unknown key inside a note's author sub-object is spliced back at
// "/notes/{id}/author/{key}", not dropped and not misplaced at the note or
// Card level.
func TestExport_PassthroughNoteAuthorExtraIsTrueInverse(t *testing.T) {
	t.Parallel()
	raw := []byte(`{
		"@type": "Card", "version": "1.0", "uid": "pt-note-author-roundtrip-example",
		"notes": {
			"N1": {
				"@type": "Note", "note": "Hello.",
				"author": { "@type": "Author", "name": "John Doe", "x-foo": 1 }
			}
		}
	}`)
	rec, _, err := Adapter{}.Import(raw)
	if err != nil {
		t.Fatalf("Import: %v", err)
	}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertJSONPointer(t, out, "/notes/N1/note", "Hello.")
	rfctest.AssertJSONPointer(t, out, "/notes/N1/author/name", "John Doe")
	rfctest.AssertJSONPointer(t, out, "/notes/N1/author/x-foo", 1)
}

// TestSpliceJSContactPassthroughRejectsPointerWithoutLeadingSlash guards the
// fail-safe filter at the top of spliceJSContactPassthrough: a passthrough key
// that is not an RFC 6901 pointer must be ignored, never spliced as a bare
// top-level property.
func TestSpliceJSContactPassthroughRejectsPointerWithoutLeadingSlash(t *testing.T) {
	t.Parallel()
	raw := []byte(`{"uid":"keep-me"}`)
	out, err := spliceJSContactPassthrough(raw, map[string]json.RawMessage{
		"not-a-pointer": json.RawMessage(`true`),
	})
	if err != nil {
		t.Fatalf("spliceJSContactPassthrough: %v", err)
	}
	require.JSONEq(t, string(raw), string(out),
		"a pointer without a leading slash must be ignored, not spliced at the document root")
}

// TestSplicePointerRejectsInvalidArrayIndexes pins the array-index guard in
// splicePointer: a non-numeric, negative or out-of-range token must leave the
// document untouched instead of fabricating a property or panicking.
func TestSplicePointerRejectsInvalidArrayIndexes(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name string
		seg  string
	}{
		{"non-numeric", "not-a-number"},
		{"negative", "-1"},
		{"out-of-range", "1"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			doc := []any{map[string]any{"keep": "yes"}}
			splicePointer(doc, []string{tc.seg, "x-custom"}, json.RawMessage(`true`))
			entry, ok := doc[0].(map[string]any)
			if !ok {
				t.Fatalf("array element shape changed: %T", doc[0])
			}
			require.Equal(t, "yes", entry["keep"])
			require.NotContains(t, entry, "x-custom",
				"an invalid array index must not splice a property into an element")
		})
	}
}

// TestSplicePointerValidArrayIndexStillSplices is the positive counterpart:
// the index guard must not reject a valid in-range pointer.
func TestSplicePointerValidArrayIndexStillSplices(t *testing.T) {
	t.Parallel()
	doc := []any{map[string]any{"keep": "yes"}}
	splicePointer(doc, []string{"0", "x-custom"}, json.RawMessage(`true`))
	entry := doc[0].(map[string]any)
	require.Equal(t, "yes", entry["keep"])
	require.Equal(t, true, entry["x-custom"])
}

// jsonPointerLookup is a minimal single-segment top-level lookup helper used
// only to assert a key's ABSENCE at the Card's top level (rfctest.AssertJSONPointer
// is built to assert presence/equality, not absence, so a small local helper
// is used here instead of stretching that one to a different job).
func jsonPointerLookup(raw []byte, pointer string) (json.RawMessage, error) {
	var doc map[string]json.RawMessage
	if err := json.Unmarshal(raw, &doc); err != nil {
		return nil, err
	}
	key := pointer[1:]
	v, ok := doc[key]
	if !ok {
		return nil, fmt.Errorf("no key %q", key)
	}
	return v, nil
}
