package models_test

// Edges of the outward record builders and personal-info merge, written to
// raise the sensitivity-filter-records mutation floor (issue #4596).

import (
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestRecordForContactBackup_FillsAMissingCardUID(t *testing.T) {
	c := &models.Contact{VCardUID: "uid-1"}
	c.Card.Keywords = []string{"k"}
	record := models.RecordForContactBackup(c, "")
	require.NotNil(t, record)
	assert.Equal(t, "uid-1", record.Card.UID)
	assert.Equal(t, []string{"k"}, record.Card.Keywords, "the stored card is kept")
}

// A department with no organisation name is still an organisation row.
func TestRecordFromContact_DepartmentAloneMakesAnOrganisation(t *testing.T) {
	record := models.RecordFromContact(&models.Contact{Department: "Research"}, "")
	require.Len(t, record.Card.Organizations, 1)
	assert.Equal(t, "Research", record.Card.Organizations[0].Units[0].Name)
}

func TestRecordFromContact_PassthroughKeepsTheGroup(t *testing.T) {
	record := models.RecordFromContact(&models.Contact{
		VCardExtra: `{"properties":{"X-ABLABEL":[{"Value":"Home","Group":"item1"}],"X-PLAIN":[{"Value":"v"}]}}`,
	}, "")
	require.Len(t, record.Passthrough.VCard, 2)
	groups := map[string]any{}
	for _, p := range record.Passthrough.VCard {
		groups[p.Name] = p.Params["group"]
	}
	assert.Equal(t, "item1", groups["X-ABLABEL"])
	assert.Nil(t, groups["X-PLAIN"])
}

func TestRecordForContact_ProjectsTheOwnersTags(t *testing.T) {
	db := dbtest.New(t)
	user := models.User{Username: "proj", Email: "proj@example.com", Password: "x"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Tagged"}
	require.NoError(t, db.Create(&contact).Error)
	tag := models.Tag{UserID: user.ID, Name: "climber"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: contact.VCardUID}).Error)

	assert.Contains(t, models.RecordForContact(&contact, "", db).Card.Keywords, "climber")
	flat := models.Contact{ID: contact.ID, UserID: user.ID, VCardUID: contact.VCardUID, Firstname: "Tagged"}
	assert.Contains(t, models.RecordForContact(&flat, "", db).Card.Keywords, "climber", "a contact with no stored card projects too")
}

// A synced card that echoes an entry keeps that entry's identity and CRM
// metadata, matched by ID first and by kind and value otherwise.
func TestMergePersonalInfoFromRemote_Matching(t *testing.T) {
	private := contactmodel.PersonalInfoMeta{Sensitivity: "private"}
	merge := func(existing []contactmodel.PersonalInfo, meta map[string]contactmodel.PersonalInfoMeta, incoming ...contactmodel.PersonalInfo) ([]contactmodel.PersonalInfo, map[string]contactmodel.PersonalInfoMeta) {
		return models.MergePersonalInfoFromRemote(existing, meta, incoming)
	}

	out, kept := merge(
		[]contactmodel.PersonalInfo{{ID: "a", Kind: "hobby", Value: "Chess"}},
		map[string]contactmodel.PersonalInfoMeta{"a": private},
		contactmodel.PersonalInfo{ID: "a", Kind: "hobby", Value: "Chess club"})
	require.Len(t, out, 1, "the same ID is the same entry even when the value changed")
	assert.Equal(t, private, kept["a"])

	out, _ = merge(
		[]contactmodel.PersonalInfo{{ID: "a", Kind: "hobby", Value: "Chess"}},
		map[string]contactmodel.PersonalInfoMeta{"a": private},
		contactmodel.PersonalInfo{ID: "z", Kind: "expertise", Value: "chess"})
	require.Len(t, out, 2, "another kind is another entry, so the hidden one is kept beside it")

	out, _ = merge(
		[]contactmodel.PersonalInfo{{ID: "a", Value: "Chess"}},
		map[string]contactmodel.PersonalInfoMeta{"a": private},
		contactmodel.PersonalInfo{ID: "z", Kind: "hobby", Value: "chess"})
	require.Len(t, out, 1, "a kind-less entry matches any kind")
	assert.Equal(t, "a", out[0].ID)

	_, kept = merge(
		[]contactmodel.PersonalInfo{{Value: "Chess"}},
		map[string]contactmodel.PersonalInfoMeta{"": private},
		contactmodel.PersonalInfo{ID: "z", Value: "chess"})
	assert.Nil(t, kept, "an entry without an ID has no metadata to carry")
}

func TestRecordFromContact_OrganisationWithoutADepartment(t *testing.T) {
	record := models.RecordFromContact(&models.Contact{Organization: "Acme"}, "")
	require.Len(t, record.Card.Organizations, 1)
	assert.Equal(t, "Acme", record.Card.Organizations[0].Name)
	assert.Empty(t, record.Card.Organizations[0].Units)
}
