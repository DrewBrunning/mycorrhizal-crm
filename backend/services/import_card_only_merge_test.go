package services

import (
	"context"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func confirmVCFUpdateAndReturn(t *testing.T, db *gorm.DB, userID uint, raw string) (*models.ImportResult, []models.ImportRowPreview) {
	t.Helper()
	contacts, previews, _, err := ParseVCF(strings.NewReader(raw), db, userID)
	require.NoError(t, err)
	require.Len(t, contacts, 1)
	require.Len(t, previews, 1)
	m := NewImportSessionManager()
	sessionID := m.CreateVCFSession(userID, contacts, previews)
	res, appErr := m.ConfirmVCF(context.Background(), db, userID, models.ImportConfirmRequest{
		SessionID: sessionID,
		Actions:   []models.RowImportAction{{RowIndex: 0, Action: "update"}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)
	return res, previews
}

func confirmJSContactUpdateAndReturn(t *testing.T, db *gorm.DB, userID uint, raw string) (*models.ImportResult, []models.ImportRowPreview) {
	t.Helper()
	contacts, previews, _, err := ParseJSContact(strings.NewReader(raw), db, userID)
	require.NoError(t, err)
	require.Len(t, contacts, 1)
	require.Len(t, previews, 1)
	m := NewImportSessionManager()
	sessionID := m.CreateJSContactSession(userID, contacts, previews)
	res, appErr := m.ConfirmVCF(context.Background(), db, userID, models.ImportConfirmRequest{
		SessionID: sessionID,
		Actions:   []models.RowImportAction{{RowIndex: 0, Action: "update"}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)
	return res, previews
}

func noteContentsForContact(t *testing.T, db *gorm.DB, userID, contactID uint) string {
	t.Helper()
	var notes []models.Note
	require.NoError(t, db.Where("user_id = ? AND contact_id = ?", userID, contactID).Find(&notes).Error)
	parts := make([]string, 0, len(notes))
	for _, n := range notes {
		parts = append(parts, n.Content)
	}
	return strings.Join(parts, "\n")
}

func TestConfirmVCFUpdate_CarriesCardOnlyFieldsAndReimportIsIdempotent(t *testing.T) {
	db, existing, userID := newOnlineServiceImportDB(t, "import-card-only-vcf")
	existing.Addresses = []models.ContactAddress{{Type: "home", Street: "9 Old Rd", City: "Oldtown"}}
	require.NoError(t, db.Save(existing).Error)
	raw := "BEGIN:VCARD\r\nVERSION:4.0\r\n" +
		"FN:Ada Example\r\nN:Example;Ada;;;\r\n" +
		"EMAIL:alice@example.com\r\n" +
		"ADR;TYPE=home:;;1 Main St;Springfield;IL;62701;USA\r\n" +
		"NOTE:remember the cake\r\n" +
		"HOBBY:Chess\r\n" +
		"PRONOUNS:she/her\r\n" +
		"DEATHDATE:20200102\r\n" +
		"CATEGORIES:VIP,Math\r\n" +
		"LOGO:https://example.com/logo.png\r\n" +
		"X-CLUB:gold\r\n" +
		"END:VCARD\r\n"

	res, previews := confirmVCFUpdateAndReturn(t, db, userID, raw)
	require.Equal(t, 1, res.Updated)
	assert.Empty(t, res.Issues, "carried Card-only fields must report no lossy issues: %+v", res.Issues)
	require.NotNil(t, previews[0].MergeDiff)
	addedKinds := map[string]bool{}
	for _, a := range previews[0].MergeDiff.Added {
		addedKinds[a.Kind] = true
	}
	for _, kind := range []string{"address", "personal_info", "note", "keyword", "anniversary", "speak_to_as", "media", "vcard_property"} {
		assert.True(t, addedKinds[kind], "import preview diff must show added %s; got %+v", kind, previews[0].MergeDiff.Added)
	}

	reloaded := reloadMergeImportContact(t, db, existing.ID)
	require.Len(t, reloaded.Addresses, 2, "incoming address is still merged alongside the existing one")
	require.Len(t, reloaded.Card.PersonalInfo, 1)
	assert.Equal(t, "Chess", reloaded.Card.PersonalInfo[0].Value)
	require.Len(t, reloaded.Card.Notes, 1)
	assert.Equal(t, "remember the cake", reloaded.Card.Notes[0].Note)
	require.NotNil(t, reloaded.Card.SpeakToAs)
	require.Len(t, reloaded.Card.SpeakToAs.Pronouns, 1)
	assert.Equal(t, "she/her", reloaded.Card.SpeakToAs.Pronouns[0].Pronouns)
	require.Len(t, reloaded.Card.Anniversaries, 1)
	assert.Equal(t, "death", reloaded.Card.Anniversaries[0].Kind)
	assert.Equal(t, 2020, *reloaded.Card.Anniversaries[0].Date.Partial.Year)
	assert.Contains(t, reloaded.Card.Keywords, "VIP")
	assert.Contains(t, reloaded.Card.Keywords, "Math")
	require.Len(t, reloaded.Card.Media, 1)
	assert.Equal(t, "logo", reloaded.Card.Media[0].Kind)
	assert.Equal(t, "https://example.com/logo.png", reloaded.Card.Media[0].URI)
	require.Equal(t, 1, countJCardPropName(reloaded.Passthrough.VCard, "X-CLUB"))
	assert.Contains(t, noteContentsForContact(t, db, userID, existing.ID), "Chess")
	assert.Contains(t, noteContentsForContact(t, db, userID, existing.ID), "remember the cake")
	assert.Contains(t, noteContentsForContact(t, db, userID, existing.ID), "she/her")
	assert.Contains(t, noteContentsForContact(t, db, userID, existing.ID), "X-CLUB")

	// Re-importing the same file changes nothing and reports no issues.
	res2, previews2 := confirmVCFUpdateAndReturn(t, db, userID, raw)
	assert.Equal(t, 1, res2.Updated)
	assert.Empty(t, res2.Issues)
	assert.Empty(t, previews2[0].MergeDiff.Added, "a repeated import adds nothing")
	after := reloadMergeImportContact(t, db, existing.ID)
	assert.Len(t, after.Card.PersonalInfo, 1)
	assert.Len(t, after.Card.Notes, 1)
	assert.Len(t, after.Card.Keywords, 2)
	require.Len(t, after.Card.Anniversaries, 1)
	require.NotNil(t, after.Card.SpeakToAs)
	assert.Len(t, after.Card.SpeakToAs.Pronouns, 1)
	assert.Len(t, after.Card.Media, 1)
	assert.Equal(t, 1, countJCardPropName(after.Passthrough.VCard, "X-CLUB"))
}

func TestConfirmJSContactUpdate_CarriesCardOnlyFields(t *testing.T) {
	db, existing, userID := newOnlineServiceImportDB(t, "import-card-only-jscontact")
	existing.Addresses = []models.ContactAddress{{Type: "home", Street: "9 Old Rd", City: "Oldtown"}}
	require.NoError(t, db.Save(existing).Error)
	raw := `{
		"@type":"Card","version":"1.0","uid":"ada-jscontact-card",
		"name":{"@type":"Name","full":"Ada Example","components":[{"kind":"given","value":"Ada"},{"kind":"surname","value":"Example"}]},
		"emails":{"E1":{"@type":"EmailAddress","address":"alice@example.com"}},
		"addresses":{"A1":{"@type":"Address","full":"1 Main St","components":[{"kind":"name","value":"1 Main St"},{"kind":"locality","value":"Springfield"}]}},
		"notes":{"N1":{"@type":"Note","note":"remember the cake"}},
		"personalInfo":{"PI1":{"@type":"PersonalInfo","kind":"hobby","value":"Chess"}},
		"speakToAs":{"@type":"SpeakToAs","pronouns":{"PR1":{"@type":"Pronouns","pronouns":"she/her"}}},
		"anniversaries":{"A1":{"@type":"Anniversary","kind":"death","date":{"@type":"PartialDate","year":2020,"month":1,"day":2}}},
		"keywords":{"VIP":true,"Math":true},
		"media":{"M1":{"@type":"Media","kind":"logo","uri":"https://example.com/logo.png"}},
		"vCardProps":[{"name":"X-CLUB","type":"text","value":"gold"}],
		"x-vendor-extension":{"foo":"bar"}
	}`

	res, previews := confirmJSContactUpdateAndReturn(t, db, userID, raw)
	require.Equal(t, 1, res.Updated)
	assert.Empty(t, res.Issues)
	require.NotNil(t, previews[0].MergeDiff)
	addedKinds := map[string]bool{}
	for _, a := range previews[0].MergeDiff.Added {
		addedKinds[a.Kind] = true
	}
	for _, kind := range []string{"personal_info", "note", "keyword", "anniversary", "speak_to_as", "media", "vcard_property", "jscontact_property"} {
		assert.True(t, addedKinds[kind], "import preview diff must show added %s; got %+v", kind, previews[0].MergeDiff.Added)
	}

	reloaded := reloadMergeImportContact(t, db, existing.ID)
	require.Len(t, reloaded.Card.PersonalInfo, 1)
	assert.Equal(t, "Chess", reloaded.Card.PersonalInfo[0].Value)
	require.Len(t, reloaded.Card.Notes, 1)
	assert.Equal(t, "remember the cake", reloaded.Card.Notes[0].Note)
	require.NotNil(t, reloaded.Card.SpeakToAs)
	require.Len(t, reloaded.Card.SpeakToAs.Pronouns, 1)
	assert.Equal(t, "she/her", reloaded.Card.SpeakToAs.Pronouns[0].Pronouns)
	require.Len(t, reloaded.Card.Anniversaries, 1)
	assert.Equal(t, "death", reloaded.Card.Anniversaries[0].Kind)
	assert.Contains(t, reloaded.Card.Keywords, "VIP")
	assert.Contains(t, reloaded.Card.Keywords, "Math")
	require.Len(t, reloaded.Card.Media, 1)
	assert.Equal(t, "logo", reloaded.Card.Media[0].Kind)
	assert.Equal(t, 1, countJCardPropName(reloaded.Passthrough.VCard, "X-CLUB"))
	assert.Contains(t, reloaded.Passthrough.JSContact, "/x-vendor-extension")
	require.Len(t, reloaded.Addresses, 2, "additional addresses are still merged")

	// Re-importing is idempotent.
	res2, previews2 := confirmJSContactUpdateAndReturn(t, db, userID, raw)
	assert.Empty(t, res2.Issues)
	assert.Empty(t, previews2[0].MergeDiff.Added)
	after := reloadMergeImportContact(t, db, existing.ID)
	assert.Len(t, after.Card.PersonalInfo, 1)
	assert.Len(t, after.Card.Notes, 1)
	assert.Equal(t, 1, countJCardPropName(after.Passthrough.VCard, "X-CLUB"))
	assert.Len(t, after.Passthrough.JSContact, 1)
}

func TestConfirmVCFUpdate_ConflictingCardOnlyFieldsReportLossyIssues(t *testing.T) {
	db, existing, userID := newOnlineServiceImportDB(t, "import-card-only-conflict")
	rec := models.RecordForContact(existing, "", db)
	rec.Card.SpeakToAs = &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "they/them"}}}
	rec.Passthrough.VCard = []contactmodel.JCardProp{{Name: "X-CLUB", Type: "text", Value: []byte(`"silver"`)}}
	models.ApplyRecordToContact(existing, rec, "")
	require.NoError(t, db.Save(existing).Error)

	raw := "BEGIN:VCARD\r\nVERSION:4.0\r\n" +
		"FN:Ada Example\r\nN:Example;Ada;;;\r\nEMAIL:alice@example.com\r\n" +
		"PRONOUNS:she/her\r\nX-CLUB:gold\r\nEND:VCARD\r\n"
	res, _ := confirmVCFUpdateAndReturn(t, db, userID, raw)
	require.Equal(t, 1, res.Updated)

	reloaded := reloadMergeImportContact(t, db, existing.ID)
	require.NotNil(t, reloaded.Card.SpeakToAs)
	require.Len(t, reloaded.Card.SpeakToAs.Pronouns, 1)
	assert.Equal(t, "they/them", reloaded.Card.SpeakToAs.Pronouns[0].Pronouns, "existing pronouns are unchanged")
	require.Equal(t, 1, countJCardPropName(reloaded.Passthrough.VCard, "X-CLUB"))
	assert.JSONEq(t, `"silver"`, string(reloaded.Passthrough.VCard[0].Value), "existing X-CLUB is unchanged")

	require.GreaterOrEqual(t, len(res.Issues), 2, "one lossy issue per not-carried value: %+v", res.Issues)
	foundPronouns, foundClub := false, false
	for _, iss := range res.Issues {
		assert.Equal(t, "warning", iss.Status)
		if strings.Contains(iss.Reason, "pronouns") && strings.Contains(iss.Reason, "she/her") {
			foundPronouns = true
		}
		if strings.Contains(strings.ToUpper(iss.Reason), "X-CLUB") && strings.Contains(iss.Reason, "gold") {
			foundClub = true
		}
	}
	assert.True(t, foundPronouns, "lossy issue must name the pronouns conflict: %+v", res.Issues)
	assert.True(t, foundClub, "lossy issue must name the X-CLUB conflict: %+v", res.Issues)

	mergedNote := noteContentsForContact(t, db, userID, existing.ID)
	assert.Contains(t, mergedNote, "she/her")
	assert.Contains(t, mergedNote, "X-CLUB")
	assert.Contains(t, mergedNote, "gold")
}
