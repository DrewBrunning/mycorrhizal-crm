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

func seedSelfBundleSourceContact(t *testing.T, db *gorm.DB, user models.User, card contactmodel.Card, meta map[string]contactmodel.PersonalInfoMeta, pass contactmodel.Passthrough) models.Contact {
	t.Helper()
	contact := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&contact, &contactmodel.Record{
		Card:        card,
		Envelope:    contactmodel.CRMEnvelope{PersonalInfoMeta: meta},
		Passthrough: pass,
	}, "")
	require.NotEmpty(t, contact.VCardUID)
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Model(&models.User{}).Where("id = ?", user.ID).
		Update("self_contact_vcard_uid", contact.VCardUID).Error)
	return contact
}

func TestAccountBundle_SelfContactRestore_PreservesCardOnlyMembersAndPersonalInfoMeta(t *testing.T) {
	srcDB := dbtest.New(t)
	dstDB := dbtest.New(t)
	owner := bundleTestUser(t, srcDB, "self-card-src")
	useBundlePhotoDir(t)
	card := contactmodel.Card{
		UID: "self-card-src",
		Name: &contactmodel.Name{
			Full:       "Ada Self",
			Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "Self"}},
		},
		PersonalInfo: []contactmodel.PersonalInfo{{ID: "hobby-secret", Kind: "hobby", Value: "Lockpicking"}},
		Notes:        []contactmodel.Note{{ID: "note-1", Note: "bundle note"}},
		Keywords:     []string{"vip"},
		SpeakToAs:    &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{ID: "pr-1", Pronouns: "she/her"}}},
		Anniversaries: []contactmodel.Anniversary{{
			ID: "death-1", Kind: "death",
			Date: contactmodel.AnniversaryDate{Partial: cardOnlyPartialDate(2020, 1, 2)},
		}},
		Media: []contactmodel.Resource{{ID: "media-1", Kind: "logo", URI: "https://example.com/logo.png"}},
	}
	meta := map[string]contactmodel.PersonalInfoMeta{
		"hobby-secret": {
			Sensitivity: models.RelationshipSensitivitySecret,
			Favorite:    true,
			Notes:       "private notes",
			Source:      models.PreferenceSourceUser,
		},
	}
	pass := contactmodel.Passthrough{
		VCard: []contactmodel.JCardProp{{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"gold"`)}},
	}
	source := seedSelfBundleSourceContact(t, srcDB, owner, card, meta, pass)
	exported, _, err := BuildAccountBundle(srcDB, owner.ID, "")
	require.NoError(t, err)
	require.Equal(t, source.VCardUID, exported.SelfContactUID)

	dest, me := selfDestination(t, dstDB, "self-card-dst")
	report, _, err := ExecuteSourceImportWithActions(t.Context(), dstDB, dest.ID, MapAccountBundle(exported), nil, nil)
	require.NoError(t, err)
	assert.Equal(t, 1, report.ContactsUpdated)
	assert.Empty(t, report.Issues, "everything fit into an empty destination self contact")

	var got models.Contact
	require.NoError(t, dstDB.First(&got, me.ID).Error)
	require.Len(t, got.Card.PersonalInfo, 1)
	entry := got.Card.PersonalInfo[0]
	assert.Equal(t, "Lockpicking", entry.Value)
	restoredMeta, ok := got.CRM.PersonalInfoMeta[entry.ID]
	require.True(t, ok, "PersonalInfoMeta must travel with its entry; got %+v", got.CRM.PersonalInfoMeta)
	assert.Equal(t, models.RelationshipSensitivitySecret, restoredMeta.Sensitivity)
	assert.True(t, restoredMeta.Favorite)
	assert.Equal(t, "private notes", restoredMeta.Notes)
	assert.Equal(t, models.PreferenceSourceUser, restoredMeta.Source)
	require.Len(t, got.Card.Notes, 1)
	assert.Equal(t, "bundle note", got.Card.Notes[0].Note)
	assert.Equal(t, []string{"vip"}, got.Card.Keywords)
	require.NotNil(t, got.Card.SpeakToAs)
	require.Len(t, got.Card.SpeakToAs.Pronouns, 1)
	assert.Equal(t, "she/her", got.Card.SpeakToAs.Pronouns[0].Pronouns)
	require.Len(t, got.Card.Anniversaries, 1)
	assert.Equal(t, "death", got.Card.Anniversaries[0].Kind)
	require.Len(t, got.Card.Media, 1)
	assert.Equal(t, "logo", got.Card.Media[0].Kind)
	assert.Equal(t, 1, countJCardPropName(got.Passthrough.VCard, "X-CLUB"))

	// The restored secret entry must stay out of the outward surfaces:
	// the CardDAV sync view and a normal-sensitivity contact-share selection.
	syncRecord := models.RecordForContactForSync(&got, "", dstDB)
	for _, pi := range syncRecord.Card.PersonalInfo {
		assert.NotEqual(t, "Lockpicking", pi.Value, "secret personalInfo must not appear in the CardDAV record")
	}
	sel := models.NewFieldSelection()
	require.NoError(t, sel.Enable(models.SectionPersonalInfo))
	shareRecord := models.RecordForContactFiltered(&got, "", dstDB, sel)
	for _, pi := range shareRecord.Card.PersonalInfo {
		assert.NotEqual(t, "Lockpicking", pi.Value, "secret personalInfo must not appear in a default contact share")
	}

	// Re-importing the same bundle adds nothing.
	beforePI, beforeNotes, beforeKeywords := len(got.Card.PersonalInfo), len(got.Card.Notes), len(got.Card.Keywords)
	secondReport, _, err := ExecuteSourceImportWithActions(t.Context(), dstDB, dest.ID, MapAccountBundle(exported), nil, nil)
	require.NoError(t, err)
	assert.Zero(t, secondReport.ContactsUpdated)
	assert.Zero(t, secondReport.ContactsCreated)
	require.NoError(t, dstDB.First(&got, me.ID).Error)
	assert.Len(t, got.Card.PersonalInfo, beforePI)
	assert.Len(t, got.Card.Notes, beforeNotes)
	assert.Len(t, got.Card.Keywords, beforeKeywords)
}

func TestAccountBundle_SelfContactRestore_DestinationPersonalInfoKeptAndMissingEntriesAdded(t *testing.T) {
	srcDB := dbtest.New(t)
	dstDB := dbtest.New(t)
	owner := bundleTestUser(t, srcDB, "self-merge-src")
	useBundlePhotoDir(t)

	card := contactmodel.Card{
		UID: "self-merge-src",
		Name: &contactmodel.Name{
			Full:       "Ada Merge",
			Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "Merge"}},
		},
		PersonalInfo: []contactmodel.PersonalInfo{
			{ID: "src-chess", Kind: "hobby", Value: "chess"},
			{ID: "src-go", Kind: "hobby", Value: "Go"},
		},
		Notes:     []contactmodel.Note{{ID: "src-note", Note: "bundle note"}},
		Keywords:  []string{"bundle-keyword"},
		SpeakToAs: &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "she/her"}}},
	}
	meta := map[string]contactmodel.PersonalInfoMeta{
		"src-chess": {Sensitivity: models.RelationshipSensitivityPrivate, Notes: "from bundle"},
		"src-go":    {Sensitivity: models.RelationshipSensitivitySecret, Favorite: true, Notes: "go notes"},
	}
	pass := contactmodel.Passthrough{
		VCard: []contactmodel.JCardProp{{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"gold"`)}},
	}
	seedSelfBundleSourceContact(t, srcDB, owner, card, meta, pass)
	exported, _, err := BuildAccountBundle(srcDB, owner.ID, "")
	require.NoError(t, err)

	dest, me := selfDestination(t, dstDB, "self-merge-dst")
	// Destination already has its own hobby/metadata, pronouns, and X-CLUB.
	rec := models.RecordForContact(&me, "", dstDB)
	rec.Card.PersonalInfo = []contactmodel.PersonalInfo{{ID: "dest-chess", Kind: "hobby", Value: "Chess"}}
	rec.Envelope.PersonalInfoMeta = map[string]contactmodel.PersonalInfoMeta{
		"dest-chess": {Favorite: true, Notes: "mine"},
	}
	rec.Card.SpeakToAs = &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "they/them"}}}
	rec.Passthrough.VCard = []contactmodel.JCardProp{{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"silver"`)}}
	models.ApplyRecordToContact(&me, rec, "")
	require.NoError(t, dstDB.Save(&me).Error)

	report, _, err := ExecuteSourceImportWithActions(t.Context(), dstDB, dest.ID, MapAccountBundle(exported), nil, nil)
	require.NoError(t, err)
	assert.Equal(t, 1, report.ContactsUpdated)

	var got models.Contact
	require.NoError(t, dstDB.First(&got, me.ID).Error)
	require.Len(t, got.Card.PersonalInfo, 2, "destination entry kept and bundle's missing entry added")
	assert.Equal(t, "dest-chess", got.Card.PersonalInfo[0].ID)
	assert.Equal(t, "Chess", got.Card.PersonalInfo[0].Value)
	destMeta := got.CRM.PersonalInfoMeta["dest-chess"]
	assert.True(t, destMeta.Favorite)
	assert.Equal(t, "mine", destMeta.Notes)
	assert.Equal(t, models.RelationshipSensitivityPrivate, destMeta.Sensitivity, "stricter sensitivity carried onto shared entry")
	assert.Equal(t, "Go", got.Card.PersonalInfo[1].Value)
	goMeta := got.CRM.PersonalInfoMeta[got.Card.PersonalInfo[1].ID]
	assert.Equal(t, models.RelationshipSensitivitySecret, goMeta.Sensitivity)
	assert.True(t, goMeta.Favorite)
	assert.Equal(t, "go notes", goMeta.Notes)
	// Destination's conflicting values are unchanged.
	require.NotNil(t, got.Card.SpeakToAs)
	require.Len(t, got.Card.SpeakToAs.Pronouns, 1)
	assert.Equal(t, "they/them", got.Card.SpeakToAs.Pronouns[0].Pronouns)
	require.Len(t, got.Passthrough.VCard, 1)
	assert.JSONEq(t, `"silver"`, string(got.Passthrough.VCard[0].Value))
	// Non-conflicting Card-only fields from the bundle are carried.
	assert.Contains(t, got.Card.Notes, contactmodel.Note{ID: "src-note", Note: "bundle note"})
	assert.Contains(t, got.Card.Keywords, "bundle-keyword")

	var pronounsLoss, clubLoss bool
	for _, iss := range report.Issues {
		if iss.Category != ImportIssueCategoryLossy {
			continue
		}
		if strings.Contains(iss.Message, "she/her") || (iss.Field == "pronouns") {
			pronounsLoss = true
		}
		if strings.Contains(iss.Message, "gold") || strings.Contains(iss.Field, "X-CLUB") {
			clubLoss = true
		}
	}
	assert.True(t, pronounsLoss, "conflicting pronouns reported lossy: %+v", report.Issues)
	assert.True(t, clubLoss, "conflicting X-CLUB reported lossy: %+v", report.Issues)
}

// A CardDAV GET test lives in backend/carddav; this test pins the same
// restored-contact behavior against the sync record used by that GET.
func TestAccountBundle_SelfContactRestore_SecretHobbyAbsentFromCardDAVSyncView(t *testing.T) {
	srcDB := dbtest.New(t)
	dstDB := dbtest.New(t)
	owner := bundleTestUser(t, srcDB, "self-carddav-src")
	useBundlePhotoDir(t)
	card := contactmodel.Card{
		UID: "self-carddav-src",
		Name: &contactmodel.Name{
			Full:       "Ada Carddav",
			Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "Carddav"}},
		},
		PersonalInfo: []contactmodel.PersonalInfo{
			{ID: "hobby-normal", Kind: "hobby", Value: "Chess"},
			{ID: "hobby-secret", Kind: "hobby", Value: "Lockpicking"},
		},
	}
	meta := map[string]contactmodel.PersonalInfoMeta{
		"hobby-normal": {Favorite: true},
		"hobby-secret": {Sensitivity: models.RelationshipSensitivitySecret},
	}
	seedSelfBundleSourceContact(t, srcDB, owner, card, meta, contactmodel.Passthrough{})
	exported, _, err := BuildAccountBundle(srcDB, owner.ID, "")
	require.NoError(t, err)
	dest, me := selfDestination(t, dstDB, "self-carddav-dst")
	_, _, err = ExecuteSourceImportWithActions(t.Context(), dstDB, dest.ID, MapAccountBundle(exported), nil, nil)
	require.NoError(t, err)

	var got models.Contact
	require.NoError(t, dstDB.First(&got, me.ID).Error)
	syncRecord := models.RecordForContactForSync(&got, "", dstDB)
	var values []string
	for _, pi := range syncRecord.Card.PersonalInfo {
		values = append(values, pi.Value)
	}
	assert.Contains(t, values, "Chess")
	assert.NotContains(t, values, "Lockpicking")
}
