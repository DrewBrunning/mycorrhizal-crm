package vcard3

import (
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"

	"github.com/stretchr/testify/require"
)

// Issue #3439: iOS Contacts reads a yearless vCard 3.0 BDAY (--11-24) as year
// 2 and writes 0002-01-24 back. Apple's own yearless form is
// BDAY;X-APPLE-OMIT-YEAR=1604:1604-MM-DD. Export emits it for a month+day
// birthday; import maps it back to a yearless date. vCard 4.0 is unchanged.

func birthRecord(y, m, d *int) *contactmodel.Record {
	return &contactmodel.Record{Card: contactmodel.Card{Anniversaries: []contactmodel.Anniversary{{
		Kind: "birth", Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{Year: y, Month: m, Day: d}},
	}}}}
}

func TestExport_YearlessBirthdayUsesAppleOmitYear(t *testing.T) {
	m, d := 11, 24
	out, _, err := (Adapter{}).Export(birthRecord(nil, &m, &d))
	require.NoError(t, err)
	rfctest.AssertVCardLine(t, out, PropBday, map[string]string{"X-APPLE-OMIT-YEAR": "1604"}, "1604-11-24")
}

func TestExport_LeapDayYearlessBirthday(t *testing.T) {
	m, d := 2, 29
	out, _, err := (Adapter{}).Export(birthRecord(nil, &m, &d))
	require.NoError(t, err)
	rfctest.AssertVCardLine(t, out, PropBday, map[string]string{"X-APPLE-OMIT-YEAR": "1604"}, "1604-02-29")
}

func TestExport_DatedAndPartialBirthdaysUnchanged(t *testing.T) {
	y, m, d := 1990, 11, 24
	out, _, err := (Adapter{}).Export(birthRecord(&y, &m, &d))
	require.NoError(t, err)
	require.NotContains(t, strings.ToUpper(string(out)), "X-APPLE-OMIT-YEAR")
	rfctest.AssertVCardLine(t, out, PropBday, nil, "1990-11-24")

	// A day-only or month-only date has no Apple form; it keeps the reduced form.
	out, _, err = (Adapter{}).Export(birthRecord(nil, nil, &d))
	require.NoError(t, err)
	rfctest.AssertVCardLine(t, out, PropBday, nil, "---24")
}

func TestImport_AppleOmitYear(t *testing.T) {
	cases := []struct {
		name, bday string
		wantYear   *int
		m, d       int
	}{
		{"dashed, matching year", "BDAY;X-APPLE-OMIT-YEAR=1604:1604-11-24", nil, 11, 24},
		{"compact, matching year", "BDAY;X-APPLE-OMIT-YEAR=1604:16041124", nil, 11, 24},
		{"lowercase parameter name", "BDAY;x-apple-omit-year=1604:1604-11-24", nil, 11, 24},
		{"param year differs from BDAY year: a real date", "BDAY;X-APPLE-OMIT-YEAR=1604:1990-11-24", ip(1990), 11, 24},
		{"bare 1604 without the parameter stays a real date", "BDAY:1604-11-24", ip(1604), 11, 24},
		{"dashed yearless", "BDAY:--11-24", nil, 11, 24},
		{"compact yearless", "BDAY:--1124", nil, 11, 24},
		{"unparseable parameter is ignored", "BDAY;X-APPLE-OMIT-YEAR=abc:1604-11-24", ip(1604), 11, 24},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			rec, _, err := (Adapter{}).Import([]byte("BEGIN:VCARD\nVERSION:3.0\nFN:X\n" + tc.bday + "\nEND:VCARD\n"))
			require.NoError(t, err)
			require.Len(t, rec.Card.Anniversaries, 1)
			p := rec.Card.Anniversaries[0].Date.Partial
			require.NotNil(t, p)
			if tc.wantYear == nil {
				require.Nil(t, p.Year)
			} else {
				require.NotNil(t, p.Year)
				require.Equal(t, *tc.wantYear, *p.Year)
			}
			require.Equal(t, tc.m, *p.Month)
			require.Equal(t, tc.d, *p.Day)
		})
	}
}

func TestRoundTrip_YearlessBirthdayThroughAppleForm(t *testing.T) {
	m, d := 11, 24
	out, _, err := (Adapter{}).Export(birthRecord(nil, &m, &d))
	require.NoError(t, err)
	back, _, err := (Adapter{}).Import(out)
	require.NoError(t, err)
	p := back.Card.Anniversaries[0].Date.Partial
	require.Nil(t, p.Year)
	require.Equal(t, 11, *p.Month)
	require.Equal(t, 24, *p.Day)
}
