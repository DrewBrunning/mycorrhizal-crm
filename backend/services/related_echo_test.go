package services

import (
	"context"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// GHSA-vc54-fx27-hrjw on the non-CardDAV write paths: a read of the owner's
// record carries the projected RELATED of every confirmed edge, and a
// read-modify-write of that record (the web/Android/MCP full-overwrite PUT,
// wedding sync) must not store the projection as Card.RelatedTo passthrough.

func seedRelatedEchoPair(t *testing.T, db *gorm.DB) (models.User, models.Contact, models.Contact) {
	t.Helper()
	u := models.User{Username: "rel", Password: "password123", Email: "rel@example.com"}
	require.NoError(t, db.Create(&u).Error)
	a := models.Contact{UserID: u.ID, Firstname: "Ada"}
	b := models.Contact{UserID: u.ID, Firstname: "Byron"}
	require.NoError(t, db.Create(&a).Error)
	require.NoError(t, db.Create(&b).Error)
	require.NoError(t, db.Create(&models.RelationshipEdge{
		ID: uuid.NewString(), UserID: u.ID, SourceID: a.VCardUID, TargetID: b.VCardUID,
		Type: "parent_of", Directional: true,
		Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal,
	}).Error)
	return u, a, b
}

func storedRelatedTargets(t *testing.T, db *gorm.DB, id uint) []string {
	t.Helper()
	var c models.Contact
	require.NoError(t, db.First(&c, id).Error)
	var out []string
	for _, r := range c.Card.RelatedTo {
		out = append(out, r.Target)
	}
	return out
}

func TestUpdateContactFromRecord_EchoedRelatedIsNotStored(t *testing.T) {
	db := dbtest.New(t)
	u, a, b := seedRelatedEchoPair(t, db)
	read := models.RecordForContact(&a, "", db)
	require.NotEmpty(t, read.Card.RelatedTo, "precondition: the owner read carries the projection")
	require.Equal(t, "urn:uuid:"+b.VCardUID, read.Card.RelatedTo[0].Target)

	_, appErr := UpdateContactFromRecord(context.Background(), db, config.Config{}, u.ID, a.ID, "",
		models.ContactRecordInput{Card: read.Card, CRM: read.Envelope}, ContactUpdateOptions{})
	require.Nil(t, appErr)
	assert.Empty(t, storedRelatedTargets(t, db, a.ID))
}

func TestSyncWeddingFromLifeEvent_DoesNotStoreProjectedRelated(t *testing.T) {
	db := dbtest.New(t)
	u, a, _ := seedRelatedEchoPair(t, db)
	require.NoError(t, SyncWeddingFromLifeEvent(db, u.ID, a.VCardUID, partialDate(2009, 8, 16)))
	assert.Empty(t, storedRelatedTargets(t, db, a.ID))
}
