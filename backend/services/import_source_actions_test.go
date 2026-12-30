package services

import (
	"context"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// The per-contact action map (issues #549/#550) lets an import assistant's
// review step exclude a contact or merge it into an existing local one,
// instead of the all-or-nothing "create every contact" ExecuteSourceImport
// keeps.

func TestExecuteSourceImportWithActions_SkipExcludesContactAndItsGraph(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	plan := &ImportSourcePlan{System: "monica"}
	plan.Contacts = []MappedContact{
		{Ref: ref("contact/1"), Record: minimalRecord("Ada", "Lovelace")},
		{Ref: ref("contact/2"), Record: minimalRecord("Ben", "Babbage")},
	}
	plan.Notes = []MappedNote{{Ref: ref("note/1"), Contact: ref("contact/1"), Content: "hi", Date: "2023-01-01T00:00:00Z"}}
	plan.Relationships = []MappedRelationship{{
		Ref: ref("rel/1"), Source: ref("contact/1"), Target: ref("contact/2"), Type: "friend_of",
	}}

	actions := map[string]SourceContactAction{
		"contact/1": {Action: SourceActionSkip},
	}
	report, ids, err := ExecuteSourceImportWithActions(context.Background(), db, user.ID, plan, actions, nil)
	require.NoError(t, err)

	assert.Equal(t, 1, report.ContactsCreated)
	assert.Equal(t, 1, report.ContactsSkipped)
	assert.Equal(t, 0, report.ContactsUpdated)
	assert.Equal(t, 0, report.NotesCreated, "a note on a skipped contact is not created")
	assert.Equal(t, 0, report.RelationshipsCreated, "an edge to a skipped contact is not created")

	_, hasSkipped := ids["contact/1"]
	assert.False(t, hasSkipped)
	_, hasCreated := ids["contact/2"]
	assert.True(t, hasCreated)

	var count int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(1), count)

	// The skip and its knock-on drops are all named on the report.
	var skipped, dropped bool
	for _, iss := range report.Issues {
		if iss.Category == ImportIssueCategorySkipped && strings.Contains(iss.Record, "contact/1") {
			skipped = true
		}
		if iss.Category == ImportIssueCategoryUnsupported {
			dropped = true
		}
	}
	assert.True(t, skipped, "the excluded contact is named")
	assert.True(t, dropped, "graph entities referencing it are named, not silently dropped")
}

func TestExecuteSourceImportWithActions_MergeIntoExistingContact(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	existing := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "WrongName"}
	require.NoError(t, db.Create(&existing).Error)
	require.NotEmpty(t, existing.VCardUID)

	plan := &ImportSourcePlan{System: "monica"}
	plan.Contacts = []MappedContact{
		{Ref: ref("contact/1"), Record: minimalRecord("Ada", "Lovelace")},
	}
	plan.Notes = []MappedNote{{Ref: ref("note/1"), Contact: ref("contact/1"), Content: "met at a talk", Date: "2023-05-01T00:00:00Z"}}

	actions := map[string]SourceContactAction{
		"contact/1": {Action: SourceActionMerge, MergeTargetUID: existing.VCardUID},
	}
	report, ids, err := ExecuteSourceImportWithActions(context.Background(), db, user.ID, plan, actions, nil)
	require.NoError(t, err)

	assert.Equal(t, 0, report.ContactsCreated)
	assert.Equal(t, 1, report.ContactsUpdated)

	// No new contact row; the existing one took the mapped surname.
	var count int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(1), count)
	var merged models.Contact
	require.NoError(t, db.First(&merged, existing.ID).Error)
	assert.Equal(t, "Lovelace", merged.Lastname)

	// A merge note documents the change; the imported note resolves onto the
	// merged contact.
	var mergeNotes int64
	require.NoError(t, db.Model(&models.Note{}).Where("contact_id = ? AND content LIKE ?", existing.ID, "Monica%").Count(&mergeNotes).Error)
	assert.Equal(t, int64(1), mergeNotes)
	assert.Equal(t, 1, report.NotesCreated)

	// The idempotency ledger records the merge so a re-run skips it.
	var links int64
	require.NoError(t, db.Model(&models.ImportSourceLink{}).
		Where("user_id = ? AND system = ? AND external_id = ?", user.ID, "monica", "contact/1").
		Count(&links).Error)
	assert.Equal(t, int64(1), links)

	assert.Equal(t, existing.ID, ids["contact/1"])
}

func TestExecuteSourceImportWithActions_MergeTargetNotFound(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	plan := &ImportSourcePlan{System: "monica"}
	plan.Contacts = []MappedContact{
		{Ref: ref("contact/1"), Record: minimalRecord("Ada", "Lovelace")},
	}
	// Both an unresolvable UID and an empty UID are named failures, not crashes.
	for _, target := range []string{"does-not-exist", ""} {
		actions := map[string]SourceContactAction{
			"contact/1": {Action: SourceActionMerge, MergeTargetUID: target},
		}
		report, _, err := ExecuteSourceImportWithActions(context.Background(), db, user.ID, plan, actions, nil)
		require.NoError(t, err)

		assert.Equal(t, 0, report.ContactsCreated)
		assert.Equal(t, 0, report.ContactsUpdated)

		var count int64
		require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", user.ID).Count(&count).Error)
		assert.Equal(t, int64(0), count)

		var named bool
		for _, iss := range report.Issues {
			if iss.Category == ImportIssueCategoryInvalid && strings.Contains(iss.Record, "contact/1") {
				named = true
			}
		}
		assert.True(t, named, "target %q must be a named failure", target)
	}
}

func TestExecuteSourceImportWithActions_NilActionsCreatesEveryContact(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	plan := &ImportSourcePlan{System: "monica"}
	plan.Contacts = []MappedContact{
		{Ref: ref("contact/1"), Record: minimalRecord("Ada", "Lovelace")},
		{Ref: ref("contact/2"), Record: minimalRecord("Ben", "Babbage")},
	}
	report, ids, err := ExecuteSourceImportWithActions(context.Background(), db, user.ID, plan, nil, nil)
	require.NoError(t, err)
	assert.Equal(t, 2, report.ContactsCreated)
	assert.Len(t, ids, 2)
}

func TestExecuteSourceImportWithActions_ProgressAndCancel(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	plan := &ImportSourcePlan{System: "monica"}
	for i := 0; i < 5; i++ {
		plan.Contacts = append(plan.Contacts, MappedContact{
			Ref:    ref("contact/" + string(rune('a'+i))),
			Record: minimalRecord("Given"+string(rune('a'+i)), "Surname"),
		})
	}

	// Progress advances.
	var lastDone, lastTotal int
	report, _, err := ExecuteSourceImportWithActions(context.Background(), db, user.ID, plan, nil,
		func(done, total int) { lastDone, lastTotal = done, total })
	require.NoError(t, err)
	assert.Equal(t, 5, report.ContactsCreated)
	assert.Equal(t, lastTotal, lastDone, "progress ends at total")
	assert.Equal(t, len(plan.Contacts)+importGraphKinds, lastTotal)
}

func TestExecuteSourceImportWithActions_CancelledContextPersistsNothing(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	plan := &ImportSourcePlan{System: "monica"}
	plan.Contacts = []MappedContact{
		{Ref: ref("contact/1"), Record: minimalRecord("Ada", "Lovelace")},
		{Ref: ref("contact/2"), Record: minimalRecord("Ben", "Babbage")},
	}

	ctx, cancel := context.WithCancel(context.Background())
	cancel() // already cancelled before the run starts

	_, _, err := ExecuteSourceImportWithActions(ctx, db, user.ID, plan, nil, nil)
	require.ErrorIs(t, err, context.Canceled)

	var count int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(0), count, "a cancelled import leaves no partial rows")
	var links int64
	require.NoError(t, db.Model(&models.ImportSourceLink{}).Where("user_id = ?", user.ID).Count(&links).Error)
	assert.Equal(t, int64(0), links)
}

// TestImportGraphKindsMatchesPass2 pins importGraphKinds against the real
// number of pass-2 entity-kind calls, so the progress bar's total stays right
// if a kind is added.
func TestImportGraphKindsMatchesPass2(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	plan := &ImportSourcePlan{System: "monica", Contacts: []MappedContact{
		{Ref: ref("contact/1"), Record: minimalRecord("Ada", "Lovelace")},
	}}
	var maxTotal int
	_, _, err := ExecuteSourceImportWithActions(context.Background(), db, user.ID, plan, nil,
		func(done, total int) { maxTotal = total })
	require.NoError(t, err)
	assert.Equal(t, 1+importGraphKinds, maxTotal)
}

func TestMergeSourceContact_NeutralOnlyContentIsCarriedNotBlanketLossy(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	existing := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "L"}
	require.NoError(t, db.Create(&existing).Error)

	rec := minimalRecord("Ada", "Lovelace")
	rec.Card.SpeakToAs = &contactmodel.SpeakToAs{
		Pronouns: []contactmodel.Pronouns{{Pronouns: "she/her"}},
	}
	rec.Card.Notes = []contactmodel.Note{{Note: "a source note"}}
	plan := &ImportSourcePlan{System: "monica", Contacts: []MappedContact{
		{Ref: ref("contact/1"), Record: rec},
	}}
	actions := map[string]SourceContactAction{
		"contact/1": {Action: SourceActionMerge, MergeTargetUID: existing.VCardUID},
	}
	report, _, err := ExecuteSourceImportWithActions(context.Background(), db, user.ID, plan, actions, nil)
	require.NoError(t, err)
	assert.Equal(t, 1, report.ContactsUpdated)
	for _, iss := range report.Issues {
		assert.NotEqual(t, ImportIssueCategoryLossy, iss.Category, "content that was carried must not be reported as a blanket loss: %+v", report.Issues)
	}

	var stored models.Contact
	require.NoError(t, db.First(&stored, existing.ID).Error)
	require.NotNil(t, stored.Card.SpeakToAs)
	require.Len(t, stored.Card.SpeakToAs.Pronouns, 1)
	assert.Equal(t, "she/her", stored.Card.SpeakToAs.Pronouns[0].Pronouns)
	require.Len(t, stored.Card.Notes, 1)
	assert.Equal(t, "a source note", stored.Card.Notes[0].Note)
}

func TestMergeSourceContact_NotCarriedValueIsReportedLossy(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	existing := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&existing, &contactmodel.Record{
		Card: contactmodel.Card{
			Name:      &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "L"}}},
			SpeakToAs: &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "they/them"}}},
		},
	}, "")
	require.NoError(t, db.Create(&existing).Error)

	rec := minimalRecord("Ada", "Lovelace")
	rec.Card.SpeakToAs = &contactmodel.SpeakToAs{
		Pronouns: []contactmodel.Pronouns{{Pronouns: "she/her"}},
	}
	plan := &ImportSourcePlan{System: "monica", Contacts: []MappedContact{
		{Ref: ref("contact/1"), Record: rec},
	}}
	actions := map[string]SourceContactAction{
		"contact/1": {Action: SourceActionMerge, MergeTargetUID: existing.VCardUID},
	}
	report, _, err := ExecuteSourceImportWithActions(context.Background(), db, user.ID, plan, actions, nil)
	require.NoError(t, err)
	assert.Equal(t, 1, report.ContactsUpdated)

	var lossy bool
	for _, iss := range report.Issues {
		if iss.Category == ImportIssueCategoryLossy && strings.Contains(iss.Message, "she/her") {
			lossy = true
		}
	}
	assert.True(t, lossy, "a conflicting pronouns value must be named as lossy: %+v", report.Issues)
	var stored models.Contact
	require.NoError(t, db.First(&stored, existing.ID).Error)
	require.NotNil(t, stored.Card.SpeakToAs)
	require.Len(t, stored.Card.SpeakToAs.Pronouns, 1)
	assert.Equal(t, "they/them", stored.Card.SpeakToAs.Pronouns[0].Pronouns)
}

// TestMergeSourceContact_AddressComponentsAndSensitivity pins issue #4444 for
// the source-import merge. The "Me" contact is covered separately because it
// runs the flat merge without going through MergeImportedContact.
func TestMergeSourceContact_AddressComponentsAndSensitivity(t *testing.T) {
	for _, self := range []bool{false, true} {
		name := "ordinary contact"
		if self {
			name = "self contact"
		}
		t.Run(name, func(t *testing.T) {
			db := setupSourceImportTestDB(t)
			user := createSourceImportUser(t, db)
			existing := addressMergeContact(user.ID, "Ada",
				addressMergeEntry("e1", "1 Main St", addressComponent("building", "Existing House")))
			require.NoError(t, db.Create(&existing).Error)

			rec := minimalRecord("Ada", "Lovelace")
			secret := addressMergeEntry("i1", "1 Main St")
			secret.Sensitivity = models.RelationshipSensitivitySecret
			rec.Card.Addresses = []contactmodel.Address{
				secret, addressMergeEntry("i2", "9 Elm Rd", addressComponent("building", "Elm House")),
			}
			plan := &ImportSourcePlan{System: "monica", Contacts: []MappedContact{{Ref: ref("contact/1"), Record: rec}}}
			if self {
				plan.SelfContact = ref("contact/1")
				require.NoError(t, db.Model(&user).Update("self_contact_vcard_uid", existing.VCardUID).Error)
			}
			report, _, err := ExecuteSourceImportWithActions(context.Background(), db, user.ID, plan,
				map[string]SourceContactAction{
					"contact/1": {Action: SourceActionMerge, MergeTargetUID: existing.VCardUID},
				}, nil)
			require.NoError(t, err)
			require.Equal(t, 1, report.ContactsUpdated)

			stored := reloadAddressContact(t, db, existing.ID)
			require.Len(t, stored.Addresses, 2)
			assert.Equal(t, models.RelationshipSensitivitySecret, stored.Addresses[0].Sensitivity)
			assert.Equal(t, models.RelationshipSensitivitySecret, stored.Card.Addresses[0].Sensitivity)
			assert.Contains(t, stored.Card.Addresses[0].Components, addressComponent("building", "Existing House"))
			assert.Contains(t, stored.Card.Addresses[1].Components, addressComponent("building", "Elm House"))

			synced := models.RecordForContactForSync(&stored, "", db)
			require.Len(t, synced.Card.Addresses, 1, "only the normal address syncs")
			assert.Contains(t, synced.Card.Addresses[0].Components, addressComponent("building", "Elm House"))
		})
	}
}
