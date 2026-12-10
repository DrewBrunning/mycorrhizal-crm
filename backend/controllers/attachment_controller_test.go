package controllers

import (
	"mycorrhizal/attachments"
	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestDeleteAttachment_NotFoundForOtherUser is the real-row cross-owner
// regression for DELETE /attachments/:id (issue #3482): user A deleting user
// B's attachment must be refused at the data-access boundary, so B's row is
// not soft-deleted and B's bytes are not removed from disk. A fake id (999)
// would pass this test even if the handler deleted whoever owned the id, so
// the fixture is a real Attachment row plus its real on-disk file.
func TestDeleteAttachment_NotFoundForOtherUser(t *testing.T) {
	db := dbtest.New(t)

	owner := models.User{Username: "attachment-owner", Password: "password123!A", Email: "attachment-owner@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	intruder := models.User{Username: "attachment-intruder", Password: "password123!A", Email: "attachment-intruder@example.com"}
	require.NoError(t, db.Create(&intruder).Error)

	contact := models.Contact{UserID: owner.ID, Firstname: "Owner"}
	require.NoError(t, db.Create(&contact).Error)

	// Seed the real file through the same helper the upload handler uses, and
	// the row pointing at its server-generated stored name.
	dir := filepath.Join(t.TempDir(), "attachments")
	data := []byte("%PDF-1.4 owner attachment that must survive the refused delete")
	storedName, err := attachments.Save(data, dir)
	require.NoError(t, err)
	attachment := models.Attachment{
		UserID:          owner.ID,
		ContactVCardUID: contact.VCardUID,
		StoredName:      storedName,
		OriginalName:    "owner.pdf",
		ContentType:     "application/pdf",
		SizeBytes:       int64(len(data)),
	}
	require.NoError(t, db.Create(&attachment).Error)

	path, err := attachments.StoredPath(dir, storedName)
	require.NoError(t, err)
	_, err = os.Stat(path)
	require.NoError(t, err, "fixture sanity: the file exists before the refused delete")

	cfg := config.Config{AttachmentsDir: dir}
	gin.SetMode(gin.ReleaseMode)
	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", intruder.ID)
		c.Set("cfg", cfg)
		c.Next()
	})
	router.DELETE("/attachments/:id", func(c *gin.Context) { DeleteAttachment(c, &cfg) })

	req, err := http.NewRequest(http.MethodDelete, "/attachments/"+strconv.FormatUint(uint64(attachment.ID), 10), nil)
	require.NoError(t, err)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assertAppErrorResponse(t, w, http.StatusNotFound, apperrors.ErrCodeNotFound, "")

	var stored models.Attachment
	require.NoError(t, db.Unscoped().First(&stored, attachment.ID).Error,
		"another user's attachment row must survive the refused delete")
	assert.False(t, stored.DeletedAt.Valid, "the row must not be soft-deleted")
	assert.Equal(t, owner.ID, stored.UserID)

	_, err = os.Stat(path)
	assert.NoError(t, err, "another user's attachment file must remain on disk")
}
