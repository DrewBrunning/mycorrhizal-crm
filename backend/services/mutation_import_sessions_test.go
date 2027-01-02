package services

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/meerkat"
	"mycorrhizal/models"
	"mycorrhizal/monica"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// The issue #4650 survivors in the Meerkat/Monica import session managers.

func TestMutationMeerkatUpload_SizeBoundaries(t *testing.T) {
	mgr := NewMeerkatImportManager()

	t.Run("zero declared size is rejected", func(t *testing.T) {
		h := fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t))
		h.Size = 0
		_, appErr := mgr.Upload(1, h)
		require.NotNil(t, appErr)
		assert.Equal(t, apperrors.ErrCodeInvalidInput, appErr.Code)
	})

	t.Run("exactly the size cap is accepted", func(t *testing.T) {
		h := fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t))
		h.Size = MaxMeerkatDBSize
		upload, appErr := mgr.Upload(1, h)
		require.Nil(t, appErr)
		require.NotNil(t, upload)
		defer mgr.Delete(upload.SessionID)
	})
}

func TestMutationMeerkatEntityTotalSumsEveryKind(t *testing.T) {
	snap := &meerkat.Snapshot{
		Contacts:      make([]meerkat.Contact, 1),
		Relationships: make([]meerkat.Relationship, 2),
		Notes:         make([]meerkat.Note, 4),
		Activities:    make([]meerkat.Activity, 8),
		Reminders:     make([]meerkat.Reminder, 16),
	}
	assert.Equal(t, 1+2+4+8+16, meerkatEntityTotal(snap))
}

func TestMutationMeerkatStartFetch_FailedRetryAndSourceUserOverride(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	t.Run("failed phase can retry", func(t *testing.T) {
		mgr := NewMeerkatImportManager()
		now := Now()
		id := "failed-retry"
		mgr.sessions[id] = &meerkatImportSession{
			id: id, userID: user.ID, snapshot: &meerkat.Snapshot{},
			phase: models.SourceImportPhaseFailed, errMsg: "boom",
			expiresAt: now.Add(time.Hour), hardExpiry: now.Add(time.Hour),
		}
		appErr := mgr.StartFetch(db, user.ID, models.MeerkatFetchRequest{SessionID: id}, meerkatTestLogger())
		require.Nil(t, appErr)
		waitMeerkatPhase(t, mgr, user.ID, id, models.SourceImportPhaseReady)
	})

	t.Run("explicit source user overrides the default", func(t *testing.T) {
		mgr := NewMeerkatImportManager()
		upload, appErr := mgr.Upload(user.ID, fileHeaderFrom(t, "meerkat.db", meerkatFixtureBytes(t)))
		require.Nil(t, appErr)
		defer mgr.Delete(upload.SessionID)

		var sourceUser2 int64
		for _, su := range upload.SourceUsers {
			if su.ID != *upload.DefaultSourceUserID {
				sourceUser2 = su.ID
			}
		}
		require.NotZero(t, sourceUser2)

		require.Nil(t, mgr.StartFetch(db, user.ID,
			models.MeerkatFetchRequest{SessionID: upload.SessionID, SourceUserID: &sourceUser2}, meerkatTestLogger()))
		waitMeerkatPhase(t, mgr, user.ID, upload.SessionID, models.SourceImportPhaseReady)

		preview, appErr := mgr.Preview(user.ID, upload.SessionID)
		require.Nil(t, appErr)
		require.Len(t, preview.Rows, 1)
		assert.Equal(t, "Zoe", preview.Rows[0].ParsedContact["firstname"])
	})
}

func TestMutationMeerkatPreview_ReadyWithNilPlanIsRejected(t *testing.T) {
	mgr := NewMeerkatImportManager()
	now := Now()
	mgr.sessions["ready-nil"] = &meerkatImportSession{
		id: "ready-nil", userID: 1, phase: models.SourceImportPhaseReady, plan: nil,
		expiresAt: now.Add(time.Hour), hardExpiry: now.Add(time.Hour),
	}
	_, appErr := mgr.Preview(1, "ready-nil")
	require.NotNil(t, appErr)
	assert.Equal(t, string(apperrors.ReasonMeerkatNotPrepared), appErr.ReasonCode)
}

func TestMutationMeerkatConfirm_PhaseTotalIncludesGraphKinds(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	mgr := NewMeerkatImportManager()
	now := Now()
	id := "confirm-total"
	mgr.sessions[id] = &meerkatImportSession{
		id: id, userID: user.ID, phase: models.SourceImportPhaseReady,
		plan:      &ImportSourcePlan{System: ""},
		expiresAt: now.Add(time.Hour), hardExpiry: now.Add(time.Hour),
	}
	appErr := mgr.Confirm(db, user.ID, models.SourceImportConfirmRequest{SessionID: id}, meerkatTestLogger())
	require.Nil(t, appErr)
	st := waitMeerkatPhase(t, mgr, user.ID, id, models.SourceImportPhaseDone)
	assert.Equal(t, importGraphKinds, st.PhaseTotal)
}

func TestMutationMonicaCleanupExpiredRequiresEitherExpiry(t *testing.T) {
	mgr := NewMonicaImportManager()
	now := Now()
	mgr.sessions["sliding-expired"] = &monicaImportSession{
		id: "sliding-expired", userID: 1,
		expiresAt: now.Add(-time.Minute), hardExpiry: now.Add(time.Hour),
	}
	mgr.sessions["hard-expired"] = &monicaImportSession{
		id: "hard-expired", userID: 1,
		expiresAt: now.Add(time.Hour), hardExpiry: now.Add(-time.Minute),
	}
	mgr.sessions["live"] = &monicaImportSession{
		id: "live", userID: 1,
		expiresAt: now.Add(time.Hour), hardExpiry: now.Add(time.Hour),
	}

	mgr.CleanupExpired()
	mgr.mu.RLock()
	defer mgr.mu.RUnlock()
	_, sliding := mgr.sessions["sliding-expired"]
	_, hard := mgr.sessions["hard-expired"]
	_, live := mgr.sessions["live"]
	assert.False(t, sliding, "a session past its sliding expiry is expired even if hard expiry is future")
	assert.False(t, hard, "a session past its hard expiry is expired even if sliding expiry is future")
	assert.True(t, live)
}

func fakeMonicaCountsServer(t *testing.T, contacts, notes int) *httptest.Server {
	t.Helper()
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		total := 0
		switch {
		case strings.HasSuffix(r.URL.Path, "/contacts"):
			total = contacts
		case strings.HasSuffix(r.URL.Path, "/notes"):
			total = notes
		}
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]any{
			"data": []any{},
			"meta": map[string]int{"current_page": 1, "last_page": 1, "total": total},
		})
	}))
}

func TestMutationMonicaConnect_SizeBoundariesAreInclusive(t *testing.T) {
	monica.DisableRateLimitForTesting()

	t.Run("contacts exactly at the cap are accepted", func(t *testing.T) {
		srv := fakeMonicaCountsServer(t, MaxMonicaContacts, 0)
		defer srv.Close()
		mgr := NewMonicaImportManager()
		resp, appErr := mgr.Connect(context.Background(), 1,
			models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: "t"}, false)
		require.Nil(t, appErr)
		require.NotNil(t, resp)
		mgr.Delete(resp.SessionID)
	})

	t.Run("total records exactly at the cap are accepted", func(t *testing.T) {
		srv := fakeMonicaCountsServer(t, 1, MaxMonicaEntities-1)
		defer srv.Close()
		mgr := NewMonicaImportManager()
		resp, appErr := mgr.Connect(context.Background(), 1,
			models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: "t"}, false)
		require.Nil(t, appErr)
		require.NotNil(t, resp)
		mgr.Delete(resp.SessionID)
	})
}

func TestMutationEstimateFetchSecondsExact(t *testing.T) {
	counts := monica.EntityCounts{
		Contacts: 250, Activities: 150, Notes: 50, Reminders: 1,
		Calls: 101, Tasks: 200, Gifts: 99, Debts: 300,
	}
	// ceil(n/100) per entity kind = 3+2+1+1+2+2+1+3 = 15, plus one per contact.
	assert.Equal(t, 15+250, estimateFetchSeconds(counts))
}

func waitSignal(t *testing.T, ch <-chan struct{}, what string) {
	t.Helper()
	select {
	case <-ch:
	case <-time.After(5 * time.Second):
		t.Fatalf("timed out waiting for %s", what)
	}
}

func TestMutationMonicaFetch_ExtrasProgressArithmetic(t *testing.T) {
	monica.DisableRateLimitForTesting()
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	enteredCalls := make(chan struct{}, 1)
	enteredDebtsPage2 := make(chan struct{}, 1)
	releaseCalls := make(chan struct{}, 1)
	releaseDebtsPage2 := make(chan struct{}, 1)
	signal := func(ch chan struct{}) {
		select {
		case ch <- struct{}{}:
		default:
		}
	}
	emit := func(w http.ResponseWriter, count, total, page, lastPage int) {
		data := make([]map[string]any, 0, count)
		for i := 0; i < count; i++ {
			data = append(data, map[string]any{"id": page*100 + i})
		}
		_ = json.NewEncoder(w).Encode(map[string]any{
			"data": data,
			"meta": map[string]int{"current_page": page, "last_page": lastPage, "total": total},
		})
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		rel := strings.TrimPrefix(r.URL.Path, "/api")
		if r.URL.Query().Get("limit") == "1" {
			totals := map[string]int{
				"/contacts": 0, "/activities": 0, "/notes": 0, "/reminders": 0,
				"/calls": 2, "/tasks": 3, "/gifts": 4, "/debts": 5,
			}
			emit(w, 0, totals[rel], 1, 1)
			return
		}
		switch rel {
		case "/calls":
			signal(enteredCalls)
			<-releaseCalls
			emit(w, 2, 2, 1, 1)
		case "/tasks":
			emit(w, 3, 3, 1, 1)
		case "/gifts":
			emit(w, 4, 4, 1, 1)
		case "/debts":
			if r.URL.Query().Get("page") == "2" {
				signal(enteredDebtsPage2)
				<-releaseDebtsPage2
				emit(w, 2, 5, 2, 2)
			} else {
				emit(w, 3, 5, 1, 2)
			}
		default:
			emit(w, 0, 0, 1, 1)
		}
	}))
	defer srv.Close()
	defer func() {
		select {
		case releaseCalls <- struct{}{}:
		default:
		}
		select {
		case releaseDebtsPage2 <- struct{}{}:
		default:
		}
	}()

	mgr := NewMonicaImportManager()
	resp, appErr := mgr.Connect(context.Background(), user.ID,
		models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: "t"}, false)
	require.Nil(t, appErr)
	sid := resp.SessionID
	defer mgr.Delete(sid)
	require.Nil(t, mgr.StartFetch(db, user.ID, models.MonicaFetchRequest{SessionID: sid, IncludeExtras: true}, monicaTestLogger(&syncBuffer{})))

	waitSignal(t, enteredCalls, "calls fetch")
	st, appErr := mgr.Status(user.ID, sid)
	require.Nil(t, appErr)
	assert.Equal(t, models.MonicaPhaseFetchingExtras, st.Phase)
	assert.Equal(t, 14, st.PhaseTotal, "extras total sums calls+tasks+gifts+debts")
	releaseCalls <- struct{}{}

	waitSignal(t, enteredDebtsPage2, "debts page 2 fetch")
	st, appErr = mgr.Status(user.ID, sid)
	require.Nil(t, appErr)
	assert.Equal(t, 14, st.PhaseTotal)
	assert.Equal(t, 2+3+4+3, st.PhaseDone, "progress accumulates calls, tasks, gifts, then debts page 1")
	releaseDebtsPage2 <- struct{}{}

	waitForPhase(t, mgr, user.ID, sid, models.MonicaPhaseReady)
}

func TestMutationMonicaFetch_RelationshipProgressAdvances(t *testing.T) {
	monica.DisableRateLimitForTesting()
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	enteredRel2 := make(chan struct{}, 1)
	releaseRel2 := make(chan struct{}, 1)
	signal := func(ch chan struct{}) {
		select {
		case ch <- struct{}{}:
		default:
		}
	}
	emit := func(w http.ResponseWriter, data any, total int) {
		_ = json.NewEncoder(w).Encode(map[string]any{
			"data": data,
			"meta": map[string]int{"current_page": 1, "last_page": 1, "total": total},
		})
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		switch r.URL.Path {
		case "/api/contacts":
			if r.URL.Query().Get("limit") == "1" {
				emit(w, []any{}, 2)
				return
			}
			emit(w, []map[string]any{{"id": 1, "first_name": "Ada"}, {"id": 2, "first_name": "Ben"}}, 2)
		case "/api/activities", "/api/notes", "/api/reminders", "/api/calls", "/api/tasks", "/api/gifts", "/api/debts":
			emit(w, []any{}, 0)
		case "/api/contacts/1/relationships":
			emit(w, []any{}, 0)
		case "/api/contacts/2/relationships":
			signal(enteredRel2)
			<-releaseRel2
			emit(w, []any{}, 0)
		default:
			emit(w, []any{}, 0)
		}
	}))
	defer srv.Close()
	defer func() {
		select {
		case releaseRel2 <- struct{}{}:
		default:
		}
	}()

	mgr := NewMonicaImportManager()
	resp, appErr := mgr.Connect(context.Background(), user.ID,
		models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: "t"}, false)
	require.Nil(t, appErr)
	sid := resp.SessionID
	defer mgr.Delete(sid)
	require.Nil(t, mgr.StartFetch(db, user.ID,
		models.MonicaFetchRequest{SessionID: sid, IncludeRelationships: true}, monicaTestLogger(&syncBuffer{})))

	waitSignal(t, enteredRel2, "second contact relationship fetch")
	st, appErr := mgr.Status(user.ID, sid)
	require.Nil(t, appErr)
	assert.Equal(t, models.MonicaPhaseFetchingRelationships, st.Phase)
	assert.Equal(t, 2, st.PhaseTotal)
	assert.Equal(t, 1, st.PhaseDone, "progress after the first contact is i+1, not i-1")
	releaseRel2 <- struct{}{}

	waitForPhase(t, mgr, user.ID, sid, models.MonicaPhaseReady)
}

func TestMutationMonicaPreviewAndConfirm_StatesAndPhaseTotal(t *testing.T) {
	t.Run("preview rejects ready session with nil plan", func(t *testing.T) {
		mgr := NewMonicaImportManager()
		now := Now()
		mgr.sessions["ready-nil"] = &monicaImportSession{
			id: "ready-nil", userID: 1, phase: models.MonicaPhaseReady, plan: nil,
			expiresAt: now.Add(time.Hour), hardExpiry: now.Add(time.Hour),
		}
		_, appErr := mgr.Preview(1, "ready-nil")
		require.NotNil(t, appErr)
		assert.Equal(t, string(apperrors.ReasonMonicaNotFetched), appErr.ReasonCode)
	})

	t.Run("confirm phase total includes graph kinds", func(t *testing.T) {
		db := setupSourceImportTestDB(t)
		user := createSourceImportUser(t, db)
		mgr := NewMonicaImportManager()
		now := Now()
		id := "confirm-total"
		mgr.sessions[id] = &monicaImportSession{
			id: id, userID: user.ID, phase: models.MonicaPhaseReady,
			plan:      &ImportSourcePlan{System: ""},
			expiresAt: now.Add(time.Hour), hardExpiry: now.Add(time.Hour),
		}
		cfg := &config.Config{ProfilePhotoDir: t.TempDir()}
		appErr := mgr.Confirm(db, user.ID, models.MonicaConfirmRequest{SessionID: id}, cfg, monicaTestLogger(&syncBuffer{}))
		require.Nil(t, appErr)
		st := waitForPhase(t, mgr, user.ID, id, models.MonicaPhaseDone)
		assert.Equal(t, importGraphKinds, st.PhaseTotal)
	})
}

func TestMutationMonicaProcessAvatars_PhaseDoneAndCounts(t *testing.T) {
	monica.DisableRateLimitForTesting()
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	c1 := models.Contact{UserID: user.ID, Firstname: "Ada"}
	c2 := models.Contact{UserID: user.ID, Firstname: "Ben"}
	require.NoError(t, db.Create(&c1).Error)
	require.NoError(t, db.Create(&c2).Error)

	avatarData := pngBytes(t)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "image/png")
		_, _ = w.Write(avatarData)
	}))
	defer srv.Close()

	client, err := monica.NewClient(srv.URL, "token", false)
	require.NoError(t, err)
	now := Now()
	s := &monicaImportSession{
		id: "avatars", userID: user.ID, client: client,
		phase:     models.MonicaPhaseImportingPhotos,
		result:    &models.MonicaImportResult{},
		expiresAt: now.Add(time.Hour), hardExpiry: now.Add(time.Hour),
	}
	mgr := NewMonicaImportManager()
	cfg := &config.Config{ProfilePhotoDir: t.TempDir()}
	tasks := []avatarTask{
		{contactID: c1.ID, avatarURL: srv.URL + "/a.png"},
		{contactID: c2.ID, avatarURL: srv.URL + "/b.png"},
	}
	mgr.processAvatars(db, s, tasks, cfg, monicaTestLogger(&syncBuffer{}))

	s.mu.Lock()
	defer s.mu.Unlock()
	assert.Equal(t, models.MonicaPhaseDone, s.phase)
	assert.Equal(t, 2, s.phaseDone)
	require.NotNil(t, s.result)
	assert.Equal(t, 2, s.result.PhotosSaved)
}
