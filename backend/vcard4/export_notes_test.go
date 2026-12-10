package vcard4

import (
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/rfctest"
)

func init() {
	registerExportCoverage("note", "keywords")
}

func TestExport_NoteAuthor(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Notes: []contactmodel.Note{{
			Note:    "This is some note.",
			Author:  &contactmodel.Author{Name: "John Doe", URI: "mailto:john@example.com"},
			Created: &contactmodel.Timestamp{UTC: "2022-11-22T15:18:23Z"},
		}},
	}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "NOTE", map[string]string{
		"AUTHOR": "mailto:john@example.com", "AUTHOR-NAME": "John Doe", "CREATED": "20221122T151823Z",
	}, "This is some note.")
}

func TestExport_Keywords(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{Keywords: []string{"family", "work"}}}
	out, _, err := Adapter{}.Export(rec)
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	rfctest.AssertVCardLine(t, out, "CATEGORIES", nil, "family,work")
}

// TestExport_KeywordsRawDelimiter asserts the wire bytes, not the re-decoded
// value: RFC 6350 §6.7.1's CATEGORIES is a comma-separated TEXT LIST, so the
// delimiter commas must be raw (go-vcard's blanket TEXT escaping would turn
// "family,work" into one category containing a comma).
func TestExport_KeywordsRawDelimiter(t *testing.T) {
	t.Parallel()
	out, _, err := Adapter{}.Export(&contactmodel.Record{Card: contactmodel.Card{
		Keywords: []string{"family", "work"},
	}})
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	raw := string(out)
	if !strings.Contains(raw, "CATEGORIES:family,work\r\n") {
		t.Errorf("output does not contain raw CATEGORIES:family,work:\n%s", out)
	}
	if strings.Contains(raw, `CATEGORIES:family\,work`) {
		t.Errorf("CATEGORIES delimiter was escaped:\n%s", out)
	}
}

// TestExport_NoteCommaStaysEscaped is the other half of the CATEGORIES fix:
// NOTE is a plain TEXT value, so its comma must stay backslash-escaped.
func TestExport_NoteCommaStaysEscaped(t *testing.T) {
	t.Parallel()
	out, _, err := Adapter{}.Export(&contactmodel.Record{Card: contactmodel.Card{
		Notes: []contactmodel.Note{{Note: "a,b"}},
	}})
	if err != nil {
		t.Fatalf("Export: %v", err)
	}
	raw := string(out)
	if !strings.Contains(raw, ":a\\,b\r\n") {
		t.Errorf("output does not contain escaped NOTE value :a\\,b:\n%s", out)
	}
	if strings.Contains(raw, ":a,b\r\n") {
		t.Errorf("NOTE comma was left unescaped:\n%s", out)
	}
}

// TestFixCategoryListEscapes exercises the line-aware rewrite directly: raw
// delimiters on CATEGORIES lines (and folded continuations), escaped commas
// on every other property, and blank/unterminated lines that must not leak
// CATEGORIES state onto their neighbours.
func TestFixCategoryListEscapes(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name string
		in   string
		want string
	}{
		{
			name: "categories_delimiter_unescaped",
			in:   "CATEGORIES:family\\,work\r\n",
			want: "CATEGORIES:family,work\r\n",
		},
		{
			name: "note_comma_preserved",
			in:   "NOTE:a\\,b\r\n",
			want: "NOTE:a\\,b\r\n",
		},
		{
			name: "folded_categories_continuation",
			in:   "CATEGORIES:aaaa\\,bbbb\r\n cccc\\,dddd\r\n",
			want: "CATEGORIES:aaaa,bbbb\r\n cccc,dddd\r\n",
		},
		{
			name: "blank_line_resets_categories",
			in:   "CATEGORIES:a\\,b\r\n\r\nNOTE:c\\,d\r\n",
			want: "CATEGORIES:a,b\r\n\r\nNOTE:c\\,d\r\n",
		},
		{
			name: "categories_after_blank_line",
			in:   "CATEGORIES:a\\,b\r\n\r\nCATEGORIES:c\\,d\r\n",
			want: "CATEGORIES:a,b\r\n\r\nCATEGORIES:c,d\r\n",
		},
		{
			name: "unterminated_tail_after_categories",
			in:   "CATEGORIES:x\\,y\r\nCATEGORIES:a\\,b",
			want: "CATEGORIES:x,y\r\nCATEGORIES:a,b",
		},
		{
			name: "lone_carriage_return_is_not_a_line_break",
			in:   "CATEGORIES:a\\,b\r",
			want: "CATEGORIES:a\\,b\r",
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			if got := string(fixCategoryListEscapes([]byte(tc.in))); got != tc.want {
				t.Errorf("fixCategoryListEscapes(%q) = %q, want %q", tc.in, got, tc.want)
			}
		})
	}
}

// TestExport_KeywordsSkipsEmpty pins the DATA-03 (issue #443) fix: empty
// keyword entries are dropped by every importer and ignored by the semantic
// comparison, so emitting them would produce a degenerate "CATEGORIES:" line
// that never survives a re-import — churning the serialized form across a
// repeated conversion. An all-empty keyword list must emit no CATEGORIES line
// at all, and empty entries must be filtered out of a mixed list.
func TestExport_KeywordsSkipsEmpty(t *testing.T) {
	t.Parallel()
	t.Run("all_empty_keywords_emit_no_categories", func(t *testing.T) {
		out, _, err := Adapter{}.Export(&contactmodel.Record{Card: contactmodel.Card{Keywords: []string{"", ""}}})
		if err != nil {
			t.Fatalf("Export: %v", err)
		}
		if strings.Contains(string(out), "CATEGORIES") {
			t.Errorf("all-empty keywords emitted a CATEGORIES line, want none:\n%s", out)
		}
	})
	t.Run("empty_entries_filtered_out", func(t *testing.T) {
		out, _, err := Adapter{}.Export(&contactmodel.Record{Card: contactmodel.Card{Keywords: []string{"", "family", ""}}})
		if err != nil {
			t.Fatalf("Export: %v", err)
		}
		rfctest.AssertVCardLine(t, out, "CATEGORIES", nil, "family")
	})
}
