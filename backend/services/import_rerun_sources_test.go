package services

import (
	"context"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/meerkatapifake"
	"mycorrhizal/models"
	"mycorrhizal/monica"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4337: the Monica and Meerkat assistants share the re-run behaviour,
// but their photo downloads must not touch a contact that was already here.

func TestImportRerun_MonicaAvatarNeverReplacesThePhotoOfAnEarlierContact(t *testing.T) {
	monica.DisableRateLimitForTesting()
	srv := mockMonica(t, mockMonicaOptions{includeAvatar: true})
	defer srv.Close()
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	log := monicaTestLogger(&syncBuffer{})
	mgr := NewMonicaImportManager()
	cfg := &config.Config{ProfilePhotoDir: t.TempDir()}

	run := func() *models.MonicaImportResult {
		resp, appErr := mgr.Connect(context.Background(), user.ID,
			models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: monicaTestToken}, false)
		require.Nil(t, appErr)
		require.Nil(t, mgr.StartFetch(db, user.ID, models.MonicaFetchRequest{SessionID: resp.SessionID}, log))
		waitForPhase(t, mgr, user.ID, resp.SessionID, models.MonicaPhaseReady)
		preview, appErr := mgr.Preview(user.ID, resp.SessionID)
		require.Nil(t, appErr)
		actions := make([]models.RowImportAction, len(preview.Rows))
		for i, row := range preview.Rows {
			actions[i] = models.RowImportAction{RowIndex: row.RowIndex, Action: "add"}
		}
		return confirmAndWait(t, mgr, db, user.ID, resp.SessionID, actions, cfg, log, models.MonicaPhaseDone).Result
	}

	require.Equal(t, 1, run().PhotosQueued)
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ? AND photo <> ''", user.ID).
		Update("photo", "chosen-here.jpg").Error)

	assert.Zero(t, run().PhotosQueued)
	var kept int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ? AND photo = ?", user.ID, "chosen-here.jpg").Count(&kept).Error)
	assert.EqualValues(t, 1, kept)
}

func TestImportRerun_MeerkatAddsANewNoteAndLeavesThePhotoAlone(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	srv := fakeWithContacts(t, 2)
	srv.Pictures = map[int64][]byte{} // the first run cannot fetch the picture
	mgr := NewMeerkatImportManager()
	cfg := apiCfg(t)

	run := func() *models.SourceImportResult {
		resp, appErr := mgr.Connect(context.Background(), user.ID, tokenReq(srv), cfg)
		require.Nil(t, appErr)
		require.Nil(t, mgr.StartFetch(db, user.ID, models.MeerkatFetchRequest{SessionID: resp.SessionID}, meerkatTestLogger()))
		waitMeerkatPhase(t, mgr, user.ID, resp.SessionID, models.SourceImportPhaseReady)
		preview, appErr := mgr.Preview(user.ID, resp.SessionID)
		require.Nil(t, appErr)
		actions := make([]models.RowImportAction, len(preview.Rows))
		for i, row := range preview.Rows {
			actions[i] = models.RowImportAction{RowIndex: row.RowIndex, Action: row.SuggestedAction}
		}
		return confirmMeerkatAndWait(t, mgr, db, user.ID, resp.SessionID, actions, models.SourceImportPhaseDone).Result
	}
	require.Equal(t, 1, run().PhotosQueued)

	srv.Pictures = map[int64][]byte{1: meerkatapifake.PNG()}
	srv.Contacts[0]["notes"] = []map[string]any{
		{"ID": 9, "content": "met at the lake", "date": "2024-05-06T07:08:09Z", "contact_id": 1},
		{"ID": 10, "content": "added since", "date": "2024-06-06T07:08:09Z", "contact_id": 1},
	}
	second := run()

	assert.Equal(t, 1, second.NotesCreated)
	assert.Zero(t, second.PhotosQueued)
	var contact models.Contact
	require.NoError(t, db.Where("user_id = ? AND firstname = ?", user.ID, "PersonA").First(&contact).Error)
	assert.Empty(t, contact.Photo)
	var notes int64
	require.NoError(t, db.Model(&models.Note{}).Where("user_id = ? AND contact_id = ? AND content IN ?",
		user.ID, contact.ID, []string{"met at the lake", "added since"}).Count(&notes).Error)
	assert.EqualValues(t, 2, notes)
}

// A re-run that cannot read what an earlier run created fails whole rather than
// importing new rows without their links.
func TestImportRerun_FailsWhenEarlierRowsCannotBeRead(t *testing.T) {
	for _, table := range []string{"contacts", "life_events"} {
		t.Run(table, func(t *testing.T) {
			db := setupSourceImportTestDB(t)
			user := createSourceImportUser(t, db)
			plan := rerunPlan("1")
			plan.LifeEvents = []MappedLifeEvent{{Ref: ref("life_event/e1"), ID: "e1", Contact: ref("contact/1"), Type: "moved", Category: "home"}}
			require.Empty(t, runPlan(t, db, user.ID, plan, nil).Issues)

			dbtest.HideTable(t, db, table)
			_, _, err := ExecuteSourceImportWithActions(t.Context(), db, user.ID, plan, nil, nil)

			assert.ErrorContains(t, err, table)
		})
	}
}
