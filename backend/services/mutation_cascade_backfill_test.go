package services

// Edges of the contact delete cascade and the one-time v1.5.0 rewrites,
// written to raise the mutation floors (issue #4596).

import (
	"fmt"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// The cascade deletes audited children in bulk, which fires no delete hook, so
// it has to write each row's delete event itself.
func TestDeleteContact_AuditsTheCascadedNotes(t *testing.T) {
	db := dbtest.New(t)
	user := models.User{Username: "cascade-audit", Email: "cascade-audit@example.com", Password: "x"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Gone"}
	require.NoError(t, db.Create(&contact).Error)
	note := models.Note{UserID: user.ID, ContactID: &contact.ID, Content: "n", Date: time.Now()}
	require.NoError(t, db.Create(&note).Error)

	require.NoError(t, DeleteContact(db, contact, user.ID, time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)))

	entityType, entityID, _ := note.AuditIdentity()
	var n int64
	require.NoError(t, db.Model(&models.AuditEvent{}).
		Where("entity_type = ? AND entity_id = ? AND operation = ?", entityType, entityID, models.AuditOpDelete).
		Count(&n).Error)
	assert.EqualValues(t, 1, n)
}

func TestNormalizeGiftDates_MoreThanTwoBatches(t *testing.T) {
	db := dbtest.New(t)
	user := models.User{Username: "gifts", Email: "gifts@example.com", Password: "x"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "G"}
	require.NoError(t, db.Create(&contact).Error)
	instant := time.Date(2026, 3, 4, 15, 30, 0, 0, time.UTC)
	gifts := make([]models.Gift, giftDateBackfillBatch+1)
	for i := range gifts {
		gifts[i] = models.Gift{UserID: user.ID, EntityID: contact.VCardUID, Description: fmt.Sprintf("g%d", i), Date: &instant}
	}
	require.NoError(t, db.CreateInBatches(&gifts, 100).Error)
	require.NoError(t, db.Exec("UPDATE gifts SET date = ?", instant).Error)

	stats, err := NormalizeGiftDatesToCalendarDays(db, time.UTC)
	require.NoError(t, err)
	assert.EqualValues(t, giftDateBackfillBatch+1, stats.GiftsUpdated)
}

func TestMergeHobbyPreference_KindlessEntryBecomesAHobby(t *testing.T) {
	record := &contactmodel.Record{}
	record.Card.PersonalInfo = []contactmodel.PersonalInfo{{ID: "p1", Value: "Chess"}}
	record.Envelope.PersonalInfoMeta = map[string]contactmodel.PersonalInfoMeta{}

	mergeHobbyPreferenceIntoRecord(record, &models.Preference{Key: "like", Value: "chess"})

	require.Len(t, record.Card.PersonalInfo, 1)
	assert.Equal(t, "hobby", record.Card.PersonalInfo[0].Kind)
}

func TestStricterSensitivity_Ties(t *testing.T) {
	const normal = models.RelationshipSensitivityNormal
	assert.Equal(t, normal, stricterSensitivity("", ""), "an empty pair normalizes")
	assert.Equal(t, normal, stricterSensitivity("", normal))
	assert.Equal(t, "unknown", stricterSensitivity("unknown", normal), "a tie keeps the existing token")
	assert.Equal(t, models.RelationshipSensitivitySecret, stricterSensitivity(normal, models.RelationshipSensitivitySecret))
}
