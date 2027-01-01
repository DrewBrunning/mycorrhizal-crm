package services

import (
	"encoding/json"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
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
		map[string]string{def.ID: `"zebrakeep"`}, models.ContactMergeAssociationCounts{}, 0, PassthroughRedaction{})
	assert.NotContains(t, content, "zebra")
}

// vcardTextProp is one text property as an importer leaves it in passthrough.
func vcardTextProp(name, value string) contactmodel.JCardProp {
	return contactmodel.JCardProp{Name: name, Type: "text", Value: json.RawMessage(`"` + value + `"`)}
}

// singleNote returns the only note's content.
func singleNote(t *testing.T, db *gorm.DB) string {
	t.Helper()
	var notes []models.Note
	require.NoError(t, db.Find(&notes).Error)
	require.Len(t, notes, 1)
	return notes[0].Content
}

func noteIndexHits(t *testing.T, db *gorm.DB, term string) int64 {
	t.Helper()
	var hits int64
	require.NoError(t, db.Raw("SELECT count(*) FROM notes_fts WHERE notes_fts MATCH ?", term).Scan(&hits).Error)
	return hits
}

// #4410: a passthrough property that belongs to a private or secret custom
// field is as sensitive as the field, so the import note names it and leaves
// its value out, whether it was added or not carried over.
func TestCreateMergeNote_HidesSensitivePassthroughProperties(t *testing.T) {
	const added, conflicting = "zebraadded", "zebraconflict"
	for _, tc := range []struct {
		name, tier      string
		retired, hidden bool
	}{
		{"private", "private", false, true},
		{"secret", "secret", false, true},
		{"retired secret", "secret", true, true},
		{"normal control", "normal", false, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db, userID := newMergeDB(t)
			for _, name := range []string{"X-ADDED", "X-KEPT"} {
				def := models.FieldDefinition{
					UserID: userID, Label: name, Key: "f_" + name[2:], Target: models.FieldDefinitionTargetContact,
					Type: models.FieldTypeText, Projection: "vcard:" + name, Sensitivity: tc.tier,
				}
				require.NoError(t, db.Create(&def).Error)
				if tc.retired {
					require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).
						Update("retired_at", time.Date(2026, 1, 2, 3, 4, 5, 0, time.UTC)).Error)
				}
			}
			existing := makeMergeContact(t, db, userID, "Ann")
			existing.Passthrough.VCard = []contactmodel.JCardProp{vcardTextProp("x-kept", "zebrakept"), vcardTextProp("x-club", "chess")}
			// Parsed names are lower-case; projections are written upper-case.
			incoming := &models.Contact{Firstname: "Ann", Passthrough: contactmodel.Passthrough{VCard: []contactmodel.JCardProp{
				vcardTextProp("x-added", added), vcardTextProp("x-kept", conflicting),
				vcardTextProp("x-club", "golf"), vcardTextProp("x-town", "springfield"),
			}}}

			require.NoError(t, CreateMergeNote(db, userID, existing.ID, existing, incoming, "VCF"))

			content := singleNote(t, db)
			assert.Contains(t, content, "X-TOWN: springfield", "a property no field owns is still listed")
			assert.Contains(t, content, "passthrough.vcard.X-CLUB")
			assert.Contains(t, content, "golf")
			assert.Contains(t, content, "passthrough.vcard.X-KEPT", "the property that was not carried is still named")
			if !tc.hidden {
				assert.Contains(t, content, added)
				assert.Contains(t, content, conflicting)
				assert.Equal(t, int64(1), noteIndexHits(t, db, added), "the index lookup itself works")
				return
			}
			assert.NotContains(t, content, "zebra")
			assert.Contains(t, content, "- vCard properties: added 1 not shown (private or secret)")
			assert.Contains(t, content, "(value not shown: "+tc.tier+" field)")
			for _, term := range []string{added, conflicting} {
				assert.Zero(t, noteIndexHits(t, db, term), "%q is in the plaintext notes index", term)
			}
		})
	}
}

// #4410: a property's parameters are part of its line in the note, so the owning
// field must be found whether or not the property has any.
func TestCreateMergeNote_HidesSensitivePassthroughPropertiesWithParameters(t *testing.T) {
	db, userID := newMergeDB(t)
	for _, name := range []string{"X-ADDED", "X-KEPT"} {
		require.NoError(t, db.Create(&models.FieldDefinition{
			UserID: userID, Label: name, Key: "f_" + name[2:], Target: models.FieldDefinitionTargetContact,
			Type: models.FieldTypeText, Projection: "vcard:" + name, Sensitivity: "secret",
		}).Error)
	}
	withType := func(name, value string) contactmodel.JCardProp {
		prop := vcardTextProp(name, value)
		prop.Params = map[string]any{"type": "home"}
		return prop
	}
	existing := makeMergeContact(t, db, userID, "Ann")
	existing.Passthrough.VCard = []contactmodel.JCardProp{vcardTextProp("x-kept", "zebrakept")}
	incoming := &models.Contact{Firstname: "Ann", Passthrough: contactmodel.Passthrough{VCard: []contactmodel.JCardProp{
		withType("x-added", "zebraadded"), withType("x-kept", "zebraconflict"), withType("x-town", "springfield"),
	}}}

	require.NoError(t, CreateMergeNote(db, userID, existing.ID, existing, incoming, "VCF"))

	content := singleNote(t, db)
	assert.NotContains(t, content, "zebra")
	assert.Contains(t, content, "added 1 not shown (private or secret)")
	assert.Contains(t, content, "passthrough.vcard.X-KEPT=(value not shown: secret field)")
	assert.Contains(t, content, "X-TOWN;TYPE=home: springfield", "a property no field owns is still listed")
	for _, term := range []string{"zebraadded", "zebraconflict"} {
		assert.Zero(t, noteIndexHits(t, db, term), "%q is in the plaintext notes index", term)
	}
}

// #4410: when the definitions cannot be read there is no telling which
// property is protected, so no passthrough value is written.
func TestCreateMergeNote_HidesAllPassthroughValuesWhenDefinitionsCannotBeLoaded(t *testing.T) {
	db, userID := newMergeDB(t)
	existing := makeMergeContact(t, db, userID, "Ann")
	existing.Passthrough.VCard = []contactmodel.JCardProp{vcardTextProp("x-kept", "zebrakept")}
	incoming := &models.Contact{Firstname: "Ann", JobTitle: "Engineer", Passthrough: contactmodel.Passthrough{VCard: []contactmodel.JCardProp{
		vcardTextProp("x-added", "zebraadded"), vcardTextProp("x-kept", "zebraconflict"),
	}}}
	dbtest.HideTable(t, db, "field_definitions")

	require.NoError(t, CreateMergeNote(db, userID, existing.ID, existing, incoming, "VCF"))

	content := singleNote(t, db)
	assert.NotContains(t, content, "zebra")
	assert.Contains(t, content, "Engineer", "the rest of the note is still written")
	assert.Contains(t, content, "vCard properties: added 1 not shown")
	assert.Contains(t, content, "passthrough.vcard.X-KEPT")
}

// #4410: JSContact passthrough has no field to take a tier from, so its values
// are never written.
func TestCreateMergeNote_NeverWritesJSContactPassthroughValues(t *testing.T) {
	db, userID := newMergeDB(t)
	existing := makeMergeContact(t, db, userID, "Ann")
	existing.Passthrough.JSContact = map[string]json.RawMessage{"/example.com:kept": json.RawMessage(`"zebrakept"`)}
	incoming := &models.Contact{Firstname: "Ann", Passthrough: contactmodel.Passthrough{JSContact: map[string]json.RawMessage{
		"/example.com:added": json.RawMessage(`{"code":"zebraadded"}`),
		"/example.com:kept":  json.RawMessage(`"zebraconflict"`),
	}}}

	require.NoError(t, CreateMergeNote(db, userID, existing.ID, existing, incoming, "VCF"))

	content := singleNote(t, db)
	assert.NotContains(t, content, "zebra")
	assert.Contains(t, content, "JSContact properties: added", "the addition is still recorded")
	assert.Contains(t, content, "passthrough.jscontact.example.com:kept")
	for _, term := range []string{"zebraadded", "zebraconflict"} {
		assert.Zero(t, noteIndexHits(t, db, term), term)
	}
}

// #4410: the wizard may send a property to a field that does not project it;
// the note must follow that choice too.
func TestConfirmVCF_UpdateNoteHidesPropertyMappedToSensitiveField(t *testing.T) {
	for _, tc := range []struct {
		name, projection string
		wizard           bool
		existingValue    string
	}{
		{"projection match, added", "vcard:X-DOOR", false, ""},
		{"wizard mapping, added", "internal-only", true, ""},
		{"wizard mapping, conflicting", "internal-only", true, "zebraold"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db := dbtest.New(t)
			user := createImportFieldMapTestUser(t, db)
			def := models.FieldDefinition{
				UserID: user.ID, Label: "Door code", Key: "door", Target: models.FieldDefinitionTargetContact,
				Type: models.FieldTypeText, Projection: tc.projection, Sensitivity: "secret",
			}
			require.NoError(t, db.Create(&def).Error)
			existing := models.Contact{UserID: user.ID, Firstname: "Casey", Lastname: "Mapper", Email: "casey@example.com"}
			if tc.existingValue != "" {
				existing.Passthrough.VCard = []contactmodel.JCardProp{vcardTextProp("x-door", tc.existingValue)}
			}
			require.NoError(t, db.Create(&existing).Error)
			var mappings []models.ImportFieldMapping
			if tc.wizard {
				mappings = append(mappings, models.ImportFieldMapping{PropertyName: "x-door", Action: "map", FieldDefinitionID: def.ID})
			}

			confirmFieldMapUpdate(t, db, user.ID, fieldMapVCard("X-DOOR:zebrafish", "X-TOWN:springfield"), mappings...)

			var fv models.FieldValue
			require.NoError(t, db.Where("field_definition_id = ?", def.ID).First(&fv).Error)
			require.JSONEq(t, `"zebrafish"`, string(fv.Value), "the property was mapped to the field")

			content := singleNote(t, db)
			assert.Contains(t, content, "X-TOWN: springfield")
			assert.NotContains(t, content, "zebra")
			if tc.existingValue == "" {
				assert.Contains(t, content, "- vCard properties: added 1 not shown (private or secret)")
			}
			assert.Zero(t, noteIndexHits(t, db, "zebrafish"))
		})
	}
}
