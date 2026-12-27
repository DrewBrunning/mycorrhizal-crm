package controllers

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4084: both account-deletion paths must remove the deleted user's
// contact profile-photo files (including trashed contacts and legacy file
// thumbnails) after the DB transaction commits, and must leave them alone when
// the transaction rolls back or the collection lookup fails.

func writeProfilePhoto(t *testing.T, dir, name string) string {
	t.Helper()
	p := filepath.Join(dir, name)
	require.NoError(t, os.WriteFile(p, []byte("photo-bytes"), 0o600))
	return p
}

func deleteUserProfilePhotoRouter(db *gorm.DB, actorID uint, cfg config.Config) *gin.Engine {
	gin.SetMode(gin.ReleaseMode)
	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", actorID)
		c.Set("cfg", cfg)
		c.Next()
	})
	router.DELETE("/users/:id", DeleteUser)
	return router
}

// TestReviewDeleteOwnAccountRemovesProfilePhotoFile is the reproduction named
// in issue #4084: self-service deletion must remove the contact's photo file
// so no orphan is left in PROFILE_PHOTO_DIR.
func TestReviewDeleteOwnAccountRemovesProfilePhotoFile(t *testing.T) {
	db, router, cfg := deleteAccountTestEnv(t)
	photoDir := t.TempDir()
	cfg.ProfilePhotoDir = photoDir
	user := seedDeleteAccountUser(t, db, "photo-self", false)
	contact := models.Contact{
		UserID:         user.ID,
		Firstname:      "Solo",
		Photo:          "self-photo.jpg",
		PhotoThumbnail: "self-thumb.jpg",
	}
	require.NoError(t, db.Create(&contact).Error)
	writeProfilePhoto(t, photoDir, contact.Photo)
	writeProfilePhoto(t, photoDir, contact.PhotoThumbnail)

	token, err := services.IssueSession(db, user, cfg, "", "")
	require.NoError(t, err)
	w, _ := doRequest(router, deleteAccountRequest(token, map[string]string{"current_password": strongPassword}))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var remaining models.User
	assert.ErrorIs(t, db.Unscoped().First(&remaining, user.ID).Error, gorm.ErrRecordNotFound)
	var contactCount int64
	require.NoError(t, db.Unscoped().Model(&models.Contact{}).Where("user_id = ?", user.ID).Count(&contactCount).Error)
	assert.Zero(t, contactCount)
	for _, name := range []string{contact.Photo, contact.PhotoThumbnail} {
		assert.NoFileExists(t, filepath.Join(photoDir, name))
	}
	entries, err := os.ReadDir(photoDir)
	require.NoError(t, err)
	assert.Empty(t, entries, "no orphaned profile-photo file may remain")
}

// TestReviewDeleteUserRemovesProfilePhotoFile is the admin-deletion
// counterpart named in issue #4084.
func TestReviewDeleteUserRemovesProfilePhotoFile(t *testing.T) {
	db := dbtest.New(t)
	photoDir := t.TempDir()
	actor := models.User{Username: "photo-admin", Email: "photo-admin@example.com", Password: "password123!A", IsAdmin: true}
	require.NoError(t, db.Create(&actor).Error)
	target := models.User{Username: "photo-target", Email: "photo-target@example.com", Password: "password123!A"}
	require.NoError(t, db.Create(&target).Error)
	contact := models.Contact{UserID: target.ID, Firstname: "Target", Photo: "target-photo.jpg", PhotoThumbnail: "target-thumb.jpg"}
	require.NoError(t, db.Create(&contact).Error)
	writeProfilePhoto(t, photoDir, contact.Photo)
	writeProfilePhoto(t, photoDir, contact.PhotoThumbnail)

	router := deleteUserProfilePhotoRouter(db, actor.ID, config.Config{ProfilePhotoDir: photoDir})
	req, _ := http.NewRequest(http.MethodDelete, "/users/"+strconv.FormatUint(uint64(target.ID), 10), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	for _, name := range []string{contact.Photo, contact.PhotoThumbnail} {
		assert.NoFileExists(t, filepath.Join(photoDir, name))
	}
}

func TestReviewDeleteUserRemovesAllOwnedContactPhotoFilesIncludingTrashed(t *testing.T) {
	db := dbtest.New(t)
	photoDir := t.TempDir()
	actor := models.User{Username: "photo-matrix-admin", Email: "photo-matrix-admin@example.com", Password: "password123!A", IsAdmin: true}
	require.NoError(t, db.Create(&actor).Error)
	target := models.User{Username: "photo-matrix-target", Email: "photo-matrix-target@example.com", Password: "password123!A"}
	require.NoError(t, db.Create(&target).Error)
	other := models.User{Username: "photo-matrix-other", Email: "photo-matrix-other@example.com", Password: "password123!A"}
	require.NoError(t, db.Create(&other).Error)

	live := models.Contact{UserID: target.ID, Firstname: "Live", Photo: "live.jpg", PhotoThumbnail: "live-thumb.jpg"}
	trashed := models.Contact{UserID: target.ID, Firstname: "Trash", Photo: "trash.jpg", PhotoThumbnail: "data:image/png;base64,AAAA"}
	second := models.Contact{UserID: target.ID, Firstname: "Second", Photo: "second.jpg"}
	foreign := models.Contact{UserID: other.ID, Firstname: "Other", Photo: "other.jpg", PhotoThumbnail: "other-thumb.jpg"}
	for _, c := range []*models.Contact{&live, &trashed, &second, &foreign} {
		require.NoError(t, db.Create(c).Error)
	}
	for _, name := range []string{"live.jpg", "live-thumb.jpg", "trash.jpg", "second.jpg", "other.jpg", "other-thumb.jpg"} {
		writeProfilePhoto(t, photoDir, name)
	}
	require.NoError(t, db.Delete(&trashed).Error)

	router := deleteUserProfilePhotoRouter(db, actor.ID, config.Config{ProfilePhotoDir: photoDir})
	req, _ := http.NewRequest(http.MethodDelete, "/users/"+strconv.FormatUint(uint64(target.ID), 10), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	for _, name := range []string{"live.jpg", "live-thumb.jpg", "trash.jpg", "second.jpg"} {
		assert.NoFileExists(t, filepath.Join(photoDir, name), "owned photo %s must be removed", name)
	}
	assert.FileExists(t, filepath.Join(photoDir, "other.jpg"), "another user's photo must survive")
	assert.FileExists(t, filepath.Join(photoDir, "other-thumb.jpg"), "another user's thumbnail must survive")
}

func TestReviewDeleteOwnAccount_AlreadyMissingPhotoFileIsIdempotent(t *testing.T) {
	db, router, cfg := deleteAccountTestEnv(t)
	photoDir := t.TempDir()
	cfg.ProfilePhotoDir = photoDir
	user := seedDeleteAccountUser(t, db, "photo-missing", false)
	missing := models.Contact{UserID: user.ID, Firstname: "Missing", Photo: "already-gone.jpg"}
	present := models.Contact{UserID: user.ID, Firstname: "Present", Photo: "present.jpg"}
	require.NoError(t, db.Create(&missing).Error)
	require.NoError(t, db.Create(&present).Error)
	writeProfilePhoto(t, photoDir, present.Photo)

	token, err := services.IssueSession(db, user, cfg, "", "")
	require.NoError(t, err)
	w, _ := doRequest(router, deleteAccountRequest(token, map[string]string{"current_password": strongPassword}))
	assert.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.NoFileExists(t, filepath.Join(photoDir, present.Photo), "remaining owned files are still removed")
}

func TestReviewDeleteOwnAccount_PhotoCollectionFailureAborts(t *testing.T) {
	db := dbtest.New(t)
	photoDir := t.TempDir()
	cfg := &config.Config{JWTSecretKey: testJWTSecret, JWTExpiryHours: 24, ProfilePhotoDir: photoDir}
	user := seedDeleteAccountUser(t, db, "photo-dberr", false)
	contact := models.Contact{UserID: user.ID, Firstname: "Err", Photo: "keep-on-error.jpg"}
	require.NoError(t, db.Create(&contact).Error)
	writeProfilePhoto(t, photoDir, contact.Photo)
	require.NoError(t, db.Exec("DROP TABLE contacts").Error)

	router := selfDeleteRouter(db, cfg, user.ID, true)
	req := deleteAccountRequest("", map[string]string{"current_password": strongPassword})
	w, _ := doRequest(router, req)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	var stillThere models.User
	assert.NoError(t, db.First(&stillThere, user.ID).Error, "a photo collection failure must abort before deleting the account")
	assert.FileExists(t, filepath.Join(photoDir, contact.Photo))
}

func TestReviewDeleteUser_PhotoCollectionFailureAborts(t *testing.T) {
	db := dbtest.New(t)
	photoDir := t.TempDir()
	actor := models.User{Username: "photo-err-admin", Email: "photo-err-admin@example.com", Password: "password123!A", IsAdmin: true}
	require.NoError(t, db.Create(&actor).Error)
	target := models.User{Username: "photo-err-target", Email: "photo-err-target@example.com", Password: "password123!A"}
	require.NoError(t, db.Create(&target).Error)
	contact := models.Contact{UserID: target.ID, Firstname: "Err", Photo: "keep-admin-error.jpg"}
	require.NoError(t, db.Create(&contact).Error)
	writeProfilePhoto(t, photoDir, contact.Photo)
	require.NoError(t, db.Exec("DROP TABLE contacts").Error)

	router := deleteUserProfilePhotoRouter(db, actor.ID, config.Config{ProfilePhotoDir: photoDir})
	req, _ := http.NewRequest(http.MethodDelete, "/users/"+strconv.FormatUint(uint64(target.ID), 10), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	var stillThere models.User
	assert.NoError(t, db.First(&stillThere, target.ID).Error, "a photo collection failure must abort before deleting the user")
	assert.FileExists(t, filepath.Join(photoDir, contact.Photo))
}

func TestReviewDeleteOwnAccount_RolledBackTransactionLeavesPhotoFiles(t *testing.T) {
	db := dbtest.New(t)
	photoDir := t.TempDir()
	cfg := &config.Config{JWTSecretKey: testJWTSecret, JWTExpiryHours: 24, ProfilePhotoDir: photoDir}
	user := seedDeleteAccountUser(t, db, "photo-rollback", false)
	contact := models.Contact{UserID: user.ID, Firstname: "Rollback", Photo: "rollback.jpg", PhotoThumbnail: "rollback-thumb.jpg"}
	require.NoError(t, db.Create(&contact).Error)
	activity := models.Activity{UserID: user.ID, Title: "rollback", Type: "call"}
	require.NoError(t, db.Create(&activity).Error)
	require.NoError(t, db.Model(&activity).Association("Contacts").Append(&contact))
	writeProfilePhoto(t, photoDir, contact.Photo)
	writeProfilePhoto(t, photoDir, contact.PhotoThumbnail)
	require.NoError(t, db.Exec("DROP TABLE activity_contacts").Error)

	router := selfDeleteRouter(db, cfg, user.ID, true)
	req := deleteAccountRequest("", map[string]string{"current_password": strongPassword})
	w, _ := doRequest(router, req)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	for _, name := range []string{contact.Photo, contact.PhotoThumbnail} {
		assert.FileExists(t, filepath.Join(photoDir, name), "a rolled-back deletion must leave %s in place", name)
	}
}
