package carddav

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4088: a CardDAV PUT to an existing card must not overwrite the
// contact's immutable VCardUID; every UID-keyed graph row would be orphaned.

func seedUIDKeyedGraphRows(t *testing.T, db *gorm.DB, userID uint, contactUID, otherUID string) {
	t.Helper()

	circle := models.Circle{UserID: userID, Name: "Friends"}
	require.NoError(t, db.Create(&circle).Error)
	require.NoError(t, db.Create(&models.CircleMember{
		CircleID: circle.ID, UserID: userID, MemberVCardUID: contactUID,
	}).Error)

	tag := models.Tag{UserID: userID, Name: "VIP"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{
		TagID: tag.ID, UserID: userID, ContactVCardUID: contactUID,
	}).Error)

	def := models.FieldDefinition{
		UserID: userID, Label: "Nickname", Key: "nickname", Target: "contact",
		Type: "string", Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&def).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: userID, EntityID: contactUID,
		Value: json.RawMessage(`"Ace"`),
	}).Error)

	require.NoError(t, db.Create(&models.RelationshipEdge{
		UserID: userID, SourceID: contactUID, TargetID: otherUID, Type: "friend_of",
		Source: models.RelationshipSourceUserConfirmed, Confidence: 1.0,
		Status: models.RelationshipStatusConfirmed,
	}).Error)
}

func assertUIDKeyedGraphRows(t *testing.T, db *gorm.DB, userID uint, wantUID, forbiddenUID string) {
	t.Helper()
	checks := []struct {
		table string
		col   string
	}{
		{"circle_members", "member_vcard_uid"},
		{"contact_tags", "contact_vcard_uid"},
		{"field_values", "entity_id"},
		{"relationship_edges", "source_id"},
	}
	for _, c := range checks {
		var wantCount int64
		require.NoError(t, db.Table(c.table).Where("user_id = ? AND "+c.col+" = ?", userID, wantUID).Count(&wantCount).Error)
		assert.EqualValues(t, 1, wantCount, "%s must remain attached to %s", c.table, wantUID)
		if forbiddenUID != "" {
			var forbiddenCount int64
			require.NoError(t, db.Table(c.table).Where("user_id = ? AND "+c.col+" = ?", userID, forbiddenUID).Count(&forbiddenCount).Error)
			assert.Zero(t, forbiddenCount, "%s must not be attached to %s", c.table, forbiddenUID)
		}
	}
}

func TestCardDAVPut_ChangedUIDIs409NoUIDConflictAndLeavesGraphIntact(t *testing.T) {
	gin.SetMode(gin.TestMode)
	db := dbtest.New(t)
	photoDir := t.TempDir()
	seedCardDAVUser(t, db)
	handler := NewHandler(db, photoDir)

	contact := models.Contact{UserID: 1, Firstname: "Orig", Lastname: "Person"}
	require.NoError(t, db.Create(&contact).Error)
	other := models.Contact{UserID: 1, Firstname: "Other"}
	require.NoError(t, db.Create(&other).Error)
	seedUIDKeyedGraphRows(t, db, 1, contact.VCardUID, other.VCardUID)

	var before models.Contact
	require.NoError(t, db.First(&before, contact.ID).Error)

	const renamedUID = "renamed-uid-4088"
	path := "/carddav/addressbooks/tester/contacts/" + contact.VCardUID + ".vcf"

	w := httptest.NewRecorder()
	c, _ := gin.CreateTestContext(w)
	c.Request, _ = http.NewRequest(http.MethodPut, path, strings.NewReader(simpleVCard4(renamedUID, "Renamed")))
	c.Request.Header.Set("Content-Type", "text/vcard")
	c.Set("userID", uint(1))
	c.Set("username", "tester")
	handler.GinHandler()(c)
	c.Writer.WriteHeaderNow()

	require.Equal(t, http.StatusConflict, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "no-uid-conflict", "RFC 6352 §6.3.2.1 precondition element")
	assert.Contains(t, w.Header().Get("Content-Type"), "application/xml")

	var after models.Contact
	require.NoError(t, db.First(&after, contact.ID).Error)
	assert.Equal(t, before.VCardUID, after.VCardUID, "VCardUID is immutable")
	assert.Equal(t, before.Firstname, after.Firstname, "rejected PUT must not change the contact")
	assert.Equal(t, before.Lastname, after.Lastname)
	assert.Equal(t, before.Revision, after.Revision, "rejected PUT must not bump revision")
	assert.Equal(t, before.ETag, after.ETag, "rejected PUT must not change ETag")

	var renamedContacts int64
	require.NoError(t, db.Model(&models.Contact{}).Where("vcard_uid = ?", renamedUID).Count(&renamedContacts).Error)
	assert.Zero(t, renamedContacts, "no contact may be created or renamed to the rejected UID")

	assertUIDKeyedGraphRows(t, db, 1, contact.VCardUID, renamedUID)
}

func TestCardDAVPut_SameUIDAndMissingUIDStillSucceed(t *testing.T) {
	backend, db := newTestBackend(t)
	ctx := ContextWithUser(context.Background(), 1, "tester", db, backend.photoDir, "")
	seedCardDAVUser(t, db)

	const uid = "orig-uid-4088"
	path := "/carddav/addressbooks/tester/contacts/" + uid + ".vcf"
	_, err := backend.PutAddressObject(ctx, path, mustParseVCard(t, simpleVCard4(uid, "Orig")), nil)
	require.NoError(t, err)

	// Same UID: succeeds and updates the card.
	_, err = backend.PutAddressObject(ctx, path, mustParseVCard(t, simpleVCard4(uid, "Same UID Edited")), nil)
	require.NoError(t, err)
	var same models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", uint(1), uid).First(&same).Error)
	assert.Equal(t, "Same UID Edited", same.Lastname)

	// No UID: accepted and keeps the stored UID.
	_, err = backend.PutAddressObject(ctx, path, simpleCard("", "No UID Edited"), nil)
	require.NoError(t, err)
	var noUID models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", uint(1), uid).First(&noUID).Error)
	assert.Equal(t, uid, noUID.VCardUID)
	assert.Equal(t, "No UID Edited", noUID.Firstname)

	// New contact via PUT keeps the UID it was sent.
	const newUID = "new-contact-uid-4088"
	_, err = backend.PutAddressObject(ctx, "/carddav/addressbooks/tester/contacts/"+newUID+".vcf",
		mustParseVCard(t, simpleVCard4(newUID, "Brand New")), nil)
	require.NoError(t, err)
	var created models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", uint(1), newUID).First(&created).Error)
	assert.Equal(t, newUID, created.VCardUID)
	assert.Equal(t, "Brand New", created.Lastname)
}
