package services

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/rs/zerolog"
	zlog "github.com/rs/zerolog/log"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// The issue #4650 survivors outside the mappers: groupings, custom-field
// mapping, the source engine's smaller helpers, and the shared review/session
// helpers.

func TestMutationGroupings_DedupeIDsAndPreviewActionCounts(t *testing.T) {
	assert.Equal(t, []string{"a", "b"}, dedupeIDs([]string{"a", "", "a", "b", ""}))

	_, _, fixed := fixedAssignmentFixture(t)
	cases := []struct {
		name    string
		preview models.ImportRowPreview
		want    int
	}{
		{"add", models.ImportRowPreview{SuggestedAction: "add"}, 1},
		{"update", models.ImportRowPreview{SuggestedAction: "update"}, 1},
		{"skip", models.ImportRowPreview{SuggestedAction: "skip"}, 0},
		{"add with validation error", models.ImportRowPreview{SuggestedAction: "add", ValidationErrors: []string{"bad"}}, 0},
		{"empty action", models.ImportRowPreview{SuggestedAction: ""}, 0},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got := BuildImportFixedAssignmentPreview(fixed, []models.ImportRowPreview{tc.preview})
			require.NotNil(t, got)
			assert.Equal(t, tc.want, got.ContactCount)
			assert.Equal(t, tc.want*(len(fixed.Circles)+len(fixed.Tags)), got.MembershipCount)
		})
	}
}

func TestMutationGroupings_ResolveEmptySideSkipsThatQuery(t *testing.T) {
	t.Run("empty circle ids never query circles", func(t *testing.T) {
		db, userID, fixed := fixedAssignmentFixture(t)
		dbtest.HideTable(t, db, "circles")
		got, appErr := ResolveImportFixedAssignment(db, userID, nil, []string{fixed.Tags[0].ID})
		require.Nil(t, appErr)
		require.NotNil(t, got)
		assert.Empty(t, got.Circles)
		require.Len(t, got.Tags, 1)
		assert.Equal(t, fixed.Tags[0].ID, got.Tags[0].ID)
	})

	t.Run("empty tag ids never query tags", func(t *testing.T) {
		db, userID, fixed := fixedAssignmentFixture(t)
		dbtest.HideTable(t, db, "tags")
		got, appErr := ResolveImportFixedAssignment(db, userID, []string{fixed.Circles[0].ID}, nil)
		require.Nil(t, appErr)
		require.NotNil(t, got)
		assert.Empty(t, got.Tags)
		require.Len(t, got.Circles, 1)
		assert.Equal(t, fixed.Circles[0].ID, got.Circles[0].ID)
	})
}

func TestMutationCustomFields_ShortCircuitsAndKeyBoundaries(t *testing.T) {
	contact := &models.Contact{
		UserID:    1,
		Firstname: "Casey",
		Passthrough: contactmodel.Passthrough{VCard: []contactmodel.JCardProp{
			{Name: "x-color", Type: "text", Value: json.RawMessage(`"green"`)},
		}},
	}
	// nil db must skip the definition lookup rather than dereference it.
	got := DiscoverCustomFieldCandidates(nil, 1, contact)
	require.Len(t, got, 1)
	assert.Equal(t, "x-color", got[0].Name)

	assert.Equal(t, "fuzz", fieldKeyFromProperty("x-fuzz"))
	assert.Equal(t, "a0b", fieldKeyFromProperty("x-a0b"))
	assert.Equal(t, "a9b", fieldKeyFromProperty("x-a9b"))
	assert.Equal(t, "a_b", fieldKeyFromProperty("x-a--b"), "consecutive separators collapse to one underscore")

	db := dbtest.New(t)
	user := createImportFieldMapTestUser(t, db)
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Color", Key: "color",
		Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText,
		Projection: "vcard:X-COLOR", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	props := []contactmodel.JCardProp{{Name: "x-color", Type: "text", Value: json.RawMessage(`"green"`)}}
	plan := importFieldPlan{"x-color": def}

	promoted, notes := promoteImportedCustomFields(db, user.ID, nil, props, plan)
	assert.Empty(t, promoted)
	assert.Empty(t, notes)

	target := &models.Contact{UserID: user.ID, VCardUID: ""}
	promoted, notes = promoteImportedCustomFields(db, user.ID, target, props, plan)
	assert.Empty(t, promoted, "a target without a VCardUID cannot receive field values")
	assert.Empty(t, notes)
	var count int64
	require.NoError(t, db.Model(&models.FieldValue{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(0), count)
}

func TestMutationSourcePreviewAndTotals(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	plan := &ImportSourcePlan{System: "test"}
	c1, c2, c3 := ref("contact/1"), ref("contact/2"), ref("contact/3")
	plan.Contacts = []MappedContact{
		{Ref: c1, Record: minimalRecord("Ada", "Lovelace")},
		{Ref: c2, Record: minimalRecord("Ben", "Babbage")},
		{Ref: c3, Record: minimalRecord("Cy", "Cipher")},
	}
	plan.Activities = []MappedActivity{
		{Ref: ref("activity/1"), Contacts: []SourceRef{c1, c2}, Title: "One", Date: "2023-01-01"},
		{Ref: ref("activity/2"), Contacts: []SourceRef{c1}, Title: "Two", Date: "2023-01-02"},
	}
	plan.Reminders = []MappedReminder{{Ref: ref("reminder/1"), Contact: c2, Message: "Check", RemindAt: "2030-01-01T00:00:00Z", Recurrence: "once"}}
	plan.Gifts = []MappedGift{{Ref: ref("gift/1"), Contact: c3, Status: models.GiftStatusIdea, Description: "Book"}}
	plan.Relationships = []MappedRelationship{{Ref: ref("rel/1"), Source: c1, Target: c3, Type: "friend_of"}}

	previews := buildSourceImportPreview(db, user.ID, plan)
	require.Len(t, previews, 3)
	assert.Equal(t, models.SourceRelatedCounts{Activities: 2, Relationships: 1}, previews[0].Related)
	assert.Equal(t, models.SourceRelatedCounts{Activities: 1, Reminders: 1}, previews[1].Related)
	assert.Equal(t, models.SourceRelatedCounts{Gifts: 1, Relationships: 1}, previews[2].Related)

	rows := []models.SourceImportRowPreview{
		{ImportRowPreview: models.ImportRowPreview{RowIndex: 0}, Related: models.SourceRelatedCounts{Activities: 2, Notes: 3, Reminders: 4, Gifts: 5}},
		{ImportRowPreview: models.ImportRowPreview{RowIndex: 1, ValidationErrors: []string{"bad"}}, Related: models.SourceRelatedCounts{Activities: 7, Notes: 11, Reminders: 13, Gifts: 17}},
		{ImportRowPreview: models.ImportRowPreview{RowIndex: 2}, Related: models.SourceRelatedCounts{Activities: 19, Notes: 23, Reminders: 29, Gifts: 31}},
	}
	valid, dups, errs, totals := previewTotals(rows, 9)
	assert.Equal(t, 2, valid)
	assert.Equal(t, 0, dups)
	assert.Equal(t, 1, errs)
	assert.Equal(t, models.SourceRelatedCounts{
		Activities: 2 + 7 + 19, Notes: 3 + 11 + 23, Reminders: 4 + 13 + 29, Gifts: 5 + 17 + 31, Relationships: 9,
	}, totals)
}

func TestMutationResolveSourceContactActions_EdgeCases(t *testing.T) {
	t.Run("no update targets skips the contact query", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		dbtest.HideTable(t, db, "contacts")
		plan := &ImportSourcePlan{System: "monica", Contacts: []MappedContact{{Ref: ref("contact/1"), Record: minimalRecord("Ada", "L")}}}
		previews := []models.SourceImportRowPreview{{ImportRowPreview: models.ImportRowPreview{RowIndex: 0}}}
		actions, appErr := resolveSourceContactActions(db, user.ID, plan, previews, []models.RowImportAction{{RowIndex: 0, Action: "add"}})
		require.Nil(t, appErr)
		assert.Equal(t, SourceActionAdd, actions["contact/1"].Action)
	})

	t.Run("update without a duplicate match falls back to add", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		plan := &ImportSourcePlan{System: "monica", Contacts: []MappedContact{{Ref: ref("contact/1"), Record: minimalRecord("Ada", "L")}}}
		previews := []models.SourceImportRowPreview{{ImportRowPreview: models.ImportRowPreview{RowIndex: 0}}}
		actions, appErr := resolveSourceContactActions(db, user.ID, plan, previews, []models.RowImportAction{{RowIndex: 0, Action: "update"}})
		require.Nil(t, appErr)
		assert.Equal(t, SourceActionAdd, actions["contact/1"].Action)
	})

	t.Run("plan longer than previews does not index past previews", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		plan := &ImportSourcePlan{System: "monica", Contacts: []MappedContact{
			{Ref: ref("contact/1"), Record: minimalRecord("Ada", "L")},
			{Ref: ref("contact/2"), Record: minimalRecord("Ben", "B")},
		}}
		previews := []models.SourceImportRowPreview{{ImportRowPreview: models.ImportRowPreview{RowIndex: 0}}}
		actions, appErr := resolveSourceContactActions(db, user.ID, plan, previews, []models.RowImportAction{
			{RowIndex: 0, Action: "add"},
			{RowIndex: 1, Action: "update"},
		})
		require.Nil(t, appErr)
		assert.Equal(t, SourceActionAdd, actions["contact/1"].Action)
		assert.Equal(t, SourceActionAdd, actions["contact/2"].Action)
	})

	t.Run("resolves an update target UID", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		existing := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "L"}
		require.NoError(t, db.Create(&existing).Error)
		plan := &ImportSourcePlan{System: "monica", Contacts: []MappedContact{{Ref: ref("contact/1"), Record: minimalRecord("Ada", "L")}}}
		previews := []models.SourceImportRowPreview{{ImportRowPreview: models.ImportRowPreview{
			RowIndex:       0,
			DuplicateMatch: &models.DuplicateMatch{ExistingContactID: existing.ID},
		}}}
		actions, appErr := resolveSourceContactActions(db, user.ID, plan, previews, []models.RowImportAction{{RowIndex: 0, Action: "update"}})
		require.Nil(t, appErr)
		assert.Equal(t, SourceActionMerge, actions["contact/1"].Action)
		assert.Equal(t, existing.VCardUID, actions["contact/1"].MergeTargetUID)
	})
}

func TestMutationSourceImportResultOnlyInvalidIssuesBecomeErrors(t *testing.T) {
	report := &ImportReport{
		Issues: []ImportIssue{
			{Record: "contact/1", Field: "email", Message: "bad value", Category: ImportIssueCategoryInvalid},
			{Record: "contact/2", Field: "contact", Message: "skipped already", Category: ImportIssueCategorySkipped},
			{Record: "contact/3", Field: "field", Message: "lossy note", Category: ImportIssueCategoryLossy},
		},
	}
	res := sourceImportResultFromReport(report, 3)
	require.Len(t, res.Errors, 1)
	assert.Equal(t, "contact/1 (email): bad value", res.Errors[0])
}

func TestMutationImportCircles_BirthdayFilterAdoption(t *testing.T) {
	t.Run("non-filter mode never flags circles", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		plan := &ImportSourcePlan{
			System:             "test",
			BirthdayFilterMode: models.BirthdayFilterModeAll,
			Circles:            []MappedCircle{{Ref: ref("circle/1"), Name: "Family", BirthdayFilter: true}},
		}
		_, err := ExecuteSourceImport(db, user.ID, plan)
		require.NoError(t, err)
		var circle models.Circle
		require.NoError(t, db.Where("user_id = ? AND name = ?", user.ID, "Family").First(&circle).Error)
		assert.False(t, circle.BirthdayFilter)
	})

	t.Run("filter mode with no flagged circle keeps the account mode", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		plan := &ImportSourcePlan{
			System:             "test",
			BirthdayFilterMode: models.BirthdayFilterModeInclude,
			Circles:            []MappedCircle{{Ref: ref("circle/1"), Name: "Family", BirthdayFilter: false}},
		}
		_, err := ExecuteSourceImport(db, user.ID, plan)
		require.NoError(t, err)
		var mode string
		require.NoError(t, db.Model(&models.User{}).Where("id = ?", user.ID).Select("birthday_filter_mode").Scan(&mode).Error)
		assert.Equal(t, models.BirthdayFilterModeAll, mode)
	})

	t.Run("filter mode with a flagged circle adopts the mode", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		plan := &ImportSourcePlan{
			System:             "test",
			BirthdayFilterMode: models.BirthdayFilterModeInclude,
			Circles:            []MappedCircle{{Ref: ref("circle/1"), Name: "Family", BirthdayFilter: true}},
		}
		_, err := ExecuteSourceImport(db, user.ID, plan)
		require.NoError(t, err)
		var mode string
		require.NoError(t, db.Model(&models.User{}).Where("id = ?", user.ID).Select("birthday_filter_mode").Scan(&mode).Error)
		assert.Equal(t, models.BirthdayFilterModeInclude, mode)
		var circle models.Circle
		require.NoError(t, db.Where("user_id = ? AND name = ?", user.ID, "Family").First(&circle).Error)
		assert.True(t, circle.BirthdayFilter)
	})
}

func TestMutationImportRemindersCountIsIncremented(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	plan := &ImportSourcePlan{
		System:   "test",
		Contacts: []MappedContact{{Ref: ref("contact/1"), Record: minimalRecord("Ada", "Lovelace")}},
		Reminders: []MappedReminder{{
			Ref: ref("reminder/1"), Contact: ref("contact/1"), Message: "Call",
			RemindAt: "2030-01-01T00:00:00Z", Recurrence: "once",
		}},
	}
	report, err := ExecuteSourceImport(db, user.ID, plan)
	require.NoError(t, err)
	assert.Equal(t, 1, report.RemindersCreated)
	var count int64
	require.NoError(t, db.Model(&models.Reminder{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(1), count)
}

func TestMutationPersistImportedFieldOverridesEmptyInputIsNoOp(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.ContactFieldOverride{
		UserID: user.ID, ContactVCardUID: contact.VCardUID, FieldKey: "emails", State: models.FieldStateShow,
	}).Error)

	err := persistImportedFieldOverrides(db, user.ID, contact.VCardUID, &MappedContact{})
	require.NoError(t, err)
	var count int64
	require.NoError(t, db.Model(&models.ContactFieldOverride{}).
		Where("user_id = ? AND contact_vcard_uid = ?", user.ID, contact.VCardUID).Count(&count).Error)
	assert.Equal(t, int64(1), count, "empty input must not clear an existing override")
}

func TestMutationValidateMappedContactNameRules(t *testing.T) {
	assert.Equal(t, []string{"contact has no usable name"}, validateMappedContact(&models.Contact{}))

	lastOnly := validateMappedContact(&models.Contact{Lastname: "Solo"})
	assert.NotContains(t, lastOnly, "contact has no usable name")
	assert.Equal(t, ValidateImportedContact(&models.Contact{Lastname: "Solo"}), lastOnly)

	nickOnly := validateMappedContact(&models.Contact{Nickname: "Nick"})
	assert.NotContains(t, nickOnly, "contact has no usable name")
	assert.Equal(t, ValidateImportedContact(&models.Contact{Nickname: "Nick"}), nickOnly)
}

func TestMutationMergeSourceContact_LabelAndFavorite(t *testing.T) {
	t.Run("system label is capitalized exactly", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		existing := models.Contact{UserID: user.ID, Firstname: "Old"}
		require.NoError(t, db.Create(&existing).Error)

		report := &ImportReport{}
		mc := &MappedContact{Ref: ref("contact/1"), Record: minimalRecord("New", "Name")}
		_, _, err := mergeSourceContact(db, user.ID, "monica", mc, &models.Contact{Firstname: "New"}, existing.VCardUID, false, report)
		require.NoError(t, err)
		var note models.Note
		require.NoError(t, db.Where("user_id = ? AND contact_id = ?", user.ID, existing.ID).First(&note).Error)
		assert.True(t, strings.HasPrefix(note.Content, "Monica Import updated this contact."),
			"note must start with the capitalized system label, got %q", note.Content)
	})

	t.Run("empty system label does not panic", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		existing := models.Contact{UserID: user.ID, Firstname: "Old"}
		require.NoError(t, db.Create(&existing).Error)

		report := &ImportReport{}
		mc := &MappedContact{Ref: ref("contact/1"), Record: minimalRecord("New", "")}
		_, _, err := mergeSourceContact(db, user.ID, "", mc, &models.Contact{Firstname: "New"}, existing.VCardUID, false, report)
		require.NoError(t, err)
	})

	t.Run("self merge ORs the favorite flag", func(t *testing.T) {
		for _, tc := range []struct {
			name     string
			existing bool
			incoming bool
			want     bool
		}{
			{"false plus true", false, true, true},
			{"true plus false", true, false, true},
		} {
			t.Run(tc.name, func(t *testing.T) {
				db := setupSourceImportTestDB(t)
				user := createSourceImportUser(t, db)
				existing := models.Contact{UserID: user.ID, Firstname: "Me", IsFavorite: tc.existing}
				require.NoError(t, db.Create(&existing).Error)
				report := &ImportReport{}
				mc := &MappedContact{Ref: ref("contact/1"), Record: minimalRecord("Me", ""), Favorite: tc.incoming}
				_, _, err := mergeSourceContact(db, user.ID, "monica", mc, &models.Contact{Firstname: "Me"}, existing.VCardUID, true, report)
				require.NoError(t, err)
				var stored models.Contact
				require.NoError(t, db.First(&stored, existing.ID).Error)
				assert.Equal(t, tc.want, stored.IsFavorite)
			})
		}
	})
}

func TestMutationCarrySelfNeutralMembersPhotoRule(t *testing.T) {
	existing := &models.Contact{Photo: "old.jpg", PhotoThumbnail: "old-thumb"}
	incoming := &models.Contact{Photo: "new.jpg", PhotoThumbnail: "new-thumb"}
	carrySelfNeutralMembers(existing, incoming)
	assert.Equal(t, "old.jpg", existing.Photo)
	assert.Equal(t, "old-thumb", existing.PhotoThumbnail)

	empty := &models.Contact{}
	carrySelfNeutralMembers(empty, incoming)
	assert.Equal(t, "new.jpg", empty.Photo)
	assert.Equal(t, "new-thumb", empty.PhotoThumbnail)
}

func TestMutationImportedPhotoFilesDiscardKeepsOtherEntries(t *testing.T) {
	w := &importedPhotoFiles{dir: t.TempDir(), files: []string{"a.jpg", "b.jpg", "c.jpg"}}
	w.discard("b.jpg")
	assert.Equal(t, []string{"a.jpg", "c.jpg"}, w.files)
	w.discard("a.jpg")
	assert.Equal(t, []string{"c.jpg"}, w.files)
}

func TestMutationPhotoRemoveHelpersLogOnFilesystemFailure(t *testing.T) {
	makeNonEmptyDir := func(t *testing.T, dir, name string) {
		t.Helper()
		require.NoError(t, os.MkdirAll(filepath.Join(dir, name, "inner"), 0o750))
	}
	captureLog := func(t *testing.T) *bytes.Buffer {
		t.Helper()
		var buf bytes.Buffer
		old := zlog.Logger
		oldLevel := zerolog.GlobalLevel()
		zlog.Logger = zerolog.New(&buf)
		zerolog.SetGlobalLevel(zerolog.DebugLevel)
		t.Cleanup(func() {
			zlog.Logger = old
			zerolog.SetGlobalLevel(oldLevel)
		})
		return &buf
	}

	t.Run("importedPhotoFiles.remove", func(t *testing.T) {
		buf := captureLog(t)
		dir := t.TempDir()
		makeNonEmptyDir(t, dir, "sub")
		w := &importedPhotoFiles{dir: dir}
		w.remove("sub")
		assert.Contains(t, buf.String(), "could not remove orphaned import photo")
	})

	t.Run("removeOrphanedPhoto", func(t *testing.T) {
		buf := captureLog(t)
		dir := t.TempDir()
		makeNonEmptyDir(t, dir, "sub")
		removeOrphanedPhoto(dir, "sub")
		assert.Contains(t, buf.String(), "could not remove orphaned import photo")
	})
}
