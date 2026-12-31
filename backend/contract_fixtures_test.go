package main

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"testing"

	"mycorrhizal/controllers"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/contractfixtures"
	"mycorrhizal/models"

	"github.com/stretchr/testify/require"
)

// TestContractFixturesMatchSpec pins the shared contract fixtures
// (testdata/contract-fixtures/, consumed by web's contractFixtures.test.ts
// and Android's ContractFixtureTest.kt) to backend/openapi.yaml's response
// examples (issue #266).
//
// The fixtures are generated, not hand-captured — each pinned response's
// `example:` in the spec IS the fixture. So a spec example change without
// regenerating the fixtures fails here, with the exact command to re-run:
//
//	cd backend && go run ./cmd/gencontract
//
// That is the whole point of the issue: a backend contract change is one edit
// to openapi.yaml plus one regeneration, and both client suites react to the
// same regenerated files. The spec's own validator (loadOpenAPIDoc) already
// rejects an example that no longer fits its schema, so a schema change that
// invalidates a fixture is caught twice.
func TestContractFixturesMatchSpec(t *testing.T) {
	doc := loadOpenAPIDoc(t)

	files, err := contractfixtures.Generate(doc)
	if err != nil {
		t.Fatalf("generating fixtures from spec: %v", err)
	}

	fixturesDir := filepath.Join("..", "testdata", "contract-fixtures")
	for _, pin := range contractfixtures.Pinned {
		got, err := os.ReadFile(filepath.Join(fixturesDir, pin.Filename))
		if err != nil {
			t.Errorf("missing checked-in fixture %s: %v (regenerate with `cd backend && go run ./cmd/gencontract`)", pin.Filename, err)
			continue
		}
		want := files[pin.Filename]
		if string(got) != string(want) {
			t.Errorf("%s is stale: its content no longer matches the %s %s %s example in openapi.yaml — "+
				"regenerate with `cd backend && go run ./cmd/gencontract`",
				pin.Filename, pin.Method, pin.Path, pin.Status)
		}
	}

	// The manifest is generated from Pinned, not from a spec example, so it
	// drifts with the registry rather than a response shape.
	gotManifest, err := os.ReadFile(filepath.Join(fixturesDir, contractfixtures.ManifestFilename))
	if err != nil {
		t.Fatalf("missing generated fixture index %s: %v (regenerate with `cd backend && go run ./cmd/gencontract`)", contractfixtures.ManifestFilename, err)
	}
	wantManifest := contractfixtures.Manifest()
	if string(gotManifest) != string(wantManifest) {
		t.Errorf("%s is stale: it no longer lists the pinned fixtures — regenerate with `cd backend && go run ./cmd/gencontract`", contractfixtures.ManifestFilename)
	}
}

// TestContractFixturesCarryEveryServerField pins the v1.10 fixtures (issue
// #4460) to the Go response types in both directions. The spec's schemas mark
// few fields as required, so an example that omits one still validates; here a
// field the server always sends but the example lacks (storage.images, issue
// #4456) reappears on re-encoding and fails, and a field only the example has
// is rejected by the strict decode.
func TestContractFixturesCarryEveryServerField(t *testing.T) {
	cases := map[string]any{
		"system-status.json": &controllers.SystemStatusResponse{},
		"contact-subscriptions-list.json": &struct {
			ContactSubscriptions []models.ContactSubscriptionResponse `json:"contact_subscriptions"`
		}{},
		"household-apply-address-preview.json":              &models.ApplyHouseholdAddressResponse{},
		"household-apply-address-applied.json":              &models.ApplyHouseholdAddressResponse{},
		"error-household-address-sensitive-source-409.json": &apperrors.ErrorResponse{},
	}
	for filename, target := range cases {
		t.Run(filename, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("..", "testdata", "contract-fixtures", filename))
			require.NoError(t, err, "regenerate with `cd backend && go run ./cmd/gencontract`")

			dec := json.NewDecoder(bytes.NewReader(raw))
			dec.DisallowUnknownFields()
			require.NoError(t, dec.Decode(target), "the example has a field the server does not send")

			encoded, err := json.Marshal(target)
			require.NoError(t, err)
			require.JSONEq(t, string(encoded), string(raw), "the example does not match what the server would send")
		})
	}
}
