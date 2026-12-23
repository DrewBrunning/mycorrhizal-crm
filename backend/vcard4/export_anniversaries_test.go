package vcard4

import (
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"
)

func init() {
	registerExportCoverage(
		"anniversary.birth", "anniversary.wedding", "anniversary.death",
		"anniversary.place.birth", "anniversary.place.death",
	)
}

func partialDate(y, m, d int) contactmodel.AnniversaryDate {
	return contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{Year: intPtr(y), Month: intPtr(m), Day: intPtr(d)}}
}

func TestExport_AnniversaryBirth(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Anniversaries: []contactmodel.Anniversary{{Kind: "birth", Date: partialDate(1985, 4, 12)}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "BDAY", nil, "1985-04-12")
}

func TestExport_AnniversaryWedding(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Anniversaries: []contactmodel.Anniversary{{Kind: "wedding", Date: partialDate(2009, 8, 16)}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "ANNIVERSARY", nil, "2009-08-16")
}

func TestExport_AnniversaryDeath(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Anniversaries: []contactmodel.Anniversary{{Kind: "death", Date: partialDate(1996, 4, 15)}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "DEATHDATE", nil, "1996-04-15")
}

// TestExport_AnniversaryCalendarScale pins RFC 6474 §2.1's CALSCALE
// parameter: a non-Gregorian partial date carries it through, while the
// default Gregorian scale is implicit and must not be emitted.
func TestExport_AnniversaryCalendarScale(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Anniversaries: []contactmodel.Anniversary{{
			Kind: "birth",
			Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{
				Month: intPtr(3), Day: intPtr(15), CalendarScale: "chinese",
			}},
		}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "BDAY", map[string]string{"CALSCALE": "chinese"}, "--03-15")
}

func TestExport_AnniversaryCalendarScaleGregorianOmitted(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Anniversaries: []contactmodel.Anniversary{{
			Kind: "birth",
			Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{
				Month: intPtr(3), Day: intPtr(15), CalendarScale: "gregorian",
			}},
		}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "BDAY", nil, "--03-15")
	if strings.Contains(strings.ToUpper(string(out)), ParamCalscale) {
		t.Errorf("gregorian CALSCALE must be implicit, but output contains %s:\n%s", ParamCalscale, out)
	}
}

func TestExport_AnniversaryPlaceBirth(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Anniversaries: []contactmodel.Anniversary{{Kind: "birth", Place: &contactmodel.Address{Full: "Babies'R'Us Hospital"}}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "BIRTHPLACE", nil, "Babies'R'Us Hospital")
}

func TestExport_AnniversaryPlaceDeath(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Anniversaries: []contactmodel.Anniversary{{Kind: "death", Place: &contactmodel.Address{Coordinates: "geo:41.7325,-49.9469"}}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "DEATHPLACE", map[string]string{"VALUE": "uri"}, "geo:41.7325,-49.9469")
}
