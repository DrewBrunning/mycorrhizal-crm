package services

import (
	"errors"
	"fmt"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4078: the startup NFC and hobby-preference backfills load rows
// Unscoped (including soft-deleted contacts) but used Save, whose revision CAS
// refuses a soft-deleted row. One trashed contact needing repair therefore
// aborted the backfill and stopped the server from starting on every boot.
// They must repair trashed rows too (a skipped row would stay unrepaired after
// a restore), without changing the trashed row's tombstone or sync metadata.

type trashedContactMetadata struct {
	DeletedAt string
	UpdatedAt string
	Revision  string
	ETag      string
}

// snapshotTrashedContactMetadata captures the raw stored bytes of the columns
// a backfill must leave alone on a trashed row, via SQLite quote() so the
// comparison is byte-for-byte (no Go time parsing/rounding).
func snapshotTrashedContactMetadata(t *testing.T, db *gorm.DB, id uint) trashedContactMetadata {
	t.Helper()
	var m trashedContactMetadata
	row := db.Raw(
		`SELECT quote(deleted_at), quote(updated_at), quote(revision), quote(etag) FROM contacts WHERE id = ?`, id,
	).Row()
	require.NoError(t, row.Scan(&m.DeletedAt, &m.UpdatedAt, &m.Revision, &m.ETag))
	require.NotEqual(t, "NULL", m.DeletedAt, "fixture contact must be soft-deleted")
	return m
}

func assertBackfillLedgerCompleted(t *testing.T, db *gorm.DB, name string, version int) {
	t.Helper()
	var n int64
	require.NoError(t, db.Table("data_backfills").
		Where("name = ? AND version = ?", name, version).Count(&n).Error)
	assert.EqualValues(t, 1, n, "the backfill must record its completion in data_backfills")
}

func newBackfillSoftDeleteFixture(t *testing.T) (*gorm.DB, models.User) {
	t.Helper()
	db := dbtest.New(t)
	user := models.User{Username: "backfill-soft-delete", Password: "password123!A", Email: "backfill-soft-delete@example.com"}
	require.NoError(t, db.Create(&user).Error)
	return db, user
}

func TestReviewBackfillsSurviveSoftDeletedContacts(t *testing.T) {
	trashAt := time.Date(2026, 10, 27, 12, 0, 0, 0, time.UTC)

	t.Run("unicode NFC backfill", func(t *testing.T) {
		db, user := newBackfillSoftDeleteFixture(t)
		live := seedLegacyNFDContact(t, db, user.ID, "Jos\u0065\u0301", "P\u0065\u0301rez", "live@example.com")
		trashed := seedLegacyNFDContact(t, db, user.ID, "Rene\u0301e", "Mu\u0308ller", "trashed@example.com")
		require.NoError(t, DeleteContact(db, trashed, user.ID, trashAt))

		before := snapshotTrashedContactMetadata(t, db, trashed.ID)

		stats, err := NormalizeContactRecordsToNFC(db)
		require.NoError(t, err, "a soft-deleted contact needing NFC repair must not abort the backfill")
		assert.EqualValues(t, 2, stats.ContactsScanned)
		assert.EqualValues(t, 2, stats.ContactsNormalized, "both the live and the trashed contact must be repaired")
		assertBackfillLedgerCompleted(t, db, ContactNFCBackfillName, ContactNFCBackfillVersion)

		var liveAfter, trashedAfter models.Contact
		require.NoError(t, db.First(&liveAfter, live.ID).Error)
		assert.Equal(t, "José", liveAfter.Firstname, "the live contact must be repaired")
		assert.Equal(t, "Pérez", liveAfter.Lastname)
		require.True(t, isNFCString(liveAfter.Firstname))

		require.NoError(t, db.Unscoped().First(&trashedAfter, trashed.ID).Error)
		assert.Equal(t, "Renée", trashedAfter.Firstname, "the trashed contact must be repaired too")
		assert.Equal(t, "Müller", trashedAfter.Lastname)
		require.True(t, isNFCString(trashedAfter.Firstname))
		require.NotNil(t, trashedAfter.Card.Name)
		var cardGiven string
		for _, comp := range trashedAfter.Card.Name.Components {
			if comp.Kind == "given" {
				cardGiven = comp.Value
			}
		}
		assert.Equal(t, "Renée", cardGiven, "the trashed contact's card must hold the repaired value")
		assert.Contains(t, trashedAfter.FN, "Renée")
		assert.Equal(t, "Müller", trashedAfter.Lastname)

		after := snapshotTrashedContactMetadata(t, db, trashed.ID)
		assert.Equal(t, before, after, "deleted_at, updated_at, revision and etag must be byte-identical")

		res, err := RestoreContact(db, user.ID, trashed.ID, trashAt.Add(time.Hour))
		require.NoError(t, err)
		require.NotNil(t, res)

		var restored models.Contact
		require.NoError(t, db.First(&restored, trashed.ID).Error)
		assert.False(t, restored.DeletedAt.Valid)
		assert.Equal(t, "Renée", restored.Firstname, "restoring must show the repaired flat name")
		assert.Equal(t, "Müller", restored.Lastname)
		require.NotNil(t, restored.Card.Name)
		restoredGiven := ""
		for _, comp := range restored.Card.Name.Components {
			if comp.Kind == "given" {
				restoredGiven = comp.Value
			}
		}
		assert.Equal(t, "Renée", restoredGiven, "restoring must show the repaired card name")
	})

	t.Run("hobby preference backfill", func(t *testing.T) {
		db, user := newBackfillSoftDeleteFixture(t)
		live := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
		require.NoError(t, db.Create(&live).Error)
		trashed := models.Contact{UserID: user.ID, Firstname: "Grace", Lastname: "Hopper"}
		require.NoError(t, db.Create(&trashed).Error)
		require.NoError(t, DeleteContact(db, trashed, user.ID, trashAt))

		seedHobbyPreference(t, db, user.ID, live.VCardUID, "favorite", "Chess", models.PreferenceLevelHigh, models.RelationshipSensitivityNormal)
		seedHobbyPreference(t, db, user.ID, trashed.VCardUID, "favorite", "Piano", models.PreferenceLevelHigh, models.RelationshipSensitivityPrivate)

		before := snapshotTrashedContactMetadata(t, db, trashed.ID)

		stats, err := MigrateHobbyPreferencesToPersonalInfo(db)
		require.NoError(t, err, "a soft-deleted contact needing hobby migration must not abort the backfill")
		assert.EqualValues(t, 2, stats.ContactsUpdated, "both the live and the trashed contact must be repaired")
		assertBackfillLedgerCompleted(t, db, HobbyPreferenceBackfillName, HobbyPreferenceBackfillVersion)

		liveAfter := reloadContact(t, db, live.ID)
		chess, ok := personalInfoByValue(liveAfter, "Chess")
		require.True(t, ok, "the live contact must receive the hobby")
		assert.Equal(t, "hobby", chess.Kind)

		var trashedAfter models.Contact
		require.NoError(t, db.Unscoped().First(&trashedAfter, trashed.ID).Error)
		piano, ok := personalInfoByValue(trashedAfter, "Piano")
		require.True(t, ok, "the trashed contact must receive the hobby")
		assert.Equal(t, "hobby", piano.Kind)
		meta := trashedAfter.CRM.PersonalInfoMeta[piano.ID]
		assert.Equal(t, models.RelationshipSensitivityPrivate, meta.Sensitivity)
		assert.True(t, meta.Favorite)

		after := snapshotTrashedContactMetadata(t, db, trashed.ID)
		assert.Equal(t, before, after, "deleted_at, updated_at, revision and etag must be byte-identical")

		res, err := RestoreContact(db, user.ID, trashed.ID, trashAt.Add(time.Hour))
		require.NoError(t, err)
		require.NotNil(t, res)

		var restored models.Contact
		require.NoError(t, db.First(&restored, trashed.ID).Error)
		assert.False(t, restored.DeletedAt.Valid)
		restoredPiano, ok := personalInfoByValue(restored, "Piano")
		require.True(t, ok, "restoring must show the repaired card hobby")
		assert.Equal(t, "hobby", restoredPiano.Kind)
		assert.True(t, restored.CRM.PersonalInfoMeta[restoredPiano.ID].Favorite)
	})
}

func isNFCString(s string) bool {
	return contactmodel.NormalizeRecord(&contactmodel.Record{
		Card: contactmodel.Card{Nicknames: []contactmodel.Nickname{{Name: s}}},
	}).Card.Nicknames[0].Name == s
}

func failContactUpdates(t *testing.T, db *gorm.DB) {
	t.Helper()
	name := "test:fail-contact-update"
	require.NoError(t, db.Callback().Update().Before("gorm:update").Register(name, func(tx *gorm.DB) {
		if tx.Statement.Table == "contacts" {
			_ = tx.AddError(errors.New("injected contact update failure"))
		}
	}))
	t.Cleanup(func() { _ = db.Callback().Update().Remove(name) })
}

func TestReviewBackfillsSurfaceTrashedWriteFailure(t *testing.T) {
	trashAt := time.Date(2026, 10, 27, 12, 0, 0, 0, time.UTC)

	t.Run("unicode NFC backfill", func(t *testing.T) {
		db, user := newBackfillSoftDeleteFixture(t)
		trashed := seedLegacyNFDContact(t, db, user.ID, "Rene\u0301e", "Mu\u0308ller", "trashed-fail@example.com")
		require.NoError(t, DeleteContact(db, trashed, user.ID, trashAt))
		failContactUpdates(t, db)

		_, err := NormalizeContactRecordsToNFC(db)
		require.ErrorContains(t, err, fmt.Sprintf("unicode NFC backfill (save contact id=%d)", trashed.ID))
	})

	t.Run("hobby preference backfill", func(t *testing.T) {
		db, user := newBackfillSoftDeleteFixture(t)
		contact := models.Contact{UserID: user.ID, Firstname: "Grace", Lastname: "Hopper"}
		require.NoError(t, db.Create(&contact).Error)
		require.NoError(t, DeleteContact(db, contact, user.ID, trashAt))
		seedHobbyPreference(t, db, user.ID, contact.VCardUID, "favorite", "Piano", models.PreferenceLevelHigh, models.RelationshipSensitivityPrivate)
		failContactUpdates(t, db)

		_, err := MigrateHobbyPreferencesToPersonalInfo(db)
		require.ErrorContains(t, err, fmt.Sprintf("hobby preference backfill (save contact id=%d)", contact.ID))
	})
}
