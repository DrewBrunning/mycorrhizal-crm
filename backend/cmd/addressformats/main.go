//go:build ignore

// Command addressformats regenerates shared/address-formats.json, the single
// source of per-country address layout consumed by the web and Android
// clients (issue #3203, part of the #3156 localized-country-picker decision).
//
// The data comes from github.com/bojanz/address (MIT), which embeds Google's
// libaddressinput (Apache-2.0) formats and the CLDR (Unicode-3.0) country list.
// That module is a tool-only dependency: it lives in backend/tools.mod, never
// in go.mod, so it is not linked into the server. Hence the "ignore" build tag
// (go mod tidy in the main module must not see the import; running the file by
// name bypasses the tag) and the -modfile flag. The file is self-contained
// (standard library plus the one module) so the tools.mod tidy gate can
// resolve it in isolation.
//
// Run from the backend directory:
//
//	go run -modfile=tools.mod ./cmd/addressformats/main.go
//	go run -modfile=tools.mod ./cmd/addressformats/main.go -check
//
// Layout only: no country or region names, no HTML. Field vocabulary and the
// line-template syntax are documented in shared/address-formats.schema.json.
package main

import (
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"runtime/debug"
	"slices"
	"strings"

	"github.com/bojanz/address"
)

// schemaVersion is bumped on any change to the file's shape.
const schemaVersion = 1

// defaultLines is today's models.FormatAddress component order (street, pobox,
// apartment, floor, city, region, postal, country), one field per line. A test
// in internal/addressformats pins it to models.FormatAddress.
var defaultLines = []string{
	"{street}", "{pobox}", "{apartment}", "{floor}",
	"{city}", "{region}", "{postal}", "{country}",
}

type entry struct {
	Lines            []string `json:"lines"`
	PostalBeforeCity bool     `json:"postalBeforeCity,omitempty"`
	RegionIsCode     bool     `json:"regionIsCode,omitempty"`
}

type sources struct {
	Generator string `json:"generator"`
	CLDR      string `json:"cldr"`
}

type document struct {
	Schema    string           `json:"$schema"`
	Version   int              `json:"version"`
	Sources   sources          `json:"sources"`
	Default   entry            `json:"default"`
	Countries map[string]entry `json:"countries"`
}

// bojanz layout placeholders. %S (sublocality) is dropped: the contact address
// model has no such field, so a line holding only it disappears.
var placeholder = map[string]string{
	"%L": "{city}",
	"%R": "{region}",
	"%P": "{postal}",
}

var fieldRe = regexp.MustCompile(`\{[a-z]+\}`)

// convertLayout turns a bojanz layout ("%1\n%2\n%3\n%L, %R %P") into line
// templates. The three street lines collapse into one {street}; the country
// line is appended, or prepended for big-to-small (street after city) layouts.
func convertLayout(layout string) []string {
	var lines []string
	for _, raw := range strings.Split(layout, "\n") {
		switch raw {
		case "%1", "%2", "%3":
			if !slices.Contains(lines, "{street}") {
				lines = append(lines, "{street}")
			}
			continue
		}
		line := strings.ReplaceAll(raw, "%S", "")
		for k, v := range placeholder {
			line = strings.ReplaceAll(line, k, v)
		}
		line = strings.TrimSpace(line)
		if line == "" || (strings.Contains(line, "%")) {
			continue
		}
		lines = append(lines, line)
	}
	if c := fieldIndex(lines, "{city}"); c >= 0 && fieldIndex(lines, "{street}") > c {
		return append([]string{"{country}"}, lines...)
	}
	return append(lines, "{country}")
}

// fieldIndex is the position of the first line containing field, or -1.
func fieldIndex(lines []string, field string) int {
	for i, l := range lines {
		if strings.Contains(l, field) {
			return i
		}
	}
	return -1
}

// postalBeforeCity reports whether {postal} is written before {city}.
func postalBeforeCity(lines []string) bool {
	flat := strings.Join(lines, "\n")
	p, c := strings.Index(flat, "{postal}"), strings.Index(flat, "{city}")
	return p >= 0 && c >= 0 && p < c
}

func convert(f address.Format) entry {
	layout := f.Layout
	if f.LocalLayout != "" {
		layout = f.LocalLayout // the country's own big-to-small convention
	}
	lines := convertLayout(layout)
	return entry{Lines: lines, PostalBeforeCity: postalBeforeCity(lines), RegionIsCode: f.ShowRegionID}
}

func build() (document, error) {
	doc := document{
		Schema:    "address-formats.schema.json",
		Version:   schemaVersion,
		Sources:   sources{Generator: "github.com/bojanz/address " + moduleVersion(), CLDR: address.CLDRVersion},
		Default:   entry{Lines: defaultLines},
		Countries: map[string]entry{},
	}
	for code, f := range address.GetFormats() {
		if code == "ZZ" { // bojanz's generic fallback; ours is Default
			continue
		}
		e := convert(f)
		for _, l := range e.Lines {
			if strings.Contains(fieldRe.ReplaceAllString(l, ""), "%") {
				return doc, fmt.Errorf("%s: unconverted placeholder in %q", code, l)
			}
		}
		doc.Countries[code] = e
	}
	return doc, nil
}

func moduleVersion() string {
	if bi, ok := debug.ReadBuildInfo(); ok {
		for _, d := range bi.Deps {
			if d.Path == "github.com/bojanz/address" {
				return d.Version
			}
		}
	}
	return "unknown"
}

// render writes the document with one country per line: stable, diff-friendly
// and small (the size budget is 25 KB raw / 8 KB gzip).
func render(doc document) ([]byte, error) {
	enc := func(v any) ([]byte, error) {
		var b bytes.Buffer
		e := json.NewEncoder(&b)
		e.SetEscapeHTML(false)
		if err := e.Encode(v); err != nil {
			return nil, err
		}
		return bytes.TrimRight(b.Bytes(), "\n"), nil
	}
	src, err := enc(doc.Sources)
	if err != nil {
		return nil, err
	}
	def, err := enc(doc.Default)
	if err != nil {
		return nil, err
	}
	var out bytes.Buffer
	fmt.Fprintf(&out, "{\n  \"$schema\": %q,\n  \"version\": %d,\n  \"sources\": %s,\n  \"default\": %s,\n  \"countries\": {\n",
		doc.Schema, doc.Version, src, def)
	codes := make([]string, 0, len(doc.Countries))
	for c := range doc.Countries {
		codes = append(codes, c)
	}
	slices.Sort(codes)
	for i, c := range codes {
		b, err := enc(doc.Countries[c])
		if err != nil {
			return nil, err
		}
		sep := ","
		if i == len(codes)-1 {
			sep = ""
		}
		fmt.Fprintf(&out, "    %q: %s%s\n", c, b, sep)
	}
	out.WriteString("  }\n}\n")
	return out.Bytes(), nil
}

func main() {
	os.Exit(run(os.Args[1:], os.Stdout, os.Stderr))
}

func run(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("addressformats", flag.ContinueOnError)
	flags.SetOutput(stderr)
	out := flags.String("out", filepath.Join("..", "shared", "address-formats.json"), "output file")
	check := flags.Bool("check", false, "fail if the committed file is stale instead of writing it")
	list := flags.Bool("list-countries", false, "print the CLDR country codes, one per line, and exit (used by tests)")
	if err := flags.Parse(args); err != nil {
		return 2
	}
	if *list {
		for _, c := range address.GetCountryCodes() {
			fmt.Fprintln(stdout, c)
		}
		return 0
	}
	doc, err := build()
	if err != nil {
		fmt.Fprintln(stderr, "addressformats:", err)
		return 1
	}
	rendered, err := render(doc)
	if err != nil {
		fmt.Fprintln(stderr, "addressformats:", err)
		return 1
	}
	if *check {
		existing, err := os.ReadFile(*out)
		if err != nil || !bytes.Equal(existing, rendered) {
			fmt.Fprintf(stderr, "addressformats: %s is stale; run: cd backend && go run -modfile=tools.mod ./cmd/addressformats/main.go\n", *out)
			return 1
		}
		fmt.Fprintf(stdout, "%s is current\n", *out)
		return 0
	}
	if err := os.MkdirAll(filepath.Dir(*out), 0o755); err != nil {
		fmt.Fprintln(stderr, "addressformats:", err)
		return 1
	}
	if err := os.WriteFile(*out, rendered, 0o644); err != nil {
		fmt.Fprintln(stderr, "addressformats:", err)
		return 1
	}
	fmt.Fprintf(stdout, "wrote %s (%d bytes, %d countries)\n", *out, len(rendered), len(doc.Countries))
	return 0
}
