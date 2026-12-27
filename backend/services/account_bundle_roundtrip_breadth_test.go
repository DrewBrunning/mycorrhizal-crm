package services

import (
	"bytes"
	"context"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/imaging"
	"mycorrhizal/internal/bundlecoverage"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #3494 (part of #3462): the declarative completeness test says which
// models the account bundle covers, but never proves the export/import path
// actually reproduces them. This test seeds one row in every covered table
// (the seedFullAccount union plus the rows it does not seed: attachment
// metadata, per-contact field overrides and one gallery image per owner kind),
// exports the bundle, imports it into a second user, and asserts per-table row
// counts plus representative content.
//
// The model list is shared with models/account_bundle_completeness_test.go via
// internal/bundlecoverage, so adding a model to models.bundleCovered without
// seeding it here fails; seeding it without import support fails the count.
//
// One deliberate exception: Attachment is export-only in bundle v1 (metadata
// without bytes), recorded as ExportOnly in the registry.

// bundleBreadthModels maps every covered model name to a value the count query
// can parse. A new bundleCovered model must be added here (and seeded below).
var bundleBreadthModels = map[string]any{
	"Activity":              &models.Activity{},
	"Attachment":            &models.Attachment{},
	"CadencePolicy":         &models.CadencePolicy{},
	"Circle":                &models.Circle{},
	"CircleMember":          &models.CircleMember{},
	"Contact":               &models.Contact{},
	"ContactFieldOverride":  &models.ContactFieldOverride{},
	"ContactTag":            &models.ContactTag{},
	"ConversationAgenda":    &models.ConversationAgenda{},
	"DataDecayPolicy":       &models.DataDecayPolicy{},
	"Entity":                &models.Entity{},
	"ContactEntityLink":     &models.ContactEntityLink{},
	"FieldDefinition":       &models.FieldDefinition{},
	"FieldValue":            &models.FieldValue{},
	"Gift":                  &models.Gift{},
	"Household":             &models.Household{},
	"HouseholdMember":       &models.HouseholdMember{},
	"LifeEvent":             &models.LifeEvent{},
	"Note":                  &models.Note{},
	"ActivityImage":         &models.ActivityImage{},
	"NoteImage":             &models.NoteImage{},
	"ContactImage":          &models.ContactImage{},
	"OccasionEvent":         &models.OccasionEvent{},
	"OccasionEventAttendee": &models.OccasionEventAttendee{},
	"OccasionObligation":    &models.OccasionObligation{},
	"Preference":            &models.Preference{},
	"RelationshipEdge":      &models.RelationshipEdge{},
	"Reminder":              &models.Reminder{},
	"ReminderCompletion":    &models.ReminderCompletion{},
	"Tag":                   &models.Tag{},
}

// seedBundleBreadthExtras creates the covered models seedFullAccount does not:
// one attachment (metadata only), the per-contact visibility overrides, and
// one gallery image for each owner kind. It also sets the account display
// preferences so the top-level bundle fields are exercised.
func seedBundleBreadthExtras(t *testing.T, db *gorm.DB, user models.User, seed bundleSeed, marker string) imaging.Store {
	t.Helper()

	ada := seed.Contacts[0]
	require.NoError(t, db.Create(&models.Attachment{
		UserID: user.ID, ContactVCardUID: ada.VCardUID, StoredName: "stored-" + marker,
		OriginalName: "breadth.pdf", ContentType: "application/pdf", SizeBytes: 42,
	}).Error)
	require.NoError(t, ReplaceContactFieldOverrides(db, user.ID, ada.VCardUID, models.ContactFieldVisibilityInput{
		Overrides: map[string]string{"emails": "hide", "suffix": "show"}, HideEmpty: "hide",
	}))
	require.NoError(t, db.Model(&models.User{}).Where("id = ?", user.ID).
		Updates(map[string]any{"time_format": "24h", "hide_empty_fields": true, "birthday_filter_mode": models.BirthdayFilterModeExclude}).Error)
	// Issue #3441: one circle is selected in the birthday filter.
	require.NoError(t, db.Model(&models.Circle{}).Where("user_id = ?", user.ID).
		Limit(1).UpdateColumn("birthday_filter", true).Error)

	var note models.Note
	require.NoError(t, db.Where("user_id = ? AND content = ?", user.ID, "note-"+marker).First(&note).Error)
	var activity models.Activity
	require.NoError(t, db.Where("user_id = ? AND title = ?", user.ID, "activity-"+marker).First(&activity).Error)

	store := imaging.Store{Dir: t.TempDir()}
	_, err := ContactImageService(db, store, 10, 50_000_000, 20<<20, UserQuota{}).
		Upload(context.Background(), user.ID, OwnerRef{ID: ada.ID, UID: ada.VCardUID}, bytes.NewReader(imageTestJPEGVariant(t, 11)))
	require.NoError(t, err)
	_, err = NoteImageService(db, store, 10, 50_000_000, 20<<20, UserQuota{}).
		Upload(context.Background(), user.ID, OwnerRef{ID: note.ID, UID: note.UUID}, bytes.NewReader(imageTestJPEGVariant(t, 12)))
	require.NoError(t, err)
	_, err = ActivityImageService(db, store, 10, 50_000_000, 20<<20, UserQuota{}).
		Upload(context.Background(), user.ID, OwnerRef{ID: activity.ID, UID: activity.UUID}, bytes.NewReader(imageTestJPEGVariant(t, 13)))
	require.NoError(t, err)
	return store
}

func bundleTableFor(t *testing.T, db *gorm.DB, model any) string {
	t.Helper()
	stmt := &gorm.Statement{DB: db}
	require.NoError(t, stmt.Parse(model))
	return stmt.Schema.Table
}

func bundleUserRowCount(t *testing.T, db *gorm.DB, model any, userID uint) int64 {
	t.Helper()
	var n int64
	require.NoError(t, db.Model(model).Where("user_id = ?", userID).Count(&n).Error)
	return n
}

func TestAccountBundle_RoundTripEveryCoveredModel(t *testing.T) {
	useFakeClock(t, svcT0)
	ownerDB := dbtest.New(t)
	targetDB := dbtest.New(t)
	owner := bundleTestUser(t, ownerDB, "bundle-breadth-owner")
	target := bundleTestUser(t, targetDB, "bundle-breadth-target")

	seed := seedFullAccount(t, ownerDB, owner, "BREADTH")
	imageStore := seedBundleBreadthExtras(t, ownerDB, owner, seed, "BREADTH")
	targetPhotoDir := useBundlePhotoDir(t)
	targetImageDir := t.TempDir()

	exported, stats, err := BuildAccountBundleWithImages(ownerDB, owner.ID, seed.PhotoDir,
		BundleImageExport{Store: imageStore, MaxBundleBytes: MaxMycorrhizalBundleSize})
	require.NoError(t, err)
	require.Equal(t, 3, stats.ImagesEmbedded)
	require.Zero(t, stats.ImagesOmitted)

	report, refToID, err := ExecuteSourceImportWithActions(t.Context(), targetDB, target.ID,
		MapAccountBundle(exported), map[string]SourceContactAction{}, nil)
	require.NoError(t, err)
	require.Equal(t, []ImportIssue{{
		Record: "Dr Ada Q BREADTH Jr", Field: "attachment", Category: ImportIssueCategoryUnsupported,
		Message: `the file "breadth.pdf" is not part of the bundle and was not moved`,
	}}, report.Issues, "a clean round-trip import reports only the attachment the bundle cannot carry")

	// Gallery images land after the entity import, exactly as the real bundle
	// session does (mycorrhizal_import_session.go runImport).
	mainByContact := map[string]string{}
	for _, c := range exported.Plan.Contacts {
		if c.MainImage != "" {
			mainByContact[c.UID] = c.MainImage
		}
	}
	imgResult := ImportBundleImages(t.Context(), targetDB, BundleImageImport{Config: config.Config{
		ImagesDir: targetImageDir, ProfilePhotoDir: targetPhotoDir,
		ImageMaxPixels: 50_000_000, ImageMaxUploadMB: 20,
		ImageMaxPerNote: 10, ImageMaxPerActivity: 10, ImageMaxPerContact: 50,
	}}, target.ID, exported.Images, mainByContact, refToID)
	require.Equal(t, 3, imgResult.Created)
	require.Zero(t, imgResult.Rejected)
	require.Zero(t, imgResult.Skipped)

	reexported, _, err := BuildAccountBundleWithImages(targetDB, target.ID, targetPhotoDir,
		BundleImageExport{Store: imaging.Store{Dir: targetImageDir}, MaxBundleBytes: MaxMycorrhizalBundleSize})
	require.NoError(t, err)
	require.Equal(t, 3, len(reexported.Images))

	// Per-table row counts for every covered model. Every source table must be
	// non-empty (a fixture that forgot a model fails here), and every restored
	// table must match on the destination.
	seen := map[string]bool{}
	for _, table := range bundlecoverage.Tables {
		model, ok := bundleBreadthModels[table.Model]
		require.True(t, ok, "covered model %s has no count model; add it to bundleBreadthModels and seed a row", table.Model)
		require.False(t, seen[table.Model], "covered model %s is listed twice", table.Model)
		seen[table.Model] = true

		require.Equal(t, table.Table, bundleTableFor(t, ownerDB, model),
			"bundlecoverage table name for %s is stale", table.Model)

		source := bundleUserRowCount(t, ownerDB, model, owner.ID)
		require.Positive(t, source, "the fixture seeded no row in covered table %s (%s)", table.Table, table.Model)

		targetCount := bundleUserRowCount(t, targetDB, model, target.ID)
		if table.ExportOnly {
			assert.Zero(t, targetCount,
				"%s (%s) is export-only and must not be recreated on import", table.Table, table.Model)
			continue
		}
		assert.Equal(t, source, targetCount,
			"table %s (%s) must round-trip row for row", table.Table, table.Model)
	}
	require.Len(t, seen, len(bundleBreadthModels),
		"bundleBreadthModels lists a model that is no longer bundle-covered")

	assertBundleBreadthContent(t, exported, reexported, targetDB, owner, target, seed)
}

// assertBundleBreadthContent proves the counts are not the only thing that
// survived: the whole re-exported plan is equal, and named fields from each
// family are checked explicitly.
func assertBundleBreadthContent(t *testing.T, exported, reexported *models.AccountBundle, targetDB *gorm.DB, owner, target models.User, seed bundleSeed) {
	t.Helper()

	// Stronger than a sample: every carried field and every remapped reference.
	require.Equal(t, canonicalPlanJSON(t, exported), canonicalPlanJSON(t, reexported),
		"the re-exported plan must equal the exported plan")

	// Attachment metadata is carried; its bytes (and therefore a destination
	// row) are deliberately omitted in v1.
	require.Len(t, exported.Attachments, 1)
	att := exported.Attachments[0]
	assert.Equal(t, "breadth.pdf", att.OriginalName)
	assert.Equal(t, "application/pdf", att.ContentType)
	assert.EqualValues(t, 42, att.SizeBytes)
	assert.Equal(t, seed.Contacts[0].VCardUID, att.ContactVCardUID)
	assert.True(t, exported.Omitted.Attachments)

	// Images: the full variant travels for every owner kind, and the
	// destination re-exports the landed images.
	require.Len(t, exported.Images, 3)
	kinds := map[string]bool{}
	for _, im := range exported.Images {
		kinds[im.OwnerKind] = true
		assert.NotEmpty(t, im.Data, "the full image variant must be embedded")
		assert.NotEmpty(t, im.Owner, "images reference their owner by portable id")
	}
	assert.True(t, kinds["contact"] && kinds["note"] && kinds["activity"])

	// Per-contact field visibility landed on the stable contact uid.
	var importedAda models.Contact
	require.NoError(t, targetDB.Where("user_id = ? AND vcard_uid = ?", target.ID, seed.Contacts[0].VCardUID).First(&importedAda).Error)
	visibility, err := GetContactFieldVisibility(targetDB, target.ID, importedAda.VCardUID)
	require.NoError(t, err)
	assert.Equal(t, map[string]string{"emails": "hide", "suffix": "show"}, visibility.Overrides)
	assert.Equal(t, models.FieldStateHide, visibility.HideEmpty)

	// One named field per entity family, so a future regression names the
	// table that changed rather than only an opaque plan diff.
	var note models.Note
	require.NoError(t, targetDB.Where("user_id = ? AND content = ?", target.ID, "note-BREADTH").First(&note).Error)
	require.NotNil(t, note.ContactID)
	assert.Equal(t, importedAda.ID, *note.ContactID, "the note's contact reference must resolve")

	var member models.HouseholdMember
	require.NoError(t, targetDB.Where("user_id = ?", target.ID).First(&member).Error)
	assert.Equal(t, "head", member.Role)

	var tag models.Tag
	require.NoError(t, targetDB.Where("user_id = ? AND name = ?", target.ID, "tag-BREADTH").First(&tag).Error)

	var def models.FieldDefinition
	require.NoError(t, targetDB.Where("user_id = ? AND key = ?", target.ID, "zodiac_BREADTH").First(&def).Error)
	assert.Equal(t, "Travel profile", def.Group)

	var entity models.Entity
	require.NoError(t, targetDB.Where("user_id = ? AND name = ?", target.ID, "Acme-BREADTH").First(&entity).Error)
	assert.Equal(t, models.RelationshipSensitivityNormal, entity.Sensitivity)

	var gift models.Gift
	require.NoError(t, targetDB.Where("user_id = ? AND description = ?", target.ID, "gift-BREADTH").First(&gift).Error)
	assert.EqualValues(t, 1234, gift.ValueCents)
	assert.Equal(t, "EUR", gift.Currency)

	var relationship models.RelationshipEdge
	require.NoError(t, targetDB.Where("user_id = ? AND type = ?", target.ID, "friend_of").First(&relationship).Error)
	assert.Equal(t, models.RelationshipStatusConfirmed, relationship.Status)
	assert.Equal(t, "chosen", relationship.Metadata["kind"])

	var reminder models.Reminder
	require.NoError(t, targetDB.Where("user_id = ? AND message = ?", target.ID, "reminder-BREADTH").First(&reminder).Error)
	assert.Equal(t, "weekly", reminder.Recurrence)

	var attendee models.OccasionEventAttendee
	require.NoError(t, targetDB.Where("user_id = ?", target.ID).First(&attendee).Error)
	assert.Equal(t, models.OccasionEventRSVPAccepted, attendee.RSVP)

	// Account-level fields outside the plan.
	assert.Equal(t, "24h", reexported.TimeFormat)
	assert.True(t, reexported.HideEmptyFields)

	// Issue #3441: the birthday filter (mode + selected circle) survives a
	// restore into a fresh account, whose circles get new ids.
	assert.Equal(t, models.BirthdayFilterModeExclude, exported.BirthdayFilterMode)
	assert.Equal(t, models.BirthdayFilterModeExclude, reexported.BirthdayFilterMode)
	restored, err := LoadBirthdayFilter(targetDB, target.ID)
	require.NoError(t, err)
	assert.Equal(t, models.BirthdayFilterModeExclude, restored.Mode)
	assert.Len(t, restored.CircleIDs, 1, "exactly the selected circle is flagged on the destination")
	assert.Equal(t, exported.SelfContactUID, reexported.SelfContactUID,
		"the self contact pointer must survive")
}
