package controllers

import (
	"bytes"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// This file pins the ownership predicate of the image gallery at the
// data-access boundary (backend trap 5) for all three owner kinds. Every
// operation that names an image is owner-scoped: the URL's owner must belong to
// the caller AND the image row must belong to both that owner and the caller.
//
// The setup deliberately includes two foreign-row shapes so removing either
// half of the service's scope fails:
//   - an image on user A's *second* owner, requested through A's first owner:
//     the user filter matches, so only the owner-key predicate stops it;
//   - for contacts, an image on user B's owner whose vCard UID collides with
//     A's first contact (the per-user unique index allows this): the owner-key
//     predicate matches, so only the user_id predicate stops it.
//
// Unlike the single-image cross-user tests in #3474, this covers the whole
// five-operation matrix (file, thumbnail, PATCH sensitivity, DELETE and the
// contact main-image PUT) against real rows, real files and Unscoped state.

type crossOwnerImageEnv struct {
	db     *gorm.DB
	router *gin.Engine
	user   models.User
	dir    string
}

func setupCrossOwnerImageRouter(t *testing.T) crossOwnerImageEnv {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	user := models.User{Username: "cross-owner-a", Password: "password123!A", Email: "cross-owner-a@example.com"}
	require.NoError(t, db.Create(&user).Error)

	dir := filepath.Join(t.TempDir(), "images")
	cfg := config.Config{
		ProfilePhotoDir:     t.TempDir(),
		ImagesDir:           dir,
		ImageMaxUploadMB:    20,
		ImageMaxPixels:      50_000_000,
		ImageMaxPerContact:  50,
		ImageMaxPerNote:     10,
		ImageMaxPerActivity: 10,
	}
	router := gin.Default()
	router.MaxMultipartMemory = 10 << 20
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", user.ID)
		c.Set("cfg", cfg)
		c.Next()
	})

	router.PUT("/contacts/:id/main-image", PutContactMainImage)

	router.GET("/contacts/:id/images/:image_id/file", func(c *gin.Context) { DownloadContactImage(c, false) })
	router.GET("/contacts/:id/images/:image_id/thumbnail", func(c *gin.Context) { DownloadContactImage(c, true) })
	router.PATCH("/contacts/:id/images/:image_id", PatchContactImage)
	router.DELETE("/contacts/:id/images/:image_id", DeleteContactImage)

	router.GET("/notes/:id/images/:image_id/file", func(c *gin.Context) { DownloadNoteImage(c, false) })
	router.GET("/notes/:id/images/:image_id/thumbnail", func(c *gin.Context) { DownloadNoteImage(c, true) })
	router.PATCH("/notes/:id/images/:image_id", PatchNoteImage)
	router.DELETE("/notes/:id/images/:image_id", DeleteNoteImage)

	router.GET("/activities/:id/images/:image_id/file", func(c *gin.Context) { DownloadActivityImage(c, false) })
	router.GET("/activities/:id/images/:image_id/thumbnail", func(c *gin.Context) { DownloadActivityImage(c, true) })
	router.PATCH("/activities/:id/images/:image_id", PatchActivityImage)
	router.DELETE("/activities/:id/images/:image_id", DeleteActivityImage)

	return crossOwnerImageEnv{db: db, router: router, user: user, dir: dir}
}

// crossOwnerImageTarget is one copied image row to try to reach through an
// owner that does not own it.
type crossOwnerImageTarget struct {
	name       string
	imageID    uint
	ownerUser  uint
	storedName string
	thumbName  string
	full       []byte
	thumb      []byte
	before     crossOwnerSnapshot
}

type crossOwnerSnapshot struct {
	sensitivity string
	updatedAt   time.Time
	deletedAt   gorm.DeletedAt
}

func crossOwnerSnapshotOf[T any, P interface {
	*T
	services.ImageRow
}](t *testing.T, db *gorm.DB, id uint) crossOwnerSnapshot {
	t.Helper()
	var row T
	require.NoError(t, db.Unscoped().First(&row, id).Error)
	f := P(&row).Fields()
	return crossOwnerSnapshot{sensitivity: f.Sensitivity, updatedAt: f.UpdatedAt, deletedAt: f.DeletedAt}
}

// seedCrossOwnerImageFields writes a real full image and thumbnail under the
// owner's user directory and returns the matching ImageFields.
func seedCrossOwnerImageFields(t *testing.T, dir string, userID uint, variant int) (models.ImageFields, []byte, []byte) {
	t.Helper()
	full := testJPEGVariant(t, variant)
	thumb := testJPEGVariant(t, variant+100)

	userDir := filepath.Join(dir, "u"+strconv.FormatUint(uint64(userID), 10))
	require.NoError(t, os.MkdirAll(userDir, 0o755))
	suffix := uuid.NewString()
	storedName := "cross-owner-" + suffix + ".jpg"
	thumbName := "cross-owner-" + suffix + "-thumb.jpg"
	require.NoError(t, os.WriteFile(filepath.Join(userDir, storedName), full, 0o600))
	require.NoError(t, os.WriteFile(filepath.Join(userDir, thumbName), thumb, 0o600))

	return models.ImageFields{
		UserID:         userID,
		UUID:           uuid.NewString(),
		StoredName:     storedName,
		ThumbName:      thumbName,
		MIMEType:       "image/jpeg",
		ThumbMIMEType:  "image/jpeg",
		Width:          64,
		Height:         48,
		SizeBytes:      int64(len(full)),
		ThumbSizeBytes: int64(len(thumb)),
		Sensitivity:    models.ImageSensitivityNormal,
	}, full, thumb
}

func crossOwnerImagePath(env crossOwnerImageEnv, target crossOwnerImageTarget, name string) string {
	return filepath.Join(env.dir, "u"+strconv.FormatUint(uint64(target.ownerUser), 10), name)
}

// assertImageUntouched pins that a rejected request left the row and both files
// exactly as seeded: no sensitivity write, no soft delete, no file removal.
func assertImageUntouched(t *testing.T, before, after crossOwnerSnapshot, env crossOwnerImageEnv, target crossOwnerImageTarget) {
	t.Helper()
	assert.Equal(t, before.sensitivity, after.sensitivity, "sensitivity must not change")
	assert.True(t, before.updatedAt.Equal(after.updatedAt), "the row must not be written")
	assert.False(t, after.deletedAt.Valid, "the row must not be soft-deleted")
	for _, name := range []string{target.storedName, target.thumbName} {
		_, err := os.Stat(crossOwnerImagePath(env, target, name))
		require.NoError(t, err, "image file must remain on disk: %s", name)
	}
}

// assertNoImageBytes proves a rejected download did not leak the full variant
// or its thumbnail, and did not answer as an image at all.
func assertNoImageBytes(t *testing.T, rec *httptest.ResponseRecorder, target crossOwnerImageTarget) {
	t.Helper()
	for _, variant := range [][]byte{target.full, target.thumb} {
		assert.False(t, bytes.Contains(rec.Body.Bytes(), variant), "the response must contain no image bytes")
	}
	assert.False(t, bytes.HasPrefix(rec.Body.Bytes(), []byte{0xFF, 0xD8, 0xFF}), "the response must not be a JPEG")
	assert.NotEqual(t, "image/jpeg", rec.Header().Get("Content-Type"))
}

// crossOwnerImageOps is the per-owner route shape: every owner kind has the
// gallery routes; only contacts have a main-image pointer.
type crossOwnerImageOps struct {
	imagesBase string
	mainImage  string
}

// runCrossOwnerImageMatrix calls each operation through the acting user's first
// owner and asserts a typed 404 with an untouched row/file for every target.
func runCrossOwnerImageMatrix(t *testing.T, env crossOwnerImageEnv, ops crossOwnerImageOps, target crossOwnerImageTarget, load func() crossOwnerSnapshot) {
	t.Helper()

	requests := []struct {
		name   string
		method string
		path   string
		body   []byte
	}{
		{"get file", http.MethodGet, fmt.Sprintf("%s/%d/file", ops.imagesBase, target.imageID), nil},
		{"get thumbnail", http.MethodGet, fmt.Sprintf("%s/%d/thumbnail", ops.imagesBase, target.imageID), nil},
		{"patch sensitivity", http.MethodPatch, fmt.Sprintf("%s/%d", ops.imagesBase, target.imageID), []byte(`{"sensitivity":"secret"}`)},
		{"delete", http.MethodDelete, fmt.Sprintf("%s/%d", ops.imagesBase, target.imageID), nil},
	}
	if ops.mainImage != "" {
		requests = append(requests, struct {
			name   string
			method string
			path   string
			body   []byte
		}{"put main image", http.MethodPut, ops.mainImage, []byte(fmt.Sprintf(`{"image_id":%d}`, target.imageID))})
	}

	for _, request := range requests {
		t.Run(target.name+"/"+request.name, func(t *testing.T) {
			var body *bytes.Reader
			if request.body != nil {
				body = bytes.NewReader(request.body)
			}
			var req *http.Request
			var err error
			if body == nil {
				req, err = http.NewRequest(request.method, request.path, nil)
			} else {
				req, err = http.NewRequest(request.method, request.path, body)
				req.Header.Set("Content-Type", "application/json")
			}
			require.NoError(t, err)

			rec := httptest.NewRecorder()
			env.router.ServeHTTP(rec, req)

			alAssertError(t, rec, http.StatusNotFound, "NOT_FOUND", "")
			assertNoImageBytes(t, rec, target)
			assertImageUntouched(t, target.before, load(), env, target)
		})
	}
}

func TestImageCrossOwner_Contact(t *testing.T) {
	env := setupCrossOwnerImageRouter(t)

	other := models.User{Username: "cross-owner-b", Password: "password123!A", Email: "cross-owner-b@example.com"}
	require.NoError(t, env.db.Create(&other).Error)

	// A's first contact is the URL owner used for every call.
	first := models.Contact{UserID: env.user.ID, Firstname: "First"}
	require.NoError(t, env.db.Create(&first).Error)
	// A's second contact is a legitimate owner A can reach directly, but not
	// through `first`.
	second := models.Contact{UserID: env.user.ID, Firstname: "Second"}
	require.NoError(t, env.db.Create(&second).Error)
	// B's contact deliberately reuses A's first vCard UID: vCard UIDs are only
	// unique per user, and a colliding import is exactly the real-world shape
	// that makes the user_id half of the image scope load-bearing.
	foreign := models.Contact{UserID: other.ID, Firstname: "Foreign", VCardUID: first.VCardUID}
	require.NoError(t, env.db.Create(&foreign).Error)

	seed := func(userID uint, ownerUID string, variant int) crossOwnerImageTarget {
		fields, full, thumb := seedCrossOwnerImageFields(t, env.dir, userID, variant)
		row := models.ContactImage{ImageFields: fields, ContactVCardUID: ownerUID}
		require.NoError(t, env.db.Create(&row).Error)
		return crossOwnerImageTarget{
			name:       "u" + strconv.FormatUint(uint64(userID), 10) + "-image-" + strconv.FormatUint(uint64(row.ID), 10),
			imageID:    row.ID,
			ownerUser:  userID,
			storedName: row.StoredName,
			thumbName:  row.ThumbName,
			full:       full,
			thumb:      thumb,
			before:     crossOwnerSnapshotOf[models.ContactImage, *models.ContactImage](t, env.db, row.ID),
		}
	}

	targets := []crossOwnerImageTarget{
		seed(env.user.ID, second.VCardUID, 11),
		seed(other.ID, foreign.VCardUID, 21),
	}

	for _, target := range targets {
		load := func() crossOwnerSnapshot {
			return crossOwnerSnapshotOf[models.ContactImage, *models.ContactImage](t, env.db, target.imageID)
		}
		runCrossOwnerImageMatrix(t, env, crossOwnerImageOps{
			imagesBase: fmt.Sprintf("/contacts/%d/images", first.ID),
			mainImage:  fmt.Sprintf("/contacts/%d/main-image", first.ID),
		}, target, load)
	}
}

func TestImageCrossOwner_Note(t *testing.T) {
	env := setupCrossOwnerImageRouter(t)

	other := models.User{Username: "cross-owner-note-b", Password: "password123!A", Email: "cross-owner-note-b@example.com"}
	require.NoError(t, env.db.Create(&other).Error)

	first := models.Note{UserID: env.user.ID, Content: "first", Date: testDate()}
	require.NoError(t, env.db.Create(&first).Error)
	second := models.Note{UserID: env.user.ID, Content: "second", Date: testDate()}
	require.NoError(t, env.db.Create(&second).Error)
	foreign := models.Note{UserID: other.ID, Content: "foreign", Date: testDate()}
	require.NoError(t, env.db.Create(&foreign).Error)

	seed := func(userID uint, ownerID uint, variant int) crossOwnerImageTarget {
		fields, full, thumb := seedCrossOwnerImageFields(t, env.dir, userID, variant)
		row := models.NoteImage{ImageFields: fields, NoteID: ownerID}
		require.NoError(t, env.db.Create(&row).Error)
		return crossOwnerImageTarget{
			name:       "u" + strconv.FormatUint(uint64(userID), 10) + "-image-" + strconv.FormatUint(uint64(row.ID), 10),
			imageID:    row.ID,
			ownerUser:  userID,
			storedName: row.StoredName,
			thumbName:  row.ThumbName,
			full:       full,
			thumb:      thumb,
			before:     crossOwnerSnapshotOf[models.NoteImage, *models.NoteImage](t, env.db, row.ID),
		}
	}

	targets := []crossOwnerImageTarget{
		seed(env.user.ID, second.ID, 31),
		seed(other.ID, foreign.ID, 41),
	}

	for _, target := range targets {
		load := func() crossOwnerSnapshot {
			return crossOwnerSnapshotOf[models.NoteImage, *models.NoteImage](t, env.db, target.imageID)
		}
		runCrossOwnerImageMatrix(t, env, crossOwnerImageOps{
			imagesBase: fmt.Sprintf("/notes/%d/images", first.ID),
		}, target, load)
	}
}

func TestImageCrossOwner_Activity(t *testing.T) {
	env := setupCrossOwnerImageRouter(t)

	other := models.User{Username: "cross-owner-activity-b", Password: "password123!A", Email: "cross-owner-activity-b@example.com"}
	require.NoError(t, env.db.Create(&other).Error)

	first := models.Activity{UserID: env.user.ID, Title: "first", Date: testDate()}
	require.NoError(t, env.db.Create(&first).Error)
	second := models.Activity{UserID: env.user.ID, Title: "second", Date: testDate()}
	require.NoError(t, env.db.Create(&second).Error)
	foreign := models.Activity{UserID: other.ID, Title: "foreign", Date: testDate()}
	require.NoError(t, env.db.Create(&foreign).Error)

	seed := func(userID uint, ownerID uint, variant int) crossOwnerImageTarget {
		fields, full, thumb := seedCrossOwnerImageFields(t, env.dir, userID, variant)
		row := models.ActivityImage{ImageFields: fields, ActivityID: ownerID}
		require.NoError(t, env.db.Create(&row).Error)
		return crossOwnerImageTarget{
			name:       "u" + strconv.FormatUint(uint64(userID), 10) + "-image-" + strconv.FormatUint(uint64(row.ID), 10),
			imageID:    row.ID,
			ownerUser:  userID,
			storedName: row.StoredName,
			thumbName:  row.ThumbName,
			full:       full,
			thumb:      thumb,
			before:     crossOwnerSnapshotOf[models.ActivityImage, *models.ActivityImage](t, env.db, row.ID),
		}
	}

	targets := []crossOwnerImageTarget{
		seed(env.user.ID, second.ID, 51),
		seed(other.ID, foreign.ID, 61),
	}

	for _, target := range targets {
		load := func() crossOwnerSnapshot {
			return crossOwnerSnapshotOf[models.ActivityImage, *models.ActivityImage](t, env.db, target.imageID)
		}
		runCrossOwnerImageMatrix(t, env, crossOwnerImageOps{
			imagesBase: fmt.Sprintf("/activities/%d/images", first.ID),
		}, target, load)
	}
}
