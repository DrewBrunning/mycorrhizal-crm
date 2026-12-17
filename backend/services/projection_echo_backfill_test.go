package services

import (
	"encoding/json"
	"strings"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// seedStoredCopies writes PersonalInfo and Passthrough.VCard straight onto the
// contact, the shape a pre-fix echo left behind.
func seedStoredCopies(t *testing.T, db *gorm.DB, c *models.Contact, pis []contactmodel.PersonalInfo, meta map[string]contactmodel.PersonalInfoMeta, props []contactmodel.JCardProp) {
	t.Helper()
	rec := models.RecordForContact(c, "", nil)
	rec.Card.PersonalInfo = pis
	rec.Envelope.PersonalInfoMeta = meta
	rec.Passthrough.VCard = props
	models.ApplyRecordToContact(c, rec, "")
	require.NoError(t, db.Save(c).Error)
}

func seedHobbyPref(t *testing.T, db *gorm.DB, userID uint, uid, value, sens string) {
	t.Helper()
	require.NoError(t, db.Create(&models.Preference{
		UserID: userID, EntityID: uid, Category: models.PreferenceCategoryHobby, Value: value, Sensitivity: sens,
	}).Error)
}

func seedXField(t *testing.T, db *gorm.DB, userID uint, uid, key, prop, value, sens string) {
	t.Helper()
	def := models.FieldDefinition{
		UserID: userID, Label: key, Key: key, Target: "contact", Type: "string",
		Projection: "vcard:" + prop, Sensitivity: sens,
	}
	require.NoError(t, db.Create(&def).Error)
	raw, err := json.Marshal(value)
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.FieldValue{FieldDefinitionID: def.ID, UserID: userID, EntityID: uid, Value: raw}).Error)
}

func textProp(name, value string) contactmodel.JCardProp {
	raw, _ := json.Marshal(value)
	return contactmodel.JCardProp{Name: name, Type: "text", Value: raw}
}

func TestStripProjectedPreferenceAndFieldEchoes(t *testing.T) {
	db := dbtest.New(t)
	u := models.User{Username: "pf-echo", Password: "password123!A", Email: "pf-echo@example.com"}
	require.NoError(t, db.Create(&u).Error)
	c := models.Contact{UserID: u.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&c).Error)

	seedHobbyPref(t, db, u.ID, c.VCardUID, "Bouldering", models.RelationshipSensitivityNormal) // copy: stripped
	seedHobbyPref(t, db, u.ID, c.VCardUID, "Chess", models.RelationshipSensitivitySecret)      // copy, but owned via meta: kept
	seedXField(t, db, u.ID, c.VCardUID, "shoe", "X-SHOE-SIZE", "42", models.RelationshipSensitivitySecret)
	seedXField(t, db, u.ID, c.VCardUID, "pet", "X-PET", "Rex", models.RelationshipSensitivityNormal)
	seedStoredCopies(t, db, &c,
		[]contactmodel.PersonalInfo{
			{ID: "pi1", Kind: "hobby", Value: "Bouldering"},
			{ID: "pi2", Kind: "hobby", Value: "Chess"},
			{ID: "pi3", Kind: "hobby", Value: "Origami"}, // imported, no preference: kept
		},
		map[string]contactmodel.PersonalInfoMeta{"pi2": {Sensitivity: models.RelationshipSensitivitySecret}},
		[]contactmodel.JCardProp{
			textProp("X-SHOE-SIZE", "42"), // copy of a secret field: stripped
			textProp("X-PET", "Fido"),     // a stale/edited value: kept
			textProp("X-IMPORTED", "yes"), // no definition: kept
		})
	revBefore := c.Revision

	stats, err := StripProjectedPreferenceAndFieldEchoes(db)
	require.NoError(t, err)
	assert.EqualValues(t, 1, stats.ContactsUpdated)
	assert.EqualValues(t, 1, stats.HobbiesRemoved)
	assert.EqualValues(t, 1, stats.FieldsRemoved)

	hobbies, props := storedProjectionCopies(t, db, c.ID)
	assert.ElementsMatch(t, []string{"Chess", "Origami"}, hobbies)
	assert.ElementsMatch(t, []string{"X-PET", "X-IMPORTED"}, props)
	var after models.Contact
	require.NoError(t, db.First(&after, c.ID).Error)
	assert.Greater(t, after.Revision, revBefore, "a live contact's revision moves so DAV clients refetch")
	assert.Contains(t, after.CRM.PersonalInfoMeta, "pi2", "the owned entry keeps its metadata")

	again, err := StripProjectedPreferenceAndFieldEchoes(db)
	require.NoError(t, err)
	assert.True(t, again.AlreadyDone, "the data_backfills ledger makes it one-shot")
}

func TestStripProjectedPreferenceAndFieldEchoes_TrashedContactStaysEncryptedAtRest(t *testing.T) {
	db := dbtest.New(t)
	kek := make([]byte, 32)
	for i := range kek {
		kek[i] = byte(0x31 + i)
	}
	require.NoError(t, atrest.Initialize(db, kek))
	t.Cleanup(atrest.ResetForTest)

	u := models.User{Username: "pf-enc", Password: "password123!A", Email: "pf-enc@example.com"}
	require.NoError(t, db.Create(&u).Error)
	c := models.Contact{UserID: u.ID, Firstname: "Zebulon"}
	require.NoError(t, db.Create(&c).Error)
	seedHobbyPref(t, db, u.ID, c.VCardUID, "Bouldering", models.RelationshipSensitivitySecret)
	seedXField(t, db, u.ID, c.VCardUID, "shoe", "X-SHOE-SIZE", "42", models.RelationshipSensitivitySecret)
	seedStoredCopies(t, db, &c, []contactmodel.PersonalInfo{{ID: "pi1", Kind: "hobby", Value: "Bouldering"}}, nil,
		[]contactmodel.JCardProp{textProp("X-SHOE-SIZE", "42")})
	require.NoError(t, db.Delete(&c).Error)

	stats, err := StripProjectedPreferenceAndFieldEchoes(db)
	require.NoError(t, err)
	assert.EqualValues(t, 1, stats.HobbiesRemoved)
	assert.EqualValues(t, 1, stats.FieldsRemoved)
	hobbies, props := storedProjectionCopies(t, db, c.ID)
	assert.Empty(t, hobbies)
	assert.Empty(t, props)
	for _, col := range []string{"card", "passthrough"} {
		var raw string
		require.NoError(t, db.Raw("SELECT "+col+" FROM contacts WHERE id = ?", c.ID).Scan(&raw).Error)
		assert.True(t, strings.HasPrefix(raw, "encv1:"), "the rewritten %s carries the at-rest envelope", col)
	}
}

func TestStripProjectedPreferenceAndFieldEchoes_NilDB(t *testing.T) {
	stats, err := StripProjectedPreferenceAndFieldEchoes(nil)
	require.NoError(t, err)
	assert.Zero(t, stats.ContactsUpdated)
}
