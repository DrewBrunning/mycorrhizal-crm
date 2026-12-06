package addressformats_test

import (
	"bytes"
	"compress/gzip"
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"github.com/santhosh-tekuri/jsonschema/v6"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"mycorrhizal/internal/citest"
	"mycorrhizal/models"
)

// Issue #3203: shared/address-formats.json is the single per-country address
// layout source for the web and Android clients. These tests pin the committed
// artifact; the drift test proves it is exactly what the generator emits.

const (
	artifactPath = "../../../shared/address-formats.json"
	schemaPath   = "../../../shared/address-formats.schema.json"
	maxRawBytes  = 25 * 1024
	maxGzipBytes = 8 * 1024
)

type entry struct {
	Lines            []string `json:"lines"`
	PostalBeforeCity bool     `json:"postalBeforeCity"`
	RegionIsCode     bool     `json:"regionIsCode"`
}

type doc struct {
	Version   int              `json:"version"`
	Default   entry            `json:"default"`
	Countries map[string]entry `json:"countries"`
}

func load(t *testing.T) (raw []byte, d doc) {
	t.Helper()
	raw, err := os.ReadFile(artifactPath)
	require.NoError(t, err)
	require.NoError(t, json.Unmarshal(raw, &d))
	return raw, d
}

// lookup is the client contract: empty/unknown/absent codes use the default.
func (d doc) lookup(code string) entry {
	if e, ok := d.Countries[code]; ok {
		return e
	}
	return d.Default
}

func TestGolden(t *testing.T) {
	_, d := load(t)
	cases := []struct {
		code string
		want entry
	}{
		{"US", entry{[]string{"{street}", "{city}, {region} {postal}", "{country}"}, false, true}},
		{"GB", entry{[]string{"{street}", "{city}", "{postal}", "{country}"}, false, false}},
		{"FR", entry{[]string{"{street}", "{postal} {city}", "{country}"}, true, false}},
		{"DE", entry{[]string{"{street}", "{postal} {city}", "{country}"}, true, false}},
		// Japan: country first, 〒 prefix, big-to-small.
		{"JP", entry{[]string{"{country}", "〒{postal}", "{region}{city}", "{street}"}, true, false}},
		// Brazil: sublocality line dropped (no such field); region as code.
		{"BR", entry{[]string{"{street}", "{city}-{region}", "{postal}", "{country}"}, false, true}},
		{"IN", entry{[]string{"{street}", "{city} {postal}", "{region}", "{country}"}, false, false}},
		// UAE: layout carries no strings, so Arabic/RTL values pass through.
		{"AE", entry{[]string{"{street}", "{city}, {region}", "{country}"}, false, false}},
	}
	for _, c := range cases {
		t.Run(c.code, func(t *testing.T) {
			assert.Equal(t, c.want, d.Countries[c.code])
			assert.Equal(t, c.want, d.lookup(c.code))
		})
	}
}

func TestUnknownAndEmptyCodesUseDefault(t *testing.T) {
	_, d := load(t)
	for _, code := range []string{"ZZ", "", "us", "XX"} {
		_, present := d.Countries[code]
		assert.False(t, present, "%q must not have its own entry", code)
		assert.Equal(t, d.Default, d.lookup(code))
	}
}

// The default entry is today's models.FormatAddress component order.
func TestDefaultMatchesFormatAddress(t *testing.T) {
	_, d := load(t)
	a := models.ContactAddress{
		Street: "street", POBox: "pobox", Apartment: "apartment", Floor: "floor",
		City: "city", Region: "region", Postal: "postal", Country: "country",
	}
	var rendered []string
	for _, l := range d.Default.Lines {
		rendered = append(rendered, strings.NewReplacer("{", "", "}", "").Replace(l))
	}
	assert.Equal(t, models.FormatAddress(a), strings.Join(rendered, ", "))
	assert.False(t, d.Default.PostalBeforeCity)
	assert.False(t, d.Default.RegionIsCode)
}

func TestValidatesAgainstSchema(t *testing.T) {
	raw, _ := load(t)
	c := jsonschema.NewCompiler()
	f, err := os.Open(schemaPath)
	require.NoError(t, err)
	defer f.Close()
	schemaDoc, err := jsonschema.UnmarshalJSON(f)
	require.NoError(t, err)
	require.NoError(t, c.AddResource("address-formats.schema.json", schemaDoc))
	schema, err := c.Compile("address-formats.schema.json")
	require.NoError(t, err)

	inst, err := jsonschema.UnmarshalJSON(bytes.NewReader(raw))
	require.NoError(t, err)
	require.NoError(t, schema.Validate(inst))

	// The schema is not vacuous: a bad placeholder and a bad key are rejected.
	for name, bad := range map[string]string{
		"unknown placeholder": `{"version":1,"sources":{"generator":"g","cldr":"c"},"default":{"lines":["{nope}"]},"countries":{}}`,
		"lowercase key":       `{"version":1,"sources":{"generator":"g","cldr":"c"},"default":{"lines":["{city}"]},"countries":{"us":{"lines":["{city}"]}}}`,
		"missing default":     `{"version":1,"sources":{"generator":"g","cldr":"c"},"countries":{}}`,
	} {
		inst, err := jsonschema.UnmarshalJSON(strings.NewReader(bad))
		require.NoError(t, err, name)
		assert.Error(t, schema.Validate(inst), name)
	}
}

func TestSizeBudget(t *testing.T) {
	raw, _ := load(t)
	assert.LessOrEqual(t, len(raw), maxRawBytes, "raw size")
	var gz bytes.Buffer
	w, _ := gzip.NewWriterLevel(&gz, gzip.BestCompression)
	_, err := w.Write(raw)
	require.NoError(t, err)
	require.NoError(t, w.Close())
	assert.LessOrEqual(t, gz.Len(), maxGzipBytes, "gzip size")
}

// Every entry is sane: has the country somewhere, no duplicate placeholders
// within an entry, and flags agree with the lines.
func TestEntriesAreCoherent(t *testing.T) {
	_, d := load(t)
	country := regexp.MustCompile(`\{country\}`)
	for code, e := range d.Countries {
		joined := strings.Join(e.Lines, "\n")
		assert.Len(t, country.FindAllString(joined, -1), 1, code)
		assert.Equal(t, 1, strings.Count(joined, "{street}"), code)
		p, c := strings.Index(joined, "{postal}"), strings.Index(joined, "{city}")
		assert.Equal(t, p >= 0 && c >= 0 && p < c, e.PostalBeforeCity, code)
	}
	assert.Greater(t, len(d.Countries), 150)
}

// Every file key is a code in the CLDR country list the generator reads, and
// every ISO 3166-1 alpha-2 code the favourite-countries validator accepts is in
// that list too (so a stored favourite always resolves in a client picker).
func TestCountryCodesAgreeWithCLDR(t *testing.T) {
	_, d := load(t)
	cldr := strings.Fields(generatorOutput(t, "-list-countries"))
	for code := range d.Countries {
		assert.Contains(t, cldr, code)
	}
	assert.Equal(t, 249, models.ISO3166Alpha2Count())
	for _, code := range allISO() {
		assert.Contains(t, cldr, code, "ISO code missing from CLDR list")
	}
}

func allISO() []string {
	var out []string
	for a := 'A'; a <= 'Z'; a++ {
		for b := 'A'; b <= 'Z'; b++ {
			if code := string(a) + string(b); models.IsISO3166Alpha2(code) {
				out = append(out, code)
			}
		}
	}
	return out
}

// generatorOutput runs the tool-only generator (its dependency lives in
// tools.mod, so it cannot be linked into the tests).
func generatorOutput(t *testing.T, args ...string) string {
	t.Helper()
	goBin, err := exec.LookPath("go")
	if err != nil {
		citest.SkipOrRequire(t, "go toolchain not on PATH")
	}
	backend, err := filepath.Abs("../..")
	require.NoError(t, err)
	cmd := exec.CommandContext(t.Context(), goBin, append([]string{"run", "-modfile=tools.mod", "./cmd/addressformats/main.go"}, args...)...) // #nosec G204 -- fixed test tooling invocation
	cmd.Dir = backend
	var stdout, stderr bytes.Buffer
	cmd.Stdout, cmd.Stderr = &stdout, &stderr
	if err := cmd.Run(); err != nil {
		if strings.Contains(stderr.String(), "no required module provides") || strings.Contains(stderr.String(), "dial tcp") || strings.Contains(stderr.String(), "lookup ") {
			citest.SkipOrRequire(t, "tools.mod module cache unavailable: "+stderr.String())
		}
		t.Fatalf("generator failed: %v\n%s", err, stderr.String())
	}
	return stdout.String()
}

// Drift: regenerating must reproduce the committed file byte for byte.
func TestArtifactIsCurrent(t *testing.T) {
	out := generatorOutput(t, "-check")
	assert.Contains(t, out, "is current")
}
