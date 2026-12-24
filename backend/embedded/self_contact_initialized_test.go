package embedded

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3987 (TC7, the embedded server): the local user starts with one self
// contact and the flag set, and a clear survives both a read and a restart.
func TestEmbedded_SelfContactIsCreatedOnce(t *testing.T) {
	hc := hostConfigForTest(t)
	require.NoError(t, os.MkdirAll(filepath.Dir(hc.DBPath), 0o700))
	cfg, err := hc.Config()
	require.NoError(t, err)

	call := func(srv *Server, client *http.Client, method, path, body string) map[string]any {
		t.Helper()
		req, err := http.NewRequest(method, "http://unix/api/v1"+path, strings.NewReader(body))
		require.NoError(t, err)
		req.Header.Set("Authorization", "Bearer "+srv.LocalSessionToken())
		req.Header.Set("Content-Type", "application/json")
		resp, err := client.Do(req)
		require.NoError(t, err)
		defer resp.Body.Close()
		raw, err := io.ReadAll(resp.Body)
		require.NoError(t, err)
		require.Equal(t, http.StatusOK, resp.StatusCode, string(raw))
		var parsed map[string]any
		require.NoError(t, json.Unmarshal(raw, &parsed))
		return parsed
	}
	contacts := func(srv *Server) int64 {
		t.Helper()
		var n int64
		require.NoError(t, srv.DB().Unscoped().Model(&models.Contact{}).Where("user_id = ?", srv.LocalUserID()).Count(&n).Error)
		return n
	}

	srv, client := startForRevokeTest(t, cfg, "s1.sock")
	stopped := false
	t.Cleanup(func() {
		if !stopped {
			_ = srv.Stop(context.Background())
		}
	})
	var user models.User
	require.NoError(t, srv.DB().First(&user, srv.LocalUserID()).Error)
	require.NotNil(t, user.SelfContactVCardUID)
	assert.EqualValues(t, 1, contacts(srv))
	assert.Equal(t, *user.SelfContactVCardUID, call(srv, client, http.MethodGet, "/users/me", "")["self_contact_vcard_uid"])

	call(srv, client, http.MethodPatch, "/users/me/self-contact", `{"vcard_uid": null}`)
	assert.NotContains(t, call(srv, client, http.MethodGet, "/users/me", ""), "self_contact_vcard_uid")
	require.NoError(t, srv.Stop(context.Background()))

	srv, client = startForRevokeTest(t, cfg, "s2.sock")
	assert.NotContains(t, call(srv, client, http.MethodGet, "/users/me", ""), "self_contact_vcard_uid")
	assert.EqualValues(t, 1, contacts(srv))
	require.NoError(t, srv.Stop(context.Background()))
	stopped = true
}

func TestEmbedded_ProvisioningSetsSelfContactInitialized(t *testing.T) {
	hc := hostConfigForTest(t)
	require.NoError(t, os.MkdirAll(filepath.Dir(hc.DBPath), 0o700))
	cfg, err := hc.Config()
	require.NoError(t, err)
	srv, _ := startForRevokeTest(t, cfg, "f1.sock")
	defer func() { require.NoError(t, srv.Stop(context.Background())) }()

	var flag bool
	require.NoError(t, srv.DB().Raw("SELECT self_contact_initialized FROM users WHERE id = ?", srv.LocalUserID()).Row().Scan(&flag))
	assert.True(t, flag)
}
