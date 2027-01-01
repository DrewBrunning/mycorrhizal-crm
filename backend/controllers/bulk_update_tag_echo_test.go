package controllers

import (
	"net/http"
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4586: the bulk field update must not store the projected tag names.
func TestBulkUpdateFieldsDoesNotStoreProjectedTags(t *testing.T) {
	db, router := bulkTestRouter(t)
	user := createBulkTestUser(t, db)
	alice := createBulkContact(t, db, user.ID, "Alice")
	tag := models.Tag{UserID: user.ID, Name: "climbing"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: alice.VCardUID}).Error)

	code, result := doBulk(t, router, models.BulkContactOperationInput{
		Action: "update_fields", VCardUIDs: []string{alice.VCardUID}, Set: map[string]string{"organization": "Acme"},
	})
	require.Equal(t, http.StatusOK, code)
	require.Equal(t, 1, result.Succeeded)
	assert.Empty(t, reloadBulkContact(t, db, alice.ID).Card.Keywords)
}
