package services

import (
	"context"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"path/filepath"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// TestMergeImportedContact_RealDB_VCF is the real-DB regression test for T49
// (T49),
// modeled directly on the ticket's own reproduction: create a contact with a
// real phone/email and a linked Gift, then run it through the exact sequence
// ConfirmVCF's "update" branch uses -- MergeImportedContact(&existing,
// incoming) followed by tx.Save(&existing) -- with an incoming contact whose
// VCardUID is freshly generated (the common case for a real-world vCard with
// no UID: property) and whose Phones/Emails don't repeat every value the
// existing contact already has.
//
// This runs against database.InitDB's real migrated schema, not AutoMigrate,
// per /CLAUDE.md's backend trap 1 -- and because the entity_id/vcard_uid
// reachability this test pins is exactly a real-schema concern.
func TestMergeImportedContact_RealDB_VCF(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "vcf-merge-real.db")
	db := dbtest.NewAt(t, dbPath)

	user := models.User{Username: "vcf-merge-realdb", Password: "password123!A", Email: "vcf-merge-realdb@example.com"}
	require.NoError(t, db.Create(&user).Error)

	existing := models.Contact{
		UserID:    user.ID,
		Firstname: "Elizabeth",
		Lastname:  "Bennet",
		Emails:    []models.ContactEmail{{Type: "home", Value: "elizabeth@example.com"}},
		Phones:    []models.ContactPhone{{Type: "cell", Value: "+1-608-000-0000"}},
	}
	require.NoError(t, db.Create(&existing).Error)
	require.NotEmpty(t, existing.VCardUID, "BeforeCreate should have minted a stable VCardUID")
	originalUID := existing.VCardUID

	gift := models.Gift{UserID: user.ID, EntityID: originalUID, Description: "Piano sheet music"}
	require.NoError(t, db.Create(&gift).Error)

	// Simulates a real-world vCard: no UID: property (ParseVCF mints a fresh
	// random UUID for it), and it only knows about a work email/second phone
	// -- it doesn't repeat the ones already on file, the way a partial or
	// differently-sourced export commonly wouldn't.
	incoming := &models.Contact{
		VCardUID: "freshly-generated-uuid-from-parsevcf",
		Emails:   []models.ContactEmail{{Type: "work", Value: "e.bennet@example.com"}},
		Phones:   []models.ContactPhone{{Type: "home", Value: "+1-608-111-1111"}},
	}

	MergeImportedContact(&existing, incoming)
	require.NoError(t, db.Save(&existing).Error)

	// 1. Identity must never move.
	assert.Equal(t, originalUID, existing.VCardUID, "an update import must never reassign the existing contact's identity")

	// 2. Existing data survives, and the new entry is added alongside it --
	// not "last import wins".
	require.Len(t, existing.Emails, 2)
	assert.Equal(t, "elizabeth@example.com", existing.Emails[0].Value)
	assert.Equal(t, "e.bennet@example.com", existing.Emails[1].Value)
	require.Len(t, existing.Phones, 2)
	assert.Equal(t, "+1-608-000-0000", existing.Phones[0].Value)
	assert.Equal(t, "+1-608-111-1111", existing.Phones[1].Value)

	// 3. The Gift row must still be reachable by the contact's (unchanged)
	// VCardUID -- the exact "gifts was also wiped out" symptom the ticket
	// reproduced (the Gift row itself was never deleted, it was orphaned).
	var reachableGifts int64
	require.NoError(t, db.Model(&models.Gift{}).Where("entity_id = ?", existing.VCardUID).Count(&reachableGifts).Error)
	assert.Equal(t, int64(1), reachableGifts)

	// Re-fetch from the DB to prove this isn't just an in-memory artifact of
	// the struct passed to Save.
	var persisted models.Contact
	require.NoError(t, db.First(&persisted, existing.ID).Error)
	assert.Equal(t, originalUID, persisted.VCardUID)
	assert.Len(t, persisted.Emails, 2)
	assert.Len(t, persisted.Phones, 2)
}

// TestMergeImportedContact_RealDB_CSV proves the same fix covers CSV import's
// merge path, not just VCF's -- MergeImportedContact is shared by both call
// sites (import_session.go), so a fix scoped to VCF alone would leave CSV
// exploitable the same way.
func TestMergeImportedContact_RealDB_CSV(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "csv-merge-real.db")
	db := dbtest.NewAt(t, dbPath)

	user := models.User{Username: "csv-merge-realdb", Password: "password123!A", Email: "csv-merge-realdb@example.com"}
	require.NoError(t, db.Create(&user).Error)

	existing := models.Contact{
		UserID:    user.ID,
		Firstname: "Fitzwilliam",
		Lastname:  "Darcy",
		Emails:    []models.ContactEmail{{Type: "home", Value: "darcy@example.com"}},
		Phones:    []models.ContactPhone{{Type: "cell", Value: "+1-608-222-2222"}},
	}
	require.NoError(t, db.Create(&existing).Error)
	originalUID := existing.VCardUID
	require.NotEmpty(t, originalUID)

	gift := models.Gift{UserID: user.ID, EntityID: originalUID, Description: "First edition novel"}
	require.NoError(t, db.Create(&gift).Error)

	// A CSV row with a mapped email column but an empty cell for it -- the
	// same "len() > 0 but no content" shape T50's vCard 2.1 gap produces,
	// reachable here via BuildContactFromRow (the CSV parse path).
	headers := []string{"First Name", "Email"}
	row := []string{"Fitzwilliam", ""}
	mappings := []models.ColumnMapping{
		{CSVColumn: "First Name", ContactField: "firstname"},
		{CSVColumn: "Email", ContactField: "email", Group: 0},
	}
	incoming := BuildContactFromRow(user.ID, headers, row, mappings)
	// BuildContactFromRow only appends an email entry for a non-empty cell
	// (putValue skips ""), so simulate the len()>0-blank-value shape directly
	// to prove the fix isn't just "CSV happens not to produce this case".
	incoming.Emails = []models.ContactEmail{{Type: "home", Value: ""}}
	incoming.VCardUID = "csv-import-has-no-vcard-uid-at-all-but-this-proves-it-would-be-ignored"

	MergeImportedContact(&existing, &incoming)
	require.NoError(t, db.Save(&existing).Error)

	assert.Equal(t, originalUID, existing.VCardUID)
	require.Len(t, existing.Emails, 1, "a blank-valued incoming email must not wipe the existing one")
	assert.Equal(t, "darcy@example.com", existing.Emails[0].Value)

	var reachableGifts int64
	require.NoError(t, db.Model(&models.Gift{}).Where("entity_id = ?", existing.VCardUID).Count(&reachableGifts).Error)
	assert.Equal(t, int64(1), reachableGifts)
}

func TestDetectDuplicate_PhoneKeyCountryCode(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "dedup-phonekey.db")
	db := dbtest.NewAt(t, dbPath)

	user := models.User{Username: "dedup-phonekey", Password: "password123!A", Email: "dedup-phonekey@example.com"}
	require.NoError(t, db.Create(&user).Error)

	existing := models.Contact{
		UserID:    user.ID,
		Firstname: "Alice",
		Lastname:  "Test",
		Phone:     "+18005551234",
		Phones:    []models.ContactPhone{{Type: "cell", Value: "+18005551234"}},
	}
	require.NoError(t, db.Create(&existing).Error)

	match := DetectDuplicate(db, user.ID, "Alice", "Different", "someone@test.com", "(800) 555-1234")
	require.NotNil(t, match, "DetectDuplicate must reconcile +18005551234 with (800) 555-1234")
	assert.Equal(t, existing.ID, match.ExistingContactID)
	assert.Equal(t, "phone", match.MatchReason)
}

func TestDetectDuplicate_PhoneUkTrunkPrefix(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "dedup-uk.db")
	db := dbtest.NewAt(t, dbPath)

	user := models.User{Username: "dedup-uk", Password: "password123!A", Email: "dedup-uk@example.com"}
	require.NoError(t, db.Create(&user).Error)

	existing := models.Contact{
		UserID:    user.ID,
		Firstname: "Bob",
		Lastname:  "UK",
		Phone:     "+44 20 7946 0958",
		Phones:    []models.ContactPhone{{Type: "work", Value: "+44 20 7946 0958"}},
	}
	require.NoError(t, db.Create(&existing).Error)

	match := DetectDuplicate(db, user.ID, "Bob", "Different", "someone@test.com", "020 7946 0958")
	require.NotNil(t, match, "DetectDuplicate must reconcile UK +44 prefix with trunk 0")
	assert.Equal(t, existing.ID, match.ExistingContactID)
	assert.Equal(t, "phone", match.MatchReason)
}

func TestDetectDuplicate_PhoneTooShortNoMatch(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "dedup-short.db")
	db := dbtest.NewAt(t, dbPath)

	user := models.User{Username: "dedup-short", Password: "password123!A", Email: "dedup-short@example.com"}
	require.NoError(t, db.Create(&user).Error)

	existing := models.Contact{
		UserID:    user.ID,
		Firstname: "Carol",
		Lastname:  "Short",
		Phone:     "5551234",
		Phones:    []models.ContactPhone{{Type: "cell", Value: "5551234"}},
	}
	require.NoError(t, db.Create(&existing).Error)

	match := DetectDuplicate(db, user.ID, "Different", "Name", "someone@test.com", "1234")
	assert.Nil(t, match, "too-short phone must not match any existing contact")
}

func TestDetectDuplicate_PhoneTooShortDoesNotMatchOtherShort(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "dedup-twoshort.db")
	db := dbtest.NewAt(t, dbPath)

	user := models.User{Username: "dedup-twoshort", Password: "password123!A", Email: "dedup-twoshort@example.com"}
	require.NoError(t, db.Create(&user).Error)

	existing := models.Contact{
		UserID:    user.ID,
		Firstname: "Dave",
		Lastname:  "First",
		Phone:     "5551",
		Phones:    []models.ContactPhone{{Type: "cell", Value: "5551"}},
	}
	require.NoError(t, db.Create(&existing).Error)

	match := DetectDuplicate(db, user.ID, "Dave", "Altered", "", "1234")
	assert.Nil(t, match, "two too-short numbers must not match through shared empty key")
}

func TestDetectDuplicate_PhonePunctuationNormalization(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "dedup-punct.db")
	db := dbtest.NewAt(t, dbPath)

	user := models.User{Username: "dedup-punct", Password: "password123!A", Email: "dedup-punct@example.com"}
	require.NoError(t, db.Create(&user).Error)

	existing := models.Contact{
		UserID:    user.ID,
		Firstname: "Eve",
		Lastname:  "Punct",
		Phone:     "800-555-1234",
		Phones:    []models.ContactPhone{{Type: "cell", Value: "800-555-1234"}},
	}
	require.NoError(t, db.Create(&existing).Error)

	match := DetectDuplicate(db, user.ID, "Eve", "Other", "someone@test.com", "800.555.1234")
	require.NotNil(t, match, "punctuation-only differences must still match")
	assert.Equal(t, existing.ID, match.ExistingContactID)
	assert.Equal(t, "phone", match.MatchReason)
}

func newOnlineServiceImportDB(t *testing.T, username string) (*gorm.DB, *models.Contact, uint) {
	t.Helper()
	dbPath := filepath.Join(t.TempDir(), username+".db")
	db := dbtest.NewAt(t, dbPath)
	user := models.User{Username: username, Password: "password123!A", Email: username + "@example.com"}
	require.NoError(t, db.Create(&user).Error)
	existing := models.Contact{
		UserID:    user.ID,
		Firstname: "Alice",
		Lastname:  "Example",
		Emails:    []models.ContactEmail{{Type: "home", Value: "alice@example.com"}},
	}
	require.NoError(t, db.Create(&existing).Error)
	return db, &existing, user.ID
}

func reloadMergeImportContact(t *testing.T, db *gorm.DB, id uint) *models.Contact {
	t.Helper()
	var got models.Contact
	require.NoError(t, db.First(&got, id).Error)
	return &got
}

func parseAndConfirmVCFUpdate(t *testing.T, db *gorm.DB, userID uint, raw string) {
	t.Helper()
	contacts, previews, _, err := ParseVCF(strings.NewReader(raw), db, userID)
	require.NoError(t, err)
	require.Len(t, contacts, 1)
	require.Len(t, previews, 1)
	m := NewImportSessionManager()
	sessionID := m.CreateVCFSession(userID, contacts, previews)
	result, appErr := m.ConfirmVCF(context.Background(), db, userID, models.ImportConfirmRequest{
		SessionID: sessionID,
		Actions:   []models.RowImportAction{{RowIndex: 0, Action: "update"}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)
	require.Equal(t, 1, result.Updated)
}

func TestImportMerge_RealDB_VCF_UsernameOnlyImpp(t *testing.T) {
	db, existing, userID := newOnlineServiceImportDB(t, "import-impp-merge")
	raw := "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Alice Example\r\nN:Example;Alice;;;\r\n" +
		"EMAIL:alice@example.com\r\nIMPP;VALUE=text;SERVICE-TYPE=Discord:alice\r\nEND:VCARD\r\n"

	contacts, previews, _, err := ParseVCF(strings.NewReader(raw), db, userID)
	require.NoError(t, err)
	require.Len(t, contacts, 1)
	require.Len(t, previews, 1)
	require.NotNil(t, previews[0].DuplicateMatch)
	require.NotNil(t, previews[0].MergeDiff)
	assert.Equal(t, []models.ImportAddedValue{{Kind: "impp", Value: "Discord: alice"}}, previews[0].MergeDiff.Added)

	m := NewImportSessionManager()
	sessionID := m.CreateVCFSession(userID, contacts, previews)
	result, appErr := m.ConfirmVCF(context.Background(), db, userID, models.ImportConfirmRequest{
		SessionID: sessionID,
		Actions:   []models.RowImportAction{{RowIndex: 0, Action: "update"}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)
	assert.Equal(t, 1, result.Updated)

	reloaded := reloadMergeImportContact(t, db, existing.ID)
	require.Len(t, reloaded.Card.ImppAddresses, 1)
	assert.Equal(t, "Discord", reloaded.Card.ImppAddresses[0].Service)
	assert.Equal(t, "alice", reloaded.Card.ImppAddresses[0].User)
	assert.Empty(t, reloaded.Card.ImppAddresses[0].URI)

	var notes []models.Note
	require.NoError(t, db.Where("contact_id = ? AND user_id = ?", existing.ID, userID).Find(&notes).Error)
	require.Len(t, notes, 1)
	assert.Contains(t, notes[0].Content, "- IMPPs: added Discord: alice")
}

func TestImportMerge_RealDB_VCF_UsernameOnlyImppIsIdempotent(t *testing.T) {
	db, existing, userID := newOnlineServiceImportDB(t, "import-impp-idempotent")
	raw := "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Alice Example\r\nN:Example;Alice;;;\r\n" +
		"EMAIL:alice@example.com\r\nIMPP;VALUE=text;SERVICE-TYPE=Discord:alice\r\nEND:VCARD\r\n"

	parseAndConfirmVCFUpdate(t, db, userID, raw)
	reloaded := reloadMergeImportContact(t, db, existing.ID)
	require.Len(t, reloaded.Card.ImppAddresses, 1)

	contacts, previews, _, err := ParseVCF(strings.NewReader(raw), db, userID)
	require.NoError(t, err)
	require.Len(t, previews, 1)
	require.NotNil(t, previews[0].MergeDiff)
	assert.Empty(t, previews[0].MergeDiff.Added, "a repeated username-only handle must not be offered as an addition")

	m := NewImportSessionManager()
	sessionID := m.CreateVCFSession(userID, contacts, previews)
	_, appErr := m.ConfirmVCF(context.Background(), db, userID, models.ImportConfirmRequest{
		SessionID: sessionID,
		Actions:   []models.RowImportAction{{RowIndex: 0, Action: "update"}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)

	after := reloadMergeImportContact(t, db, existing.ID)
	require.Len(t, after.Card.ImppAddresses, 1)
	assert.Equal(t, "alice", after.Card.ImppAddresses[0].User)
}

func TestImportMerge_RealDB_VCF_SocialProfile(t *testing.T) {
	db, existing, userID := newOnlineServiceImportDB(t, "import-social-merge")
	raw := "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Alice Example\r\nN:Example;Alice;;;\r\n" +
		"EMAIL:alice@example.com\r\nSOCIALPROFILE;VALUE=text;SERVICE-TYPE=Instagram:alice\r\nEND:VCARD\r\n"

	contacts, previews, _, err := ParseVCF(strings.NewReader(raw), db, userID)
	require.NoError(t, err)
	require.Len(t, contacts, 1)
	require.Len(t, previews, 1)
	require.NotNil(t, previews[0].MergeDiff)
	assert.Contains(t, previews[0].MergeDiff.Added, models.ImportAddedValue{Kind: "online_service", Value: "Instagram: alice"})

	m := NewImportSessionManager()
	sessionID := m.CreateVCFSession(userID, contacts, previews)
	result, appErr := m.ConfirmVCF(context.Background(), db, userID, models.ImportConfirmRequest{
		SessionID: sessionID,
		Actions:   []models.RowImportAction{{RowIndex: 0, Action: "update"}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)
	assert.Equal(t, 1, result.Updated)

	reloaded := reloadMergeImportContact(t, db, existing.ID)
	require.Len(t, reloaded.Card.SocialProfiles, 1)
	assert.Equal(t, "Instagram", reloaded.Card.SocialProfiles[0].Service)
	assert.Equal(t, "alice", reloaded.Card.SocialProfiles[0].User)
	assert.Empty(t, reloaded.Card.SocialProfiles[0].URI)

	var notes []models.Note
	require.NoError(t, db.Where("contact_id = ? AND user_id = ?", existing.ID, userID).Find(&notes).Error)
	require.Len(t, notes, 1)
	assert.Contains(t, notes[0].Content, "- Social profiles: added Instagram: alice")
}

func TestImportMerge_RealDB_VCF_UsernameOnlySocialMatchesURIExport(t *testing.T) {
	db, existing, userID := newOnlineServiceImportDB(t, "import-social-resolved")
	existing.Card.SocialProfiles = []contactmodel.OnlineService{{
		ID:      "social-1",
		Service: "Instagram",
		User:    "alice",
	}}
	require.NoError(t, db.Save(existing).Error)

	raw := "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Alice Example\r\nN:Example;Alice;;;\r\n" +
		"EMAIL:alice@example.com\r\n" +
		"SOCIALPROFILE;SERVICE-TYPE=Instagram;USERNAME=alice:https://instagram.com/alice\r\nEND:VCARD\r\n"

	contacts, previews, _, err := ParseVCF(strings.NewReader(raw), db, userID)
	require.NoError(t, err)
	require.Len(t, contacts, 1)
	require.Len(t, previews, 1)
	require.NotNil(t, previews[0].MergeDiff)
	assert.Contains(t, previews[0].MergeDiff.Added,
		models.ImportAddedValue{Kind: "online_service", Value: "https://instagram.com/alice"},
		"filling the URI is a change the preview must show")

	m := NewImportSessionManager()
	sessionID := m.CreateVCFSession(userID, contacts, previews)
	result, appErr := m.ConfirmVCF(context.Background(), db, userID, models.ImportConfirmRequest{
		SessionID: sessionID,
		Actions:   []models.RowImportAction{{RowIndex: 0, Action: "update"}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)
	assert.Equal(t, 1, result.Updated)

	reloaded := reloadMergeImportContact(t, db, existing.ID)
	require.Len(t, reloaded.Card.SocialProfiles, 1)
	row := reloaded.Card.SocialProfiles[0]
	assert.Equal(t, "social-1", row.ID)
	assert.Equal(t, "Instagram", row.Service)
	assert.Equal(t, "alice", row.User)
	assert.Equal(t, "https://instagram.com/alice", row.URI)

	var notes []models.Note
	require.NoError(t, db.Where("contact_id = ? AND user_id = ?", existing.ID, userID).Find(&notes).Error)
	require.Len(t, notes, 1)
	assert.Contains(t, notes[0].Content, "- Social profiles: added https://instagram.com/alice")
}

func TestImportMerge_RealDB_VCF_SocialProfileIsIdempotent(t *testing.T) {
	db, existing, userID := newOnlineServiceImportDB(t, "import-social-idempotent")
	raw := "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Alice Example\r\nN:Example;Alice;;;\r\n" +
		"EMAIL:alice@example.com\r\nSOCIALPROFILE;VALUE=text;SERVICE-TYPE=Instagram:alice\r\nEND:VCARD\r\n"

	parseAndConfirmVCFUpdate(t, db, userID, raw)
	reloaded := reloadMergeImportContact(t, db, existing.ID)
	require.Len(t, reloaded.Card.SocialProfiles, 1)

	contacts, previews, _, err := ParseVCF(strings.NewReader(raw), db, userID)
	require.NoError(t, err)
	require.Len(t, previews, 1)
	require.NotNil(t, previews[0].MergeDiff)
	for _, added := range previews[0].MergeDiff.Added {
		assert.NotEqual(t, "online_service", added.Kind, "a repeated social profile must not be offered as an addition")
	}

	m := NewImportSessionManager()
	sessionID := m.CreateVCFSession(userID, contacts, previews)
	_, appErr := m.ConfirmVCF(context.Background(), db, userID, models.ImportConfirmRequest{
		SessionID: sessionID,
		Actions:   []models.RowImportAction{{RowIndex: 0, Action: "update"}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)

	after := reloadMergeImportContact(t, db, existing.ID)
	require.Len(t, after.Card.SocialProfiles, 1)
}

func TestMergeImportedContact_RealDB_CSVLeavesSocialProfilesUntouched(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "csv-social-unchanged.db")
	db := dbtest.NewAt(t, dbPath)
	user := models.User{Username: "csv-social-unchanged", Password: "password123!A", Email: "csv-social-unchanged@example.com"}
	require.NoError(t, db.Create(&user).Error)

	pref := 1
	want := []contactmodel.OnlineService{{
		ID:       "social-1",
		Service:  "Instagram",
		User:     "alice",
		Contexts: []string{"work"},
		Pref:     &pref,
		Label:    "social",
	}}
	existing := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&existing, &contactmodel.Record{Card: contactmodel.Card{
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{
			{Kind: "given", Value: "Alice"},
			{Kind: "surname", Value: "Example"},
		}},
		Emails:         []contactmodel.Email{{Address: "alice@example.com", Label: "home"}},
		SocialProfiles: want,
	}}, "")
	require.NoError(t, db.Create(&existing).Error)

	headers := []string{"First Name", "Last Name", "Email"}
	mappings := []models.ColumnMapping{
		{CSVColumn: "First Name", ContactField: "firstname"},
		{CSVColumn: "Last Name", ContactField: "lastname"},
		{CSVColumn: "Email", ContactField: "email", Group: 0},
	}
	incoming := BuildContactFromRow(user.ID, headers, []string{"Alice", "Example", "alice@example.com"}, mappings)

	MergeImportedContact(&existing, &incoming)
	require.NoError(t, db.Save(&existing).Error)

	reloaded := reloadMergeImportContact(t, db, existing.ID)
	assert.Equal(t, want, reloaded.Card.SocialProfiles)
}

// TestMergeImportedContact_RealDB_AddressComponentsAndSensitivity pins issue
// #4444 for the import "update" path: the Card address entry travels with its
// flat projection, and a repeated address takes the stricter sensitivity.
func TestMergeImportedContact_RealDB_AddressComponentsAndSensitivity(t *testing.T) {
	db := dbtest.New(t)
	user := createAddressTestUser(t, db, "import-address-card")

	update := func(t *testing.T, existingAddrs []contactmodel.Address, incoming *models.Contact) models.Contact {
		t.Helper()
		created := addressMergeContact(user.ID, "Ada", existingAddrs...)
		require.NoError(t, db.Create(&created).Error)
		existing := reloadAddressContact(t, db, created.ID)
		MergeImportedContact(&existing, incoming)
		require.NoError(t, db.Save(&existing).Error)
		return reloadAddressContact(t, db, created.ID)
	}
	withMeta := func(a contactmodel.Address, sensitivity, coordinates string) contactmodel.Address {
		a.Sensitivity, a.Coordinates = sensitivity, coordinates
		return a
	}

	t.Run("appended address keeps every unprojected component", func(t *testing.T) {
		incoming := addressMergeContact(user.ID, "Ada",
			addressMergeEntry("i1", "1 Main St"),
			addressMergeEntry("i2", "9 Elm Rd", unprojectedAddressComponents()...))
		stored := update(t, []contactmodel.Address{
			addressMergeEntry("e1", "1 Main St"), addressMergeEntry("e2", "2 Side St"),
		}, &incoming)

		require.Len(t, stored.Card.Addresses, 3)
		assert.Equal(t, "9 Elm Rd", stored.Addresses[2].Street)
		assert.Subset(t, stored.Card.Addresses[2].Components, unprojectedAddressComponents())
		assertDistinctAddressIDs(t, stored)

		synced := models.RecordForContactForSync(&stored, "", db)
		require.Len(t, synced.Card.Addresses, 3)
		assert.Subset(t, synced.Card.Addresses[2].Components, unprojectedAddressComponents())
	})

	t.Run("colliding ID is replaced and components are kept", func(t *testing.T) {
		incoming := addressMergeContact(user.ID, "Ada",
			addressMergeEntry("a1", "9 Elm Rd", addressComponent("building", "Tower B")))
		stored := update(t, []contactmodel.Address{addressMergeEntry("a1", "1 Main St")}, &incoming)

		require.Len(t, stored.Card.Addresses, 2)
		assert.Equal(t, "a1", stored.Card.Addresses[0].ID, "the existing address keeps its ID")
		assertDistinctAddressIDs(t, stored)
		assert.Contains(t, stored.Card.Addresses[1].Components, addressComponent("building", "Tower B"))
	})

	t.Run("duplicate fills an entry that has no unprojected components", func(t *testing.T) {
		incoming := addressMergeContact(user.ID, "Ada",
			addressMergeEntry("i1", "1 Main St", addressComponent("building", "Tower B")))
		stored := update(t, []contactmodel.Address{addressMergeEntry("e1", "1 Main St")}, &incoming)

		require.Len(t, stored.Card.Addresses, 1)
		assert.Contains(t, stored.Card.Addresses[0].Components, addressComponent("building", "Tower B"))
	})

	t.Run("duplicate never replaces existing components", func(t *testing.T) {
		incoming := addressMergeContact(user.ID, "Ada", addressMergeEntry("i1", "1 Main St",
			addressComponent("building", "Incoming House"), addressComponent("landmark", "Opposite the station")))
		stored := update(t, []contactmodel.Address{
			addressMergeEntry("e1", "1 Main St", addressComponent("building", "Existing House")),
		}, &incoming)

		require.Len(t, stored.Card.Addresses, 1)
		assert.Equal(t, addressMergeEntry("", "1 Main St", addressComponent("building", "Existing House")).Components,
			stored.Card.Addresses[0].Components)
	})

	const geoOld, geoNew = "geo:1,2", "geo:39.78,-89.65"
	for _, tc := range []struct {
		name                         string
		existing, incoming, want     string
		existingGeo, incomingGeo, wg string
	}{
		{"unset takes secret and empty coordinates are filled", "", "secret", "secret", "", geoNew, geoNew},
		{"normal takes private", "normal", "private", "private", "", "", ""},
		{"private takes secret, existing coordinates win", "private", "secret", "secret", geoOld, geoNew, geoOld},
		{"secret is not lowered by normal", "secret", "normal", "secret", "", "", ""},
		{"private is not lowered by unset", "private", "", "private", "", "", ""},
	} {
		t.Run("duplicate sensitivity: "+tc.name, func(t *testing.T) {
			building := addressComponent("building", "Existing House")
			incoming := addressMergeContact(user.ID, "Ada",
				withMeta(addressMergeEntry("i1", "1 Main St"), tc.incoming, tc.incomingGeo))
			stored := update(t, []contactmodel.Address{
				withMeta(addressMergeEntry("e1", "1 Main St", building), tc.existing, tc.existingGeo),
			}, &incoming)

			require.Len(t, stored.Addresses, 1)
			assert.Equal(t, tc.want, stored.Addresses[0].Sensitivity, "flat sensitivity")
			assert.Equal(t, tc.want, stored.Card.Addresses[0].Sensitivity, "Card sensitivity")
			assert.Equal(t, tc.wg, stored.Addresses[0].Coordinates, "flat coordinates")
			assert.Equal(t, tc.wg, stored.Card.Addresses[0].Coordinates, "Card coordinates")
			assert.Contains(t, stored.Card.Addresses[0].Components, building)
			assert.Empty(t, models.RecordForContactForSync(&stored, "", db).Card.Addresses,
				"an above-normal address must not reach a sync client")
		})
	}

	t.Run("appended entry is a deep copy", func(t *testing.T) {
		existing := addressMergeContact(user.ID, "Ada")
		pref := 1
		src := addressMergeEntry("i1", "9 Elm Rd", addressComponent("building", "Tower B"))
		src.Pref = &pref
		incoming := addressMergeContact(user.ID, "Ada", src)
		MergeImportedContact(&existing, &incoming)

		require.Len(t, existing.Card.Addresses, 1, "the Card entry is appended with the flat one")
		got := existing.Card.Addresses[0]
		require.NotNil(t, got.Pref)
		got.Components[0].Value, got.Contexts[0], *got.Pref = "changed", "changed", 99

		kept := incoming.Card.Addresses[0]
		assert.Equal(t, "9 Elm Rd", kept.Components[0].Value)
		assert.Equal(t, "private", kept.Contexts[0])
		assert.Equal(t, 1, *kept.Pref)
	})
}
