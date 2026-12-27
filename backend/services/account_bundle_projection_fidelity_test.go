package services

import (
	"encoding/json"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func seedProjectedContactFixture(t *testing.T, db *gorm.DB, user models.User) (models.Contact, models.Contact, models.FieldDefinition) {
	t.Helper()
	contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&contact).Error)
	other := models.Contact{UserID: user.ID, Firstname: "Bob", Lastname: "Builder"}
	require.NoError(t, db.Create(&other).Error)

	require.NoError(t, db.Create(&models.RelationshipEdge{
		UserID: user.ID, SourceID: contact.VCardUID, TargetID: other.VCardUID,
		Type: "friend_of", Source: models.RelationshipSourceUserConfirmed, Confidence: 1,
		Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal,
	}).Error)
	tag := models.Tag{UserID: user.ID, Name: "vip"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: contact.VCardUID}).Error)
	require.NoError(t, db.Create(&models.Preference{
		UserID: user.ID, EntityID: contact.VCardUID, Category: models.PreferenceCategoryHobby,
		Value: "Chess", Sensitivity: models.RelationshipSensitivityNormal,
	}).Error)
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club_" + contact.VCardUID, Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeText, Projection: "vcard:X-CLUB", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"gold"`),
	}).Error)
	return contact, other, def
}

func findBundleContact(t *testing.T, b *models.AccountBundle, uid string) models.AccountBundleContact {
	t.Helper()
	for _, c := range b.Plan.Contacts {
		if c.UID == uid {
			return c
		}
	}
	t.Fatalf("contact %s not found in bundle", uid)
	return models.AccountBundleContact{}
}

func TestAccountBundleExport_ContactCardCarriesNoReadTimeProjections(t *testing.T) {
	db := dbtest.New(t)
	owner := bundleTestUser(t, db, "bundle-projection-owner")
	contact, _, _ := seedProjectedContactFixture(t, db, owner)

	bundle, _, err := BuildAccountBundle(db, owner.ID, "")
	require.NoError(t, err)

	bc := findBundleContact(t, bundle, contact.VCardUID)
	assert.Empty(t, bc.Card.RelatedTo, "relatedTo is a read-time projection, not stored card data")
	assert.Empty(t, bc.Card.Keywords, "tag projection must not be baked into the exported card")
	assert.Empty(t, bc.Card.PersonalInfo, "hobby preference projection must not be baked into the exported card")
	assert.Empty(t, bc.Passthrough.VCard, "custom-field projection must not be baked into the exported passthrough")

	require.Len(t, bundle.Plan.Relationships, 1, "relationship travels in its dedicated section")
	require.Len(t, bundle.Plan.Tags, 1, "tag travels in its dedicated section")
	require.Len(t, bundle.Plan.Preferences, 1, "hobby preference travels in its dedicated section")
	require.Len(t, bundle.Plan.CustomFieldDefinitions, 1, "field definition travels in its dedicated section")
	require.Len(t, bundle.Plan.CustomFieldValues, 1, "field value travels in its dedicated section")
}

func TestAccountBundle_RoundTripRestoredContactFollowsSourceDeletionAndSensitivityChange(t *testing.T) {
	srcDB := dbtest.New(t)
	dstDB := dbtest.New(t)
	owner := bundleTestUser(t, srcDB, "bundle-projection-src")
	target := bundleTestUser(t, dstDB, "bundle-projection-dst")
	contact, _, _ := seedProjectedContactFixture(t, srcDB, owner)
	useBundlePhotoDir(t)

	exported, _, err := BuildAccountBundle(srcDB, owner.ID, "")
	require.NoError(t, err)
	report, _, err := ExecuteSourceImportWithActions(t.Context(), dstDB, target.ID, MapAccountBundle(exported), map[string]SourceContactAction{}, nil)
	require.NoError(t, err)
	require.Empty(t, report.Issues)

	var restored models.Contact
	require.NoError(t, dstDB.Where("user_id = ? AND vcard_uid = ?", target.ID, contact.VCardUID).First(&restored).Error)
	assert.Empty(t, restored.Card.RelatedTo)
	assert.Empty(t, restored.Card.Keywords)
	assert.Empty(t, restored.Card.PersonalInfo)
	assert.Empty(t, restored.Passthrough.VCard)

	// Before the source row changes, the restored dedicated sections still
	// project all four facts on the owner's read.
	record := models.RecordForContact(&restored, "", dstDB)
	assert.NotEmpty(t, record.Card.RelatedTo)
	assert.Contains(t, record.Card.Keywords, "vip")
	require.Len(t, record.Card.PersonalInfo, 1)
	assert.Equal(t, "Chess", record.Card.PersonalInfo[0].Value)
	assert.NotEmpty(t, record.Passthrough.VCard)

	// Reclassify the custom-field definition as secret: the restored value
	// must no longer leave through the CardDAV-facing outward record.
	var def models.FieldDefinition
	require.NoError(t, dstDB.Where("user_id = ? AND key LIKE ?", target.ID, "club_%").First(&def).Error)
	require.NoError(t, dstDB.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).Update("sensitivity", models.RelationshipSensitivitySecret).Error)
	syncRecord := models.RecordForContactForSync(&restored, "", dstDB)
	assert.NotContains(t, vcardPropNamesForTest(syncRecord), "X-CLUB")
	for _, p := range syncRecord.Passthrough.VCard {
		assert.NotContains(t, string(p.Value), "gold")
	}

	// Now delete the edge/tag/preference and retire the definition: a later
	// export shows no ghost projections.
	require.NoError(t, dstDB.Where("user_id = ?", target.ID).Delete(&models.RelationshipEdge{}).Error)
	require.NoError(t, dstDB.Where("user_id = ?", target.ID).Delete(&models.ContactTag{}).Error)
	require.NoError(t, dstDB.Where("user_id = ?", target.ID).Delete(&models.Tag{}).Error)
	require.NoError(t, dstDB.Where("user_id = ?", target.ID).Delete(&models.Preference{}).Error)
	require.NoError(t, dstDB.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).Update("retired_at", Now().UTC()).Error)

	reexported, _, err := BuildAccountBundle(dstDB, target.ID, "")
	require.NoError(t, err)
	bc := findBundleContact(t, reexported, contact.VCardUID)
	assert.Empty(t, bc.Card.RelatedTo)
	assert.Empty(t, bc.Card.Keywords)
	assert.Empty(t, bc.Card.PersonalInfo)
	assert.Empty(t, bc.Passthrough.VCard)
	assert.Empty(t, reexported.Plan.Relationships)
	assert.Empty(t, reexported.Plan.Tags)
	assert.Empty(t, reexported.Plan.Preferences)
}

func vcardPropNamesForTest(record *contactmodel.Record) []string {
	out := make([]string, 0, len(record.Passthrough.VCard))
	for _, p := range record.Passthrough.VCard {
		out = append(out, p.Name)
	}
	return out
}

func TestMapAccountBundle_StripsLegacyProjectedEchoesAndKeepsOwnData(t *testing.T) {
	db := dbtest.New(t)
	owner := bundleTestUser(t, db, "bundle-legacy-import")
	name := func(given string) *contactmodel.Name {
		return &contactmodel.Name{Full: given, Components: []contactmodel.NameComponent{{Kind: "given", Value: given}}}
	}
	bundle := &models.AccountBundle{
		Format:  models.AccountBundleFormat,
		Version: models.AccountBundleVersion,
		Plan: models.AccountBundlePlan{
			Contacts: []models.AccountBundleContact{
				{
					UID: "legacy-ada",
					Card: contactmodel.Card{
						UID:  "legacy-ada",
						Name: name("Ada"),
						RelatedTo: []contactmodel.Relation{
							{Target: "urn:uuid:legacy-bob", Relations: []string{"friend"}},
						},
						Keywords: []string{"vip", "own-keyword"},
						PersonalInfo: []contactmodel.PersonalInfo{
							{ID: "p-old", Kind: "hobby", Value: "Chess"},
							{ID: "p-own", Kind: "hobby", Value: "Stamps"},
						},
					},
					Passthrough: contactmodel.Passthrough{
						VCard: []contactmodel.JCardProp{
							{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"gold"`)},
							{Name: "X-OWN", Type: "text", Value: json.RawMessage(`"mine"`)},
						},
					},
				},
				{
					UID:  "legacy-bob",
					Card: contactmodel.Card{UID: "legacy-bob", Name: name("Bob")},
				},
			},
			Relationships: []models.AccountBundleRelationship{{
				ID: "edge-1", SourceID: "legacy-ada", TargetID: "legacy-bob", Type: "friend_of",
				Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal, Confidence: 1,
			}},
			Tags: []models.AccountBundleTag{{ID: "tag-1", Name: "vip", ContactUIDs: []string{"legacy-ada"}}},
			Preferences: []models.AccountBundlePreference{{
				ID: "pref-1", EntityID: "legacy-ada", Category: models.PreferenceCategoryHobby,
				Value: "Chess", Sensitivity: models.RelationshipSensitivityNormal,
			}},
			CustomFieldDefinitions: []models.AccountBundleFieldDefinition{{
				ID: "def-1", Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
				Type: models.FieldTypeText, Projection: "vcard:X-CLUB", Sensitivity: models.RelationshipSensitivityNormal,
			}},
			CustomFieldValues: []models.AccountBundleFieldValue{{
				FieldDefinitionID: "def-1", EntityID: "legacy-ada", Value: json.RawMessage(`"gold"`),
			}},
		},
	}

	report, _, err := ExecuteSourceImportWithActions(t.Context(), db, owner.ID, MapAccountBundle(bundle), map[string]SourceContactAction{}, nil)
	require.NoError(t, err)
	require.Empty(t, report.Issues)

	var stored models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", owner.ID, "legacy-ada").First(&stored).Error)
	assert.Empty(t, stored.Card.RelatedTo, "legacy projected RELATED copy must be stripped")
	assert.Equal(t, []string{"own-keyword"}, stored.Card.Keywords, "only the projected tag copy is stripped")
	require.Len(t, stored.Card.PersonalInfo, 1)
	assert.Equal(t, "Stamps", stored.Card.PersonalInfo[0].Value, "projected hobby copy stripped, own hobby kept")
	require.Len(t, stored.Passthrough.VCard, 1)
	assert.Equal(t, "X-OWN", stored.Passthrough.VCard[0].Name, "projected X-CLUB copy stripped, other passthrough kept")

	// The restored dedicated sections still project each fact exactly once.
	record := models.RecordForContact(&stored, "", db)
	require.Len(t, record.Card.RelatedTo, 1)
	assert.Equal(t, "urn:uuid:legacy-bob", record.Card.RelatedTo[0].Target)
	assert.Equal(t, []string{"own-keyword", "vip"}, record.Card.Keywords)
	require.Len(t, record.Card.PersonalInfo, 2)
	values := []string{record.Card.PersonalInfo[0].Value, record.Card.PersonalInfo[1].Value}
	assert.ElementsMatch(t, []string{"Stamps", "Chess"}, values)
	require.Len(t, record.Passthrough.VCard, 2)
	assert.Equal(t, 1, countJCardPropName(record.Passthrough.VCard, "X-OWN"))
	assert.Equal(t, 1, countJCardPropName(record.Passthrough.VCard, "X-CLUB"))
}

func countJCardPropName(props []contactmodel.JCardProp, name string) int {
	n := 0
	for _, p := range props {
		if strings.EqualFold(strings.TrimSpace(p.Name), name) {
			n++
		}
	}
	return n
}

func TestMapAccountBundle_KeepsOwnVCardPropertyWithDifferentValue(t *testing.T) {
	db := dbtest.New(t)
	owner := bundleTestUser(t, db, "bundle-own-vcard")
	bundle := &models.AccountBundle{
		Format:  models.AccountBundleFormat,
		Version: models.AccountBundleVersion,
		Plan: models.AccountBundlePlan{
			Contacts: []models.AccountBundleContact{{
				UID: "own-property-ada",
				Card: contactmodel.Card{
					UID:  "own-property-ada",
					Name: &contactmodel.Name{Full: "Ada", Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}}},
				},
				Passthrough: contactmodel.Passthrough{
					VCard: []contactmodel.JCardProp{{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"silver"`)}},
				},
			}},
			CustomFieldDefinitions: []models.AccountBundleFieldDefinition{{
				ID: "def-1", Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
				Type: models.FieldTypeText, Projection: "vcard:X-CLUB", Sensitivity: models.RelationshipSensitivityNormal,
			}},
			CustomFieldValues: []models.AccountBundleFieldValue{{
				FieldDefinitionID: "def-1", EntityID: "own-property-ada", Value: json.RawMessage(`"gold"`),
			}},
		},
	}

	_, _, err := ExecuteSourceImportWithActions(t.Context(), db, owner.ID, MapAccountBundle(bundle), map[string]SourceContactAction{}, nil)
	require.NoError(t, err)

	var stored models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", owner.ID, "own-property-ada").First(&stored).Error)
	require.Len(t, stored.Passthrough.VCard, 1)
	assert.Equal(t, "X-CLUB", stored.Passthrough.VCard[0].Name)
	assert.JSONEq(t, `"silver"`, string(stored.Passthrough.VCard[0].Value), "the contact's own differing value must be kept")
}

func TestBundleProjectedEchoIndex_EdgeCases(t *testing.T) {
	idx := indexBundleProjectedEchoes(nil)
	assert.Empty(t, idx.confirmedEdges)
	stripBundleProjectedEchoes(idx, "uid", nil, nil, nil) // nil card/passthrough is a no-op

	bundle := &models.AccountBundle{Plan: models.AccountBundlePlan{
		Relationships: []models.AccountBundleRelationship{{
			ID: "r1", SourceID: "a", TargetID: "b", Type: "friend_of", Status: "", Sensitivity: "normal",
		}},
		Tags: []models.AccountBundleTag{{ID: "t-empty", Name: "", ContactUIDs: []string{"a"}}},
	}}
	idx = indexBundleProjectedEchoes(bundle)
	require.Len(t, idx.confirmedEdges, 1, "empty status defaults to confirmed like the importer")
	assert.Empty(t, idx.tagNames, "an empty tag name is ignored")
}
