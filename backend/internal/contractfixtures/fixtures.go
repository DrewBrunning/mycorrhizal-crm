// Package contractfixtures generates the shared web+Android contract-test
// fixtures from backend/openapi.yaml's response examples (issue #266).
//
// Issue #257 shipped a small set of *hand-captured* real responses under
// testdata/contract-fixtures/ that both client suites parse: web via a direct
// TS import (frontend/src/api/contractFixtures.test.ts), Android via a
// resources.srcDirs entry (android/core/network/.../ContractFixtureTest.kt).
// This package replaces the hand-capture with a spec-derived single source of
// truth: each pinned response's `example:` in the OpenAPI spec IS the fixture,
// pretty-printed verbatim into the shared directory. A backend spec change is
// now "edit the example in openapi.yaml, run `go run ./cmd/gencontract`", and
// both client suites react to the regenerated files — the maintenance-churn
// loop the issue existed to break.
//
// The spec's own validator (openapi_test.go's loadOpenAPIDoc, which runs
// doc.Validate) already rejects an example that does not fit its schema; this
// package re-validates with VisitJSON as a belt-and-suspenders so the
// generator cannot emit a fixture the schema contradicts.
//
// Fixtures live in testdata/contract-fixtures/ (already the shared location
// both clients point at) rather than docs/contracts/ — moving them would
// churn both clients' wiring for no behavioral gain, and testdata/ is the
// conventional home for checked-in test fixtures.
package contractfixtures

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/getkin/kin-openapi/openapi3"
)

// Pin is one checked-in fixture file and the spec response it derives from.
type Pin struct {
	Filename string // filename under FixturesDir
	Method   string // HTTP method
	Path     string // spec path (already in {param} form)
	Status   string // response status code
	// Example names one entry of the response's OpenAPI `examples` map. Empty
	// selects the singular `example:`. The map form lets one operation pin
	// several variants (e.g. /health's server and embedded deployments, issue
	// #1263) without inventing a second operation.
	Example string
}

// Pinned are the contract fixtures the web and Android suites share. Adding a
// pinned response means: add an `example:` to that response in
// backend/openapi.yaml, add a Pin here, regenerate
// (`cd backend && go run ./cmd/gencontract`), and wire the new file into both
// client suites.
var Pinned = []Pin{
	{Filename: "contacts-list.json", Method: "GET", Path: "/contacts", Status: "200"},
	{Filename: "contact-counts.json", Method: "GET", Path: "/contacts/counts", Status: "200"},
	{Filename: "contact-detail.json", Method: "GET", Path: "/contacts/{id}/detail", Status: "200"},
	// The merge preview with values it cannot carry over (issue #4446).
	{Filename: "contact-merge-preview.json", Method: "POST", Path: "/contacts/merge/preview", Status: "200"},
	{Filename: "dashboard.json", Method: "GET", Path: "/dashboard", Status: "200"},
	// List fixtures consumed by both client suites (Android's
	// ContractFixtureTest reads each by name through its ApiClient method).
	{Filename: "contact-notes.json", Method: "GET", Path: "/contacts/{id}/notes", Status: "200"},
	{Filename: "activities-list.json", Method: "GET", Path: "/activities", Status: "200"},
	{Filename: "contact-reminders.json", Method: "GET", Path: "/contacts/{id}/reminders", Status: "200"},
	{Filename: "relationship-edges-list.json", Method: "GET", Path: "/relationship-edges", Status: "200"},
	{Filename: "life-events-list.json", Method: "GET", Path: "/life-events", Status: "200"},
	{Filename: "circles-list.json", Method: "GET", Path: "/circles", Status: "200"},
	{Filename: "tags-list.json", Method: "GET", Path: "/tags", Status: "200"},
	{Filename: "occasion-events-list.json", Method: "GET", Path: "/occasion-events", Status: "200"},
	// ADR 0028 Decision 2 (issue #1263): the two capability shapes a client
	// must gate on — an older/full server (every token) and the Android app's
	// embedded deployment (network-only surfaces omitted). One operation, two
	// named examples.
	{Filename: "health.json", Method: "GET", Path: "/health", Status: "200", Example: "server"},
	{Filename: "health-embedded.json", Method: "GET", Path: "/health", Status: "200", Example: "embedded"},
	// Error envelopes (issue #3469): pin the validation, account-lockout and
	// stale-precondition shapes ApiClient maps onto ApiError so a spec example
	// change cannot silently break Android's error parsing.
	{Filename: "error-validation.json", Method: "PUT", Path: "/contacts/{id}", Status: "400"},
	{Filename: "error-lockout-429.json", Method: "POST", Path: "/login", Status: "429"},
	{Filename: "error-412.json", Method: "PUT", Path: "/contacts/{id}", Status: "412"},
	// Search, graph, households and entities (issue #3508): composite responses
	// whose collection keys a client reads without a null guard.
	{Filename: "search.json", Method: "GET", Path: "/search", Status: "200"},
	{Filename: "graph.json", Method: "GET", Path: "/graph", Status: "200"},
	{Filename: "graph-connections.json", Method: "GET", Path: "/graph/connections", Status: "200"},
	{Filename: "households-list.json", Method: "GET", Path: "/households", Status: "200"},
	{Filename: "entities-list.json", Method: "GET", Path: "/entities", Status: "200"},
	// Reminders, notes, occasions, shares, system events, notification health
	// and MCP calls (issue #3509). Each list operation is pinned in both of its
	// documented shapes — populated and empty — because an empty page is the
	// case a client is most likely to crash on (absent vs []). Named examples
	// keep both variants on the same operation.
	{Filename: "reminders-list.json", Method: "GET", Path: "/reminders", Status: "200", Example: "populated"},
	{Filename: "reminders-list-empty.json", Method: "GET", Path: "/reminders", Status: "200", Example: "empty"},
	{Filename: "notes-list.json", Method: "GET", Path: "/notes", Status: "200", Example: "populated"},
	{Filename: "notes-list-empty.json", Method: "GET", Path: "/notes", Status: "200", Example: "empty"},
	{Filename: "occasions-upcoming.json", Method: "GET", Path: "/occasions/upcoming", Status: "200", Example: "populated"},
	{Filename: "occasions-upcoming-empty.json", Method: "GET", Path: "/occasions/upcoming", Status: "200", Example: "empty"},
	{Filename: "contact-shares-incoming.json", Method: "GET", Path: "/contact-shares/incoming", Status: "200", Example: "populated"},
	{Filename: "contact-shares-incoming-empty.json", Method: "GET", Path: "/contact-shares/incoming", Status: "200", Example: "empty"},
	{Filename: "contact-shares-outgoing.json", Method: "GET", Path: "/contact-shares/outgoing", Status: "200", Example: "populated"},
	{Filename: "contact-shares-outgoing-empty.json", Method: "GET", Path: "/contact-shares/outgoing", Status: "200", Example: "empty"},
	{Filename: "system-events-list.json", Method: "GET", Path: "/admin/system-events", Status: "200", Example: "populated"},
	{Filename: "system-events-list-empty.json", Method: "GET", Path: "/admin/system-events", Status: "200", Example: "empty"},
	{Filename: "notification-health.json", Method: "GET", Path: "/notifications/health", Status: "200", Example: "populated"},
	{Filename: "notification-health-empty.json", Method: "GET", Path: "/notifications/health", Status: "200", Example: "empty"},
	{Filename: "mcp-calls-list.json", Method: "GET", Path: "/mcp-calls", Status: "200", Example: "populated"},
	{Filename: "mcp-calls-list-empty.json", Method: "GET", Path: "/mcp-calls", Status: "200", Example: "empty"},
	// The CardDAV sync scope preview (issue #4411): clients confirm on
	// removed_count before a save that makes phones delete contacts.
	{Filename: "carddav-sync-scope-preview.json", Method: "POST", Path: "/users/me/carddav-sync-scope/preview", Status: "200"},
	// v1.10 responses a hand-written client model had already drifted from
	// (issue #4460): the admin system status with storage.images (#4456), the
	// contact subscription list, and household apply-address as previewed, as
	// applied, and as refused over a sensitive source address.
	{Filename: "system-status.json", Method: "GET", Path: "/admin/system-status", Status: "200"},
	{Filename: "contact-subscriptions-list.json", Method: "GET", Path: "/contact-subscriptions", Status: "200"},
	{Filename: "household-apply-address-preview.json", Method: "POST", Path: "/households/{id}/apply-address", Status: "200", Example: "preview"},
	{Filename: "household-apply-address-applied.json", Method: "POST", Path: "/households/{id}/apply-address", Status: "200", Example: "applied"},
	{Filename: "error-household-address-sensitive-source-409.json", Method: "POST", Path: "/households/{id}/apply-address", Status: "409"},
}

// ManifestFilename is the generated index of every pinned fixture. The web
// contract suite reads it to fail a generated fixture that has no consumer
// (issue #3508), and the backend drift test keeps it in sync with Pinned.
const ManifestFilename = "manifest.json"

// Manifest returns the JSON index of Pinned. Unlike the response fixtures it
// is not derived from the OpenAPI examples — it lists the generator's own
// registry so a consumer can assert it covers every generated file.
func Manifest() []byte {
	var b strings.Builder
	b.WriteString("{\n  \"fixtures\": [\n")
	for i, pin := range Pinned {
		b.WriteString("    ")
		b.WriteString(strconv.Quote(pin.Filename))
		if i < len(Pinned)-1 {
			b.WriteString(",")
		}
		b.WriteString("\n")
	}
	b.WriteString("  ]\n}\n")
	return []byte(b.String())
}

// FixturesDir is the shared checked-in fixture directory, repo-relative.
const FixturesDir = "testdata/contract-fixtures"

// SpecPath is the OpenAPI document the fixtures derive from, backend-relative.
const SpecPath = "openapi.yaml"

// Load parses and validates the spec. The doc is validated (which includes
// example-vs-schema checks in kin-openapi) so the generator and the drift
// test never operate on a broken document.
func Load(specPath string) (*openapi3.T, error) {
	loader := openapi3.NewLoader()
	loader.IsExternalRefsAllowed = false
	doc, err := loader.LoadFromFile(specPath)
	if err != nil {
		return nil, fmt.Errorf("loading %s: %w", specPath, err)
	}
	if err := doc.Validate(context.Background()); err != nil {
		return nil, fmt.Errorf("%s failed validation: %w", specPath, err)
	}
	return doc, nil
}

// Generate extracts every pinned response's example from doc, validates it
// against that response's schema, and returns the pretty-printed JSON for
// each fixture filename.
func Generate(doc *openapi3.T) (map[string][]byte, error) {
	out := make(map[string][]byte, len(Pinned))
	for _, pin := range Pinned {
		example, err := responseExample(doc, pin)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", pin.Filename, err)
		}
		var buf bytes.Buffer
		enc := json.NewEncoder(&buf)
		enc.SetIndent("", "  ")
		if err := enc.Encode(example); err != nil {
			// An example always comes from a YAML-parsed spec document
			// (objects/arrays/scalars), which json.Encoder.Encode can never
			// fail on, so no test can reach this.
			return nil, fmt.Errorf("%s: encoding example: %w", pin.Filename, err) // # pragma: no cover — see above
		}
		out[pin.Filename] = buf.Bytes()
	}
	return out, nil
}

// responseExample resolves a pin's operation → response → application/json
// media type, returns its example, and verifies the example fits the response
// schema.
func responseExample(doc *openapi3.T, pin Pin) (any, error) {
	pi := doc.Paths.Find(pin.Path)
	if pi == nil {
		return nil, fmt.Errorf("spec has no path %s", pin.Path)
	}
	op := operationForMethod(pi, pin.Method)
	if op == nil {
		return nil, fmt.Errorf("spec has no %s operation for %s", pin.Method, pin.Path)
	}
	respRef := op.Responses.Value(pin.Status)
	if respRef == nil {
		return nil, fmt.Errorf("spec %s %s has no %s response", pin.Method, pin.Path, pin.Status)
	}
	media := respRef.Value.Content.Get("application/json")
	if media == nil {
		return nil, fmt.Errorf("spec %s %s %s has no application/json content", pin.Method, pin.Path, pin.Status)
	}
	example, err := mediaExample(media, pin)
	if err != nil {
		return nil, err
	}
	if media.Schema == nil || media.Schema.Value == nil {
		return nil, fmt.Errorf("spec %s %s %s has no resolvable schema", pin.Method, pin.Path, pin.Status)
	}
	if err := media.Schema.Value.VisitJSON(example); err != nil {
		return nil, fmt.Errorf("spec %s %s %s example fails schema validation: %w", pin.Method, pin.Path, pin.Status, err)
	}
	return example, nil
}

// mediaExample resolves the pinned example value, from the named `examples` map
// when Pin.Example is set or from the singular `example:` otherwise.
func mediaExample(media *openapi3.MediaType, pin Pin) (any, error) {
	if pin.Example == "" {
		if media.Example == nil {
			return nil, fmt.Errorf("spec %s %s %s has no example — add one to %s", pin.Method, pin.Path, pin.Status, SpecPath)
		}
		return media.Example, nil
	}
	ref, ok := media.Examples[pin.Example]
	if !ok || ref == nil || ref.Value == nil {
		return nil, fmt.Errorf("spec %s %s %s has no examples.%s — add it to %s", pin.Method, pin.Path, pin.Status, pin.Example, SpecPath)
	}
	return ref.Value.Value, nil
}

// operationForMethod returns the PathItem's operation for the given HTTP
// method, or nil if the path item has none.
func operationForMethod(pi *openapi3.PathItem, method string) *openapi3.Operation {
	switch method {
	case "GET":
		return pi.Get
	case "POST":
		return pi.Post
	case "PUT":
		return pi.Put
	case "PATCH":
		return pi.Patch
	case "DELETE":
		return pi.Delete
	}
	return nil
}

// FixturePath returns the absolute path of a fixture filename under dir.
func FixturePath(dir, filename string) string {
	return filepath.Join(dir, filename)
}
