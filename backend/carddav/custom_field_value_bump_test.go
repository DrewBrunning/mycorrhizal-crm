package carddav

// Issue #4083: adding a contact's first value for an active vcard-projected
// custom field must advance the CardDAV ETag (PROPFIND) and serve the
// property on GET.

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestCardDAV_AddingFirstProjectedValueBumpsETagAndServesProperty(t *testing.T) {
	gin.SetMode(gin.TestMode)
	db := dbtest.New(t)
	user := models.User{Username: "dav-bump", Password: "password123!A", Email: "dav-bump@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "vcard:X-CLUB", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)

	photoDir := t.TempDir()
	handler := NewHandler(db, photoDir)
	h := handler.GinHandler()
	propfind := func() string {
		t.Helper()
		w := httptest.NewRecorder()
		req, _ := http.NewRequest("PROPFIND", "/carddav/addressbooks/"+user.Username+"/contacts/", strings.NewReader(
			`<?xml version="1.0" encoding="utf-8" ?><D:propfind xmlns:D="DAV:"><D:prop><D:getetag/></D:prop></D:propfind>`))
		req.Header.Set("Depth", "1")
		req.Header.Set("Content-Type", "application/xml")
		c, _ := gin.CreateTestContext(w)
		c.Request = req
		c.Set("userID", user.ID)
		c.Set("username", user.Username)
		h(c)
		require.Equal(t, http.StatusMultiStatus, w.Code)
		return w.Body.String()
	}

	oldETag := fmt.Sprintf("e-%d-1", contact.ID)
	newETag := fmt.Sprintf("e-%d-2", contact.ID)
	before := propfind()
	require.Contains(t, before, oldETag, "the initial PROPFIND carries the contact's first ETag")

	_, appErr := services.NewCustomFieldService(db).ReplaceFieldValues(
		context.Background(), user.ID, contact.VCardUID, models.FieldDefinitionTargetContact,
		[]models.FieldValueInput{{FieldDefinitionID: def.ID, Value: json.RawMessage(`"Chess"`)}})
	require.Nil(t, appErr)

	after := propfind()
	assert.Contains(t, after, newETag, "adding the first projected value advances the PROPFIND ETag")
	assert.NotContains(t, after, oldETag, "the stale ETag must no longer be served")

	backend := NewBackend(db, photoDir)
	ctx := ContextWithUser(context.Background(), user.ID, user.Username, db, photoDir, "")
	obj, err := backend.GetAddressObject(ctx, "/carddav/addressbooks/"+user.Username+"/contacts/"+contact.VCardUID+".vcf", nil)
	require.NoError(t, err)
	assertCardProp(t, obj.Card, "X-CLUB", "GET serves the newly added projected custom-field property")
}
