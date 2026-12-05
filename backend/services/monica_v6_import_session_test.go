package services

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"testing"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/models"
	"mycorrhizal/monica"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestMonicaV6ImportSession_ConnectFetchPreview(t *testing.T) {
	monica.DisableRateLimitForTesting()
	fixture, err := os.ReadFile(findUp(t, monicaV6ExportRelPath))
	require.NoError(t, err)

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/api/v1/status":
			_, _ = w.Write([]byte(`{"status":"ok","version":"6.0.0-preview.1"}`))
		case r.URL.Path == "/api/v1/vaults":
			_, _ = w.Write([]byte(`{"data":[{"type":"vault","id":"vault-1","attributes":{"contact_count":4}}],"meta":{"page":1,"per_page":100,"total":1}}`))
		case r.Method == http.MethodPost && r.URL.Path == "/api/v1/exports":
			w.WriteHeader(http.StatusAccepted)
			_, _ = w.Write([]byte(`{"data":{"type":"account_export","id":"export-1","attributes":{"status":"preparing"}}}`))
		case r.Method == http.MethodGet && r.URL.Path == "/api/v1/exports/export-1":
			_, _ = w.Write([]byte(`{"data":{"type":"account_export","id":"export-1","attributes":{"status":"ready"}}}`))
		case r.Method == http.MethodGet && r.URL.Path == "/api/v1/exports/export-1/download":
			_, _ = w.Write(fixture)
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	log := monicaTestLogger(&syncBuffer{})
	mgr := NewMonicaImportManager()

	resp, appErr := mgr.Connect(context.Background(), user.ID,
		models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: monicaTestToken}, false)
	require.Nil(t, appErr)
	assert.Equal(t, 4, resp.Totals.Contacts)

	require.Nil(t, mgr.StartFetch(db, user.ID, models.MonicaFetchRequest{SessionID: resp.SessionID}, log))
	waitForPhase(t, mgr, user.ID, resp.SessionID, models.MonicaPhaseReady)

	preview, appErr := mgr.Preview(user.ID, resp.SessionID)
	require.Nil(t, appErr)
	assert.Len(t, preview.Rows, 4)
	assert.Equal(t, 0, preview.Totals.Relationships, "the relationship checkbox is off by default, so they are filtered out")
	assert.NotEmpty(t, preview.LossReport, "profiles and unknown fields are named in the loss report")
}

// TestMonicaV6ImportSession_IncludeRelationships drives the v6 branch with
// the relationship checkbox on: the export's edges reach the preview (the
// fixture test pins how they land in the database).
func TestMonicaV6ImportSession_IncludeRelationships(t *testing.T) {
	monica.DisableRateLimitForTesting()
	fixture, err := os.ReadFile(findUp(t, monicaV6ExportRelPath))
	require.NoError(t, err)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/api/v1/status":
			assert.Empty(t, r.Header.Get("Authorization"))
			_, _ = w.Write([]byte(`{"status":"ok","version":"6.0.0-preview.1"}`))
		case r.URL.Path == "/api/v1/vaults":
			_, _ = w.Write([]byte(`{"data":[{"attributes":{"contact_count":5}}],"meta":{"page":1,"per_page":100,"total":1}}`))
		case r.Method == http.MethodPost && r.URL.Path == "/api/v1/exports":
			w.WriteHeader(http.StatusAccepted)
			_, _ = w.Write([]byte(`{"data":{"id":"export-1","attributes":{"status":"preparing"}}}`))
		case r.URL.Path == "/api/v1/exports/export-1":
			_, _ = w.Write([]byte(`{"data":{"id":"export-1","attributes":{"status":"ready"}}}`))
		case r.URL.Path == "/api/v1/exports/export-1/download":
			_, _ = w.Write(fixture)
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	log := monicaTestLogger(&syncBuffer{})
	mgr := NewMonicaImportManager()
	resp, appErr := mgr.Connect(context.Background(), user.ID,
		models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: monicaTestToken}, false)
	require.Nil(t, appErr)
	require.Nil(t, mgr.StartFetch(db, user.ID, models.MonicaFetchRequest{SessionID: resp.SessionID, IncludeRelationships: true}, log))
	waitForPhase(t, mgr, user.ID, resp.SessionID, models.MonicaPhaseReady)

	preview, appErr := mgr.Preview(user.ID, resp.SessionID)
	require.Nil(t, appErr)
	assert.Equal(t, 3, preview.Totals.Relationships, "parent, spouse and the user-defined type")
}

func TestMonicaV6ImportSession_ChandlerIsRefused(t *testing.T) {
	monica.DisableRateLimitForTesting()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/user", "/api/vaults":
			_, _ = w.Write([]byte(`{"data":{}}`))
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	mgr := NewMonicaImportManager()
	_, appErr := mgr.Connect(context.Background(), 1,
		models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: monicaTestToken}, false)
	require.NotNil(t, appErr)
	assert.Equal(t, string(apperrors.ReasonMonicaVersionChandler), appErr.ReasonCode)
	assert.Contains(t, appErr.Message, "Chandler")
}

func TestMonicaV6ImportSession_UnknownIsRefused(t *testing.T) {
	monica.DisableRateLimitForTesting()
	srv := httptest.NewServer(http.NotFoundHandler())
	defer srv.Close()

	mgr := NewMonicaImportManager()
	_, appErr := mgr.Connect(context.Background(), 1,
		models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: monicaTestToken}, false)
	require.NotNil(t, appErr)
	assert.Equal(t, string(apperrors.ReasonMonicaVersionUnknown), appErr.ReasonCode)
}

func TestMonicaV6ErrorMapping(t *testing.T) {
	t.Parallel()
	cases := []struct {
		err        error
		message    string
		reasonCode string
	}{
		{monica.ErrUnauthorized, "Monica rejected the API token", string(apperrors.ReasonMonicaTokenRejected)},
		{monica.ErrV6SensitiveScopeRequired, "needs an API key with the sensitive-fields scope", string(apperrors.ReasonMonicaV6ExportScope)},
		{monica.ErrV6ExportFailed, "could not build the account export", string(apperrors.ReasonMonicaV6ExportFailed)},
		{monica.ErrV6ExportExpired, "expired before it was downloaded", string(apperrors.ReasonMonicaV6ExportFailed)},
		{monica.ErrV6ExportTimeout, "did not become ready in time", string(apperrors.ReasonMonicaV6ExportFailed)},
		{monica.ErrV6ExportFormat, "not a v6 export", string(apperrors.ReasonMonicaV6ExportFormat)},
		{monica.ErrInvalidURL, "URL is invalid", string(apperrors.ReasonMonicaUrlInvalid)},
		{monica.ErrPrivateAddress, "private address", string(apperrors.ReasonMonicaUrlPrivate)},
		{monica.ErrInvalidData, "did not respond like a Monica API", string(apperrors.ReasonMonicaNotMonicaAPI)},
	}
	for _, tc := range cases {
		assert.Contains(t, userSafeMonicaError(tc.err), tc.message)
		appErr := monicaAppError(tc.err)
		require.NotNil(t, appErr)
		assert.Equal(t, tc.reasonCode, appErr.ReasonCode)
	}
	assert.Equal(t, "The Monica instance could not be reached", userSafeMonicaError(errors.New("boom")))
}

func TestMonicaV6ImportSession_NewerVersionIsRefused(t *testing.T) {
	monica.DisableRateLimitForTesting()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/api/v1/status" {
			_, _ = w.Write([]byte(`{"status":"ok","version":"7.0.0"}`))
			return
		}
		http.NotFound(w, r)
	}))
	defer srv.Close()

	mgr := NewMonicaImportManager()
	_, appErr := mgr.Connect(context.Background(), 1,
		models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: monicaTestToken}, false)
	require.NotNil(t, appErr)
	assert.Equal(t, string(apperrors.ReasonMonicaVersionNewer), appErr.ReasonCode)
	assert.Contains(t, appErr.Message, "newer than the v6 versions")
}

func TestMonicaV6ImportSession_CountFailure(t *testing.T) {
	monica.DisableRateLimitForTesting()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/v1/status":
			_, _ = w.Write([]byte(`{"status":"ok","version":"6.0.0"}`))
		case "/api/v1/vaults":
			w.WriteHeader(http.StatusForbidden)
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	mgr := NewMonicaImportManager()
	_, appErr := mgr.Connect(context.Background(), 1,
		models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: monicaTestToken}, false)
	require.NotNil(t, appErr)
	assert.Equal(t, string(apperrors.ReasonMonicaTokenRejected), appErr.ReasonCode)
}

func TestMonicaV6ImportSession_FetchFailureSurfaces(t *testing.T) {
	monica.DisableRateLimitForTesting()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/api/v1/status":
			_, _ = w.Write([]byte(`{"status":"ok","version":"6.0.0"}`))
		case r.URL.Path == "/api/v1/vaults":
			_, _ = w.Write([]byte(`{"data":[{"attributes":{"contact_count":1}}]}`))
		case r.Method == http.MethodPost && r.URL.Path == "/api/v1/exports":
			w.WriteHeader(http.StatusForbidden)
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	log := monicaTestLogger(&syncBuffer{})
	mgr := NewMonicaImportManager()
	resp, appErr := mgr.Connect(context.Background(), user.ID,
		models.MonicaConnectRequest{BaseURL: srv.URL, APIToken: monicaTestToken}, false)
	require.Nil(t, appErr)
	require.Nil(t, mgr.StartFetch(db, user.ID, models.MonicaFetchRequest{SessionID: resp.SessionID}, log))
	status := waitForPhase(t, mgr, user.ID, resp.SessionID, models.MonicaPhaseFailed)
	assert.Contains(t, status.Error, "sensitive-fields scope")
}
