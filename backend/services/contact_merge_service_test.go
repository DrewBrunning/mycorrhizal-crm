package services

import (
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func mergeContactWithOnlineServices(impp, social, other []contactmodel.OnlineService) *models.Contact {
	c := &models.Contact{}
	models.ApplyRecordToContact(c, &contactmodel.Record{Card: contactmodel.Card{
		ImppAddresses:       impp,
		SocialProfiles:      social,
		OtherOnlineServices: other,
	}}, "")
	return c
}

func TestComputeContactMergeResolution_MultiValuedUnion(t *testing.T) {
	keeper := &models.Contact{Emails: []models.ContactEmail{{Type: "home", Value: "alice@home.example"}}}
	loser := &models.Contact{Emails: []models.ContactEmail{{Type: "work", Value: "alice@work.example"}}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Len(t, res.Emails, 2, "multi-valued fields must UNION, not overwrite -- this is the ticket's core regression")
	values := []string{res.Emails[0].Value, res.Emails[1].Value}
	assert.Contains(t, values, "alice@home.example")
	assert.Contains(t, values, "alice@work.example")
}

func TestComputeContactMergeResolution_EmailDedupCaseInsensitive(t *testing.T) {
	keeper := &models.Contact{Emails: []models.ContactEmail{{Type: "home", Value: "Alice@Example.com"}}}
	loser := &models.Contact{Emails: []models.ContactEmail{{Type: "home", Value: "alice@example.com"}}}

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.Emails, 1, "same (type, value) case-insensitively must dedup to one entry")
	assert.Equal(t, "Alice@Example.com", res.Emails[0].Value, "keeper's casing should win the tie")
}

func TestComputeContactMergeResolution_PhoneDedupByNormalizedDigits(t *testing.T) {
	keeper := &models.Contact{Phones: []models.ContactPhone{{Type: "mobile", Value: "(555) 123-4567"}}}
	loser := &models.Contact{Phones: []models.ContactPhone{{Type: "mobile", Value: "5551234567"}}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Len(t, res.Phones, 1, "phones equal after PhoneKey normalization must dedup")
}

func TestComputeContactMergeResolution_PhoneDedupByCountryCodeReconciliation(t *testing.T) {
	keeper := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "+18005551234"}}}
	loser := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "(800) 555-1234"}}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Len(t, res.Phones, 1, "+18005551234 and (800) 555-1234 share the same last-10-digit key and must dedup")
	assert.Equal(t, "+18005551234", res.Phones[0].Value, "keeper's value wins")
}

func TestComputeContactMergeResolution_PhoneThreeWayCountryCodeReconciliation(t *testing.T) {
	keeper := &models.Contact{Phones: []models.ContactPhone{
		{Type: "cell", Value: "800-555-1234"},
	}}
	loser := &models.Contact{Phones: []models.ContactPhone{
		{Type: "cell", Value: "+18005551234"},
		{Type: "cell", Value: "(800) 555-1234"},
	}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Len(t, res.Phones, 1, "all three forms — 800-555-1234, +18005551234, (800) 555-1234 — must collapse to one")
}

func TestComputeContactMergeResolution_PhoneDedupUkTrunkPrefix(t *testing.T) {
	keeper := &models.Contact{Phones: []models.ContactPhone{{Type: "work", Value: "+44 20 7946 0958"}}}
	loser := &models.Contact{Phones: []models.ContactPhone{{Type: "work", Value: "020 7946 0958"}}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Len(t, res.Phones, 1, "UK number with and without international prefix must dedup via last-10-digit key")
}

func TestComputeContactMergeResolution_PhoneTooShortDoesNotMatch(t *testing.T) {
	keeper := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "5551234"}}}
	loser := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "9001234"}}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Len(t, res.Phones, 2, "numbers below 7 digits must not match each other through an empty key")
}

func TestComputeContactMergeResolution_PhoneTooShortDoesNotMatchLong(t *testing.T) {
	keeper := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "5551234"}}}
	loser := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "800-555-1234"}}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Len(t, res.Phones, 2, "a too-short number must not match a valid 10-digit number")
}

func TestComputeContactMergeResolution_PhoneEmptyKeyDoesNotMatchEmptyKey(t *testing.T) {
	keeper := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "1234"}}}
	loser := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "567"}}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Len(t, res.Phones, 2, "two numbers both too short to key must not compare equal through a shared empty string")
}

func TestComputeContactMergeResolution_PhoneIdenticalShortValuesNotDeduped(t *testing.T) {
	keeper := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "1234"}}}
	loser := &models.Contact{Phones: []models.ContactPhone{{Type: "cell", Value: "1234"}}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Len(t, res.Phones, 2, "identical values below the 7-digit threshold are not deduped — PhoneKey returns \"\" so the seen map is bypassed for all sub-7-digit entries")
}

func TestComputeContactMergeResolution_ScalarOnlyOneSideSet(t *testing.T) {
	keeper := &models.Contact{Firstname: "Alice"}
	loser := &models.Contact{Lastname: "Smith"}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Equal(t, "Alice", res.ResolvedScalars["firstname"])
	assert.Equal(t, "Smith", res.ResolvedScalars["lastname"])
	assert.Empty(t, res.Conflicts)
}

func TestComputeContactMergeResolution_IdenticalScalarNotAConflict(t *testing.T) {
	keeper := &models.Contact{Firstname: "Alice"}
	loser := &models.Contact{Firstname: "Alice"}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Equal(t, "Alice", res.ResolvedScalars["firstname"])
	assert.Empty(t, res.Conflicts)
}

func TestComputeContactMergeResolution_DifferingScalarIsAConflict(t *testing.T) {
	keeper := &models.Contact{Firstname: "Alice"}
	loser := &models.Contact{Firstname: "Robert"}

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.Conflicts, 1)
	assert.Equal(t, "firstname", res.Conflicts[0].Field)
	assert.Equal(t, "Alice", res.Conflicts[0].KeeperValue)
	assert.Equal(t, "Robert", res.Conflicts[0].LoserValue)
	_, resolved := res.ResolvedScalars["firstname"]
	assert.False(t, resolved, "a conflicting field must not also appear as auto-resolved")
}

func TestComputeContactMergeResolution_CirclesUnionCaseInsensitive(t *testing.T) {
	keeper := &models.Contact{Circles: []string{"Friends"}}
	loser := &models.Contact{Circles: []string{"friends", "Work"}}

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Equal(t, []string{"Friends", "Work"}, res.Circles)
}

func TestApplyContactMergeResolution_MissingResolutionErrors(t *testing.T) {
	keeper := &models.Contact{Firstname: "Alice"}
	loser := &models.Contact{Firstname: "Robert"}
	res := ComputeContactMergeResolution(keeper, loser)

	err := ApplyContactMergeResolution(keeper, res, map[string]string{})

	require.Error(t, err)
	assert.Contains(t, err.Error(), "firstname")
}

func TestApplyContactMergeResolution_AppliesChosenValueAndUnions(t *testing.T) {
	keeper := &models.Contact{
		Firstname: "Alice",
		Emails:    []models.ContactEmail{{Type: "home", Value: "alice@home.example"}},
	}
	loser := &models.Contact{
		Firstname: "Robert",
		Emails:    []models.ContactEmail{{Type: "work", Value: "bob@work.example"}},
	}
	res := ComputeContactMergeResolution(keeper, loser)

	err := ApplyContactMergeResolution(keeper, res, map[string]string{"firstname": "Alice"})

	require.NoError(t, err)
	assert.Equal(t, "Alice", keeper.Firstname)
	assert.Len(t, keeper.Emails, 2)
}

func TestUnionAddresses_DedupsOnFullNormalizedTuple(t *testing.T) {
	a := []models.ContactAddress{{Type: "home", Street: "123 Main St", City: "Springfield"}}
	b := []models.ContactAddress{{Type: "HOME", Street: "123 main st", City: "springfield"}}

	out := unionAddresses(a, b)

	assert.Len(t, out, 1, "same address differing only in case must dedup")
}

func TestUnionAddresses_DistinctAddressesBothSurvive(t *testing.T) {
	a := []models.ContactAddress{{Type: "home", Street: "123 Main St", City: "Springfield"}}
	b := []models.ContactAddress{{Type: "work", Street: "456 Oak Ave", City: "Shelbyville"}}

	out := unionAddresses(a, b)

	assert.Len(t, out, 2)
}

func TestUnionAddresses_SubStreetFieldsArePartOfTheTuple(t *testing.T) {
	// T79: the flat struct now carries PO box / apartment / floor, so two
	// addresses that differ only in apartment must NOT dedup -- collapsing
	// them would be real data loss the projection can now prevent.
	a := []models.ContactAddress{{Type: "home", Street: "123 Main St", Apartment: "Apt 3B", City: "Springfield"}}
	b := []models.ContactAddress{{Type: "home", Street: "123 Main St", Apartment: "Apt 4B", City: "Springfield"}}

	out := unionAddresses(a, b)

	assert.Len(t, out, 2, "addresses differing only in apartment are distinct")
}

func TestComputeContactMergeResolution_ImppUsernameOnlyCaseInsensitiveDedup(t *testing.T) {
	keeper := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "Discord", User: "alice"},
	}, nil, nil)
	loser := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "discord", User: "ALICE"},
	}, nil, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.ImppAddresses, 1, "same service+username case-insensitively must dedup")
	assert.Equal(t, "Discord", res.ImppAddresses[0].Service, "keeper's row must win the tie")
	assert.Equal(t, "alice", res.ImppAddresses[0].User, "keeper's casing must win the tie")
}

func TestComputeContactMergeResolution_ImppDuplicateRowsOnKeeperPreserved(t *testing.T) {
	keeperRows := []contactmodel.OnlineService{
		{Service: "Mastodon", URI: "https://m.example/@a"},
		{Service: "Mastodon", URI: "https://m.example/@a", User: "alice", Contexts: []string{"work"}, Label: "work"},
	}
	keeper := mergeContactWithOnlineServices(keeperRows, nil, nil)
	loser := mergeContactWithOnlineServices(nil, nil, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Equal(t, keeperRows, res.ImppAddresses, "the keeper's own rows must never be dropped or altered by a merge")
}

func TestComputeContactMergeResolution_SocialDuplicateRowsOnKeeperPreserved(t *testing.T) {
	keeperRows := []contactmodel.OnlineService{
		{Service: "Mastodon", URI: "https://m.example/@a"},
		{Service: "Mastodon", URI: "https://m.example/@a", User: "alice", Contexts: []string{"work"}, Label: "work"},
	}
	keeper := mergeContactWithOnlineServices(nil, keeperRows, nil)
	loser := mergeContactWithOnlineServices(nil, nil, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	assert.Equal(t, keeperRows, res.SocialProfiles, "the keeper's own rows must never be dropped or altered by a merge")
}

func TestComputeContactMergeResolution_OnlineServiceIDsUniqueAcrossArrays(t *testing.T) {
	keeper := mergeContactWithOnlineServices(
		[]contactmodel.OnlineService{{ID: "svc1", Service: "Signal", URI: "signal:alice"}},
		nil,
		nil,
	)
	loser := mergeContactWithOnlineServices(nil,
		[]contactmodel.OnlineService{
			{ID: "svc1", Service: "Instagram", User: "alice"},
			{ID: "svc2", Service: "Mastodon", User: "bob"},
		},
		[]contactmodel.OnlineService{
			{ID: "svc1", Service: "Keybase", URI: "https://keybase.io/alice"},
			{ID: "svc2", Service: "Example", URI: "https://example.com/bob"},
		},
	)

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.ImppAddresses, 1)
	assert.Equal(t, "svc1", res.ImppAddresses[0].ID)
	require.Len(t, res.SocialProfiles, 2)
	assert.Empty(t, res.SocialProfiles[0].ID, "an ID colliding with the keeper's IMPP array must be cleared")
	assert.Equal(t, "svc2", res.SocialProfiles[1].ID)
	require.Len(t, res.OtherOnlineServices, 2)
	assert.Empty(t, res.OtherOnlineServices[0].ID, "an ID colliding with the keeper's IMPP array must be cleared")
	assert.Empty(t, res.OtherOnlineServices[1].ID, "an ID already used by a copied row must be cleared")
}

func TestComputeContactMergeResolution_MatchesUsernameOnlyOnlineServiceWithURI(t *testing.T) {
	t.Run("social profile", func(t *testing.T) {
		keeper := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{{
			ID:       "social-1",
			Service:  "Instagram",
			User:     "alice",
			Contexts: []string{"work"},
			Label:    "social",
		}}, nil)
		loser := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{{
			Service: "Instagram",
			URI:     "https://instagram.com/alice",
			User:    "alice",
		}}, nil)

		res := ComputeContactMergeResolution(keeper, loser)

		require.Len(t, res.SocialProfiles, 1, "the same account must not be duplicated")
		row := res.SocialProfiles[0]
		assert.Equal(t, "social-1", row.ID)
		assert.Equal(t, "https://instagram.com/alice", row.URI, "the keeper's missing URI is filled in")
		assert.Equal(t, []string{"work"}, row.Contexts)
		assert.Equal(t, "social", row.Label)
	})

	t.Run("impp", func(t *testing.T) {
		keeper := mergeContactWithOnlineServices([]contactmodel.OnlineService{{
			ID:      "impp-1",
			Service: "Signal",
			User:    "alice",
		}}, nil, nil)
		loser := mergeContactWithOnlineServices([]contactmodel.OnlineService{{
			Service: "Signal",
			URI:     "https://signal.me/#p/alice",
			User:    "alice",
		}}, nil, nil)

		res := ComputeContactMergeResolution(keeper, loser)

		require.Len(t, res.ImppAddresses, 1, "the same account must not be duplicated")
		assert.Equal(t, "https://signal.me/#p/alice", res.ImppAddresses[0].URI)
	})

	t.Run("incoming username-only matches existing URI row", func(t *testing.T) {
		keeper := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{{
			Service: "Instagram",
			URI:     "https://instagram.com/alice",
			User:    "alice",
		}}, nil)
		loser := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{{
			Service: "Instagram",
			User:    "alice",
		}}, nil)

		res := ComputeContactMergeResolution(keeper, loser)

		require.Len(t, res.SocialProfiles, 1, "the same account must not be duplicated")
		assert.Equal(t, "https://instagram.com/alice", res.SocialProfiles[0].URI, "the existing URI must be kept")
	})

	t.Run("two explicit URIs with the same username stay distinct", func(t *testing.T) {
		keeper := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{{
			Service: "Instagram",
			URI:     "https://instagram.com/alice",
			User:    "alice",
		}}, nil)
		loser := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{{
			Service: "Instagram",
			URI:     "https://instagram.com/alice.work",
			User:    "alice",
		}}, nil)

		res := ComputeContactMergeResolution(keeper, loser)

		require.Len(t, res.SocialProfiles, 2, "two explicit URIs are distinct rows even with the same service+username")
	})
}

func TestComputeContactMergeResolution_ImppUsernameFilledIn(t *testing.T) {
	keeper := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "Telegram", URI: "tg:@alice"},
	}, nil, nil)
	loser := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "telegram", URI: "TG:@alice", User: "alice"},
	}, nil, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.ImppAddresses, 1)
	assert.Equal(t, "tg:@alice", res.ImppAddresses[0].URI, "keeper's URI must be kept")
	assert.Equal(t, "alice", res.ImppAddresses[0].User, "a username absent on the keeper is copied across")
}

func TestComputeContactMergeResolution_ImppExistingUsernameNotReplaced(t *testing.T) {
	keeper := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "Telegram", URI: "tg:@alice", User: "alice"},
	}, nil, nil)
	loser := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "Telegram", URI: "tg:@alice", User: "bob"},
	}, nil, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.ImppAddresses, 1)
	assert.Equal(t, "alice", res.ImppAddresses[0].User, "an existing keeper username must not be replaced")
}

func TestComputeContactMergeResolution_ImppBlankRows(t *testing.T) {
	keeper := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "Discord"},
	}, nil, nil)
	loser := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "Discord"},
		{Service: "Signal"},
	}, nil, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.ImppAddresses, 1, "blank rows from the merged-away contact must be skipped")
	assert.Equal(t, "Discord", res.ImppAddresses[0].Service, "the keeper's blank row must be kept as-is")
}

func TestComputeContactMergeResolution_ImppCollidingRowIDCleared(t *testing.T) {
	keeper := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{ID: "dup-id", Service: "Signal", URI: "signal:alice"},
	}, nil, nil)
	loser := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{ID: "dup-id", Service: "Discord", User: "alice"},
		{ID: "fresh-id", Service: "Keybase", URI: "https://keybase.io/alice"},
	}, nil, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.ImppAddresses, 3)
	assert.Equal(t, "dup-id", res.ImppAddresses[0].ID, "the keeper's row keeps its own ID")
	assert.Empty(t, res.ImppAddresses[1].ID, "a copied row whose ID collides with the keeper's must lose its ID")
	assert.Equal(t, "fresh-id", res.ImppAddresses[2].ID, "a non-colliding copied row keeps its ID")
}

func TestComputeContactMergeResolution_SocialProfilesCaseInsensitiveDedup(t *testing.T) {
	keeperRow := contactmodel.OnlineService{Service: "Instagram", User: "alice"}
	keeper := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{keeperRow}, nil)
	loser := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{
		{Service: "instagram", User: "Alice"},
	}, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.SocialProfiles, 1)
	assert.Equal(t, keeperRow, res.SocialProfiles[0], "keeper's original row must be the one that survives")

	require.NoError(t, ApplyContactMergeResolution(keeper, res, map[string]string{}))
	assert.Equal(t, []contactmodel.OnlineService{keeperRow}, keeper.Card.SocialProfiles)
}

func TestComputeContactMergeResolution_SocialProfilesDifferentHandlesBothKept(t *testing.T) {
	keeper := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{
		{Service: "Instagram", User: "alice"},
	}, nil)
	loser := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{
		{Service: "Instagram", User: "alice.work"},
	}, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.SocialProfiles, 2)
	assert.Equal(t, "alice", res.SocialProfiles[0].User)
	assert.Equal(t, "alice.work", res.SocialProfiles[1].User)
}

func TestComputeContactMergeResolution_OnlineServiceArraysNeverMix(t *testing.T) {
	keeperSocial := contactmodel.OnlineService{Service: "Instagram", User: "alice"}
	keeper := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{keeperSocial}, nil)
	loser := mergeContactWithOnlineServices(nil, nil, []contactmodel.OnlineService{
		{Service: "Keybase", URI: "https://keybase.io/ada"},
	})

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.SocialProfiles, 1, "OtherOnlineServices rows must not move into SocialProfiles")
	assert.Equal(t, keeperSocial, res.SocialProfiles[0])
	require.Len(t, res.OtherOnlineServices, 1)
	assert.Equal(t, "Keybase", res.OtherOnlineServices[0].Service)

	require.NoError(t, ApplyContactMergeResolution(keeper, res, map[string]string{}))
	assert.Equal(t, []contactmodel.OnlineService{keeperSocial}, keeper.Card.SocialProfiles)
	assert.Equal(t, res.OtherOnlineServices, keeper.Card.OtherOnlineServices)
}

func TestComputeContactMergeResolution_SchemelessURIMatchesNormalizedExport(t *testing.T) {
	cases := []struct {
		name     string
		existing contactmodel.OnlineService
		incoming contactmodel.OnlineService
		wantRows int
		wantURI  string
		wantUser string
	}{
		{
			name:     "typed existing matches https export",
			existing: contactmodel.OnlineService{Service: "Facebook", URI: "facebook.com/alice", User: "alice"},
			incoming: contactmodel.OnlineService{Service: "Facebook", URI: "https://facebook.com/alice", User: "alice"},
			wantRows: 1, wantURI: "facebook.com/alice", wantUser: "alice",
		},
		{
			name:     "typed existing without username matches https export",
			existing: contactmodel.OnlineService{Service: "Instagram", URI: "instagram.com/alice"},
			incoming: contactmodel.OnlineService{Service: "Instagram", URI: "https://instagram.com/alice"},
			wantRows: 1, wantURI: "instagram.com/alice",
		},
		{
			name:     "https existing matches typed incoming",
			existing: contactmodel.OnlineService{Service: "Instagram", URI: "https://instagram.com/alice"},
			incoming: contactmodel.OnlineService{Service: "Instagram", URI: "instagram.com/alice"},
			wantRows: 1, wantURI: "https://instagram.com/alice",
		},
		{
			name:     "match fills missing username",
			existing: contactmodel.OnlineService{Service: "Facebook", URI: "facebook.com/alice"},
			incoming: contactmodel.OnlineService{Service: "Facebook", URI: "https://facebook.com/alice", User: "alice"},
			wantRows: 1, wantURI: "facebook.com/alice", wantUser: "alice",
		},
		{
			name:     "different normalized paths stay separate",
			existing: contactmodel.OnlineService{Service: "Facebook", URI: "facebook.com/alice"},
			incoming: contactmodel.OnlineService{Service: "Facebook", URI: "https://facebook.com/bob"},
			wantRows: 2, wantURI: "facebook.com/alice",
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			keeper := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{tc.existing}, nil)
			loser := mergeContactWithOnlineServices(nil, []contactmodel.OnlineService{tc.incoming}, nil)

			res := ComputeContactMergeResolution(keeper, loser)

			require.Len(t, res.SocialProfiles, tc.wantRows)
			assert.Equal(t, tc.wantURI, res.SocialProfiles[0].URI)
			assert.Equal(t, tc.wantUser, res.SocialProfiles[0].User)
		})
	}
}

func TestComputeContactMergeResolution_SchemelessURIKeysMatchImppRows(t *testing.T) {
	keeper := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "Facebook", URI: "facebook.com/alice", User: "alice"},
	}, nil, nil)
	loser := mergeContactWithOnlineServices([]contactmodel.OnlineService{
		{Service: "Facebook", URI: "https://facebook.com/alice", User: "alice"},
	}, nil, nil)

	res := ComputeContactMergeResolution(keeper, loser)

	require.Len(t, res.ImppAddresses, 1)
	assert.Equal(t, "facebook.com/alice", res.ImppAddresses[0].URI)
	assert.Equal(t, "alice", res.ImppAddresses[0].User)
}

// TestReviewMergePreservesDuplicateAddressSensitivityAndCoordinates reproduces
// issue #4076: merging two contacts carrying the same normalized address must
// keep the stricter sensitivity and non-empty coordinates rather than taking
// the keeper's normal coordinate-less copy verbatim.
func TestReviewMergePreservesDuplicateAddressSensitivityAndCoordinates(t *testing.T) {
	db := setupAddressSuggestionTestDB(t)
	user := createAddressTestUser(t, db, "merge-review")
	normal := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Country: "USA"}
	secret := normal
	secret.Sensitivity = "secret"
	secret.Coordinates = "geo:39.78,-89.65"
	keeper := models.Contact{UserID: user.ID, Firstname: "Keeper", Addresses: []models.ContactAddress{normal}}
	loser := models.Contact{UserID: user.ID, Firstname: "Loser", Addresses: []models.ContactAddress{secret}}
	require.NoError(t, db.Create(&keeper).Error)
	require.NoError(t, db.Create(&loser).Error)

	res := ComputeContactMergeResolution(&keeper, &loser)
	require.Len(t, res.Addresses, 1)
	assert.Equal(t, "secret", res.Addresses[0].Sensitivity, "merge must not downgrade a secret address to normal")
	assert.Equal(t, "geo:39.78,-89.65", res.Addresses[0].Coordinates, "merge must not drop coordinates")
}

// TestMergeDuplicateAddresses_StricterSensitivityBothDirections pins the
// normal < private < secret ordering in both directions, so neither keeper
// nor loser can lower the surviving tier.
func TestMergeDuplicateAddresses_StricterSensitivityBothDirections(t *testing.T) {
	base := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Country: "USA"}
	cases := []struct {
		name                string
		keeperSensitivity   string
		loserSensitivity    string
		expectedSensitivity string
	}{
		{"keeper private loser secret", models.RelationshipSensitivityPrivate, models.RelationshipSensitivitySecret, models.RelationshipSensitivitySecret},
		{"keeper secret loser private", models.RelationshipSensitivitySecret, models.RelationshipSensitivityPrivate, models.RelationshipSensitivitySecret},
		{"keeper normal loser private", models.RelationshipSensitivityNormal, models.RelationshipSensitivityPrivate, models.RelationshipSensitivityPrivate},
		{"keeper private loser normal", models.RelationshipSensitivityPrivate, models.RelationshipSensitivityNormal, models.RelationshipSensitivityPrivate},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			keeperAddr := base
			keeperAddr.Sensitivity = tc.keeperSensitivity
			loserAddr := base
			loserAddr.Sensitivity = tc.loserSensitivity
			keeper := &models.Contact{Addresses: []models.ContactAddress{keeperAddr}}
			loser := &models.Contact{Addresses: []models.ContactAddress{loserAddr}}

			res := ComputeContactMergeResolution(keeper, loser)
			require.Len(t, res.Addresses, 1)
			assert.Equal(t, tc.expectedSensitivity, res.Addresses[0].Sensitivity)
		})
	}
}

// TestMergeDuplicateAddresses_CoordinatesPrecedence pins the conflicting
// coordinates rule: the keeper's coordinates win when both entries carry them,
// the loser's fill an empty keeper coordinate, and a non-empty loser never
// overwrites a non-empty keeper coordinate.
func TestMergeDuplicateAddresses_CoordinatesPrecedence(t *testing.T) {
	base := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Country: "USA"}
	cases := []struct {
		name           string
		keeperSens     string
		keeperCoords   string
		loserSens      string
		loserCoords    string
		expectedSens   string
		expectedCoords string
	}{
		{"keeper coordinates win when both present", models.RelationshipSensitivityNormal, "geo:39.70,-89.60", models.RelationshipSensitivitySecret, "geo:39.78,-89.65", models.RelationshipSensitivitySecret, "geo:39.70,-89.60"},
		{"loser fills empty keeper coordinates", models.RelationshipSensitivitySecret, "", models.RelationshipSensitivityPrivate, "geo:39.78,-89.65", models.RelationshipSensitivitySecret, "geo:39.78,-89.65"},
		{"stricter keeper coordinates override loser", models.RelationshipSensitivitySecret, "geo:39.70,-89.60", models.RelationshipSensitivityPrivate, "geo:39.78,-89.65", models.RelationshipSensitivitySecret, "geo:39.70,-89.60"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			keeperAddr := base
			keeperAddr.Sensitivity = tc.keeperSens
			keeperAddr.Coordinates = tc.keeperCoords
			loserAddr := base
			loserAddr.Sensitivity = tc.loserSens
			loserAddr.Coordinates = tc.loserCoords
			keeper := &models.Contact{Addresses: []models.ContactAddress{keeperAddr}}
			loser := &models.Contact{Addresses: []models.ContactAddress{loserAddr}}

			res := ComputeContactMergeResolution(keeper, loser)
			require.Len(t, res.Addresses, 1)
			assert.Equal(t, tc.expectedSens, res.Addresses[0].Sensitivity)
			assert.Equal(t, tc.expectedCoords, res.Addresses[0].Coordinates)
		})
	}
}
