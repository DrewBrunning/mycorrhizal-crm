package services

// GHSA-vc54-fx27-hrjw: echo suppression fails closed. When a projection lookup
// fails, every read-modify-write path aborts the write instead of storing what
// may be an echo, and the backfills report the failure instead of recording
// themselves as done.

import (
	"context"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// echoLookupTables are the tables each suppression reads.
var echoLookupTables = []string{"relationship_edges", "preferences", "field_values", "contact_tags"}

// seedContactStoringEveryProjectionShape stores a RELATED, a hobby and an X-
// property on the contact itself, so every read of it carries all three and
// every suppression has to look its source table up.
func seedContactStoringEveryProjectionShape(t *testing.T, db *gorm.DB) (models.User, models.Contact) {
	t.Helper()
	u := models.User{Username: "echo-err", Password: "password123", Email: "echo-err@example.com"}
	require.NoError(t, db.Create(&u).Error)
	c := models.Contact{UserID: u.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&c).Error)
	rec := models.RecordForContact(&c, "", nil)
	rec.Card.RelatedTo = []contactmodel.Relation{{Target: "urn:uuid:7a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d", Relations: []string{"friend"}}}
	rec.Card.PersonalInfo = []contactmodel.PersonalInfo{{ID: "pi1", Kind: "hobby", Value: "Origami"}}
	rec.Passthrough.VCard = []contactmodel.JCardProp{textProp("X-IMPORTED", "yes")}
	rec.Card.Keywords = []string{"imported"}
	models.ApplyRecordToContact(&c, rec, "")
	require.NoError(t, db.Save(&c).Error)
	return u, c
}

func TestUpdateContactFromRecord_AbortsWhenAnEchoLookupFails(t *testing.T) {
	for _, table := range echoLookupTables {
		t.Run(table, func(t *testing.T) {
			db := dbtest.New(t)
			u, c := seedContactStoringEveryProjectionShape(t, db)
			read := models.RecordForContact(&c, "", nil)
			require.NoError(t, db.Exec("DROP TABLE "+table).Error)

			_, appErr := UpdateContactFromRecord(context.Background(), db, config.Config{}, u.ID, c.ID, "",
				models.ContactRecordInput{Card: read.Card, CRM: read.Envelope, Passthrough: read.Passthrough}, ContactUpdateOptions{})
			require.NotNil(t, appErr, "a failed %s lookup must abort the write", table)
		})
	}
}

func TestSyncWeddingFromLifeEvent_AbortsWhenAnEchoLookupFails(t *testing.T) {
	for _, table := range echoLookupTables {
		t.Run(table, func(t *testing.T) {
			db := dbtest.New(t)
			u, c := seedContactStoringEveryProjectionShape(t, db)
			require.NoError(t, db.Exec("DROP TABLE "+table).Error)
			assert.Error(t, SyncWeddingFromLifeEvent(db, u.ID, c.VCardUID, partialDate(2009, 8, 16)),
				"a failed %s lookup must abort the write", table)
		})
	}
}

func TestSuppressPreferenceAndFieldProjectionEcho_NoOpInputs(t *testing.T) {
	rec := &contactmodel.Record{Card: contactmodel.Card{PersonalInfo: []contactmodel.PersonalInfo{{Kind: "hobby", Value: "x"}}}}
	require.NoError(t, models.SuppressPreferenceAndFieldProjectionEcho(nil, &models.Contact{VCardUID: "u"}, rec))
	require.NoError(t, models.SuppressPreferenceAndFieldProjectionEcho(dbtest.New(t), nil, rec))
	require.NoError(t, models.SuppressPreferenceAndFieldProjectionEcho(dbtest.New(t), &models.Contact{}, rec))
	assert.Len(t, rec.Card.PersonalInfo, 1)
}

func TestStripProjectedPreferenceAndFieldEchoes_ReportsLookupFailures(t *testing.T) {
	for _, table := range []string{"data_backfills", "preferences"} {
		t.Run(table, func(t *testing.T) {
			db := dbtest.New(t)
			seedContactStoringEveryProjectionShape(t, db)
			require.NoError(t, db.Exec("DROP TABLE "+table).Error)
			_, err := StripProjectedPreferenceAndFieldEchoes(db)
			assert.Error(t, err)
		})
	}
}

func TestStripProjectedRelatedEchoes_ReportsLookupFailures(t *testing.T) {
	for _, table := range []string{"data_backfills", "relationship_edges"} {
		t.Run(table, func(t *testing.T) {
			db := dbtest.New(t)
			require.NoError(t, db.Exec("DROP TABLE "+table).Error)
			_, err := StripProjectedRelatedEchoes(db)
			assert.Error(t, err)
		})
	}
}

func TestEchoBackfills_ReportContactLoadFailures(t *testing.T) {
	db := dbtest.New(t)
	u, c := seedContactStoringEveryProjectionShape(t, db)
	seedHobbyPref(t, db, u.ID, c.VCardUID, "Origami", models.RelationshipSensitivityNormal)
	require.NoError(t, db.Create(&models.RelationshipEdge{
		ID: "0b6f4e1a-2c3d-4e5f-8a9b-1c2d3e4f5a6b", UserID: u.ID, SourceID: c.VCardUID, TargetID: c.VCardUID,
		Type: "friend_of", Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal,
	}).Error)
	require.NoError(t, db.Exec("PRAGMA foreign_keys = OFF").Error)
	require.NoError(t, db.Exec("DROP TABLE contacts").Error)

	_, err := StripProjectedPreferenceAndFieldEchoes(db)
	assert.Error(t, err)
	_, err = StripProjectedRelatedEchoes(db)
	assert.Error(t, err)
}
