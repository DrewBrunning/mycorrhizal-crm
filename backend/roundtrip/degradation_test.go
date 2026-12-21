package roundtrip

import (
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/correspondence"
	"mycorrhizal/internal/rfctest"
	"mycorrhizal/internal/semanticequal"
	"mycorrhizal/jscontact"
	"mycorrhizal/vcard3"

	"github.com/stretchr/testify/require"
)

// --- classification unit tests ----------------------------------------------
//
// classify encodes ADR-0002's two-tier degradation. The fixture-driven test
// (TestRoundTrip_CanonicalFixture) exercises the *accept* paths; these tests
// pin the *defect* paths that the fixture must never hit — a silent drop, a
// mapped field failing to land, a change with no warn to explain it.

func TestClassify_LossWithHomeAndNoWarn_IsDefect(t *testing.T) {
	t.Parallel()
	d := semanticequal.Difference{Concept: "email", PresentA: true}
	// email has a v4 home (v4_prop EMAIL).
	row := correspondence.Row{ConceptID: "email", V4Prop: "EMAIL"}
	problems := classify(d, formats[1], row, nil)
	if len(problems) == 0 {
		t.Fatal("a mapped field lost with no warn must be a defect")
	}
	if !strings.Contains(problems[0], "DEFECT") {
		t.Errorf("problem should be labelled a defect, got %q", problems[0])
	}
}

func TestClassify_LossWithHomeAndWarn_IsAcceptable(t *testing.T) {
	t.Parallel()
	d := semanticequal.Difference{Concept: "adr", PresentA: true}
	row := correspondence.Row{ConceptID: "adr", V3Prop: "ADR"}
	diags := []contactmodel.Diagnostic{{Severity: "warn", Concept: "adr"}}
	if problems := classify(d, formats[0], row, diags); len(problems) != 0 {
		t.Errorf("a warn documented the loss; must be acceptable, got %v", problems)
	}
}

func TestClassify_LossWithoutHomeAndNoWarn_IsSilentDropDefect(t *testing.T) {
	t.Parallel()
	d := semanticequal.Difference{Concept: "kind", PresentA: true}
	row := correspondence.Row{ConceptID: "kind", V3Prop: "-"}
	problems := classify(d, formats[0], row, nil)
	if len(problems) == 0 {
		t.Fatal("a no-home field dropped without a warn must be a silent-drop defect")
	}
	if !strings.Contains(problems[0], "silent drop") {
		t.Errorf("problem should name the silent drop, got %q", problems[0])
	}
}

func TestClassify_LossWithoutHomeAndWarn_IsAcceptable(t *testing.T) {
	t.Parallel()
	d := semanticequal.Difference{Concept: "created", PresentA: true}
	row := correspondence.Row{ConceptID: "created", V3Prop: "-"}
	diags := []contactmodel.Diagnostic{{Severity: "warn", Concept: "created"}}
	if problems := classify(d, formats[0], row, diags); len(problems) != 0 {
		t.Errorf("a no-home field with its warn must be acceptable, got %v", problems)
	}
}

func TestClassify_ChangedWithoutWarn_IsDefect(t *testing.T) {
	t.Parallel()
	d := semanticequal.Difference{Concept: "email", PresentA: true, PresentB: true}
	row := correspondence.Row{ConceptID: "email", V4Prop: "EMAIL"}
	if problems := classify(d, formats[1], row, nil); len(problems) == 0 {
		t.Fatal("a changed value with no warn must be a defect")
	}
	// the same change with a warn (e.g. v3's X-ANNIVERSARY redirect changing a
	// timestamp into a partial date) is acceptable.
	diags := []contactmodel.Diagnostic{{Severity: "warn", Concept: "email"}}
	if problems := classify(d, formats[1], row, diags); len(problems) != 0 {
		t.Errorf("a warn documented the change; must be acceptable, got %v", problems)
	}
}

func TestClassify_Gain_IsAcceptable(t *testing.T) {
	t.Parallel()
	// A value present only in the round-tripped record (vCard 3.0 synthesizing
	// the mandatory FN from components) is reported, not failed.
	d := semanticequal.Difference{Concept: "name.full", PresentB: true}
	if problems := classify(d, formats[0], correspondence.Row{ConceptID: "name.full", V3Prop: "FN"}, nil); len(problems) != 0 {
		t.Errorf("a gain must be acceptable, got %v", problems)
	}
}

func TestHasWarn_MatchesConceptAndSeverity(t *testing.T) {
	t.Parallel()
	diags := []contactmodel.Diagnostic{
		{Severity: "info", Concept: "kind"},
		{Severity: "warn", Concept: "created"},
	}
	if hasWarn(diags, "kind") {
		t.Error("info diagnostics are not warns")
	}
	if !hasWarn(diags, "created") {
		t.Error("warn diagnostic must be found")
	}
	if hasWarn(diags, "email") {
		t.Error("concept must match")
	}
	if hasWarn(nil, "created") {
		t.Error("nil diagnostics must not match")
	}
}

// TestClassify_OnlineServiceLinkUnresolvedWarnExplainsDataConcept pins
// issue #3914: the online-service link resolver reports its plain-text/omitted
// fallback under the diagnostic-only concept "onlineservice.link-unresolved"
// (#3904), not under the data concept whose row it degrades ("impp" or
// "social"). That warn must account for the changed or lost row; otherwise
// the deep nightly property run flags an intentional, warned degradation as a
// silent DEFECT.
func TestClassify_OnlineServiceLinkUnresolvedWarnExplainsDataConcept(t *testing.T) {
	t.Parallel()
	diags := []contactmodel.Diagnostic{{Severity: "warn", Concept: "onlineservice.link-unresolved"}}
	for _, concept := range []string{"impp", "social"} {
		row := correspondence.Row{ConceptID: concept, V4Prop: "SOCIALPROFILE"}
		for _, d := range []semanticequal.Difference{
			{Concept: concept, PresentA: true},
			{Concept: concept, PresentA: true, PresentB: true},
		} {
			if problems := classify(d, formats[1], row, diags); len(problems) != 0 {
				t.Errorf("%s difference with link-unresolved warn must be acceptable, got %v", concept, problems)
			}
		}
	}
}

// TestClassify_UnrelatedWarnDoesNotExplainOnlineServiceLoss guards the alias
// above: only the diagnostic concept that documents the online-service
// fallback explains its data concepts; a warn about something else does not.
func TestClassify_UnrelatedWarnDoesNotExplainOnlineServiceLoss(t *testing.T) {
	t.Parallel()
	row := correspondence.Row{ConceptID: "social", V4Prop: "SOCIALPROFILE"}
	d := semanticequal.Difference{Concept: "social", PresentA: true, PresentB: true}
	diags := []contactmodel.Diagnostic{{Severity: "warn", Concept: "email"}}
	if problems := classify(d, formats[1], row, diags); len(problems) == 0 {
		t.Fatal("an unrelated warn must not explain a changed online service")
	}
	// And the diagnostic-only warn must not explain an unrelated data concept.
	email := semanticequal.Difference{Concept: "email", PresentA: true, PresentB: true}
	if problems := classify(email, formats[1], correspondence.Row{ConceptID: "email", V4Prop: "EMAIL"},
		[]contactmodel.Diagnostic{{Severity: "warn", Concept: "onlineservice.link-unresolved"}}); len(problems) == 0 {
		t.Fatal("the link-unresolved warn must only explain impp/social differences")
	}
}

// TestRoundTrip_UnresolvedOnlineServiceWarnsAndIsAccepted pins the
// #3914/#3917 classification rule against the fallback that still emits the
// link-unresolved warn: an unresolvable bare handle stored as URI (the
// scheme-prefixed unparseable case from that nightly counterexample is now
// emitted verbatim without warning — #3922). Both vCard adapters export the
// handle as plain text with the link-unresolved warn, so re-import lands it in
// User with URI empty; the round trip must classify that warned change as an
// acceptable degradation rather than a defect.
func TestRoundTrip_UnresolvedOnlineServiceWarnsAndIsAccepted(t *testing.T) {
	t.Parallel()
	byConcept := correspondence.ByConcept()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		Kind: "individual",
		SocialProfiles: []contactmodel.OnlineService{
			{URI: "barehandle"},
		},
	}}
	for _, f := range []format{formats[0], formats[1]} {
		t.Run(f.name, func(t *testing.T) {
			out, exportDiags, err := f.exporter.Export(rec)
			require.NoError(t, err)
			if !hasWarn(exportDiags, "onlineservice.link-unresolved") {
				t.Fatalf("export diagnostics = %+v, want a link-unresolved warn", exportDiags)
			}
			roundTripped, _, err := f.importer.Import(out)
			require.NoError(t, err)
			report := semanticequal.Compare(rec, roundTripped)
			for _, d := range report.Differences {
				for _, problem := range classify(d, f, byConcept[d.Concept], exportDiags) {
					t.Errorf("%s\n  %s\n  output: %s", d.String(), problem, out)
				}
			}
		})
	}
}

// TestRoundTrip_UnparseableSchemeOnlineServiceKeptVerbatim pins the #3922
// behavior that supersedes the old fallback for scheme-prefixed but
// unparseable addresses (such as the invalid port in "https://:-"): both vCard
// adapters carry the address verbatim and preserve its username, emitting no
// link-unresolved warning because no mappable data is degraded.
func TestRoundTrip_UnparseableSchemeOnlineServiceKeptVerbatim(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{
			{URI: "https://:-", User: "alice"},
		},
	}}
	for _, f := range []format{formats[0], formats[1]} {
		t.Run(f.name, func(t *testing.T) {
			out, exportDiags, err := f.exporter.Export(rec)
			require.NoError(t, err)
			if hasWarn(exportDiags, "onlineservice.link-unresolved") {
				t.Fatalf("export diagnostics = %+v, want no link-unresolved warn for verbatim address", exportDiags)
			}
			roundTripped, _, err := f.importer.Import(out)
			require.NoError(t, err)
			require.Len(t, roundTripped.Card.SocialProfiles, 1, "output: %s", out)
			got := roundTripped.Card.SocialProfiles[0]
			if got.URI != "https://:-" || got.User != "alice" {
				t.Fatalf("online service = %+v, want URI https://:- and User alice\n  output: %s", got, out)
			}
			report := semanticequal.Compare(rec, roundTripped)
			for _, d := range report.Differences {
				if d.Concept == "social" {
					t.Fatalf("online service changed on round trip: %s\n  output: %s", d.String(), out)
				}
			}
		})
	}
}

// --- passthrough round trips (ADR-0002: preserve, don't reject) -------------

// TestRoundTrip_UnknownVCardPropertySurvivesViaPassthrough is the "an unknown
// X- property survives import -> export unchanged via Passthrough" check from
// the issue's How-to-verify list: an unrecognized vCard property is captured
// into Record.Passthrough.VCard on import, re-emitted on export, and compares
// equal across the full round trip.
func TestRoundTrip_UnknownVCardPropertySurvivesViaPassthrough(t *testing.T) {
	t.Parallel()
	for _, f := range []format{formats[0], formats[1]} {
		t.Run(f.name, func(t *testing.T) {
			raw := []byte("BEGIN:VCARD\nVERSION:" + vcardVersion(f.name) + "\nFN:Test\nUID:test-1\nX-CUSTOM;TYPE=CUSTOM:keep-me\nEND:VCARD\n")
			rec, _, err := f.importer.Import(raw)
			require.NoError(t, err)
			require.Len(t, rec.Passthrough.VCard, 1, "unknown property must be captured into Passthrough.VCard")

			out, _, err := f.exporter.Export(rec)
			require.NoError(t, err)
			rfctest.AssertVCardLine(t, out, "X-CUSTOM", map[string]string{"TYPE": "CUSTOM"}, "keep-me")

			rec2, _, err := f.importer.Import(out)
			require.NoError(t, err)
			report := semanticequal.Compare(rec, rec2)
			if !report.Equal() {
				t.Errorf("unknown property did not round-trip unchanged:\n%s", report.DiffText())
			}
		})
	}
}

func vcardVersion(name string) string {
	if name == "vcard3" {
		return "3.0"
	}
	return "4.0"
}

// TestRoundTrip_UnknownJSContactPropertySurvivesViaPassthrough is the JSContact
// half of the same check: an unknown top-level JSContact property is captured
// into Record.Passthrough.JSContact and re-spliced on export.
func TestRoundTrip_UnknownJSContactPropertySurvivesViaPassthrough(t *testing.T) {
	t.Parallel()
	raw := []byte(`{"@type":"Card","version":"1.0","uid":"test-1","kind":"individual","x-vendor-prop":"verbatim"}`)
	rec, _, err := jscontact.Adapter{}.Import(raw)
	require.NoError(t, err)
	require.NotEmpty(t, rec.Passthrough.JSContact, "unknown property must be captured into Passthrough.JSContact")

	out, _, err := jscontact.Adapter{}.Export(rec)
	require.NoError(t, err)
	rfctest.AssertJSONPointer(t, out, "/x-vendor-prop", "verbatim")

	rec2, _, err := jscontact.Adapter{}.Import(out)
	require.NoError(t, err)
	report := semanticequal.Compare(rec, rec2)
	if !report.Equal() {
		t.Errorf("unknown JSContact property did not round-trip unchanged:\n%s", report.DiffText())
	}
}

// TestRoundTrip_NoHomeFieldWarnsInsteadOfSilentDrop pins the "a field with no
// target-format home produces a warn diagnostic rather than a silent drop or a
// hard failure" check for a representative vCard 3.0 case (kind has no 3.0
// home): the export succeeds, emits the warn, and omits the property.
func TestRoundTrip_NoHomeFieldWarnsInsteadOfSilentDrop(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{Kind: "group", UID: "u1", Name: &contactmodel.Name{Full: "Test"}}}
	out, diags, err := vcard3.Adapter{}.Export(rec)
	require.NoError(t, err, "no-home fields must never hard-fail export")
	if !hasWarn(diags, "kind") {
		t.Errorf("diags = %+v, want a warn for concept kind", diags)
	}
	for _, line := range splitLines(string(out)) {
		if len(line) > 3 && line[:3] == "KIND" {
			t.Errorf("KIND must not appear in vCard 3.0 output:\n%s", out)
		}
	}
}

func splitLines(s string) []string {
	var out []string
	start := 0
	for i := 0; i < len(s); i++ {
		if s[i] == '\n' {
			out = append(out, s[start:i])
			start = i + 1
		}
	}
	if start < len(s) {
		out = append(out, s[start:])
	}
	return out
}
