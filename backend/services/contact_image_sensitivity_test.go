package services

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/imaging"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4085: adopting an image into the contact gallery uses the same
// stricter-of-two sensitivity rule as upload dedupe: a near-duplicate raises
// the existing gallery row when the source is stricter and never lowers it.

func TestAdoptImageIntoContact_SensitivityMatrix(t *testing.T) {
	ctx := context.Background()

	t.Run("a new copy carries private and secret sensitivity", func(t *testing.T) {
		for _, sens := range []string{models.ImageSensitivityPrivate, models.ImageSensitivitySecret} {
			svc, contact, userID, dir := contactImageServiceEnv(t)
			note := models.Note{UserID: userID, ContactID: &contact.ID, Content: "n"}
			require.NoError(t, svc.DB.Create(&note).Error)
			src := uploadNoteImage(t, svc.DB, dir, userID, note.ID)
			require.NoError(t, svc.DB.Model(&models.NoteImage{}).Where("id = ?", src.ID).Update("sensitivity", sens).Error)

			row, err := adoptForTest(svc.DB, imaging.Store{Dir: dir}, userID, &contact, "note", note.ID, src.ID, 10)
			require.NoError(t, err)
			assert.Equal(t, sens, row.Sensitivity)
		}
	})

	cases := []struct {
		name     string
		stored   string
		incoming string
		want     string
	}{
		{name: "normal raised to private", stored: models.ImageSensitivityNormal, incoming: models.ImageSensitivityPrivate, want: models.ImageSensitivityPrivate},
		{name: "normal raised to secret", stored: models.ImageSensitivityNormal, incoming: models.ImageSensitivitySecret, want: models.ImageSensitivitySecret},
		{name: "private raised to secret", stored: models.ImageSensitivityPrivate, incoming: models.ImageSensitivitySecret, want: models.ImageSensitivitySecret},
		{name: "secret not lowered by normal", stored: models.ImageSensitivitySecret, incoming: models.ImageSensitivityNormal, want: models.ImageSensitivitySecret},
		{name: "secret not lowered by private", stored: models.ImageSensitivitySecret, incoming: models.ImageSensitivityPrivate, want: models.ImageSensitivitySecret},
		{name: "private not lowered by normal", stored: models.ImageSensitivityPrivate, incoming: models.ImageSensitivityNormal, want: models.ImageSensitivityPrivate},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			svc, contact, userID, dir := contactImageServiceEnv(t)
			owner := OwnerRef{ID: contact.ID, UID: contact.VCardUID}
			existing, err := svc.Upload(ctx, userID, owner, bytes.NewReader(imageTestJPEG(t)))
			require.NoError(t, err)
			require.NoError(t, svc.DB.Model(&models.ContactImage{}).Where("id = ?", existing.ID).Update("sensitivity", tc.stored).Error)

			note := models.Note{UserID: userID, ContactID: &contact.ID, Content: "n"}
			require.NoError(t, svc.DB.Create(&note).Error)
			src := uploadNoteImage(t, svc.DB, dir, userID, note.ID)
			require.NoError(t, svc.DB.Model(&models.NoteImage{}).Where("id = ?", src.ID).Update("sensitivity", tc.incoming).Error)

			row, dup, err := AdoptImageIntoContact(ctx, svc, userID, &contact, "note", note.ID, src.ID)
			require.NoError(t, err)
			assert.True(t, dup, "the source is a near-duplicate of the existing gallery image")
			assert.Equal(t, existing.ID, row.ID)
			assert.Equal(t, tc.want, row.Sensitivity, "returned row")

			var stored models.ContactImage
			require.NoError(t, svc.DB.First(&stored, existing.ID).Error)
			assert.Equal(t, tc.want, stored.Sensitivity, "persisted row")
		})
	}
}

func countServiceFiles(t *testing.T, dir string) int {
	t.Helper()
	n := 0
	err := filepath.WalkDir(dir, func(path string, d os.DirEntry, err error) error {
		if err != nil {
			if os.IsNotExist(err) {
				return nil
			}
			return err
		}
		if !d.IsDir() {
			n++
		}
		return nil
	})
	if err != nil && !os.IsNotExist(err) {
		require.NoError(t, err)
	}
	return n
}

func TestImageService_UploadAcceptsSensitivity(t *testing.T) {
	ctx := context.Background()

	t.Run("contact", func(t *testing.T) {
		svc, contact, userID, _ := contactImageServiceEnv(t)
		owner := OwnerRef{ID: contact.ID, UID: contact.VCardUID}
		for _, sens := range []string{models.ImageSensitivityPrivate, models.ImageSensitivitySecret} {
			row, err := svc.Upload(ctx, userID, owner, bytes.NewReader(imageTestJPEGVariant(t, len(sens))), sens)
			require.NoError(t, err)
			assert.Equal(t, sens, row.Sensitivity)
			var stored models.ContactImage
			require.NoError(t, svc.DB.First(&stored, row.ID).Error)
			assert.Equal(t, sens, stored.Sensitivity)
		}
	})

	t.Run("note", func(t *testing.T) {
		db := dbtest.New(t)
		user := models.User{Username: "note-sens", Password: "password123!A", Email: "note-sens@example.com"}
		require.NoError(t, db.Create(&user).Error)
		note := models.Note{UserID: user.ID, Content: "sens", Date: svcT0}
		require.NoError(t, db.Create(&note).Error)
		svc := NoteImageService(db, imaging.Store{Dir: t.TempDir()}, 10, 50_000_000, 20<<20, UserQuota{})
		for _, sens := range []string{models.ImageSensitivityPrivate, models.ImageSensitivitySecret} {
			row, err := svc.Upload(ctx, user.ID, OwnerRef{ID: note.ID}, bytes.NewReader(imageTestJPEGVariant(t, len(sens))), sens)
			require.NoError(t, err)
			assert.Equal(t, sens, row.Sensitivity)
			var stored models.NoteImage
			require.NoError(t, db.First(&stored, row.ID).Error)
			assert.Equal(t, sens, stored.Sensitivity)
		}
	})

	t.Run("activity", func(t *testing.T) {
		svc, activity, userID, _ := imageServiceEnv(t)
		for _, sens := range []string{models.ImageSensitivityPrivate, models.ImageSensitivitySecret} {
			row, err := svc.Upload(ctx, userID, OwnerRef{ID: activity.ID}, bytes.NewReader(imageTestJPEGVariant(t, len(sens))), sens)
			require.NoError(t, err)
			assert.Equal(t, sens, row.Sensitivity)
			var stored models.ActivityImage
			require.NoError(t, svc.DB.First(&stored, row.ID).Error)
			assert.Equal(t, sens, stored.Sensitivity)
		}
	})
}

func TestImageService_UploadRejectsInvalidSensitivity(t *testing.T) {
	ctx := context.Background()
	svc, contact, userID, dir := contactImageServiceEnv(t)
	owner := OwnerRef{ID: contact.ID, UID: contact.VCardUID}

	_, err := svc.Upload(ctx, userID, owner, bytes.NewReader(imageTestJPEG(t)), "bogus")
	var appErr *apperrors.AppError
	require.ErrorAs(t, err, &appErr)
	assert.Equal(t, string(apperrors.ReasonValidationInvalid), appErr.ReasonCode)
	assert.Equal(t, "sensitivity", appErr.ReasonParams["field"])
	assert.Equal(t, apperrors.ErrCodeInvalidInput, appErr.Code)

	_, _, err = svc.UploadDeduped(ctx, userID, owner, bytes.NewReader(imageTestJPEG(t)), "bogus")
	require.ErrorAs(t, err, &appErr)
	assert.Equal(t, string(apperrors.ReasonValidationInvalid), appErr.ReasonCode)

	count, err := svc.Count(ctx, userID, owner)
	require.NoError(t, err)
	assert.Zero(t, count, "invalid sensitivity stores no row")
	assert.Zero(t, countServiceFiles(t, dir), "invalid sensitivity stores no file")
}

func TestImageService_UploadDedupedSensitivityMaxMatrix(t *testing.T) {
	ctx := context.Background()
	cases := []struct {
		name     string
		stored   string
		incoming string
		want     string
	}{
		{name: "normal to private", stored: models.ImageSensitivityNormal, incoming: models.ImageSensitivityPrivate, want: models.ImageSensitivityPrivate},
		{name: "normal to secret", stored: models.ImageSensitivityNormal, incoming: models.ImageSensitivitySecret, want: models.ImageSensitivitySecret},
		{name: "private to secret", stored: models.ImageSensitivityPrivate, incoming: models.ImageSensitivitySecret, want: models.ImageSensitivitySecret},
		{name: "secret stays secret for normal", stored: models.ImageSensitivitySecret, incoming: models.ImageSensitivityNormal, want: models.ImageSensitivitySecret},
		{name: "secret stays secret for private", stored: models.ImageSensitivitySecret, incoming: models.ImageSensitivityPrivate, want: models.ImageSensitivitySecret},
		{name: "private stays private for normal", stored: models.ImageSensitivityPrivate, incoming: models.ImageSensitivityNormal, want: models.ImageSensitivityPrivate},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			svc, contact, userID, _ := contactImageServiceEnv(t)
			owner := OwnerRef{ID: contact.ID, UID: contact.VCardUID}
			data := imageTestJPEG(t)
			first, dup, err := svc.UploadDeduped(ctx, userID, owner, bytes.NewReader(data))
			require.NoError(t, err)
			require.False(t, dup)
			require.NoError(t, svc.DB.Model(&models.ContactImage{}).Where("id = ?", first.ID).Update("sensitivity", tc.stored).Error)

			again, dup, err := svc.UploadDeduped(ctx, userID, owner, bytes.NewReader(data), tc.incoming)
			require.NoError(t, err)
			assert.True(t, dup)
			assert.Equal(t, first.ID, again.ID)
			assert.Equal(t, tc.want, again.Sensitivity)
			var stored models.ContactImage
			require.NoError(t, svc.DB.First(&stored, first.ID).Error)
			assert.Equal(t, tc.want, stored.Sensitivity)
		})
	}
}

func TestMaxImageSensitivity_EmptyStoredDefaultsToNormal(t *testing.T) {
	assert.Equal(t, models.ImageSensitivityNormal, maxImageSensitivity("", "normal"))
	assert.Equal(t, models.ImageSensitivityPrivate, maxImageSensitivity("", "private"))
}

func TestImageService_UploadDedupedSensitivityUpdateFailure(t *testing.T) {
	ctx := context.Background()
	svc, contact, userID, _ := contactImageServiceEnv(t)
	owner := OwnerRef{ID: contact.ID, UID: contact.VCardUID}
	data := imageTestJPEG(t)
	first, dup, err := svc.UploadDeduped(ctx, userID, owner, bytes.NewReader(data))
	require.NoError(t, err)
	require.False(t, dup)

	require.NoError(t, svc.DB.Callback().Update().Before("gorm:update").Register("test:fail_image_sensitivity_update", func(tx *gorm.DB) {
		if tx.Statement.Table == "contact_images" {
			_ = tx.AddError(errors.New("boom"))
		}
	}))
	_, _, err = svc.UploadDeduped(ctx, userID, owner, bytes.NewReader(data), models.ImageSensitivitySecret)
	var appErr *apperrors.AppError
	require.ErrorAs(t, err, &appErr)
	assert.Equal(t, apperrors.ErrCodeDatabase, appErr.Code)
	var stored models.ContactImage
	require.NoError(t, svc.DB.First(&stored, first.ID).Error)
	assert.Equal(t, models.ImageSensitivityNormal, stored.Sensitivity)
}

func TestAdoptImageIntoContact_DedupeSensitivityUpdateFailure(t *testing.T) {
	ctx := context.Background()
	svc, contact, userID, dir := contactImageServiceEnv(t)
	owner := OwnerRef{ID: contact.ID, UID: contact.VCardUID}
	existing, err := svc.Upload(ctx, userID, owner, bytes.NewReader(imageTestJPEG(t)))
	require.NoError(t, err)
	note := models.Note{UserID: userID, ContactID: &contact.ID, Content: "n"}
	require.NoError(t, svc.DB.Create(&note).Error)
	src := uploadNoteImage(t, svc.DB, dir, userID, note.ID)
	require.NoError(t, svc.DB.Model(&models.NoteImage{}).Where("id = ?", src.ID).Update("sensitivity", models.ImageSensitivitySecret).Error)

	require.NoError(t, svc.DB.Callback().Update().Before("gorm:update").Register("test:fail_adopt_sensitivity_update", func(tx *gorm.DB) {
		if tx.Statement.Table == "contact_images" {
			_ = tx.AddError(errors.New("boom"))
		}
	}))
	_, _, err = AdoptImageIntoContact(ctx, svc, userID, &contact, "note", note.ID, src.ID)
	var appErr *apperrors.AppError
	require.ErrorAs(t, err, &appErr)
	assert.Equal(t, apperrors.ErrCodeDatabase, appErr.Code)
	var stored models.ContactImage
	require.NoError(t, svc.DB.First(&stored, existing.ID).Error)
	assert.Equal(t, models.ImageSensitivityNormal, stored.Sensitivity)
}

func TestAdoptImageIntoContact_DedupeMainImageClearFailure(t *testing.T) {
	ctx := context.Background()
	svc, contact, userID, dir := contactImageServiceEnv(t)
	owner := OwnerRef{ID: contact.ID, UID: contact.VCardUID}
	existing, err := svc.Upload(ctx, userID, owner, bytes.NewReader(imageTestJPEG(t)))
	require.NoError(t, err)
	contact.MainImageID = &existing.ID
	contact.Photo = "avatar.jpg"
	require.NoError(t, svc.DB.Save(&contact).Error)
	note := models.Note{UserID: userID, ContactID: &contact.ID, Content: "n"}
	require.NoError(t, svc.DB.Create(&note).Error)
	src := uploadNoteImage(t, svc.DB, dir, userID, note.ID)
	require.NoError(t, svc.DB.Model(&models.NoteImage{}).Where("id = ?", src.ID).Update("sensitivity", models.ImageSensitivityPrivate).Error)
	require.NoError(t, svc.DB.Callback().Update().Before("gorm:update").Register("test:fail_adopt_main_clear", func(tx *gorm.DB) {
		if tx.Statement.Table == "contacts" {
			_ = tx.AddError(errors.New("boom"))
		}
	}))

	_, _, err = AdoptImageIntoContact(ctx, svc, userID, &contact, "note", note.ID, src.ID)
	var appErr *apperrors.AppError
	require.ErrorAs(t, err, &appErr)
	assert.Equal(t, apperrors.ErrCodeDatabase, appErr.Code)
}
