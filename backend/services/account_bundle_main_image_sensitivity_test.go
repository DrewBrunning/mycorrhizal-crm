package services

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/rs/zerolog"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4086: bundle import must enforce the main-image sensitivity guard in
// both branches (contact with a photo and without), keep the imported gallery
// image, preserve the contact's own photo, and report the un-restored
// main-image choice instead of silently dropping it.

func exportedBundleWithNonNormalMainImage(t *testing.T, f bundleImageFixture, sensitivity string) (models.AccountBundle, *models.ContactImage) {
	t.Helper()
	contactImg, _, _ := f.uploadAll(t)
	require.NoError(t, f.db.Model(contactImg).Update("sensitivity", sensitivity).Error)
	require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", f.contact.ID).Update("main_image_id", contactImg.ID).Error)
	bundle, _, err := BuildAccountBundleWithImages(f.db, f.user.ID, t.TempDir(), BundleImageExport{Store: f.store(), MaxBundleBytes: MaxMycorrhizalBundleSize})
	require.NoError(t, err)
	return *bundle, contactImg
}

func TestImportBundleImages_NonNormalMainImageKeepsPointerUnsetAndPhotoUnchanged(t *testing.T) {
	for _, sens := range []string{models.ImageSensitivityPrivate, models.ImageSensitivitySecret} {
		for _, withPhoto := range []bool{true, false} {
			name := sens + "/with-photo=" + map[bool]string{true: "yes", false: "no"}[withPhoto]
			t.Run(name, func(t *testing.T) {
				useFakeClock(t, svcT0)
				f := newBundleImageFixture(t)
				bundle, sourceImg := exportedBundleWithNonNormalMainImage(t, f, sens)

				dest := models.User{Username: "main-sec-" + sens + map[bool]string{true: "p", false: "n"}[withPhoto], Password: "password123!A", Email: "main-sec-" + sens + map[bool]string{true: "p", false: "n"}[withPhoto] + "@example.com"}
				require.NoError(t, f.db.Create(&dest).Error)
				destContact := models.Contact{UserID: dest.ID, Firstname: "Dest"}
				if withPhoto {
					destContact.Photo = "own-photo.jpg"
					destContact.PhotoThumbnail = "own-thumb.jpg"
				}
				require.NoError(t, f.db.Create(&destContact).Error)

				photoDir := t.TempDir()
				opts := BundleImageImport{Config: config.Config{
					ImagesDir: t.TempDir(), ProfilePhotoDir: photoDir,
					ImageMaxPixels: 50_000_000, ImageMaxUploadMB: 20,
					ImageMaxPerNote: 10, ImageMaxPerActivity: 10, ImageMaxPerContact: 50,
				}}
				refToID := map[string]uint{"contact/" + f.contact.VCardUID: destContact.ID}
				mainByContact := map[string]string{f.contact.VCardUID: sourceImg.UUID}
				ImportBundleImages(context.Background(), f.db, opts, dest.ID, bundle.Images, mainByContact, refToID)

				var got models.Contact
				require.NoError(t, f.db.First(&got, destContact.ID).Error)
				assert.Nil(t, got.MainImageID, "a non-normal image is never restored as the main image")
				if withPhoto {
					assert.Equal(t, "own-photo.jpg", got.Photo, "the contact's own photo is unchanged")
					assert.Equal(t, "own-thumb.jpg", got.PhotoThumbnail)
				} else {
					assert.Empty(t, got.Photo, "no avatar may be derived from a non-normal image")
					assert.Empty(t, got.PhotoThumbnail)
				}
				entries, err := os.ReadDir(photoDir)
				require.NoError(t, err)
				assert.Empty(t, entries, "no avatar file may be written for a non-normal main image")

				var imported models.ContactImage
				require.NoError(t, f.db.Where("user_id = ? AND contact_vcard_uid = ?", dest.ID, got.VCardUID).First(&imported).Error)
				assert.Equal(t, sens, imported.Sensitivity, "the gallery image is imported with its sensitivity")
			})
		}
	}
}

func TestImportBundleImages_NormalMainImageRestoresBothBranches(t *testing.T) {
	for _, withPhoto := range []bool{true, false} {
		name := "with-photo=" + map[bool]string{true: "yes", false: "no"}[withPhoto]
		t.Run(name, func(t *testing.T) {
			useFakeClock(t, svcT0)
			f := newBundleImageFixture(t)
			contactImg, _, _ := f.uploadAll(t)
			require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", f.contact.ID).Update("main_image_id", contactImg.ID).Error)
			bundle, _, err := BuildAccountBundleWithImages(f.db, f.user.ID, t.TempDir(), BundleImageExport{Store: f.store(), MaxBundleBytes: MaxMycorrhizalBundleSize})
			require.NoError(t, err)

			dest := models.User{Username: "main-normal-" + map[bool]string{true: "p", false: "n"}[withPhoto], Password: "password123!A", Email: "main-normal-" + map[bool]string{true: "p", false: "n"}[withPhoto] + "@example.com"}
			require.NoError(t, f.db.Create(&dest).Error)
			destContact := models.Contact{UserID: dest.ID, Firstname: "Dest"}
			if withPhoto {
				destContact.Photo = "own-photo.jpg"
			}
			require.NoError(t, f.db.Create(&destContact).Error)

			photoDir := t.TempDir()
			opts := BundleImageImport{Config: config.Config{
				ImagesDir: t.TempDir(), ProfilePhotoDir: photoDir,
				ImageMaxPixels: 50_000_000, ImageMaxUploadMB: 20,
				ImageMaxPerNote: 10, ImageMaxPerActivity: 10, ImageMaxPerContact: 50,
			}}
			refToID := map[string]uint{"contact/" + f.contact.VCardUID: destContact.ID}
			ImportBundleImages(context.Background(), f.db, opts, dest.ID, bundle.Images,
				map[string]string{f.contact.VCardUID: contactImg.UUID}, refToID)

			var got models.Contact
			require.NoError(t, f.db.First(&got, destContact.ID).Error)
			require.NotNil(t, got.MainImageID, "a normal main image is restored in both branches")
			if withPhoto {
				assert.Equal(t, "own-photo.jpg", got.Photo, "with a photo only the pointer is set")
			} else {
				assert.NotEmpty(t, got.Photo, "without a photo the avatar is derived")
				assert.FileExists(t, filepath.Join(photoDir, got.Photo))
			}
		})
	}
}

// TestMycorrhizalImport_NonNormalMainImageReportedInResult drives the real
// session import and asserts the named main-image issue reaches the result's
// import report (a log line alone is not enough).
func TestMycorrhizalImport_NonNormalMainImageReportedInResult(t *testing.T) {
	useFakeClock(t, svcT0)
	f := newBundleImageFixture(t)
	bundle, _ := exportedBundleWithNonNormalMainImage(t, f, models.ImageSensitivityPrivate)
	data, err := json.Marshal(bundle)
	require.NoError(t, err)

	targetDB := dbtest.New(t)
	target := bundleTestUser(t, targetDB, "session-private-main")
	mgr := NewMycorrhizalImportManager()
	log := zerolog.Nop()
	up, appErr := mgr.Upload(target.ID, bundleMultipartHeader(t, data))
	require.Nil(t, appErr)
	require.Nil(t, mgr.StartFetch(targetDB, target.ID, models.MycorrhizalFetchRequest{SessionID: up.SessionID}, &log))
	waitForMycorrhizalPhase(t, mgr, target.ID, up.SessionID, models.SourceImportPhaseReady)
	preview, appErr := mgr.Preview(target.ID, up.SessionID)
	require.Nil(t, appErr)
	actions := make([]models.RowImportAction, len(preview.Rows))
	for i, row := range preview.Rows {
		actions[i] = models.RowImportAction{RowIndex: row.RowIndex, Action: "add"}
	}
	cfg := fullImportConfig(t.TempDir())
	require.Nil(t, mgr.Confirm(targetDB, target.ID, models.SourceImportConfirmRequest{SessionID: up.SessionID, Actions: actions}, cfg, &log))
	status := waitForMycorrhizalPhase(t, mgr, target.ID, up.SessionID, models.SourceImportPhaseDone)

	require.NotNil(t, status.Result)
	var landed models.Contact
	require.NoError(t, targetDB.Where("user_id = ?", target.ID).First(&landed).Error)
	assert.Nil(t, landed.MainImageID, "the private main image is not restored")
	assert.Empty(t, landed.Photo)

	found := false
	for _, iss := range status.Result.Issues {
		if strings.Contains(strings.ToLower(iss.Reason), "private or secret") ||
			strings.Contains(strings.ToLower(iss.Reason), "main image") {
			found = true
		}
	}
	assert.True(t, found, "the import report must name the main-image choice that was not restored: %+v", status.Result.Issues)
}

func TestImportBundleImages_NonNormalMainImageReportedInResultAndReport(t *testing.T) {
	useFakeClock(t, svcT0)
	f := newBundleImageFixture(t)
	bundle, sourceImg := exportedBundleWithNonNormalMainImage(t, f, models.ImageSensitivitySecret)

	dest := models.User{Username: "main-report", Password: "password123!A", Email: "main-report@example.com"}
	require.NoError(t, f.db.Create(&dest).Error)
	destContact := models.Contact{UserID: dest.ID, Firstname: "Report", Photo: "own.jpg"}
	require.NoError(t, f.db.Create(&destContact).Error)
	opts := BundleImageImport{Config: config.Config{
		ImagesDir: t.TempDir(), ProfilePhotoDir: t.TempDir(),
		ImageMaxPixels: 50_000_000, ImageMaxUploadMB: 20,
		ImageMaxPerNote: 10, ImageMaxPerActivity: 10, ImageMaxPerContact: 50,
	}}
	refToID := map[string]uint{"contact/" + f.contact.VCardUID: destContact.ID}
	report := &ImportReport{}
	res := ImportBundleImages(context.Background(), f.db, opts, dest.ID, bundle.Images,
		map[string]string{f.contact.VCardUID: sourceImg.UUID}, refToID, report)

	require.Len(t, res.Issues, 1)
	require.Len(t, report.Issues, 1)
	for _, issue := range []ImportIssue{res.Issues[0], report.Issues[0]} {
		assert.Contains(t, issue.Record, f.contact.VCardUID, "the report entry names the contact")
		assert.Equal(t, "main_image", issue.Field)
		assert.Equal(t, ImportIssueCategorySkipped, issue.Category)
		assert.Contains(t, issue.Message, "private or secret")
	}
	var got models.Contact
	require.NoError(t, f.db.First(&got, destContact.ID).Error)
	assert.Nil(t, got.MainImageID)
	assert.Equal(t, "own.jpg", got.Photo)
}

func TestImportBundleImages_NormalMainImageDeriveFailureIsReportedNotFatal(t *testing.T) {
	useFakeClock(t, svcT0)
	f := newBundleImageFixture(t)
	bundle, sourceImg := exportedBundleWithNonNormalMainImage(t, f, models.ImageSensitivityNormal)

	dest := models.User{Username: "main-derive-fail", Password: "password123!A", Email: "main-derive-fail@example.com"}
	require.NoError(t, f.db.Create(&dest).Error)
	destContact := models.Contact{UserID: dest.ID, Firstname: "DeriveFail"}
	require.NoError(t, f.db.Create(&destContact).Error)
	notADir := filepath.Join(t.TempDir(), "photo-file")
	require.NoError(t, os.WriteFile(notADir, []byte("x"), 0o600))
	opts := BundleImageImport{Config: config.Config{
		ImagesDir: t.TempDir(), ProfilePhotoDir: notADir,
		ImageMaxPixels: 50_000_000, ImageMaxUploadMB: 20,
		ImageMaxPerNote: 10, ImageMaxPerActivity: 10, ImageMaxPerContact: 50,
	}}
	var contactImage models.AccountBundleImage
	for _, im := range bundle.Images {
		if im.OwnerKind == "contact" {
			contactImage = im
			break
		}
	}
	refToID := map[string]uint{"contact/" + f.contact.VCardUID: destContact.ID}
	res := ImportBundleImages(context.Background(), f.db, opts, dest.ID, []models.AccountBundleImage{contactImage},
		map[string]string{f.contact.VCardUID: sourceImg.UUID}, refToID)
	assert.Equal(t, 1, res.Created)
	var got models.Contact
	require.NoError(t, f.db.First(&got, destContact.ID).Error)
	assert.Nil(t, got.MainImageID, "a failed avatar derive is logged and leaves no pointer")
	assert.Empty(t, got.Photo)
}
