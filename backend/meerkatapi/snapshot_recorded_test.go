package meerkatapi

// Issue #3473: pin the snapshot client against a committed, sanitized
// recording of the Meerkat v1.7 response shapes instead of only hand-built
// maps in each test. The recording is synthesized from the documented v1.7
// shape (no live server was available); the README records that provenance.

import (
	"context"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestClientParsesRecordedResponses(t *testing.T) {
	recorded, err := filepath.Abs(filepath.Join("testdata", "recorded"))
	require.NoError(t, err)

	var mu sync.Mutex
	var contactQueries []map[string]string

	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer recorded-token" {
			http.Error(w, `{"error":"unauthorized"}`, http.StatusUnauthorized)
			return
		}
		switch r.URL.Path {
		case "/api/v1/users/me":
			body, readErr := os.ReadFile(filepath.Join(recorded, "me.json"))
			if readErr != nil {
				http.Error(w, readErr.Error(), http.StatusInternalServerError)
				return
			}
			_, _ = w.Write(body)
		case "/api/v1/contacts":
			q := map[string]string{}
			for k := range r.URL.Query() {
				q[k] = r.URL.Query().Get(k)
			}
			mu.Lock()
			contactQueries = append(contactQueries, q)
			mu.Unlock()
			body, readErr := os.ReadFile(filepath.Join(recorded, "contacts-page-1.json"))
			if readErr != nil {
				http.Error(w, readErr.Error(), http.StatusInternalServerError)
				return
			}
			_, _ = w.Write(body)
		default:
			http.NotFound(w, r)
		}
	}))
	defer server.Close()

	client, err := NewClient(server.URL, false)
	require.NoError(t, err)
	client.SetToken("recorded-token")

	me, err := client.Me(context.Background())
	require.NoError(t, err)
	assert.Equal(t, Me{ID: 7, Username: "ada", Email: "ada@example.test"}, me)

	count, err := client.CountContacts(context.Background())
	require.NoError(t, err)
	assert.Equal(t, 3, count)

	var progress [][2]int
	snap, err := client.FetchSnapshot(context.Background(), me, Limits{}, func(done, total int) {
		progress = append(progress, [2]int{done, total})
	})
	require.NoError(t, err)

	assert.Len(t, snap.Contacts, 3)
	assert.Len(t, snap.Relationships, 1)
	assert.Len(t, snap.Notes, 1)
	assert.Len(t, snap.Activities, 1)
	assert.Len(t, snap.Reminders, 1)
	assert.Len(t, snap.ActivityContacts, 1, "the activity is linked to its contact")
	assert.Equal(t, [][2]int{{3, 3}}, progress, "the recorded page reports the full total once")
	assert.Equal(t, "Ada", *snap.Contacts[0].Firstname)
	assert.Equal(t, int64(1), *snap.Contacts[2].Archived, "the archived contact is carried, not dropped")
	assert.Equal(t, "Grace Hopper", *snap.Relationships[0].Name)
	assert.Equal(t, "Prefers letters.", *snap.Notes[0].Content)
	assert.Equal(t, "Coffee", *snap.Activities[0].Title)
	assert.Equal(t, "Ask about the Notes", *snap.Reminders[0].Message)

	mu.Lock()
	defer mu.Unlock()
	require.Len(t, contactQueries, 2, "CountContacts plus one snapshot page")
	snapshotQuery := contactQueries[1]
	assert.Equal(t, "1", snapshotQuery["page"])
	assert.Equal(t, "100", snapshotQuery["limit"])
	assert.Equal(t, "true", snapshotQuery["include_archived"])
	assert.Contains(t, snapshotQuery["includes"], "notes")
	assert.Contains(t, snapshotQuery["includes"], "relationships")
}
