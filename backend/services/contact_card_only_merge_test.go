package services

import (
	"encoding/json"
	"reflect"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func cardOnlyTestContact(card contactmodel.Card, meta map[string]contactmodel.PersonalInfoMeta, pass contactmodel.Passthrough) *models.Contact {
	return &models.Contact{
		Card:        card,
		CRM:         contactmodel.CRMEnvelope{PersonalInfoMeta: meta},
		Passthrough: pass,
	}
}

func notCarriedHas(nc []models.ContactMergeNotCarried, fieldPart, valuePart string) bool {
	for _, item := range nc {
		if strings.Contains(item.Field, fieldPart) && strings.Contains(item.Value, valuePart) {
			return true
		}
	}
	return false
}

func cardOnlyPartialDate(y, m, d int) *contactmodel.PartialDate {
	return &contactmodel.PartialDate{Year: &y, Month: &m, Day: &d}
}

// Table-driven coverage for every row of the #4091 Card-only merge rules.
func TestMergeCardOnlyMembers_RulesTable(t *testing.T) {
	t.Run("PersonalInfo_absentOnKeeper_copiesEntryAndMetadata", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			PersonalInfo: []contactmodel.PersonalInfo{{ID: "pi1", Kind: "hobby", Value: "Chess", Level: "high"}},
		}, map[string]contactmodel.PersonalInfoMeta{
			"pi1": {Sensitivity: models.RelationshipSensitivitySecret, Favorite: true, Notes: "private"},
		}, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		require.Len(t, dst.Card.PersonalInfo, 1)
		assert.Equal(t, "pi1", dst.Card.PersonalInfo[0].ID)
		assert.Equal(t, "Chess", dst.Card.PersonalInfo[0].Value)
		assert.Equal(t, models.RelationshipSensitivitySecret, dst.CRM.PersonalInfoMeta["pi1"].Sensitivity)
		assert.True(t, dst.CRM.PersonalInfoMeta["pi1"].Favorite)
		assert.Equal(t, "private", dst.CRM.PersonalInfoMeta["pi1"].Notes)
	})

	t.Run("PersonalInfo_identicalOnBoth_oneEntryWithStricterSensitivity", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{
			PersonalInfo: []contactmodel.PersonalInfo{{ID: "k1", Kind: "Hobby", Value: "Chess", Level: "high"}},
		}, map[string]contactmodel.PersonalInfoMeta{
			"k1": {Sensitivity: models.RelationshipSensitivityNormal, Favorite: true, Notes: "keeper note"},
		}, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			PersonalInfo: []contactmodel.PersonalInfo{{ID: "l1", Kind: "hobby", Value: "chess", Level: "low"}},
		}, map[string]contactmodel.PersonalInfoMeta{
			"l1": {Sensitivity: models.RelationshipSensitivityPrivate, Favorite: false, Notes: "loser note"},
		}, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		require.Len(t, dst.Card.PersonalInfo, 1)
		assert.Equal(t, "k1", dst.Card.PersonalInfo[0].ID, "keeper entry is kept")
		assert.Equal(t, "high", dst.Card.PersonalInfo[0].Level, "keeper entry fields are not overwritten")
		meta := dst.CRM.PersonalInfoMeta["k1"]
		assert.Equal(t, models.RelationshipSensitivityPrivate, meta.Sensitivity, "stricter sensitivity wins")
		assert.True(t, meta.Favorite)
		assert.Equal(t, "keeper note", meta.Notes)
	})

	t.Run("PersonalInfo_differentValuesOnBoth_keepsBoth", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{
			PersonalInfo: []contactmodel.PersonalInfo{{ID: "k1", Kind: "hobby", Value: "Chess"}},
		}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			PersonalInfo: []contactmodel.PersonalInfo{{ID: "l1", Kind: "hobby", Value: "Go"}},
		}, map[string]contactmodel.PersonalInfoMeta{"l1": {Sensitivity: models.RelationshipSensitivityPrivate}}, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		require.Len(t, dst.Card.PersonalInfo, 2)
		assert.Equal(t, "Chess", dst.Card.PersonalInfo[0].Value)
		assert.Equal(t, "Go", dst.Card.PersonalInfo[1].Value)
		assert.Equal(t, models.RelationshipSensitivityPrivate, dst.CRM.PersonalInfoMeta["l1"].Sensitivity)
	})

	t.Run("Notes_absentIdenticalAndDifferent", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{
			Notes: []contactmodel.Note{{ID: "n1", Note: "keep me"}},
		}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			Notes: []contactmodel.Note{
				{ID: "s1", Note: "  keep me  "},
				{ID: "s2", Note: "a new note"},
			},
		}, nil, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		require.Len(t, dst.Card.Notes, 2)
		assert.Equal(t, "keep me", dst.Card.Notes[0].Note)
		assert.Equal(t, "a new note", dst.Card.Notes[1].Note)
	})

	t.Run("Keywords_caseInsensitiveUnion", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{Keywords: []string{"VIP", "Math"}}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{Keywords: []string{"vip", "Science"}}, nil, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		assert.Equal(t, []string{"VIP", "Math", "Science"}, dst.Card.Keywords)
	})

	t.Run("Anniversaries_absentKindAdded_sameKindDifferentDateReported_birthWeddingSkipped", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{
			Anniversaries: []contactmodel.Anniversary{{ID: "a1", Kind: "death", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2020, 1, 2)}}},
		}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			Anniversaries: []contactmodel.Anniversary{
				{ID: "s1", Kind: "death", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2020, 1, 2)}},
				{ID: "s2", Kind: "death", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2021, 2, 3)}},
				{ID: "s3", Kind: "other", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2019, 5, 6)}},
				{ID: "s4", Kind: "birth", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(1990, 1, 1)}},
				{ID: "s5", Kind: "wedding", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2015, 1, 1)}},
			},
		}, nil, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		require.Len(t, dst.Card.Anniversaries, 2)
		assert.Equal(t, "death", dst.Card.Anniversaries[0].Kind)
		assert.Equal(t, 2020, *dst.Card.Anniversaries[0].Date.Partial.Year)
		assert.Equal(t, "other", dst.Card.Anniversaries[1].Kind)
		assert.True(t, notCarriedHas(nc, "anniversary", "2021"), "conflicting death date must be reported: %+v", nc)
		assert.False(t, notCarriedHas(nc, "birth", ""), "birth stays with flat-field handling")
		assert.False(t, notCarriedHas(nc, "wedding", ""), "wedding stays with flat-field handling")
	})

	t.Run("Anniversaries_absentOnKeeperAdded", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			Anniversaries: []contactmodel.Anniversary{{ID: "d1", Kind: "death", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2020, 1, 2)}}},
		}, nil, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		require.Len(t, dst.Card.Anniversaries, 1)
		assert.Equal(t, "death", dst.Card.Anniversaries[0].Kind)
	})

	t.Run("SpeakToAs_copiedWhenKeeperHasNone", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			SpeakToAs: &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "she/her"}}},
		}, nil, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		require.NotNil(t, dst.Card.SpeakToAs)
		require.Len(t, dst.Card.SpeakToAs.Pronouns, 1)
		assert.Equal(t, "she/her", dst.Card.SpeakToAs.Pronouns[0].Pronouns)
	})

	t.Run("SpeakToAs_identicalKept", func(t *testing.T) {
		speak := &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "they/them"}}}
		dst := cardOnlyTestContact(contactmodel.Card{SpeakToAs: speak}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			SpeakToAs: &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "they/them"}}},
		}, nil, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		assert.Equal(t, speak, dst.Card.SpeakToAs)
	})

	t.Run("SpeakToAs_differentKeepsKeeperAndReports", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{
			SpeakToAs: &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "they/them"}}},
		}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			SpeakToAs: &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "she/her"}}},
		}, nil, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		require.NotNil(t, dst.Card.SpeakToAs)
		assert.Equal(t, "they/them", dst.Card.SpeakToAs.Pronouns[0].Pronouns)
		assert.True(t, notCarriedHas(nc, "pronouns", "she/her"), "loser pronouns must be reported: %+v", nc)
	})

	t.Run("Media_nonPhotoAbsentAdded_duplicateSkipped_photoSkipped", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{
			Media: []contactmodel.Resource{{ID: "m1", Kind: "logo", URI: "https://example.com/logo.png"}},
		}, nil, contactmodel.Passthrough{})
		src := cardOnlyTestContact(contactmodel.Card{
			Media: []contactmodel.Resource{
				{ID: "m2", Kind: "logo", URI: "https://example.com/logo.png"},
				{ID: "m3", Kind: "sound", URI: "https://example.com/sound.wav"},
				{ID: "m4", Kind: "photo", URI: "https://example.com/photo.jpg"},
			},
		}, nil, contactmodel.Passthrough{})

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		require.Len(t, dst.Card.Media, 2)
		assert.Equal(t, "https://example.com/logo.png", dst.Card.Media[0].URI)
		assert.Equal(t, "sound", dst.Card.Media[1].Kind)
	})

	t.Run("PassthroughVCard_addsAbsentDedupsSameReportsDifferentValue", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{}, nil, contactmodel.Passthrough{
			VCard: []contactmodel.JCardProp{
				{Name: "X-KEEP", Type: "text", Value: json.RawMessage(`"keep"`)},
				{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"silver"`)},
			},
		})
		src := cardOnlyTestContact(contactmodel.Card{}, nil, contactmodel.Passthrough{
			VCard: []contactmodel.JCardProp{
				{Name: "x-keep", Type: "text", Value: json.RawMessage(`"keep"`)},
				{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"gold"`)},
				{Name: "X-NEW", Type: "text", Value: json.RawMessage(`"new"`)},
			},
		})

		nc := MergeCardOnlyMembers(dst, src)

		require.Len(t, dst.Passthrough.VCard, 3)
		assert.Equal(t, "X-KEEP", dst.Passthrough.VCard[0].Name)
		assert.Equal(t, `"silver"`, string(dst.Passthrough.VCard[1].Value), "keeper value unchanged")
		assert.Equal(t, "X-NEW", dst.Passthrough.VCard[2].Name)
		assert.True(t, notCarriedHas(nc, "X-CLUB", "gold"), "conflicting vCard property value reported: %+v", nc)
	})

	t.Run("PassthroughJSContact_addsAbsentDedupsSameReportsDifferent", func(t *testing.T) {
		dst := cardOnlyTestContact(contactmodel.Card{}, nil, contactmodel.Passthrough{
			JSContact: map[string]json.RawMessage{
				"/same":  json.RawMessage(`{"a":1}`),
				"/clash": json.RawMessage(`"silver"`),
			},
		})
		src := cardOnlyTestContact(contactmodel.Card{}, nil, contactmodel.Passthrough{
			JSContact: map[string]json.RawMessage{
				"/same":  json.RawMessage(`{"a": 1}`),
				"/clash": json.RawMessage(`"gold"`),
				"/new":   json.RawMessage(`"new"`),
			},
		})

		nc := MergeCardOnlyMembers(dst, src)

		assert.JSONEq(t, `"silver"`, string(dst.Passthrough.JSContact["/clash"]))
		assert.JSONEq(t, `"new"`, string(dst.Passthrough.JSContact["/new"]))
		assert.True(t, notCarriedHas(nc, "jscontact", "gold"), "conflicting JSContact property reported: %+v", nc)
	})
}

func TestMergeCardOnlyMembers_ElementIDCollisionMovesMetadata(t *testing.T) {
	dst := cardOnlyTestContact(contactmodel.Card{
		PersonalInfo: []contactmodel.PersonalInfo{{ID: "same-id", Kind: "hobby", Value: "Chess"}},
	}, map[string]contactmodel.PersonalInfoMeta{
		"same-id": {Favorite: true, Notes: "keeper"},
	}, contactmodel.Passthrough{})
	src := cardOnlyTestContact(contactmodel.Card{
		PersonalInfo: []contactmodel.PersonalInfo{{ID: "same-id", Kind: "hobby", Value: "Go"}},
	}, map[string]contactmodel.PersonalInfoMeta{
		"same-id": {Sensitivity: models.RelationshipSensitivitySecret, Notes: "source"},
	}, contactmodel.Passthrough{})

	nc := MergeCardOnlyMembers(dst, src)

	assert.Empty(t, nc)
	require.Len(t, dst.Card.PersonalInfo, 2)
	assert.Equal(t, "same-id", dst.Card.PersonalInfo[0].ID)
	assert.Equal(t, "Chess", dst.Card.PersonalInfo[0].Value)
	assert.Equal(t, "Go", dst.Card.PersonalInfo[1].Value)
	newID := dst.Card.PersonalInfo[1].ID
	require.NotEmpty(t, newID)
	assert.NotEqual(t, "same-id", newID, "a colliding source ID must get a new element ID")
	assert.True(t, dst.CRM.PersonalInfoMeta["same-id"].Favorite, "keeper metadata stays on the keeper entry")
	assert.Equal(t, "keeper", dst.CRM.PersonalInfoMeta["same-id"].Notes)
	require.Contains(t, dst.CRM.PersonalInfoMeta, newID, "source metadata must move with the new ID")
	assert.Equal(t, models.RelationshipSensitivitySecret, dst.CRM.PersonalInfoMeta[newID].Sensitivity)
	assert.Equal(t, "source", dst.CRM.PersonalInfoMeta[newID].Notes)
}

func TestMergeCardOnlyMembers_OtherCardOnlyCollections(t *testing.T) {
	dst := cardOnlyTestContact(contactmodel.Card{
		Kind:     "individual",
		Language: "en",
		Calendars: []contactmodel.Resource{
			{ID: "c1", URI: "https://cal.example/ada"},
		},
		PreferredLanguages: []contactmodel.LanguagePref{{ID: "l1", Language: "en"}},
		Members:            []string{"urn:uuid:one"},
		Localizations:      map[string]json.RawMessage{"/name": json.RawMessage(`{"full":"Ada"}`)},
		RelatedTo: []contactmodel.Relation{
			{Target: "urn:uuid:bob", Relations: []string{"friend"}},
		},
	}, nil, contactmodel.Passthrough{})
	src := cardOnlyTestContact(contactmodel.Card{
		Kind:     "org",
		Language: "de",
		Calendars: []contactmodel.Resource{
			{ID: "c2", URI: "https://cal.example/ada"},
			{ID: "c3", URI: "https://cal.example/work"},
		},
		FreeBusyURLs:        []contactmodel.Resource{{ID: "fb1", URI: "https://cal.example/fb"}},
		SchedulingAddresses: []contactmodel.Resource{{ID: "sa1", URI: "mailto:ada@example.com"}},
		CryptoKeys:          []contactmodel.Resource{{ID: "k1", URI: "https://keys.example/ada"}},
		Directories:         []contactmodel.Resource{{ID: "d1", Kind: "directory", URI: "ldap://dir.example"}},
		ContactURIs:         []contactmodel.Resource{{ID: "cu1", URI: "https://ada.example/contact"}},
		PreferredLanguages: []contactmodel.LanguagePref{
			{ID: "l2", Language: "en"},
			{ID: "l3", Language: "de"},
		},
		RelatedTo: []contactmodel.Relation{
			{Target: "urn:uuid:bob", Relations: []string{"friend", "colleague"}},
			{Target: "urn:uuid:cy", Relations: []string{"sibling"}},
		},
		Members:       []string{"urn:uuid:one", "urn:uuid:two"},
		Localizations: map[string]json.RawMessage{"/name": json.RawMessage(`{"full":"Ada L."}`), "/title": json.RawMessage(`{"x":1}`)},
	}, nil, contactmodel.Passthrough{})

	nc := MergeCardOnlyMembers(dst, src)

	assert.Equal(t, "individual", dst.Card.Kind, "keeper scalar metadata not overwritten")
	assert.Equal(t, "en", dst.Card.Language)
	assert.True(t, notCarriedHas(nc, "language", "de"), "conflicting scalar card metadata reported: %+v", nc)
	require.Len(t, dst.Card.Calendars, 2)
	assert.Equal(t, "c3", dst.Card.Calendars[1].ID)
	assert.Len(t, dst.Card.FreeBusyURLs, 1)
	assert.Len(t, dst.Card.SchedulingAddresses, 1)
	assert.Len(t, dst.Card.CryptoKeys, 1)
	assert.Len(t, dst.Card.Directories, 1)
	assert.Len(t, dst.Card.ContactURIs, 1)
	assert.Len(t, dst.Card.PreferredLanguages, 2)
	assert.Equal(t, []string{"urn:uuid:one", "urn:uuid:two"}, dst.Card.Members)
	require.Len(t, dst.Card.RelatedTo, 2)
	assert.Equal(t, []string{"friend", "colleague"}, dst.Card.RelatedTo[0].Relations)
	assert.Equal(t, "urn:uuid:cy", dst.Card.RelatedTo[1].Target)
	assert.JSONEq(t, `{"full":"Ada"}`, string(dst.Card.Localizations["/name"]))
	assert.JSONEq(t, `{"x":1}`, string(dst.Card.Localizations["/title"]))
	assert.True(t, notCarriedHas(nc, "localizations", "Ada L."), "conflicting localization reported: %+v", nc)
}

// Guard: new contactmodel.Card members must be classified as either handled by
// existing flat/online-service merge paths or by MergeCardOnlyMembers.
func TestMergeCardOnlyMembers_CoversEveryCardMember(t *testing.T) {
	handledElsewhere := map[string]bool{
		"UID": true, "Name": true, "Nicknames": true, "Organizations": true,
		"Titles": true, "Emails": true, "Phones": true, "ImppAddresses": true,
		"SocialProfiles": true, "OtherOnlineServices": true, "Addresses": true,
		"Links": true,
	}
	handledByCardOnlyMerge := map[string]bool{
		"Kind": true, "Language": true, "ProdID": true, "Created": true, "Updated": true,
		"Anniversaries": true, "SpeakToAs": true, "PersonalInfo": true, "Notes": true,
		"Keywords": true, "Media": true, "Calendars": true, "FreeBusyURLs": true,
		"SchedulingAddresses": true, "CryptoKeys": true, "Directories": true,
		"ContactURIs": true, "PreferredLanguages": true, "RelatedTo": true,
		"Members": true, "Localizations": true,
	}

	cardType := reflect.TypeOf(contactmodel.Card{})
	seen := map[string]bool{}
	for i := 0; i < cardType.NumField(); i++ {
		name := cardType.Field(i).Name
		seen[name] = true
		if handledElsewhere[name] {
			continue
		}
		if !handledByCardOnlyMerge[name] {
			t.Errorf("contactmodel.Card.%s is a new member the Card-only merge does not handle; add a rule and a table case", name)
		}
	}
	for name := range handledByCardOnlyMerge {
		if !seen[name] {
			t.Errorf("handledByCardOnlyMerge lists %q, which no longer exists on contactmodel.Card", name)
		}
	}
}

func TestMergeCardOnlyMembers_NilAndEmptyInputs(t *testing.T) {
	assert.Nil(t, MergeCardOnlyMembers(nil, &models.Contact{}))
	assert.Nil(t, MergeCardOnlyMembers(&models.Contact{}, nil))

	dst := cardOnlyTestContact(contactmodel.Card{}, nil, contactmodel.Passthrough{})
	src := cardOnlyTestContact(contactmodel.Card{
		PersonalInfo: []contactmodel.PersonalInfo{{Kind: "", Value: ""}},
		Notes:        []contactmodel.Note{{Note: "   "}},
		Keywords:     []string{"   "},
		Anniversaries: []contactmodel.Anniversary{
			{Kind: "birth", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(1990, 1, 1)}},
			{Kind: "wedding", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2015, 1, 1)}},
		},
		Media:              []contactmodel.Resource{{Kind: "logo", URI: "  "}, {Kind: "photo", URI: "https://example.com/p.jpg"}},
		PreferredLanguages: []contactmodel.LanguagePref{{ID: "l0", Language: "  "}},
		RelatedTo:          []contactmodel.Relation{{Target: "  ", Relations: []string{"friend"}}},
		Members:            []string{"  "},
	}, nil, contactmodel.Passthrough{
		VCard: []contactmodel.JCardProp{{Name: "  ", Type: "text", Value: json.RawMessage(`"x"`)}},
	})

	nc := MergeCardOnlyMembers(dst, src)

	assert.Empty(t, nc)
	assert.Empty(t, dst.Card.PersonalInfo)
	assert.Empty(t, dst.Card.Notes)
	assert.Empty(t, dst.Card.Keywords)
	assert.Empty(t, dst.Card.Anniversaries)
	assert.Empty(t, dst.Card.Media)
	assert.Empty(t, dst.Card.PreferredLanguages)
	assert.Empty(t, dst.Card.RelatedTo)
	assert.Empty(t, dst.Card.Members)
	assert.Empty(t, dst.Passthrough.VCard)
}

func TestMergeCardOnlyMembers_PersonalInfoKeeperGetsIDForStricterSecret(t *testing.T) {
	dst := cardOnlyTestContact(contactmodel.Card{
		PersonalInfo: []contactmodel.PersonalInfo{{Kind: "hobby", Value: "Chess"}},
	}, nil, contactmodel.Passthrough{})
	src := cardOnlyTestContact(contactmodel.Card{
		PersonalInfo: []contactmodel.PersonalInfo{{ID: "src-pi", Kind: "hobby", Value: "chess"}},
	}, map[string]contactmodel.PersonalInfoMeta{
		"src-pi": {Sensitivity: models.RelationshipSensitivitySecret, Notes: "source"},
	}, contactmodel.Passthrough{})

	nc := MergeCardOnlyMembers(dst, src)

	assert.Empty(t, nc)
	require.Len(t, dst.Card.PersonalInfo, 1)
	id := dst.Card.PersonalInfo[0].ID
	require.NotEmpty(t, id, "keeper entry needs an ID to hold metadata")
	meta := dst.CRM.PersonalInfoMeta[id]
	assert.Equal(t, models.RelationshipSensitivitySecret, meta.Sensitivity)
	assert.Empty(t, meta.Notes, "only the stricter sensitivity moves from the source entry")
}

func TestMergeCardOnlyMembers_ElementIDCollisionsAcrossCollections(t *testing.T) {
	dst := cardOnlyTestContact(contactmodel.Card{
		Notes:         []contactmodel.Note{{ID: "dup", Note: "old"}},
		Anniversaries: []contactmodel.Anniversary{{ID: "dup", Kind: "death", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2020, 1, 2)}}},
		Media:         []contactmodel.Resource{{ID: "dup", Kind: "logo", URI: "https://example.com/old.png"}},
		Calendars:     []contactmodel.Resource{{ID: "dup", URI: "https://cal.example/old", Label: "old"}},
		PreferredLanguages: []contactmodel.LanguagePref{
			{ID: "dup", Language: "en"},
		},
	}, nil, contactmodel.Passthrough{})
	src := cardOnlyTestContact(contactmodel.Card{
		Notes:         []contactmodel.Note{{ID: "dup", Note: "new"}},
		Anniversaries: []contactmodel.Anniversary{{ID: "dup", Kind: "other", Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2021, 2, 3)}}},
		Media:         []contactmodel.Resource{{ID: "dup", Kind: "sound", URI: "https://example.com/new.wav"}},
		Calendars: []contactmodel.Resource{
			{ID: "dup", URI: "https://cal.example/new", Label: "new"},
			{ID: "dup", URI: "https://cal.example/old", Label: "different label"},
		},
		PreferredLanguages: []contactmodel.LanguagePref{
			{ID: "dup", Language: "de", Pref: cardOnlyIntPtr(2)},
			{ID: "dup", Language: "en", Pref: cardOnlyIntPtr(9)},
		},
	}, nil, contactmodel.Passthrough{})

	nc := MergeCardOnlyMembers(dst, src)

	require.Len(t, dst.Card.Notes, 2)
	assert.NotEqual(t, "dup", dst.Card.Notes[1].ID)
	require.Len(t, dst.Card.Anniversaries, 2)
	assert.NotEqual(t, "dup", dst.Card.Anniversaries[1].ID)
	require.Len(t, dst.Card.Media, 2)
	assert.NotEqual(t, "dup", dst.Card.Media[1].ID)
	require.Len(t, dst.Card.Calendars, 2)
	assert.NotEqual(t, "dup", dst.Card.Calendars[1].ID)
	require.Len(t, dst.Card.PreferredLanguages, 2)
	assert.NotEqual(t, "dup", dst.Card.PreferredLanguages[1].ID)
	assert.True(t, notCarriedHas(nc, "calendars", "https://cal.example/old"), "same-identity resource conflict reported: %+v", nc)
	assert.True(t, notCarriedHas(nc, "preferred_languages", "en"), "same-language preference conflict reported: %+v", nc)
}

func cardOnlyIntPtr(v int) *int { return &v }

func TestMergeCardOnlyMembers_SpeakToAsDifferencesAndProdID(t *testing.T) {
	dst := cardOnlyTestContact(contactmodel.Card{
		SpeakToAs: &contactmodel.SpeakToAs{
			Pronouns:           []contactmodel.Pronouns{{Pronouns: "they/them", Contexts: []string{"private"}}, {Pronouns: "they"}},
			GrammaticalGenders: []contactmodel.GrammaticalGender{{Value: "feminine", Language: "de"}},
		},
		ProdID: "-//keeper//EN",
	}, nil, contactmodel.Passthrough{})
	src := cardOnlyTestContact(contactmodel.Card{
		SpeakToAs: &contactmodel.SpeakToAs{
			Pronouns:           []contactmodel.Pronouns{{Pronouns: "they/them", Contexts: []string{"work"}}, {Pronouns: "she/her"}},
			GrammaticalGenders: []contactmodel.GrammaticalGender{{Value: "masculine", Language: "de"}, {Value: "neuter"}},
		},
		ProdID: "-//source//EN",
	}, nil, contactmodel.Passthrough{})

	nc := MergeCardOnlyMembers(dst, src)

	assert.True(t, notCarriedHas(nc, "pronouns", "they/them"), "context/length difference reported")
	assert.True(t, notCarriedHas(nc, "grammatical_gender", "masculine (de)"), "grammatical gender difference reported: %+v", nc)
	assert.True(t, notCarriedHas(nc, "prod_id", "-//source//EN"), "ProdID conflict reported: %+v", nc)
	assert.Equal(t, "-//keeper//EN", dst.Card.ProdID)
}

func TestCardOnlyMergeHelpers_EdgeCases(t *testing.T) {
	ts := "2020-01-02T00:00:00Z"
	assert.True(t, anniversaryDatesEqual(
		contactmodel.AnniversaryDate{Timestamp: &ts},
		contactmodel.AnniversaryDate{Timestamp: &ts},
	))
	assert.False(t, anniversaryDatesEqual(
		contactmodel.AnniversaryDate{Timestamp: &ts},
		contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2020, 1, 2)},
	))
	assert.True(t, anniversaryDatesEqual(contactmodel.AnniversaryDate{}, contactmodel.AnniversaryDate{}))
	assert.False(t, anniversaryDatesEqual(
		contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2020, 1, 2)},
		contactmodel.AnniversaryDate{},
	))
	assert.Nil(t, cloneSpeakToAs(nil))
	assert.Equal(t, "", formatSpeakToAs(nil))
	assert.Equal(t, "chess", formatPersonalInfo(contactmodel.PersonalInfo{Value: "chess"}))
	assert.Equal(t, "", formatPartialDate(nil))
	assert.Equal(t, "death 2020-01-02T00:00:00Z", formatAnniversary(contactmodel.Anniversary{
		Kind: "death", Date: contactmodel.AnniversaryDate{Timestamp: &ts},
	}))
	assert.Equal(t, "death", formatAnniversary(contactmodel.Anniversary{Kind: "death"}))
	assert.Nil(t, cloneRawMessage(nil))
	assert.True(t, jsonRawEqual(nil, nil))
	assert.False(t, jsonRawEqual(json.RawMessage(`"a"`), nil))
	assert.True(t, jsonRawEqual(json.RawMessage(`"a"`), json.RawMessage(`"a"`)))
	assert.True(t, jsonRawEqual(json.RawMessage(`{"a":1}`), json.RawMessage(`{"a": 1}`)))
	assert.False(t, jsonRawEqual(json.RawMessage(`{`), json.RawMessage(`}`)), "invalid JSON falls back to byte compare")
	assert.True(t, jsonRawEqual(json.RawMessage(`{`), json.RawMessage(`{`)))
	assert.Equal(t, "", displayRawJSON(nil))
	assert.Equal(t, "text", displayRawJSON(json.RawMessage(`"text"`)))
	assert.Equal(t, `{`, displayRawJSON(json.RawMessage(`{`)), "invalid raw JSON is shown verbatim")
	var res cardOnlyMergeResult
	res.add("x", "")
	assert.Empty(t, res.Added)
}

func vcardPropValues(c *models.Contact, name string) []string {
	var out []string
	for _, p := range c.Passthrough.VCard {
		if strings.EqualFold(p.Name, name) {
			var v string
			_ = json.Unmarshal(p.Value, &v)
			out = append(out, v)
		}
	}
	return out
}

// A vCard may repeat a property. Merging into a contact that has none of them
// must keep every instance (#4374).
func TestMergeImportedContact_RepeatedVCardPropertyKeepsEveryInstance(t *testing.T) {
	db := dbtest.New(t)
	vcf := "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Ann Lee\r\nN:Lee;Ann;;;\r\nX-CLUB:chess\r\nX-CLUB:golf\r\nEND:VCARD\r\n"
	parsed, _, _, err := ParseVCF(strings.NewReader(vcf), db, 1)
	require.NoError(t, err)
	incoming := parsed[0].Contact
	require.Equal(t, []string{"chess", "golf"}, vcardPropValues(incoming, "X-CLUB"), "the parser keeps both")

	existing := &models.Contact{Firstname: "Ann", Lastname: "Lee"}
	notCarried := MergeImportedContact(existing, incoming)
	assert.Equal(t, []string{"chess", "golf"}, vcardPropValues(existing, "X-CLUB"))
	assert.Empty(t, notCarried, "the existing contact held no conflicting value")
}

func TestMergeCardOnlyMembers_RepeatedVCardProperty(t *testing.T) {
	prop := func(name, value string, params map[string]any) contactmodel.JCardProp {
		return contactmodel.JCardProp{Name: name, Params: params, Type: "text", Value: json.RawMessage(`"` + value + `"`)}
	}
	contact := func(props ...contactmodel.JCardProp) *models.Contact {
		return cardOnlyTestContact(contactmodel.Card{}, nil, contactmodel.Passthrough{VCard: props})
	}

	t.Run("identical_on_both_is_not_a_conflict", func(t *testing.T) {
		dst := contact(prop("X-CLUB", "chess", nil), prop("X-CLUB", "golf", nil))
		src := contact(prop("x-club", "chess", nil), prop("X-CLUB", "golf", nil))

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		assert.Equal(t, []string{"chess", "golf"}, vcardPropValues(dst, "X-CLUB"))
	})

	t.Run("conflict_with_the_kept_value_is_reported", func(t *testing.T) {
		dst := contact(prop("X-CLUB", "chess", nil))
		src := contact(prop("X-CLUB", "golf", nil))

		nc := MergeCardOnlyMembers(dst, src)

		assert.Equal(t, []string{"chess"}, vcardPropValues(dst, "X-CLUB"))
		require.Len(t, nc, 1)
		assert.True(t, notCarriedHas(nc, "passthrough.vcard.X-CLUB", "golf"))
	})

	t.Run("same_value_with_different_params_is_kept_twice", func(t *testing.T) {
		dst := contact()
		src := contact(
			prop("X-ABLabel", "Home", map[string]any{"group": "item1"}),
			prop("X-ABLabel", "Home", map[string]any{"group": "item2"}),
		)

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		require.Len(t, dst.Passthrough.VCard, 2)
		assert.Equal(t, "item1", dst.Passthrough.VCard[0].Params["group"])
		assert.Equal(t, "item2", dst.Passthrough.VCard[1].Params["group"])
	})

	t.Run("exact_repeat_in_the_source_is_added_once", func(t *testing.T) {
		dst := contact()
		src := contact(prop("X-CLUB", "chess", nil), prop("x-club", "chess", map[string]any{}))

		nc := MergeCardOnlyMembers(dst, src)

		assert.Empty(t, nc)
		assert.Equal(t, []string{"chess"}, vcardPropValues(dst, "X-CLUB"))
	})

	// #4455: parameters are part of the property, so a difference in them is a
	// conflict to report, not a duplicate to drop silently.
	for _, tc := range []struct {
		name                 string
		dstParams, srcParams map[string]any
	}{
		{"different_params", map[string]any{"type": "alpha"}, map[string]any{"type": "beta"}},
		{"params_only_on_the_source", nil, map[string]any{"type": "beta"}},
		{"group_and_params_both_differ",
			map[string]any{"group": "item1", "type": "alpha"}, map[string]any{"group": "item2", "type": "beta"}},
	} {
		t.Run("same_value_"+tc.name+"_is_reported", func(t *testing.T) {
			dst := contact(prop("X-FOO", "bar", tc.dstParams))
			src := contact(prop("X-FOO", "bar", tc.srcParams))

			nc := MergeCardOnlyMembers(dst, src)

			require.Len(t, dst.Passthrough.VCard, 1, "the kept property is not joined by the source's")
			assert.Equal(t, tc.dstParams, dst.Passthrough.VCard[0].Params)
			require.Len(t, nc, 1)
			assert.Equal(t, "passthrough.vcard.X-FOO", nc[0].Field)
			assert.Contains(t, nc[0].Value, "bar")
			assert.Contains(t, nc[0].Value, "beta", "the parameters are the only difference, so they are shown")
		})
	}

	t.Run("same_value_params_only_on_the_kept_property_is_reported", func(t *testing.T) {
		dst := contact(prop("X-FOO", "bar", map[string]any{"type": "alpha"}))
		src := contact(prop("X-FOO", "bar", nil))

		nc := MergeCardOnlyMembers(dst, src)

		require.Len(t, dst.Passthrough.VCard, 1)
		require.Len(t, nc, 1)
		assert.True(t, notCarriedHas(nc, "passthrough.vcard.X-FOO", "bar"))
	})

	// The "item1."/"item2." group prefix only has meaning inside one file.
	for _, tc := range []struct {
		name                 string
		dstParams, srcParams map[string]any
	}{
		{"different_group", map[string]any{"group": "item1"}, map[string]any{"group": "item2"}},
		{"group_only_on_the_source", nil, map[string]any{"group": "item2"}},
		{"group_only_on_the_kept_property", map[string]any{"group": "item1"}, map[string]any{}},
		{"different_group_same_params",
			map[string]any{"group": "item1", "type": "alpha"}, map[string]any{"group": "item2", "type": "alpha"}},
		{"exact_duplicate", map[string]any{"type": "alpha"}, map[string]any{"type": "alpha"}},
	} {
		t.Run("same_value_"+tc.name+"_is_not_a_conflict", func(t *testing.T) {
			dst := contact(prop("X-FOO", "bar", tc.dstParams))
			src := contact(prop("x-foo", "bar", tc.srcParams))

			nc := MergeCardOnlyMembers(dst, src)

			assert.Empty(t, nc)
			require.Len(t, dst.Passthrough.VCard, 1)
			assert.Equal(t, tc.dstParams, dst.Passthrough.VCard[0].Params)
		})
	}
}
