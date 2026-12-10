package vcard4

import (
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"
)

func init() {
	registerExportCoverage(
		"name.full", "name.surname", "name.given", "name.given2",
		"name.title", "name.credential", "name.surname2", "name.generation",
		"name.phonetic",
	)
}

func TestExport_NameFull(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{Name: &contactmodel.Name{Full: "J. Doe"}}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "FN", nil, "J. Doe")
}

func TestExport_NameComponents(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{Name: &contactmodel.Name{
		Full: "Dr. John Philip Paul Stevenson Jr.",
		Components: []contactmodel.NameComponent{
			{Kind: "surname", Value: "Stevenson"},
			{Kind: "given", Value: "John"},
			{Kind: "given2", Value: "Philip"},
			{Kind: "title", Value: "Dr."},
			{Kind: "credential", Value: "Jr."},
			{Kind: "surname2", Value: "Torres"},
			{Kind: "generation", Value: "Jr."},
		},
	}}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	// n_component: N order = Family;Given;Additional;Prefix;Suffix;Surname2;Generation.
	rfctest.AssertVCardLine(t, out, "N", nil, "Stevenson;John;Philip;Dr.;Jr.;Torres;Jr.")
}

func TestExport_NameSurname2AndGeneration(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{Name: &contactmodel.Name{
		Components: []contactmodel.NameComponent{
			{Kind: "surname", Value: "Garcia"},
			{Kind: "surname2", Value: "Torres"},
			{Kind: "generation", Value: "II"},
		},
	}}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "N", nil, "Garcia;;;;;Torres;II")
}

// TestExport_NameEmptyWarns pins the RFC 6350 §6.2.1 requirement that FN is
// mandatory: with no Full and no components to derive one from, export still
// emits an empty FN and reports why via a name.full warning. It must not
// invent an N line for a name that has no components.
func TestExport_NameEmptyWarns(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{}
	out, diags, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "FN", nil, "")
	if strings.Contains(string(out), "\r\nN:") {
		t.Errorf("empty name emitted an N line:\n%s", out)
	}
	var found bool
	for _, d := range diags {
		if d.Concept == "name.full" && d.Severity == "warn" {
			found = true
		}
	}
	if !found {
		t.Errorf("expected a name.full warning for the empty FN, got %+v", diags)
	}
}

func TestExport_NameDerivedFN(t *testing.T) {
	t.Parallel()
	// Reproduces the golden fixture derived-fn.v4.vcf: N:;John;Quinlan;Mr.;
	// -> FN;DERIVED=TRUE:Mr. John Quinlan (RFC 9554 §4.4).
	rec := &contactmodel.Record{Card: contactmodel.Card{Name: &contactmodel.Name{
		Components: []contactmodel.NameComponent{
			{Kind: "given", Value: "John"},
			{Kind: "given2", Value: "Quinlan"},
			{Kind: "title", Value: "Mr."},
		},
	}}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "FN", map[string]string{"DERIVED": "TRUE"}, "Mr. John Quinlan")
}

func TestExport_NamePhonetic(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{Name: &contactmodel.Name{
		PhoneticSystem: "jyut",
		PhoneticScript: "Latn",
		Components: []contactmodel.NameComponent{
			{Kind: "surname", Value: "孫", Phonetic: "syun1"},
			{Kind: "given", Value: "中山", Phonetic: "zung1saan1"},
		},
	}}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "N",
		map[string]string{"PHONETIC": "jyut", "SCRIPT": "Latn"},
		"syun1;zung1saan1;;;;;")
}
