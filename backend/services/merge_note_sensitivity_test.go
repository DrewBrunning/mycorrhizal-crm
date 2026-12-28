package services

import (
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// #4373: merging a source entry marked private or secret carries it, with its
// tier, but must not copy its value into a note, which has no tier of its own.
func TestImportMerge_BundleImportKeepsProtectedEntriesOutOfTheNote(t *testing.T) {
	db := dbtest.New(t)
	u := models.User{Username: "u", Email: "u@example.com", Password: "x"}
	require.NoError(t, db.Create(&u).Error)
	existing := models.Contact{UserID: u.ID, Firstname: "Ann"}
	require.NoError(t, db.Create(&existing).Error)

	address := func(street, sensitivity string) contactmodel.Address {
		return contactmodel.Address{
			Components:  []contactmodel.AddressComponent{{Kind: "name", Value: street}},
			Sensitivity: sensitivity,
		}
	}
	ref := bundleContactRef("src-ann")
	plan := &ImportSourcePlan{System: "mycorrhizal", Contacts: []MappedContact{{
		Ref: ref,
		Record: &contactmodel.Record{
			UID: "src-ann",
			Card: contactmodel.Card{
				Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ann"}}},
				PersonalInfo: []contactmodel.PersonalInfo{
					{ID: "p1", Kind: "hobby", Value: "zebrasecret"},
					{ID: "p2", Kind: "hobby", Value: "zebraprivate"},
					{ID: "p3", Kind: "hobby", Value: "gardening"},
					{ID: "p4", Kind: "hobby", Value: "chess"},
					// The same entry again with a stricter tier: the one
					// carried entry ends up secret.
					{ID: "p5", Kind: "hobby", Value: "zebralater"},
					{ID: "p6", Kind: "hobby", Value: "zebralater"},
				},
				Addresses: []contactmodel.Address{
					address("Zebraprivate Lane", "private"),
					address("Zebrasecret Road", "secret"),
					address("Open Street", "normal"),
					address("Plain Avenue", ""),
				},
			},
			Envelope: contactmodel.CRMEnvelope{PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{
				"p1": {Sensitivity: "secret"},
				"p2": {Sensitivity: "private"},
				"p3": {Sensitivity: "normal"},
				"p6": {Sensitivity: "secret"},
			}},
		},
	}}}
	report, _, err := ExecuteSourceImportWithActions(t.Context(), db, u.ID, plan, map[string]SourceContactAction{
		ref.ExternalID: {Action: SourceActionMerge, MergeTargetUID: existing.VCardUID},
	}, nil)
	require.NoError(t, err)
	require.Equal(t, 1, report.ContactsUpdated)

	var merged models.Contact
	require.NoError(t, db.First(&merged, existing.ID).Error)
	tiers := map[string]string{}
	for _, pi := range merged.Card.PersonalInfo {
		tiers[pi.Value] = merged.CRM.PersonalInfoMeta[pi.ID].NormalizedSensitivity()
	}
	require.Equal(t, map[string]string{
		"zebrasecret": "secret", "zebraprivate": "private", "gardening": "normal", "chess": "normal", "zebralater": "secret",
	}, tiers, "the entries are carried with their tier")
	streets := map[string]string{}
	for _, a := range merged.Addresses {
		streets[a.Street] = a.Sensitivity
	}
	require.Len(t, streets, 4)
	require.Equal(t, "private", streets["Zebraprivate Lane"])
	require.Equal(t, "secret", streets["Zebrasecret Road"])

	var notes []models.Note
	require.NoError(t, db.Find(&notes).Error)
	require.Len(t, notes, 1)
	content := notes[0].Content
	assert.NotContains(t, content, "zebra")
	assert.NotContains(t, content, "Zebra")
	assert.Contains(t, content, "- Personal info: added hobby: gardening, hobby: chess\n")
	assert.Contains(t, content, "- Personal info: added 3 not shown (private or secret)")
	assert.Contains(t, content, "Open Street")
	assert.Contains(t, content, "Plain Avenue")
	assert.Contains(t, content, "- Addresses: added 2 not shown (private or secret)")
}

// #4373: a conflict whose definition cannot be loaded for this user is treated
// as secret, so the merge note fails closed.
func TestComputeFieldValueConflicts_MissingDefinitionCountsAsSecret(t *testing.T) {
	db, userID := newMergeDB(t)
	keeper := makeMergeContact(t, db, userID, "Keeper")
	loser := makeMergeContact(t, db, userID, "Loser")
	def := makeFieldDef(t, db, userID, "door", "Door code")
	for uid, v := range map[string]string{keeper.VCardUID: `"zebrakeep"`, loser.VCardUID: `"zebralose"`} {
		require.NoError(t, db.Create(&models.FieldValue{
			FieldDefinitionID: def.ID, UserID: userID, EntityID: uid, Value: []byte(v),
		}).Error)
	}
	other := models.User{Username: "other", Email: "other@example.com", Password: "x"}
	require.NoError(t, db.Create(&other).Error)
	require.NoError(t, db.Exec("UPDATE field_definitions SET user_id = ? WHERE id = ?", other.ID, def.ID).Error)

	conflicts, err := ComputeFieldValueConflicts(db, userID, keeper.VCardUID, loser.VCardUID)
	require.NoError(t, err)
	require.Len(t, conflicts, 1)
	assert.Equal(t, models.RelationshipSensitivitySecret, conflicts[0].Sensitivity)

	content := BuildContactMergeNoteContent(loser,
		&models.ContactMergeResolution{FieldValueConflicts: conflicts},
		map[string]string{def.ID: `"zebrakeep"`}, models.ContactMergeAssociationCounts{}, 0)
	assert.NotContains(t, content, "zebra")
}
