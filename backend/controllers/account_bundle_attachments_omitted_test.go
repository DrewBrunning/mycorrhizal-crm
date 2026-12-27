package controllers

import (
	"net/http"
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4336: the export says how many attachments it leaves out, so a client
// can warn even when the destination is too old to report the loss itself.
func TestExportAccountBundle_AttachmentsOmittedHeader(t *testing.T) {
	db, router := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	router.GET("/export/account", ExportAccountBundle)

	w := exportBundleOnce(t, router)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Equal(t, "0", w.Header().Get("X-Mycorrhizal-Bundle-Attachments-Omitted"))

	other := models.User{Username: "omitted-other", Password: "password123!A", Email: "omitted-other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Dana"}
	require.NoError(t, db.Create(&contact).Error)
	for _, owner := range []uint{user.ID, user.ID, user.ID, other.ID} {
		require.NoError(t, db.Create(&models.Attachment{
			UserID: owner, ContactVCardUID: contact.VCardUID, StoredName: "s", OriginalName: "f.pdf",
			ContentType: "application/pdf", SizeBytes: 1,
		}).Error)
	}

	w = exportBundleOnce(t, router)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Equal(t, "3", w.Header().Get("X-Mycorrhizal-Bundle-Attachments-Omitted"), "only the caller's own attachments count")
}
