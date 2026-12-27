package controllers

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"testing"

	"mycorrhizal/carddav"
	"mycorrhizal/imaging"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/emersion/go-vcard"
	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4085: the documented multipart sensitivity field is accepted on every
// image upload, a deduped upload raises but never lowers the existing row's
// sensitivity, and raising a contact's main image above normal clears the
// outward avatar (including the CardDAV PHOTO property).

func uploadImageSensitivity(t *testing.T, router *gin.Engine, path string, data []byte, sensitivity *string) *httptest.ResponseRecorder {
	t.Helper()
	var buf bytes.Buffer
	w := multipart.NewWriter(&buf)
	part, err := w.CreateFormFile("file", "photo.jpg")
	require.NoError(t, err)
	_, err = part.Write(data)
	require.NoError(t, err)
	if sensitivity != nil {
		require.NoError(t, w.WriteField("sensitivity", *sensitivity))
	}
	require.NoError(t, w.Close())
	req, _ := http.NewRequest("POST", path, &buf)
	req.Header.Set("Content-Type", w.FormDataContentType())
	rec := httptest.NewRecorder()
	router.ServeHTTP(rec, req)
	return rec
}

func sensitivityPtr(s string) *string { return &s }

func countTreeFiles(t *testing.T, root string) int {
	t.Helper()
	n := 0
	err := filepath.WalkDir(root, func(path string, d os.DirEntry, err error) error {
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

type uploadSensitivityEnv struct {
	router  *gin.Engine
	db      *gorm.DB
	dir     string
	ownerID uint
	url     string
	table   string
}

func uploadSensitivityCases(t *testing.T) []struct {
	name string
	make func(t *testing.T) uploadSensitivityEnv
} {
	t.Helper()
	return []struct {
		name string
		make func(t *testing.T) uploadSensitivityEnv
	}{
		{
			name: "contact",
			make: func(t *testing.T) uploadSensitivityEnv {
				env := setupContactImageRouter(t)
				contact := models.Contact{UserID: env.user.ID, Firstname: "Sens"}
				require.NoError(t, env.db.Create(&contact).Error)
				return uploadSensitivityEnv{router: env.router, db: env.db, dir: env.dir, ownerID: contact.ID, url: "/contacts/" + strconv.FormatUint(uint64(contact.ID), 10) + "/images", table: "contact_images"}
			},
		},
		{
			name: "note",
			make: func(t *testing.T) uploadSensitivityEnv {
				env := setupNoteImageRouter(t)
				note := models.Note{UserID: env.user.ID, Content: "Sens", Date: testDate()}
				require.NoError(t, env.db.Create(&note).Error)
				return uploadSensitivityEnv{router: env.router, db: env.db, dir: env.dir, ownerID: note.ID, url: "/notes/" + strconv.FormatUint(uint64(note.ID), 10) + "/images", table: "note_images"}
			},
		},
		{
			name: "activity",
			make: func(t *testing.T) uploadSensitivityEnv {
				env := setupImageRouter(t)
				activity := models.Activity{UserID: env.user.ID, Title: "Sens", Date: testDate()}
				require.NoError(t, env.db.Create(&activity).Error)
				return uploadSensitivityEnv{router: env.router, db: env.db, dir: env.dir, ownerID: activity.ID, url: "/activities/" + strconv.FormatUint(uint64(activity.ID), 10) + "/images", table: "activity_images"}
			},
		},
	}
}

func TestImageUpload_AcceptsAndPersistsSensitivity(t *testing.T) {
	for _, tc := range uploadSensitivityCases(t) {
		t.Run(tc.name, func(t *testing.T) {
			env := tc.make(t)
			seed := 0
			for _, sens := range []string{"private", "secret", ""} {
				seed++
				rec := uploadImageSensitivity(t, env.router, env.url, testJPEGVariant(t, seed), sensitivityPtr(sens))
				require.Equal(t, http.StatusCreated, rec.Code, rec.Body.String())
				var out struct {
					Image struct {
						ID          uint   `json:"id"`
						Sensitivity string `json:"sensitivity"`
					} `json:"image"`
				}
				require.NoError(t, json.Unmarshal(rec.Body.Bytes(), &out))
				want := sens
				if want == "" {
					want = models.ImageSensitivityNormal
				}
				assert.Equal(t, want, out.Image.Sensitivity, "DTO sensitivity")
				var stored string
				require.NoError(t, env.db.Table(env.table).Select("sensitivity").Where("id = ?", out.Image.ID).Scan(&stored).Error)
				assert.Equal(t, want, stored, "persisted sensitivity")
			}
		})
	}
}

func TestImageUpload_RejectsInvalidSensitivityBeforeStoring(t *testing.T) {
	for _, tc := range uploadSensitivityCases(t) {
		t.Run(tc.name, func(t *testing.T) {
			env := tc.make(t)
			before := countTreeFiles(t, env.dir)
			rec := uploadImageSensitivity(t, env.router, env.url, testJPEG(t), sensitivityPtr("bogus"))
			require.Equal(t, http.StatusBadRequest, rec.Code, rec.Body.String())
			reason, params := wireReason(t, rec)
			assert.Equal(t, "validation_invalid", reason)
			assert.Equal(t, "sensitivity", params["field"])
			var count int64
			require.NoError(t, env.db.Table(env.table).Count(&count).Error)
			assert.Zero(t, count, "an invalid sensitivity must not store a row")
			assert.Equal(t, before, countTreeFiles(t, env.dir), "an invalid sensitivity must not store a file")
		})
	}
}

func TestContactImageUpload_DedupeRaisesButNeverLowersSensitivity(t *testing.T) {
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
			env := setupContactImageRouter(t)
			contact := models.Contact{UserID: env.user.ID, Firstname: "DupSens"}
			require.NoError(t, env.db.Create(&contact).Error)
			url := "/contacts/" + strconv.FormatUint(uint64(contact.ID), 10) + "/images"
			data := testJPEG(t)

			first := uploadImageSensitivity(t, env.router, url, data, nil)
			require.Equal(t, http.StatusCreated, first.Code, first.Body.String())
			var created struct {
				Image ContactImageDTO `json:"image"`
			}
			require.NoError(t, json.Unmarshal(first.Body.Bytes(), &created))
			require.NoError(t, env.db.Model(&models.ContactImage{}).Where("id = ?", created.Image.ID).Update("sensitivity", tc.stored).Error)

			second := uploadImageSensitivity(t, env.router, url, data, sensitivityPtr(tc.incoming))
			require.Equal(t, http.StatusOK, second.Code, second.Body.String())
			assert.Contains(t, second.Body.String(), `"deduplicated":true`)
			var out struct {
				Image        ContactImageDTO `json:"image"`
				Deduplicated bool            `json:"deduplicated"`
			}
			require.NoError(t, json.Unmarshal(second.Body.Bytes(), &out))
			assert.True(t, out.Deduplicated)
			assert.Equal(t, created.Image.ID, out.Image.ID)
			assert.Equal(t, tc.want, out.Image.Sensitivity, "response shows the resulting sensitivity")

			var stored models.ContactImage
			require.NoError(t, env.db.First(&stored, created.Image.ID).Error)
			assert.Equal(t, tc.want, stored.Sensitivity, "stored sensitivity")
		})
	}
}

func cardDAVHasPhoto(t *testing.T, env contactImageTestEnv, contact models.Contact) bool {
	t.Helper()
	backend := carddav.NewBackend(env.db, env.profilePhotoDir)
	ctx := carddav.ContextWithUser(context.Background(), env.user.ID, env.user.Username, env.db, env.profilePhotoDir, "")
	obj, err := backend.GetAddressObject(ctx, "/carddav/addressbooks/"+env.user.Username+"/contacts/"+contact.VCardUID+".vcf", nil)
	require.NoError(t, err)
	return len(obj.Card[vcard.FieldPhoto]) > 0
}

func TestContactImages_RaisingMainImageOnDedupeClearsAvatarAndCardDAVPhoto(t *testing.T) {
	for _, sens := range []string{models.ImageSensitivityPrivate, models.ImageSensitivitySecret} {
		t.Run(sens, func(t *testing.T) {
			env := galleryEnv(t)
			contact := models.Contact{UserID: env.user.ID, Firstname: "MainDedupe"}
			require.NoError(t, env.db.Create(&contact).Error)
			url := galleryPath(contact.ID, "/images")
			data := testJPEG(t)

			first := uploadImageSensitivity(t, env.router, url, data, nil)
			require.Equal(t, http.StatusCreated, first.Code, first.Body.String())
			var created struct {
				Image ContactImageDTO `json:"image"`
			}
			require.NoError(t, json.Unmarshal(first.Body.Bytes(), &created))
			rec := galleryDo(env, "PUT", galleryPath(contact.ID, "/main-image"), map[string]any{"image_id": created.Image.ID})
			require.Equal(t, http.StatusOK, rec.Code, rec.Body.String())
			var before models.Contact
			require.NoError(t, env.db.First(&before, contact.ID).Error)
			require.NotEmpty(t, before.Photo)
			require.True(t, cardDAVHasPhoto(t, env, before), "control: the normal main image has an outward PHOTO")

			second := uploadImageSensitivity(t, env.router, url, data, sensitivityPtr(sens))
			require.Equal(t, http.StatusOK, second.Code, second.Body.String())
			var out struct {
				Image        ContactImageDTO `json:"image"`
				Deduplicated bool            `json:"deduplicated"`
			}
			require.NoError(t, json.Unmarshal(second.Body.Bytes(), &out))
			assert.True(t, out.Deduplicated)
			assert.Equal(t, sens, out.Image.Sensitivity)

			var after models.Contact
			require.NoError(t, env.db.First(&after, contact.ID).Error)
			assert.Nil(t, after.MainImageID, "the raised main image is cleared")
			assert.Empty(t, after.Photo, "the derived avatar is cleared")
			assert.Empty(t, after.PhotoThumbnail)
			assert.NoFileExists(t, filepath.Join(env.profilePhotoDir, before.Photo))
			assert.False(t, cardDAVHasPhoto(t, env, after), "the CardDAV PHOTO property is cleared")
		})
	}
}

func TestContactImages_RaisingMainImageOnAdoptClearsAvatarAndCardDAVPhoto(t *testing.T) {
	for _, sens := range []string{models.ImageSensitivityPrivate, models.ImageSensitivitySecret} {
		t.Run(sens, func(t *testing.T) {
			env := galleryEnv(t)
			contact := models.Contact{UserID: env.user.ID, Firstname: "MainAdopt"}
			require.NoError(t, env.db.Create(&contact).Error)
			note := models.Note{UserID: env.user.ID, ContactID: &contact.ID, Content: "n"}
			require.NoError(t, env.db.Create(&note).Error)
			data := testJPEG(t)

			first := uploadImageSensitivity(t, env.router, galleryPath(contact.ID, "/images"), data, nil)
			require.Equal(t, http.StatusCreated, first.Code, first.Body.String())
			var created struct {
				Image ContactImageDTO `json:"image"`
			}
			require.NoError(t, json.Unmarshal(first.Body.Bytes(), &created))
			rec := galleryDo(env, "PUT", galleryPath(contact.ID, "/main-image"), map[string]any{"image_id": created.Image.ID})
			require.Equal(t, http.StatusOK, rec.Code, rec.Body.String())
			var before models.Contact
			require.NoError(t, env.db.First(&before, contact.ID).Error)
			require.True(t, cardDAVHasPhoto(t, env, before))

			noteSvc := services.NoteImageService(env.db, imaging.Store{Dir: env.dir}, 10, 50_000_000, 20<<20, services.UserQuota{})
			noteImg, err := noteSvc.Upload(context.Background(), env.user.ID, services.OwnerRef{ID: note.ID}, bytes.NewReader(data))
			require.NoError(t, err)
			require.NoError(t, env.db.Model(&models.NoteImage{}).Where("id = ?", noteImg.ID).Update("sensitivity", sens).Error)

			adopt := galleryDo(env, "POST", galleryPath(contact.ID, "/images/adopt"), map[string]any{"source_kind": "note", "source_id": note.ID, "image_id": noteImg.ID})
			require.Equal(t, http.StatusOK, adopt.Code, adopt.Body.String())
			var out struct {
				Image        ContactImageDTO `json:"image"`
				Deduplicated bool            `json:"deduplicated"`
			}
			require.NoError(t, json.Unmarshal(adopt.Body.Bytes(), &out))
			assert.True(t, out.Deduplicated)
			assert.Equal(t, sens, out.Image.Sensitivity)

			var after models.Contact
			require.NoError(t, env.db.First(&after, contact.ID).Error)
			assert.Nil(t, after.MainImageID)
			assert.Empty(t, after.Photo)
			assert.Empty(t, after.PhotoThumbnail)
			assert.NoFileExists(t, filepath.Join(env.profilePhotoDir, before.Photo))
			assert.False(t, cardDAVHasPhoto(t, env, after))
		})
	}
}

func TestContactImages_DedupeRaiseMainImageClearFailureSurfaces(t *testing.T) {
	env := galleryEnv(t)
	contact := models.Contact{UserID: env.user.ID, Firstname: "MainClearFail"}
	require.NoError(t, env.db.Create(&contact).Error)
	url := galleryPath(contact.ID, "/images")
	data := testJPEG(t)
	first := uploadImageSensitivity(t, env.router, url, data, nil)
	require.Equal(t, http.StatusCreated, first.Code, first.Body.String())
	var created struct {
		Image ContactImageDTO `json:"image"`
	}
	require.NoError(t, json.Unmarshal(first.Body.Bytes(), &created))
	require.Equal(t, http.StatusOK, galleryDo(env, "PUT", galleryPath(contact.ID, "/main-image"), map[string]any{"image_id": created.Image.ID}).Code)

	require.NoError(t, env.db.Callback().Update().Before("gorm:update").Register("test:fail_contact_save_on_dedupe", func(tx *gorm.DB) {
		if tx.Statement.Table == "contacts" {
			_ = tx.AddError(errors.New("boom"))
		}
	}))
	second := uploadImageSensitivity(t, env.router, url, data, sensitivityPtr(models.ImageSensitivityPrivate))
	assert.Equal(t, http.StatusInternalServerError, second.Code, second.Body.String())
	var row models.ContactImage
	require.NoError(t, env.db.First(&row, created.Image.ID).Error)
	assert.Equal(t, models.ImageSensitivityPrivate, row.Sensitivity, "the raised sensitivity is still persisted")
}
