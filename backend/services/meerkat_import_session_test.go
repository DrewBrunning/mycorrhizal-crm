package services

import (
	"bytes"
	"mime/multipart"
	"net/http"
	"os"
	"path/filepath"
	"testing"
	"time"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/meerkatfixture"
	"mycorrhizal/models"

	"github.com/rs/zerolog"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// fileHeaderFrom builds a *multipart.FileHeader carrying data, so a session
// test can call Upload directly without a full HTTP request.
func fileHeaderFrom(t *testing.T, filename string, data []byte) *multipart.FileHeader {
	t.Helper()
	var body bytes.Buffer
	w := multipart.NewWriter(&body)
	part, err := w.CreateFormFile("file", filename)
	require.NoError(t, err)
	_, err = part.Write(data)
	require.NoError(t, err)
	require.NoError(t, w.Close())

	r := multipart.NewReader(&body, w.Boundary())
	form, err := r.ReadForm(int64(len(data)) + 4096)
	require.NoError(t, err)
	t.Cleanup(func() { _ = form.RemoveAll() })
	return form.File["file"][0]
}

// meerkatFixtureBytes builds the checked-in fixture into a temp Meerkat SQLite
// file and returns its raw bytes.
func meerkatFixtureBytes(t *testing.T) []byte {
	t.Helper()
	m, err := meerkatfixture.Read()
	require.NoError(t, err)
	path := filepath.Join(t.TempDir(), "fixture.sqlite")
	require.NoError(t, meerkatfixture.Populate(path, m))
	data, err := os.ReadFile(path)
	require.NoError(t, err)
	return data
}

func meerkatTestLogger() *zerolog.Logger {
	l := zerolog.New(&bytes.Buffer{})
	return &l
}

func waitMeerkatPhase(t *testing.T, m *MeerkatImportManager, userID uint, sid, want string) *models.SourceImportStatus {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		st, appErr := m.Status(userID, sid)
		require.Nil(t, appErr)
		if st.Phase == want {
			return st
		}
		if st.Phase == models.SourceImportPhaseFailed && want != models.SourceImportPhaseFailed {
			t.Fatalf("meerkat session failed: %s", st.Error)
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for meerkat phase %q", want)
	return nil
}

func confirmMeerkatAndWait(t *testing.T, m *MeerkatImportManager, db *gorm.DB, userID uint, sid string, actions []models.RowImportAction, want string) *models.SourceImportStatus {
	t.Helper()
	require.Nil(t, m.Confirm(db, userID, models.SourceImportConfirmRequest{SessionID: sid, Actions: actions}, meerkatTestLogger()))
	return waitMeerkatPhase(t, m, userID, sid, want)
}

func TestMeerkatImportSession_FullFlow_SourceUserPickerAndImport(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	mgr := NewMeerkatImportManager()
	log := meerkatTestLogger()

	upload, appErr := mgr.Upload(user.ID, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
	require.Nil(t, appErr)

	// The picker reflects the fixture's two source users with contact counts.
	require.Len(t, upload.SourceUsers, 2)
	byID := map[int64]models.MeerkatSourceUser{}
	for _, u := range upload.SourceUsers {
		byID[u.ID] = u
	}
	assert.Equal(t, "fixture", byID[1].Username)
	assert.Equal(t, 4, byID[1].Contacts)
	assert.Equal(t, 1, byID[2].Contacts)
	require.NotNil(t, upload.DefaultSourceUserID)
	assert.Equal(t, int64(1), *upload.DefaultSourceUserID)

	// Fetch scoped to user 1.
	require.Nil(t, mgr.StartFetch(db, user.ID,
		models.MeerkatFetchRequest{SessionID: upload.SessionID, SourceUserID: upload.DefaultSourceUserID}, log))
	waitMeerkatPhase(t, mgr, user.ID, upload.SessionID, models.SourceImportPhaseReady)

	preview, appErr := mgr.Preview(user.ID, upload.SessionID)
	require.Nil(t, appErr)
	assert.NotNil(t, preview.LossReport)
	// Only user 1's contacts are in the plan (the "other-user" contact is user 2's).
	for _, row := range preview.Rows {
		assert.NotEqual(t, "other-user", row.ParsedContact["firstname"])
	}
	// The fixture's known losses (photo unsupported; a dangling relationship)
	// are named, not silent.
	var sawUnsupported bool
	for _, iss := range preview.LossReport {
		if iss.Category == "unsupported" {
			sawUnsupported = true
		}
	}
	assert.True(t, sawUnsupported, "the fixture's unsupported losses are named: %+v", preview.LossReport)

	actions := make([]models.RowImportAction, len(preview.Rows))
	for i, row := range preview.Rows {
		actions[i] = models.RowImportAction{RowIndex: row.RowIndex, Action: "add"}
	}
	st := confirmMeerkatAndWait(t, mgr, db, user.ID, upload.SessionID, actions, models.SourceImportPhaseDone)
	require.NotNil(t, st.Result)
	assert.Greater(t, st.Result.Created, 0)

	var runs int64
	require.NoError(t, db.Model(&models.ImportRun{}).Where("user_id = ? AND format = ?", user.ID, models.ImportFormatMeerkat).Count(&runs).Error)
	assert.Equal(t, int64(1), runs)

	// Re-running the same import is idempotent.
	upload2, appErr := mgr.Upload(user.ID, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
	require.Nil(t, appErr)
	require.Nil(t, mgr.StartFetch(db, user.ID,
		models.MeerkatFetchRequest{SessionID: upload2.SessionID, SourceUserID: upload2.DefaultSourceUserID}, log))
	waitMeerkatPhase(t, mgr, user.ID, upload2.SessionID, models.SourceImportPhaseReady)
	preview2, _ := mgr.Preview(user.ID, upload2.SessionID)
	actions2 := make([]models.RowImportAction, len(preview2.Rows))
	for i, row := range preview2.Rows {
		actions2[i] = models.RowImportAction{RowIndex: row.RowIndex, Action: "add"}
	}
	st2 := confirmMeerkatAndWait(t, mgr, db, user.ID, upload2.SessionID, actions2, models.SourceImportPhaseDone)
	assert.Equal(t, 0, st2.Result.Created, "a re-run creates nothing")
}

// TestMeerkatImportSession_ConfirmWithMergeAction pins #550's premise that the
// Meerkat assistant reuses the shared merge path: confirming a duplicate row
// with the "update" action resolves to SourceActionMerge and folds the mapped
// record into the existing local contact via MergeImportedContact +
// CreateMergeNote — the same path Monica's FullFlow_AddAndMerge exercises —
// rather than creating a second contact.
func TestMeerkatImportSession_ConfirmWithMergeAction(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	mgr := NewMeerkatImportManager()
	log := meerkatTestLogger()

	// A local contact the fixture's "Ada Lovelace" (source user 1) duplicates,
	// seeded without an email so the merge has something to carry over.
	localAda := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&localAda).Error)

	upload, appErr := mgr.Upload(user.ID, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
	require.Nil(t, appErr)
	require.Nil(t, mgr.StartFetch(db, user.ID,
		models.MeerkatFetchRequest{SessionID: upload.SessionID, SourceUserID: upload.DefaultSourceUserID}, log))
	waitMeerkatPhase(t, mgr, user.ID, upload.SessionID, models.SourceImportPhaseReady)

	preview, appErr := mgr.Preview(user.ID, upload.SessionID)
	require.Nil(t, appErr)

	adaRowIdx := -1
	actions := make([]models.RowImportAction, 0, len(preview.Rows))
	for _, row := range preview.Rows {
		if row.ParsedContact["firstname"] == "Ada" {
			adaRowIdx = row.RowIndex
			require.NotNil(t, row.DuplicateMatch, "the seeded local Ada is detected as a duplicate")
			require.Equal(t, localAda.ID, row.DuplicateMatch.ExistingContactID)
			actions = append(actions, models.RowImportAction{RowIndex: row.RowIndex, Action: "update"})
			continue
		}
		actions = append(actions, models.RowImportAction{RowIndex: row.RowIndex, Action: "add"})
	}
	require.NotEqual(t, -1, adaRowIdx, "the fixture carries an Ada Lovelace row")

	st := confirmMeerkatAndWait(t, mgr, db, user.ID, upload.SessionID, actions, models.SourceImportPhaseDone)
	require.NotNil(t, st.Result)
	assert.Equal(t, 1, st.Result.Updated, "the Ada row merged into the existing contact")

	// Ada was merged, not duplicated.
	var adaCount int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ? AND firstname = ? AND lastname = ?", user.ID, "Ada", "Lovelace").Count(&adaCount).Error)
	assert.Equal(t, int64(1), adaCount)

	var mergedAda models.Contact
	require.NoError(t, db.First(&mergedAda, localAda.ID).Error)
	assert.Equal(t, "ada@example.com", mergedAda.Email, "the Meerkat email was merged in")

	// CreateMergeNote wrote an audit note on the existing contact.
	var mergeNotes int64
	require.NoError(t, db.Model(&models.Note{}).Where("contact_id = ? AND content LIKE ?", localAda.ID, "Meerkat Import updated this contact.%").Count(&mergeNotes).Error)
	assert.Equal(t, int64(1), mergeNotes, "a merge note records what the update changed")
}

func TestMeerkatImportSession_RejectsNonSQLite(t *testing.T) {
	mgr := NewMeerkatImportManager()
	_, appErr := mgr.Upload(1, fileHeaderFrom(t, "notes.db", []byte("this is not a sqlite database at all")))
	require.NotNil(t, appErr)
	assert.Equal(t, "file", appErr.Details["field"])
}

func TestMeerkatImportSession_RejectsWrongExtension(t *testing.T) {
	mgr := NewMeerkatImportManager()
	_, appErr := mgr.Upload(1, fileHeaderFrom(t, "contacts.csv", meerkatFixtureBytes(t)))
	require.NotNil(t, appErr)
	assert.Equal(t, "file", appErr.Details["field"])
}

func TestMeerkatImportSession_RejectsOversized(t *testing.T) {
	mgr := NewMeerkatImportManager()
	h := fileHeaderFrom(t, "big.db", []byte("SQLite format 3\x00padding"))
	h.Size = MaxMeerkatDBSize + 1
	_, appErr := mgr.Upload(1, h)
	require.NotNil(t, appErr)
	// The guard is an invalid-input 400 (not a 413 and not a generic 500) whose
	// reason names the size limit, so the client can tell the user why.
	assert.Equal(t, http.StatusBadRequest, appErr.HTTPStatus)
	assert.Equal(t, apperrors.ErrCodeInvalidInput, appErr.Code)
	assert.Equal(t, "file", appErr.Details["field"])
	assert.Equal(t, "The database file is empty or larger than the 100 MB limit", appErr.Details["reason"])
}

func TestMeerkatImportSession_CancelRemovesTempDir(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	mgr := NewMeerkatImportManager()

	upload, appErr := mgr.Upload(user.ID, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
	require.Nil(t, appErr)

	mgr.mu.RLock()
	tempDir := mgr.sessions[upload.SessionID].tempDir
	mgr.mu.RUnlock()
	require.DirExists(t, tempDir)

	require.Nil(t, mgr.Cancel(user.ID, upload.SessionID))
	_, appErr = mgr.Status(user.ID, upload.SessionID)
	require.NotNil(t, appErr, "the session is gone")
	assert.NoDirExists(t, tempDir, "the uploaded file's temp dir is deleted on cancel")
}

func TestMeerkatImportSession_OwnershipEnforced(t *testing.T) {
	db := setupSourceImportTestDB(t)
	owner := createSourceImportUser(t, db)
	mgr := NewMeerkatImportManager()

	upload, appErr := mgr.Upload(owner.ID, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
	require.Nil(t, appErr)
	_, appErr = mgr.Status(owner.ID+999, upload.SessionID)
	require.NotNil(t, appErr)
	assert.Equal(t, http.StatusNotFound, appErr.HTTPStatus)
	assert.Equal(t, wantImportSessionUnknownMessage, appErr.Message)
}

// TestMeerkatImportSession_CountActiveRequiresBothExpiries pins the live
// predicate: a session is live only while BOTH its sliding expiry and its
// absolute hard expiry are in the future, and another user's session never
// counts toward this user's quota.
func TestMeerkatImportSession_CountActiveRequiresBothExpiries(t *testing.T) {
	mgr := NewMeerkatImportManager()
	upload, appErr := mgr.Upload(7, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
	require.Nil(t, appErr)
	_, appErr = mgr.Upload(8, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
	require.Nil(t, appErr)

	now := Now()
	mgr.mu.Lock()
	s := mgr.sessions[upload.SessionID]
	s.expiresAt = now.Add(time.Hour)
	s.hardExpiry = now.Add(-time.Minute)
	mgr.mu.Unlock()
	assert.Equal(t, 0, mgr.CountActive(7), "a hard-expired session must not count even with a future sliding expiry")

	mgr.mu.Lock()
	s.expiresAt = now.Add(-time.Minute)
	s.hardExpiry = now.Add(time.Hour)
	mgr.mu.Unlock()
	assert.Equal(t, 0, mgr.CountActive(7), "a sliding-expired session must not count even with a future hard expiry")

	mgr.mu.Lock()
	s.expiresAt = now.Add(time.Hour)
	s.hardExpiry = now.Add(time.Hour)
	mgr.mu.Unlock()
	assert.Equal(t, 1, mgr.CountActive(7), "a fully live session counts once")
	assert.Equal(t, 1, mgr.CountActive(8), "another user's live session counts only for that user")
}

func TestMeerkatImportSession_CleanupExpiredRemovesTempDir(t *testing.T) {
	mgr := NewMeerkatImportManager()
	upload, appErr := mgr.Upload(7, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
	require.Nil(t, appErr)

	mgr.mu.Lock()
	s := mgr.sessions[upload.SessionID]
	tempDir := s.tempDir
	s.expiresAt = time.Now().Add(-time.Minute)
	s.hardExpiry = time.Now().Add(-time.Minute)
	mgr.mu.Unlock()

	mgr.CleanupExpired()
	assert.Equal(t, 0, mgr.CountActive(7))
	assert.NoDirExists(t, tempDir)
}

// Issue #2463: a row excluded in the review step comes back in the confirm
// result's issues and is persisted on the import run.
func TestMeerkatImportSession_SkippedRowIsReportedAndPersisted(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	mgr := NewMeerkatImportManager()

	upload, appErr := mgr.Upload(user.ID, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
	require.Nil(t, appErr)
	require.Nil(t, mgr.StartFetch(db, user.ID,
		models.MeerkatFetchRequest{SessionID: upload.SessionID, SourceUserID: upload.DefaultSourceUserID}, meerkatTestLogger()))
	waitMeerkatPhase(t, mgr, user.ID, upload.SessionID, models.SourceImportPhaseReady)
	preview, appErr := mgr.Preview(user.ID, upload.SessionID)
	require.Nil(t, appErr)
	require.NotEmpty(t, preview.Rows)

	actions := make([]models.RowImportAction, len(preview.Rows))
	for i, row := range preview.Rows {
		actions[i] = models.RowImportAction{RowIndex: row.RowIndex, Action: "add"}
	}
	actions[0].Action = "skip"
	st := confirmMeerkatAndWait(t, mgr, db, user.ID, upload.SessionID, actions, models.SourceImportPhaseDone)
	require.NotNil(t, st.Result)

	var skipped []models.ImportRowIssue
	for _, iss := range st.Result.Issues {
		if iss.Reason == "excluded in the import review step" {
			skipped = append(skipped, iss)
		}
	}
	require.Len(t, skipped, 1, "the excluded row is itemized: %+v", st.Result.Issues)
	assert.Equal(t, "skipped", skipped[0].Status)

	var run models.ImportRun
	require.NoError(t, db.Where("user_id = ? AND format = ?", user.ID, models.ImportFormatMeerkat).First(&run).Error)
	assert.Equal(t, len(st.Result.Issues), run.IssueCount)
	detail := run.Detail()
	require.Len(t, detail.Issues, len(st.Result.Issues))
	assert.Equal(t, st.Result.Issues[0].Reason, detail.Issues[0].Reason)
	assert.Empty(t, detail.Issues[0].Email)
}
