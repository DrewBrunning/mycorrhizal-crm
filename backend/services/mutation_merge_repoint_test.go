package services

// A merge has to move every kind of linked record. These rows are repointed
// late in RepointContactAssociations, where an early return would leave them
// behind on the deleted contact (issue #4596, services-merge floor).

import (
	"testing"
	"time"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func TestRepointContactAssociations_MovesEveryEntityKeyedRow(t *testing.T) {
	w := newSessionWorld(t)
	keeper, loser := models.Contact{UserID: w.user.ID, Firstname: "Keep"}, models.Contact{UserID: w.user.ID, Firstname: "Lose"}
	require.NoError(t, w.db.Create(&keeper).Error)
	require.NoError(t, w.db.Create(&loser).Error)
	uid := loser.VCardUID

	month, dayOf := 3, 4
	obligation := models.OccasionObligation{UserID: w.user.ID, EntityID: uid, Label: "l", Kind: models.OccasionObligationKindGift, AnchorMonth: &month, AnchorDay: &dayOf}
	event := models.OccasionEvent{UserID: w.user.ID, Title: "party", StartsAt: time.Date(2026, 3, 4, 0, 0, 0, 0, time.UTC)}
	require.NoError(t, w.db.Create(&event).Error)
	attendee := models.OccasionEventAttendee{UserID: w.user.ID, EventID: event.ID, EntityID: uid, RSVP: "yes"}
	feed := models.Feed{ID: "feed-1", UserID: w.user.ID, Name: "f", Kind: models.FeedKindContact, EntityID: uid, TokenHash: "h"}
	link := models.ImportSourceLink{UserID: w.user.ID, System: "monica", ExternalID: "1", EntityKind: models.ImportSourceLinkKindContact, EntityUID: uid}
	resolution := models.LifeEventSuggestionResolution{UserID: w.user.ID, EntityID: uid, SourceKind: "note", SourceEntryID: "n1", EventType: "moved", Resolution: "dismissed"}
	cadence := models.CadencePolicy{UserID: w.user.ID, EntityID: uid, TargetIntervalDays: 30}
	decay := models.DataDecayPolicy{UserID: w.user.ID, EntityID: uid, IntervalDays: 90}
	for _, row := range []any{&obligation, &attendee, &feed, &link, &resolution, &cadence, &decay} {
		require.NoError(t, w.db.Create(row).Error, "%T", row)
	}

	require.NoError(t, w.db.Transaction(func(tx *gorm.DB) error {
		_, err := RepointContactAssociations(tx, w.user.ID, &keeper, &loser, nil, nil)
		return err
	}))

	for table, column := range map[string]string{
		"occasion_obligations": "entity_id", "occasion_event_attendees": "entity_id", "feeds": "entity_id",
		"import_source_links": "entity_uid", "life_event_suggestion_resolutions": "entity_id",
		"cadence_policies": "entity_id", "data_decay_policies": "entity_id",
	} {
		var got []string
		require.NoError(t, w.db.Table(table).Pluck(column, &got).Error, table)
		assert.Equal(t, []string{keeper.VCardUID}, got, table)
	}
}

// When both contacts carry a policy the chosen one survives.
func TestRepointContactAssociations_PolicyConflicts(t *testing.T) {
	for _, chooseLoser := range []bool{true, false} {
		w := newSessionWorld(t)
		keeper, loser := models.Contact{UserID: w.user.ID, Firstname: "Keep"}, models.Contact{UserID: w.user.ID, Firstname: "Lose"}
		require.NoError(t, w.db.Create(&keeper).Error)
		require.NoError(t, w.db.Create(&loser).Error)
		require.NoError(t, w.db.Create(&models.CadencePolicy{UserID: w.user.ID, EntityID: keeper.VCardUID, TargetIntervalDays: 10}).Error)
		require.NoError(t, w.db.Create(&models.CadencePolicy{UserID: w.user.ID, EntityID: loser.VCardUID, TargetIntervalDays: 20}).Error)
		require.NoError(t, w.db.Create(&models.DataDecayPolicy{UserID: w.user.ID, EntityID: keeper.VCardUID, IntervalDays: 10}).Error)
		require.NoError(t, w.db.Create(&models.DataDecayPolicy{UserID: w.user.ID, EntityID: loser.VCardUID, IntervalDays: 20}).Error)
		cadence, err := ComputeCadencePolicyConflict(w.db, w.user.ID, keeper.VCardUID, loser.VCardUID)
		require.NoError(t, err)
		decay, err := ComputeDataDecayPolicyConflict(w.db, w.user.ID, keeper.VCardUID, loser.VCardUID)
		require.NoError(t, err)
		pick := func(c *models.ContactMergeFieldConflict) string {
			if chooseLoser {
				return c.LoserValue
			}
			return c.KeeperValue
		}

		require.NoError(t, w.db.Transaction(func(tx *gorm.DB) error {
			_, err := RepointContactAssociations(tx, w.user.ID, &keeper, &loser, nil,
				map[string]string{cadence.Field: pick(cadence), decay.Field: pick(decay)})
			return err
		}))

		want := 10
		if chooseLoser {
			want = 20
		}
		var cadences []models.CadencePolicy
		require.NoError(t, w.db.Where("entity_id = ?", keeper.VCardUID).Find(&cadences).Error)
		require.Len(t, cadences, 1)
		assert.Equal(t, want, cadences[0].TargetIntervalDays)
		var decays []models.DataDecayPolicy
		require.NoError(t, w.db.Where("entity_id = ?", keeper.VCardUID).Find(&decays).Error)
		require.Len(t, decays, 1)
		assert.Equal(t, want, decays[0].IntervalDays)
	}
}
