package services_test

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"testing"
	"time"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Tests for the shared note/activity write services and conditional-write
// helper (issue #3349, ADR 0047 §3). The REST-vs-service identity of the
// validation/ownership behaviour is pinned in controllers/write_service_parity_test.go.

func wsUser(t *testing.T, db *gorm.DB, name string) uint {
	t.Helper()
	u := models.User{Username: name, Password: "password123", Email: name + "@example.com"}
	require.NoError(t, db.Create(&u).Error)
	return u.ID
}

var wsDate = time.Date(2026, 3, 4, 0, 0, 0, 0, time.UTC)

func TestIfMatchSatisfied(t *testing.T) {
	cases := []struct {
		hdr  string
		rev  int64
		want bool
	}{
		{"", 5, true}, {"  ", 5, true}, {"*", 5, true}, {"5", 5, true}, {`"5"`, 5, true},
		{`W/"5"`, 5, true}, {`"1", "5"`, 5, true}, {`"4"`, 5, false}, {"abc", 5, false},
		{"05", 5, false}, {`"1","2"`, 5, false},
	}
	for _, tc := range cases {
		assert.Equal(t, tc.want, services.IfMatchSatisfied(tc.hdr, tc.rev), "%q vs %d", tc.hdr, tc.rev)
	}
}

func TestCheckIfMatch_Shape(t *testing.T) {
	assert.Nil(t, services.CheckIfMatch("", 3))
	assert.Nil(t, services.CheckIfMatch("3", 3))
	err := services.CheckIfMatch(`"9"`, 3)
	require.NotNil(t, err)
	assert.Equal(t, apperrors.ErrCodePreconditionFailed, err.Code)
	assert.Equal(t, http.StatusPreconditionFailed, err.HTTPStatus)
	assert.Equal(t, int64(3), err.Details["expected_revision"])
	assert.Equal(t, `"9"`, err.Details["if_match"])
	assert.Equal(t, string(apperrors.ReasonCommonPreconditionFailed), err.ReasonCode)
}

func TestClassifyRevisionConflict(t *testing.T) {
	assert.Nil(t, services.ClassifyRevisionConflict("Note", errors.New("other")))
	gone := services.ClassifyRevisionConflict("Note", &models.ErrRevisionConflict{ID: 7, Deleted: true})
	require.NotNil(t, gone)
	assert.Equal(t, http.StatusNotFound, gone.HTTPStatus)
	assert.Equal(t, "7", gone.Details["id"])
	stale := services.ClassifyRevisionConflict("Note", fmt.Errorf("wrapped: %w", &models.ErrRevisionConflict{ID: 7, ExpectedRevision: 4}))
	require.NotNil(t, stale)
	assert.Equal(t, http.StatusPreconditionFailed, stale.HTTPStatus)
	assert.Equal(t, int64(4), stale.Details["expected_revision"])
}

func TestNoteWrite_CreateUpdateOwnershipAndStale(t *testing.T) {
	db := dbtest.New(t)
	ctx := context.Background()
	cfg := config.Config{}
	u := wsUser(t, db, "a")
	other := wsUser(t, db, "b")
	mine := models.Contact{UserID: u, Firstname: "M"}
	theirs := models.Contact{UserID: other, Firstname: "T"}
	require.NoError(t, db.Create(&mine).Error)
	require.NoError(t, db.Create(&theirs).Error)

	// Validation: empty content refused unless images are awaited.
	_, err := services.CreateNote(ctx, db, cfg, u, models.NoteInput{Date: wsDate}, services.NoteCreateOptions{})
	require.NotNil(t, err)
	assert.Equal(t, string(apperrors.ReasonNoteRequiresContentOrImage), err.ReasonCode)
	_, err = services.CreateNote(ctx, db, cfg, u, models.NoteInput{Date: wsDate, AwaitingImages: true}, services.NoteCreateOptions{})
	require.Nil(t, err)

	// Ownership: another user's contact is a 404 on both create shapes.
	_, err = services.CreateNote(ctx, db, cfg, u, models.NoteInput{Content: "x", Date: wsDate, ContactID: &theirs.ID}, services.NoteCreateOptions{})
	require.NotNil(t, err)
	assert.Equal(t, http.StatusNotFound, err.HTTPStatus)
	assert.NotContains(t, err.Details, "id")
	_, err = services.CreateNote(ctx, db, cfg, u, models.NoteInput{Content: "x", Date: wsDate, ContactID: &theirs.ID}, services.NoteCreateOptions{ContactFromPath: true})
	require.NotNil(t, err)
	assert.Equal(t, fmt.Sprint(theirs.ID), err.Details["id"])
	var n int64
	require.NoError(t, db.Model(&models.Note{}).Where("contact_id = ?", theirs.ID).Count(&n).Error)
	assert.Zero(t, n)

	note, err := services.CreateNote(ctx, db, cfg, u, models.NoteInput{Content: "hello", Date: wsDate, ContactID: &mine.ID}, services.NoteCreateOptions{ContactFromPath: true})
	require.Nil(t, err)
	assert.Equal(t, u, note.UserID)

	// Stale if_match: 412 and the row is byte-identical afterwards.
	var before, after models.Note
	require.NoError(t, db.First(&before, note.ID).Error)
	_, err = services.UpdateNote(ctx, db, cfg, u, note.ID, "999", models.NoteInput{Content: "changed", Date: wsDate})
	require.NotNil(t, err)
	assert.Equal(t, http.StatusPreconditionFailed, err.HTTPStatus)
	require.NoError(t, db.First(&after, note.ID).Error)
	assert.Equal(t, before, after)

	// Another user's note id is a 404 and is untouched.
	_, err = services.UpdateNote(ctx, db, cfg, other, note.ID, "", models.NoteInput{Content: "steal", Date: wsDate})
	require.NotNil(t, err)
	assert.Equal(t, http.StatusNotFound, err.HTTPStatus)
	require.NoError(t, db.First(&after, note.ID).Error)
	assert.Equal(t, before, after)

	// Empty content with no images / foreign contact / missing note.
	_, err = services.UpdateNote(ctx, db, cfg, u, note.ID, "", models.NoteInput{Content: "  ", Date: wsDate})
	require.NotNil(t, err)
	assert.Equal(t, string(apperrors.ReasonNoteRequiresContentOrImage), err.ReasonCode)
	_, err = services.UpdateNote(ctx, db, cfg, u, note.ID, "", models.NoteInput{Content: "x", Date: wsDate, ContactID: &theirs.ID})
	require.NotNil(t, err)
	assert.Equal(t, http.StatusNotFound, err.HTTPStatus)
	_, err = services.UpdateNote(ctx, db, cfg, u, 99999, "", models.NoteInput{Content: "x", Date: wsDate})
	require.NotNil(t, err)
	assert.Equal(t, "99999", err.Details["id"])
	require.NoError(t, db.First(&after, note.ID).Error)
	assert.Equal(t, before, after)

	// Matching if_match succeeds and bumps the revision.
	updated, err := services.UpdateNote(ctx, db, cfg, u, note.ID, fmt.Sprint(before.Revision), models.NoteInput{Content: "changed", Date: wsDate})
	require.Nil(t, err)
	assert.Equal(t, "changed", updated.Content)
	assert.Greater(t, updated.Revision, before.Revision)
	// An image-backed note may be emptied of text.
	img := models.NoteImage{NoteID: note.ID, ImageFields: models.ImageFields{UserID: u, UUID: "img-1", StoredName: "a", ThumbName: "b", MIMEType: "image/png", ThumbMIMEType: "image/png"}}
	require.NoError(t, db.Create(&img).Error)
	emptied, err := services.UpdateNote(ctx, db, cfg, u, note.ID, "", models.NoteInput{Content: "", Date: wsDate})
	require.Nil(t, err)
	assert.Empty(t, emptied.Content)
}

func TestActivityWrite_CreateUpdateOwnershipAndStale(t *testing.T) {
	db := dbtest.New(t)
	ctx := context.Background()
	cfg := config.Config{}
	u := wsUser(t, db, "a")
	other := wsUser(t, db, "b")
	mine := models.Contact{UserID: u, Firstname: "M"}
	theirs := models.Contact{UserID: other, Firstname: "T"}
	require.NoError(t, db.Create(&mine).Error)
	require.NoError(t, db.Create(&theirs).Error)

	in := models.ActivityInput{Title: "Lunch", Date: wsDate, ContactIDs: []uint{mine.ID}}
	_, _, err := services.CreateActivity(ctx, db, cfg, u, models.ActivityInput{Title: "x", Date: wsDate, ContactIDs: []uint{mine.ID, theirs.ID}})
	require.NotNil(t, err)
	assert.Equal(t, http.StatusNotFound, err.HTTPStatus)
	var n int64
	require.NoError(t, db.Model(&models.Activity{}).Count(&n).Error)
	assert.Zero(t, n)

	act, existed, err := services.CreateActivity(ctx, db, cfg, u, in)
	require.Nil(t, err)
	assert.False(t, existed)

	// GeoPulse stay refs dedupe.
	ref := services.GeoPulseStayRefPrefix + "abc"
	stay := models.ActivityInput{Title: "Stay", Date: wsDate, ExternalRef: &ref}
	first, existed, err := services.CreateActivity(ctx, db, cfg, u, stay)
	require.Nil(t, err)
	assert.False(t, existed)
	again, existed, err := services.CreateActivity(ctx, db, cfg, u, stay)
	require.Nil(t, err)
	assert.True(t, existed)
	assert.Equal(t, first.ID, again.ID)

	// Stale if_match: 412 and the row and its links are unchanged.
	var before, after models.Activity
	require.NoError(t, db.Preload("Contacts").First(&before, act.ID).Error)
	_, err = services.UpdateActivity(ctx, db, cfg, u, act.ID, "999", models.ActivityInput{Title: "changed", Date: wsDate, ContactIDs: []uint{}})
	require.NotNil(t, err)
	assert.Equal(t, http.StatusPreconditionFailed, err.HTTPStatus)
	require.NoError(t, db.Preload("Contacts").First(&after, act.ID).Error)
	assert.Equal(t, before, after)

	// Ownership: foreign activity 404; foreign contact id 404, links untouched.
	_, err = services.UpdateActivity(ctx, db, cfg, other, act.ID, "", models.ActivityInput{Title: "steal", Date: wsDate})
	require.NotNil(t, err)
	assert.Equal(t, http.StatusNotFound, err.HTTPStatus)
	_, err = services.UpdateActivity(ctx, db, cfg, u, act.ID, "", models.ActivityInput{Title: "x", Date: wsDate, ContactIDs: []uint{theirs.ID}})
	require.NotNil(t, err)
	assert.Equal(t, http.StatusNotFound, err.HTTPStatus)
	require.NoError(t, db.Preload("Contacts").First(&after, act.ID).Error)
	assert.Equal(t, before, after)

	// Omitted contact_ids keeps links, empty clears them.
	got, err := services.UpdateActivity(ctx, db, cfg, u, act.ID, fmt.Sprint(before.Revision), models.ActivityInput{Title: "renamed", Date: wsDate})
	require.Nil(t, err)
	assert.Len(t, got.Contacts, 1)
	got, err = services.UpdateActivity(ctx, db, cfg, u, act.ID, "", models.ActivityInput{Title: "renamed", Date: wsDate, ContactIDs: []uint{}})
	require.Nil(t, err)
	assert.Empty(t, got.Contacts)

	// End before start is a 400 on end_date, on create and update.
	end := models.OptionalDate{Set: true, Value: &[]time.Time{wsDate.AddDate(0, 0, -1)}[0]}
	_, _, err = services.CreateActivity(ctx, db, cfg, u, models.ActivityInput{Title: "x", Date: wsDate, EndDate: end})
	require.NotNil(t, err)
	assert.Equal(t, string(apperrors.ReasonActivityEndBeforeStart), err.ReasonCode)
	_, err = services.UpdateActivity(ctx, db, cfg, u, act.ID, "", models.ActivityInput{Title: "x", Date: wsDate, EndDate: end})
	require.NotNil(t, err)
	assert.Equal(t, string(apperrors.ReasonActivityEndBeforeStart), err.ReasonCode)

	_, err = services.UpdateActivity(ctx, db, cfg, u, 99999, "", in)
	require.NotNil(t, err)
	assert.Equal(t, "99999", err.Details["id"])
}

// TestActivityWrite_DuplicateContactIDsAreDeduped pins the activityContacts
// ownership check: the same owned contact listed twice is one contact, not an
// id-vs-row-count mismatch that 404s the write. The link must be stored once.
func TestActivityWrite_DuplicateContactIDsAreDeduped(t *testing.T) {
	db := dbtest.New(t)
	ctx := context.Background()
	u := wsUser(t, db, "dedupe")
	mine := models.Contact{UserID: u, Firstname: "M"}
	require.NoError(t, db.Create(&mine).Error)

	act, _, err := services.CreateActivity(ctx, db, config.Config{}, u, models.ActivityInput{
		Title: "Lunch", Date: wsDate, ContactIDs: []uint{mine.ID, mine.ID},
	})
	require.Nil(t, err, "duplicate contact ids naming one owned contact must be accepted")
	require.Len(t, act.Contacts, 1)

	var links int64
	require.NoError(t, db.Table("activity_contacts").Where("activity_id = ?", act.ID).Count(&links).Error)
	assert.EqualValues(t, 1, links, "the duplicate must not create a second join row")
}

func TestWriteServices_QuotaAndDatabaseFailures(t *testing.T) {
	ctx := context.Background()
	date := models.NoteInput{Content: "x", Date: wsDate}

	// Opt-in note quota: refused (507) before any write.
	db := dbtest.New(t)
	u := wsUser(t, db, "a")
	_, err := services.CreateNote(ctx, db, config.Config{PerUserNoteLimit: 1}, u, date, services.NoteCreateOptions{})
	require.Nil(t, err)
	_, err = services.CreateNote(ctx, db, config.Config{PerUserNoteLimit: 1}, u, date, services.NoteCreateOptions{})
	require.NotNil(t, err)
	assert.Equal(t, http.StatusInsufficientStorage, err.HTTPStatus)

	// Each lookup/save failing surfaces a typed 500 rather than a panic or a
	// misleading 404.
	for _, tc := range []struct {
		table string
		run   func(db *gorm.DB) *apperrors.AppError
	}{
		{"notes", func(db *gorm.DB) *apperrors.AppError {
			_, e := services.CreateNote(ctx, db, config.Config{}, u, date, services.NoteCreateOptions{})
			return e
		}},
		{"contacts", func(db *gorm.DB) *apperrors.AppError {
			id := uint(1)
			_, e := services.CreateNote(ctx, db, config.Config{}, u, models.NoteInput{Content: "x", Date: wsDate, ContactID: &id}, services.NoteCreateOptions{})
			return e
		}},
		{"notes", func(db *gorm.DB) *apperrors.AppError {
			_, e := services.UpdateNote(ctx, db, config.Config{}, u, 1, "", date)
			return e
		}},
		{"note_images", func(db *gorm.DB) *apperrors.AppError {
			_, e := services.UpdateNote(ctx, db, config.Config{}, u, 1, "", models.NoteInput{Date: wsDate})
			return e
		}},
		{"activities", func(db *gorm.DB) *apperrors.AppError {
			_, _, e := services.CreateActivity(ctx, db, config.Config{}, u, models.ActivityInput{Title: "t", Date: wsDate})
			return e
		}},
		{"activities", func(db *gorm.DB) *apperrors.AppError {
			ref := services.GeoPulseStayRefPrefix + "z"
			_, _, e := services.CreateActivity(ctx, db, config.Config{}, u, models.ActivityInput{Title: "t", Date: wsDate, ExternalRef: &ref})
			return e
		}},
		{"activities", func(db *gorm.DB) *apperrors.AppError {
			_, e := services.UpdateActivity(ctx, db, config.Config{}, u, 1, "", models.ActivityInput{Title: "t", Date: wsDate})
			return e
		}},
	} {
		fdb := dbtest.New(t)
		fu := wsUser(t, fdb, "a")
		require.Equal(t, u, fu)
		require.NoError(t, fdb.Create(&models.Contact{UserID: fu, Firstname: "c"}).Error)
		require.NoError(t, fdb.Create(&models.Note{UserID: fu, Content: "n", Date: wsDate}).Error)
		require.NoError(t, fdb.Create(&models.Activity{UserID: fu, Title: "a", Date: wsDate}).Error)
		dbtest.HideTable(t, fdb, tc.table)
		appErr := tc.run(fdb)
		require.NotNil(t, appErr, tc.table)
		assert.Equal(t, http.StatusInternalServerError, appErr.HTTPStatus, tc.table)
	}
}

// TestActivityWrite_UpdateFailedSaveKeepsContactLinks pins issue #3409: the
// contact-association Replace and the row Save commit together, so a failing
// Save must not leave the activity linked to the new contacts.
func TestActivityWrite_UpdateFailedSaveKeepsContactLinks(t *testing.T) {
	db := dbtest.New(t)
	ctx := context.Background()
	u := wsUser(t, db, "txlinks")
	a := models.Contact{UserID: u, Firstname: "A"}
	b := models.Contact{UserID: u, Firstname: "B"}
	require.NoError(t, db.Create(&a).Error)
	require.NoError(t, db.Create(&b).Error)
	act, _, aerr := services.CreateActivity(ctx, db, config.Config{}, u, models.ActivityInput{
		Title: "Lunch", Date: wsDate, ContactIDs: []uint{a.ID},
	})
	require.Nil(t, aerr)

	require.NoError(t, db.Exec(
		`CREATE TRIGGER force_fail BEFORE UPDATE OF title ON activities BEGIN SELECT RAISE(ABORT,'forced'); END`).Error)

	_, aerr = services.UpdateActivity(ctx, db, config.Config{}, u, act.ID, "", models.ActivityInput{
		Title: "renamed", Date: wsDate, ContactIDs: []uint{b.ID},
	})
	require.NotNil(t, aerr)
	assert.Equal(t, http.StatusInternalServerError, aerr.HTTPStatus)

	var linked []uint
	require.NoError(t, db.Table("activity_contacts").Where("activity_id = ?", act.ID).Pluck("contact_id", &linked).Error)
	assert.Equal(t, []uint{a.ID}, linked, "a failed save must leave the contact links unchanged")
}

// TestActivityWrite_UpdateTransactionPreservesStatuses pins that the typed
// AppError survives the transaction closure (backend trap 8): a revision
// moved by a concurrent write between load and save stays a 412, a failed
// association write stays a 500, and in both cases the links roll back.
func TestActivityWrite_UpdateTransactionPreservesStatuses(t *testing.T) {
	cases := []struct {
		name    string
		trigger string
		status  int
		keep    bool // omit contact_ids so only the row Save runs
	}{
		{
			name:    "concurrent revision bump during save is 412",
			trigger: `CREATE TRIGGER bump_rev_save BEFORE UPDATE OF title ON activities BEGIN UPDATE activities SET revision = revision + 1 WHERE id = NEW.id; END`,
			status:  http.StatusPreconditionFailed,
			keep:    true,
		},
		{
			name:    "concurrent revision bump during replace is 412",
			trigger: `CREATE TRIGGER bump_rev AFTER INSERT ON activity_contacts BEGIN UPDATE activities SET revision = revision + 1 WHERE id = NEW.activity_id; END`,
			status:  http.StatusPreconditionFailed,
		},
		{
			name:    "failed association write is 500",
			trigger: `CREATE TRIGGER fail_link BEFORE INSERT ON activity_contacts BEGIN SELECT RAISE(ABORT,'forced'); END`,
			status:  http.StatusInternalServerError,
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db := dbtest.New(t)
			ctx := context.Background()
			u := wsUser(t, db, "txstatus")
			a := models.Contact{UserID: u, Firstname: "A"}
			b := models.Contact{UserID: u, Firstname: "B"}
			require.NoError(t, db.Create(&a).Error)
			require.NoError(t, db.Create(&b).Error)
			act, _, aerr := services.CreateActivity(ctx, db, config.Config{}, u, models.ActivityInput{
				Title: "Lunch", Date: wsDate, ContactIDs: []uint{a.ID},
			})
			require.Nil(t, aerr)
			require.NoError(t, db.Exec(tc.trigger).Error)

			in := models.ActivityInput{Title: "renamed", Date: wsDate, ContactIDs: []uint{b.ID}}
			if tc.keep {
				in.ContactIDs = nil
			}
			_, aerr = services.UpdateActivity(ctx, db, config.Config{}, u, act.ID, "", in)
			require.NotNil(t, aerr)
			assert.Equal(t, tc.status, aerr.HTTPStatus)

			var linked []uint
			require.NoError(t, db.Table("activity_contacts").Where("activity_id = ?", act.ID).Pluck("contact_id", &linked).Error)
			assert.Equal(t, []uint{a.ID}, linked)
		})
	}
}
