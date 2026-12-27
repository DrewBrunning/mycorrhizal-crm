package services

import (
	"encoding/json"
	"testing"

	"mycorrhizal/models"

	"github.com/emersion/go-webdav/carddav"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4088: subscription reconcile must keep the local contact's immutable
// VCardUID even when the remote card changes its UID, or every UID-keyed graph
// row is orphaned.

func seedSyncUIDGraphRows(t *testing.T, db *gorm.DB, userID uint, contactUID, otherUID string) {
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

func TestReconcileContactSync_ChangedRemoteUIDKeepsLocalUID(t *testing.T) {
	db := setupContactSyncTestDB(t)
	cfg := contactSyncTestConfig()
	user := createContactSyncTestUser(t, db)
	sub := newContactTestSubscription(t, db, cfg, user.ID, "https://example.com/addressbooks/test/", "", "")

	const (
		origUID    = "11111111-1111-4111-8111-111111111111"
		renamedUID = "22222222-2222-4222-8222-222222222222"
	)
	href := "/addressbooks/test/orig.vcf"
	first := carddav.AddressObject{Path: href, ETag: `"etag-1"`, Card: testCard(t, origUID, "Orig", "Person", "orig@example.com")}
	stats, err := reconcileContactSync(db, sub, []carddav.AddressObject{first}, nil, false, "")
	require.NoError(t, err)
	require.Equal(t, ContactSyncStats{Created: 1}, stats)

	var link models.ContactSyncLink
	require.NoError(t, db.Where("subscription_id = ? AND href = ?", sub.ID, href).First(&link).Error)

	other := models.Contact{UserID: user.ID, Firstname: "Other"}
	require.NoError(t, db.Create(&other).Error)
	seedSyncUIDGraphRows(t, db, user.ID, origUID, other.VCardUID)

	// Remote changes both the UID and ordinary fields.
	second := carddav.AddressObject{
		Path: href, ETag: `"etag-2"`,
		Card: testCard(t, renamedUID, "Renamed", "Person", "renamed@example.com"),
	}
	stats, err = reconcileContactSync(db, sub, []carddav.AddressObject{second}, nil, false, "")
	require.NoError(t, err)
	assert.Equal(t, ContactSyncStats{Updated: 1}, stats)

	var contact models.Contact
	require.NoError(t, db.First(&contact, link.ContactID).Error)
	assert.Equal(t, origUID, contact.VCardUID, "local UID must survive a remote UID change")
	assert.Equal(t, "Renamed", contact.Firstname, "other remote changes must still apply")
	assert.Equal(t, "renamed@example.com", contact.Email)

	var renamedContacts int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ? AND vcard_uid = ?", user.ID, renamedUID).Count(&renamedContacts).Error)
	assert.Zero(t, renamedContacts, "remote UID must not become a new local contact identity")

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
		var oldCount int64
		require.NoError(t, db.Table(c.table).Where("user_id = ? AND "+c.col+" = ?", user.ID, origUID).Count(&oldCount).Error)
		assert.EqualValues(t, 1, oldCount, "%s must remain attached to the surviving contact UID", c.table)
		var newCount int64
		require.NoError(t, db.Table(c.table).Where("user_id = ? AND "+c.col+" = ?", user.ID, renamedUID).Count(&newCount).Error)
		assert.Zero(t, newCount, "%s must not be orphaned onto the remote UID", c.table)
	}

	// A second sync of the same remote content is a no-op.
	revisionAfterUpdate := contact.Revision
	stats, err = reconcileContactSync(db, sub, []carddav.AddressObject{second}, nil, false, "")
	require.NoError(t, err)
	assert.Equal(t, ContactSyncStats{Skipped: 1}, stats, "re-syncing the same remote card must skip")

	var afterSecond models.Contact
	require.NoError(t, db.First(&afterSecond, link.ContactID).Error)
	assert.Equal(t, origUID, afterSecond.VCardUID)
	assert.Equal(t, revisionAfterUpdate, afterSecond.Revision, "the second sync must make no further change")
}
