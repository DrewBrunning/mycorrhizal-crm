package services

import (
	"strings"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// GHSA-vc54-fx27-hrjw, existing data: before the write-path fix, a client that
// saved a contact back stored the projected RELATED of its confirmed edges.
// The one-shot backfill strips every stored RELATED that a CURRENT confirmed
// edge projects (any sensitivity) — lossless, since the graph still projects a
// normal edge, and exactly the leak fix for a private/secret one. RELATED that
// no current edge projects (imported, or an echo of a since-deleted edge,
// which cannot be told apart) is kept.

func seedEchoContact(t *testing.T, db *gorm.DB, userID uint, given string, related []contactmodel.Relation) models.Contact {
	t.Helper()
	c := models.Contact{UserID: userID}
	models.ApplyRecordToContact(&c, &contactmodel.Record{Card: contactmodel.Card{
		UID:       uuid.NewString(),
		Name:      &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: given}}},
		RelatedTo: related,
	}}, "")
	require.NoError(t, db.Create(&c).Error)
	return c
}

func seedEchoEdge(t *testing.T, db *gorm.DB, userID uint, source, target, sensitivity string) {
	t.Helper()
	require.NoError(t, db.Create(&models.RelationshipEdge{
		ID: uuid.NewString(), UserID: userID, SourceID: source, TargetID: target,
		Type: "parent_of", Directional: true,
		Status: models.RelationshipStatusConfirmed, Sensitivity: sensitivity,
	}).Error)
}

func storedRelated(t *testing.T, db *gorm.DB, id uint) map[string][]string {
	t.Helper()
	var c models.Contact
	require.NoError(t, db.Unscoped().First(&c, id).Error)
	out := map[string][]string{}
	for _, r := range c.Card.RelatedTo {
		out[r.Target] = r.Relations
	}
	return out
}

func TestStripProjectedRelatedEchoes(t *testing.T) {
	logtest.Guard(t)
	db := dbtest.New(t)
	u := models.User{Username: "echo-bf", Password: "password123!A", Email: "echo-bf@example.com"}
	require.NoError(t, db.Create(&u).Error)

	child := seedEchoContact(t, db, u.ID, "Child", nil)
	secretChild := seedEchoContact(t, db, u.ID, "Secret", nil)
	imported := "urn:uuid:" + uuid.NewString() // no edge: imported RELATED
	ghost := "urn:uuid:" + uuid.NewString()    // an echo whose edge is gone
	parent := seedEchoContact(t, db, u.ID, "Parent", []contactmodel.Relation{
		{Target: "urn:uuid:" + child.VCardUID, Relations: []string{"child"}},
		{Target: "URN:UUID:" + secretChild.VCardUID, Relations: []string{"Child", "friend"}},
		{Target: imported, Relations: []string{"friend"}},
		{Target: ghost, Relations: []string{"child"}},
	})
	seedEchoEdge(t, db, u.ID, parent.VCardUID, child.VCardUID, models.RelationshipSensitivityNormal)
	seedEchoEdge(t, db, u.ID, parent.VCardUID, secretChild.VCardUID, models.RelationshipSensitivitySecret)

	// A soft-deleted contact holding an echo: an undo would bring it back.
	trashed := seedEchoContact(t, db, u.ID, "Trashed", []contactmodel.Relation{
		{Target: "urn:uuid:" + parent.VCardUID, Relations: []string{"parent"}},
	})
	seedEchoEdge(t, db, u.ID, parent.VCardUID, trashed.VCardUID, models.RelationshipSensitivityNormal)
	require.NoError(t, db.Delete(&trashed).Error)

	// Another user's identical-looking RELATED is not touched by this user's edges.
	other := models.User{Username: "echo-bf-2", Password: "password123!A", Email: "echo-bf-2@example.com"}
	require.NoError(t, db.Create(&other).Error)
	stranger := seedEchoContact(t, db, other.ID, "Stranger", []contactmodel.Relation{
		{Target: "urn:uuid:" + child.VCardUID, Relations: []string{"child"}},
	})

	revBefore := parent.Revision
	stats, err := StripProjectedRelatedEchoes(db)
	require.NoError(t, err)
	assert.False(t, stats.AlreadyDone)
	assert.Equal(t, int64(2), stats.ContactsUpdated)
	assert.Equal(t, int64(3), stats.RelationsRemoved)

	assert.Equal(t, map[string][]string{
		"URN:UUID:" + secretChild.VCardUID: {"friend"},
		imported:                           {"friend"},
		ghost:                              {"child"},
	}, storedRelated(t, db, parent.ID))
	assert.Empty(t, storedRelated(t, db, trashed.ID))
	var trashedAfter models.Contact
	require.NoError(t, db.Unscoped().First(&trashedAfter, trashed.ID).Error)
	assert.True(t, trashedAfter.DeletedAt.Valid, "the contact stays in the Trash")
	require.NotNil(t, trashedAfter.Card.Name)
	assert.Equal(t, "Trashed", trashedAfter.Card.Name.Components[0].Value, "the rest of the card is kept")
	assert.Len(t, storedRelated(t, db, stranger.ID), 1, "edges never strip another user's card")

	var reloaded models.Contact
	require.NoError(t, db.First(&reloaded, parent.ID).Error)
	assert.Greater(t, reloaded.Revision, revBefore, "the revision moves so DAV clients refetch")

	// The normal edge still projects; the secret one no longer leaks via sync.
	sync := models.RecordForContactForSync(&reloaded, "", db)
	served := map[string]bool{}
	for _, r := range sync.Card.RelatedTo {
		for _, tag := range r.Relations {
			served[strings.ToLower(r.Target+" "+tag)] = true
		}
	}
	assert.True(t, served["urn:uuid:"+child.VCardUID+" child"])
	assert.False(t, served["urn:uuid:"+secretChild.VCardUID+" child"], "the secret edge must not leak via its stored echo")
	assert.True(t, served["urn:uuid:"+secretChild.VCardUID+" friend"], "the user's own value on the same target is kept")

	again, err := StripProjectedRelatedEchoes(db)
	require.NoError(t, err)
	assert.True(t, again.AlreadyDone, "the data_backfills ledger makes it run once")
}

func TestStripProjectedRelatedEchoes_NilDB(t *testing.T) {
	stats, err := StripProjectedRelatedEchoes(nil)
	require.NoError(t, err)
	assert.Zero(t, stats.ContactsUpdated)
}

// With field-level encryption armed, the trashed-contact rewrite (which skips
// Save) still stores the card through the at-rest serializer.
func TestStripProjectedRelatedEchoes_TrashedContactStaysEncryptedAtRest(t *testing.T) {
	db := dbtest.New(t)
	kek := make([]byte, 32)
	for i := range kek {
		kek[i] = byte(0x24 + i)
	}
	require.NoError(t, atrest.Initialize(db, kek))
	t.Cleanup(atrest.ResetForTest)

	u := models.User{Username: "echo-enc", Password: "password123!A", Email: "echo-enc@example.com"}
	require.NoError(t, db.Create(&u).Error)
	parent := seedEchoContact(t, db, u.ID, "Parent", nil)
	trashed := seedEchoContact(t, db, u.ID, "Zebulon", []contactmodel.Relation{
		{Target: "urn:uuid:" + parent.VCardUID, Relations: []string{"parent"}},
	})
	seedEchoEdge(t, db, u.ID, parent.VCardUID, trashed.VCardUID, models.RelationshipSensitivityNormal)
	require.NoError(t, db.Delete(&trashed).Error)

	stats, err := StripProjectedRelatedEchoes(db)
	require.NoError(t, err)
	require.EqualValues(t, 1, stats.RelationsRemoved)

	assert.Empty(t, storedRelated(t, db, trashed.ID))
	var raw string
	require.NoError(t, db.Raw("SELECT card FROM contacts WHERE id = ?", trashed.ID).Scan(&raw).Error)
	assert.True(t, strings.HasPrefix(raw, "encv1:"), "the rewritten card carries the at-rest envelope")
	assert.NotContains(t, raw, "Zebulon")
}
