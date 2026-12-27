package embedded

import (
	"context"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/config"
	"mycorrhizal/database"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4078: one soft-deleted contact that still needs NFC normalization or
// hobby migration used to make the startup backfill return an error, and Start
// treats that error as fatal — so a single trashed row stopped the server
// from booting on every start. The backfills repair trashed rows now and Start
// succeeds.
func TestStart_SucceedsWithSoftDeletedContactNeedingBackfill(t *testing.T) {
	atrest.ResetForTest()
	t.Cleanup(atrest.ResetForTest)
	cfg := newTestConfig(t, config.DeploymentEmbedded)

	db, err := database.InitDB(cfg.DBPath)
	require.NoError(t, err)

	user := models.User{Username: "embedded-backfill", Password: "password123!A", Email: "embedded-backfill@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Rene\u0301e", Lastname: "Mu\u0308ller"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Delete(&contact).Error)
	pref := models.Preference{
		UserID:      user.ID,
		EntityID:    contact.VCardUID,
		Category:    models.PreferenceCategoryHobby,
		Key:         "favorite",
		Value:       "Piano",
		Source:      models.PreferenceSourceUser,
		Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&pref).Error)

	sqlDB, err := db.DB()
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	ln, _ := listenUnix(t, "backfill-soft-deleted.sock")
	srv, err := Start(context.Background(), cfg, Options{Listener: ln, disableInitialTriggers: true})
	require.NoError(t, err, "Start must succeed with a soft-deleted contact pending NFC/hobby backfill")
	t.Cleanup(func() { _ = srv.Stop(context.Background()) })

	var stored models.Contact
	require.NoError(t, srv.db.Unscoped().First(&stored, contact.ID).Error)
	assert.True(t, stored.DeletedAt.Valid, "the contact stays in the Trash")
	assert.Equal(t, "Renée", stored.Firstname, "the trashed contact must be NFC-normalized")
	assert.Equal(t, "Müller", stored.Lastname)
	foundPiano := false
	for _, entry := range stored.Card.PersonalInfo {
		if entry.Value == "Piano" {
			foundPiano = true
		}
	}
	assert.True(t, foundPiano, "the trashed contact must receive its migrated hobby")

	var ledgers int64
	require.NoError(t, srv.db.Table("data_backfills").
		Where("name IN ?", []string{services.ContactNFCBackfillName, services.HobbyPreferenceBackfillName}).
		Count(&ledgers).Error)
	assert.EqualValues(t, 2, ledgers, "both startup backfills must complete")
}
