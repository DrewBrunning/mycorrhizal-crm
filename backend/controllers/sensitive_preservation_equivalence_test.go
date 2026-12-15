package controllers

// Equivalence pin for the two full-replace contact write paths that must not
// erase private/secret data the caller never saw:
//
//   - CardDAV PUT (carddav.Backend.PutAddressObject), which re-attaches withheld
//     addresses and personalInfo entries before the apply.
//   - MCP update_contact (ADR 0047 section 4), which does the same through
//     services.UpdateContactFromRecord with PreserveSensitive.
//
// Each case seeds one stored contact per surface from the same recipe, has each
// surface's client submit its own read projection plus an edit, and compares the
// stored result to an expected outcome stated in the table and, independently,
// to the other surface. Both surfaces are driven end to end through their public
// entry points (never the preserve helpers), so the test survives the planned
// merge of those helpers into one models helper.
//
// The surfaces intentionally differ on an ID match (CardDAV: server copy wins,
// the client never saw the element; MCP: caller's copy wins, it may have read
// with include_sensitive) and on the ID-less matching rule; those differences
// are pinned by each helper's unit tests, not here (ADR 0047 section 4).
//
// Normalisation (cosmetic differences that are not data loss): element IDs the
// server mints, ordering, and the display label (Address.Full) of an address a
// vCard cannot carry verbatim are excluded from the comparison; see summarize.

import (
	"context"
	"encoding/json"
	"fmt"
	"sort"
	"strings"
	"testing"

	"github.com/emersion/go-vcard"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"mycorrhizal/carddav"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"
)

const (
	eqPrivate = models.RelationshipSensitivityPrivate
	eqSecret  = models.RelationshipSensitivitySecret
)

type eqAddr struct {
	street string
	sens   string
	noID   bool // stored without an element id (pre-#1433)
}

type eqPI struct {
	value string
	sens  string
	fav   bool
}

type eqSeed struct {
	addrs []eqAddr
	pis   []eqPI
}

// eqEdit is the edit one client makes to its own read projection, expressed
// per surface because the wire shapes differ.
type eqEdit struct {
	mcp func(t *testing.T, card map[string]any)
	dav func(t *testing.T, card vcard.Card)
}

type eqCase struct {
	name string
	seed eqSeed
	edit eqEdit
	// mcpIncludeSensitive makes the MCP client read with include_sensitive=true
	// (the owner opted in), so it can resend a sensitive element.
	mcpIncludeSensitive bool
	// skipMCP / skipDAV record a surface that cannot express the case.
	skipMCP, skipDAV string
	// want is the expected stored summary on every surface that runs the case.
	want eqSummary
}

type eqSummary struct {
	Addresses    []string // "street|sensitivity", sorted
	PersonalInfo []string // "value|sensitivity|favorite", sorted
}

func summarize(c models.Contact) eqSummary {
	var s eqSummary
	for _, a := range c.Card.Addresses {
		street := a.Full
		for _, comp := range a.Components {
			if comp.Kind == "name" || comp.Kind == "street" {
				street = comp.Value
			}
		}
		s.Addresses = append(s.Addresses, street+"|"+a.Sensitivity)
	}
	for _, e := range c.Card.PersonalInfo {
		m := c.CRM.PersonalInfoMeta[e.ID]
		s.PersonalInfo = append(s.PersonalInfo, fmt.Sprintf("%s|%s|%v", e.Value, m.Sensitivity, m.Favorite))
	}
	sort.Strings(s.Addresses)
	sort.Strings(s.PersonalInfo)
	return s
}

func eqSeedContact(t *testing.T, f *mcpFixture, uid string, seed eqSeed) models.Contact {
	t.Helper()
	card := contactmodel.Card{
		UID:  uid,
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Eq"}}},
	}
	meta := map[string]contactmodel.PersonalInfoMeta{}
	for i, a := range seed.addrs {
		card.Addresses = append(card.Addresses, contactmodel.Address{
			ID:          fmt.Sprintf("addr-%d", i),
			Full:        a.street,
			Components:  []contactmodel.AddressComponent{{Kind: "name", Value: a.street}},
			Sensitivity: a.sens,
		})
	}
	for i, p := range seed.pis {
		id := fmt.Sprintf("pi-%d", i)
		card.PersonalInfo = append(card.PersonalInfo, contactmodel.PersonalInfo{ID: id, Kind: "hobby", Value: p.value})
		if p.sens != "" || p.fav {
			meta[id] = contactmodel.PersonalInfoMeta{Sensitivity: p.sens, Favorite: p.fav}
		}
	}
	c := models.Contact{UserID: f.alice.ID}
	models.ApplyRecordToContact(&c, &contactmodel.Record{Card: card, Envelope: contactmodel.CRMEnvelope{PersonalInfoMeta: meta}}, "")
	require.NoError(t, f.db.Create(&c).Error)

	// A pre-#1433 address has no element id; the save path assigns one, so
	// strip it from the stored Card directly, as the MCP legacy test does.
	anyNoID := false
	for _, a := range seed.addrs {
		anyNoID = anyNoID || a.noID
	}
	if anyNoID {
		require.NoError(t, f.db.First(&c, c.ID).Error)
		for i, a := range seed.addrs {
			if a.noID {
				c.Card.Addresses[i].ID = ""
			}
		}
		raw, err := json.Marshal(c.Card)
		require.NoError(t, err)
		require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", c.ID).Update("card", string(raw)).Error)
	}
	require.NoError(t, f.db.First(&c, c.ID).Error)
	return c
}

func eqRunMCP(t *testing.T, f *mcpFixture, c models.Contact, tc eqCase) models.Contact {
	t.Helper()
	read := f.call(t, f.alice.ID, "get_contact", map[string]any{"id": c.ID, "include_sensitive": tc.mcpIncludeSensitive})
	require.False(t, read.isError, read.text)
	out := read.structured["contact"].(map[string]any)
	card := out["card"].(map[string]any)
	// The ordinary edit every case carries, so the write is never a no-op.
	card["name"] = map[string]any{"components": []any{map[string]any{"kind": "given", "value": "Edited"}}}
	if tc.edit.mcp != nil {
		tc.edit.mcp(t, card)
	}
	r := f.call(t, f.alice.ID, "update_contact", map[string]any{"id": c.ID, "card": card, "crm": out["crm"]})
	require.False(t, r.isError, r.text)
	var after models.Contact
	require.NoError(t, f.db.First(&after, c.ID).Error)
	assert.Equal(t, "Edited", after.Firstname, "the ordinary edit applied on MCP")
	return after
}

func eqRunDAV(t *testing.T, f *mcpFixture, c models.Contact, tc eqCase) models.Contact {
	t.Helper()
	backend := carddav.NewBackend(f.db, t.TempDir())
	ctx := carddav.ContextWithUser(context.Background(), f.alice.ID, "alice", f.db, t.TempDir(), "")
	urlPath := "/carddav/addressbooks/alice/contacts/" + c.VCardUID + ".vcf"
	obj, err := backend.GetAddressObject(ctx, urlPath, nil)
	require.NoError(t, err)
	card := obj.Card
	card.SetValue(vcard.FieldFormattedName, "Edited Eq")
	card.SetValue(vcard.FieldName, "Eq;Edited;;;")
	if tc.edit.dav != nil {
		tc.edit.dav(t, card)
	}
	_, err = backend.PutAddressObject(ctx, urlPath, card, nil)
	require.NoError(t, err)
	var after models.Contact
	require.NoError(t, f.db.First(&after, c.ID).Error)
	assert.Equal(t, "Edited Eq", after.FN, "the ordinary edit applied on CardDAV")
	return after
}

func eqRemoveADR(card vcard.Card, label string) {
	var keep []*vcard.Field
	for _, f := range card["ADR"] {
		if f.Params.Get("LABEL") != label && !strings.Contains(f.Value, label) {
			keep = append(keep, f)
		}
	}
	if len(keep) == 0 {
		delete(card, "ADR")
		return
	}
	card["ADR"] = keep
}

func eqEditHobby(card vcard.Card, from, to string) bool {
	for _, f := range card["HOBBY"] {
		if f.Value == from {
			f.Value = to
			return true
		}
	}
	return false
}

func TestSensitivePreservation_CardDAVAndMCPAreEquivalent(t *testing.T) {
	logtest.Guard(t)

	allSeed := eqSeed{
		addrs: []eqAddr{
			{street: "1 Normal St"},
			{street: "2 Private St", sens: eqPrivate},
			{street: "3 Secret St", sens: eqSecret, noID: true},
		},
		pis: []eqPI{
			{value: "Chess", fav: true},
			{value: "Birdwatching", sens: eqPrivate},
			{value: "Lockpicking", sens: eqSecret},
		},
	}

	cases := []eqCase{
		{
			name: "private address with an id, omitted",
			seed: eqSeed{addrs: []eqAddr{{street: "1 Normal St"}, {street: "2 Private St", sens: eqPrivate}}},
			want: eqSummary{Addresses: []string{"1 Normal St|", "2 Private St|private"}},
		},
		{
			name: "secret address without an id (pre-#1433), omitted",
			seed: eqSeed{addrs: []eqAddr{{street: "1 Normal St"}, {street: "3 Secret St", sens: eqSecret, noID: true}}},
			want: eqSummary{Addresses: []string{"1 Normal St|", "3 Secret St|secret"}},
		},
		{
			// The resend needs the client to hold the sensitive entry: MCP via an
			// include_sensitive read, CardDAV via a copy synced before the address
			// became secret (the vCard read withholds it). Only the display label
			// changes; the components identify the same address.
			name:                "secret address without an id, resent with a non-identifying edit",
			seed:                eqSeed{addrs: []eqAddr{{street: "3 Secret St", sens: eqSecret, noID: true}}},
			mcpIncludeSensitive: true,
			edit: eqEdit{
				mcp: func(t *testing.T, card map[string]any) {
					addrs := card["addresses"].([]any)
					require.Len(t, addrs, 1)
					addrs[0].(map[string]any)["full"] = "3 Secret Street"
				},
				dav: func(t *testing.T, card vcard.Card) {
					require.Empty(t, card["ADR"], "the vCard read must withhold the secret address")
					card["ADR"] = []*vcard.Field{{Value: ";;3 Secret St;;;;", Params: vcard.Params{"LABEL": []string{"3 Secret Street"}}}}
				},
			},
			want: eqSummary{Addresses: []string{"3 Secret St|secret"}},
		},
		{
			name: "private personalInfo entry omitted, metadata kept",
			seed: eqSeed{pis: []eqPI{{value: "Chess", fav: true}, {value: "Birdwatching", sens: eqPrivate}}},
			want: eqSummary{PersonalInfo: []string{"Birdwatching|private|false", "Chess||true"}},
		},
		{
			name: "normal address deleted really deletes",
			seed: eqSeed{addrs: []eqAddr{{street: "1 Normal St"}, {street: "2 Private St", sens: eqPrivate}}},
			edit: eqEdit{
				mcp: func(t *testing.T, card map[string]any) {
					var keep []any
					for _, a := range card["addresses"].([]any) {
						if a.(map[string]any)["full"] != "1 Normal St" {
							keep = append(keep, a)
						}
					}
					card["addresses"] = keep
				},
				dav: func(t *testing.T, card vcard.Card) { eqRemoveADR(card, "1 Normal St") },
			},
			want: eqSummary{Addresses: []string{"2 Private St|private"}},
		},
		{
			name: "normal personalInfo entry edited",
			seed: eqSeed{pis: []eqPI{{value: "Chess", fav: true}, {value: "Birdwatching", sens: eqPrivate}}},
			edit: eqEdit{
				mcp: func(t *testing.T, card map[string]any) {
					for _, e := range card["personalInfo"].([]any) {
						if m := e.(map[string]any); m["value"] == "Chess" {
							m["value"] = "Go"
						}
					}
				},
				dav: func(t *testing.T, card vcard.Card) { require.True(t, eqEditHobby(card, "Chess", "Go")) },
			},
			want: eqSummary{PersonalInfo: []string{"Birdwatching|private|false", "Go||true"}},
		},
		{
			name: "mix: omit sensitive, delete a normal address, edit a normal entry",
			seed: allSeed,
			edit: eqEdit{
				mcp: func(t *testing.T, card map[string]any) {
					card["addresses"] = []any{}
					for _, e := range card["personalInfo"].([]any) {
						if m := e.(map[string]any); m["value"] == "Chess" {
							m["value"] = "Go"
						}
					}
				},
				dav: func(t *testing.T, card vcard.Card) {
					eqRemoveADR(card, "1 Normal St")
					require.True(t, eqEditHobby(card, "Chess", "Go"))
				},
			},
			want: eqSummary{
				Addresses:    []string{"2 Private St|private", "3 Secret St|secret"},
				PersonalInfo: []string{"Birdwatching|private|false", "Go||true", "Lockpicking|secret|false"},
			},
		},
	}

	f := newMCPFixture(t)
	for i, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			results := map[string]eqSummary{}
			if tc.skipMCP != "" {
				t.Logf("MCP skipped: %s", tc.skipMCP)
			} else {
				c := eqSeedContact(t, f, fmt.Sprintf("eq-mcp-%d", i), tc.seed)
				results["mcp"] = summarize(eqRunMCP(t, f, c, tc))
			}
			if tc.skipDAV != "" {
				t.Logf("CardDAV skipped: %s", tc.skipDAV)
			} else {
				c := eqSeedContact(t, f, fmt.Sprintf("eq-dav-%d", i), tc.seed)
				results["carddav"] = summarize(eqRunDAV(t, f, c, tc))
			}
			require.NotEmpty(t, results, "a case must run on at least one surface")
			for surface, got := range results {
				assert.Equal(t, tc.want, got, "%s stored result", surface)
			}
		})
	}
}
