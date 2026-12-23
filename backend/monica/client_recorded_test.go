package monica

// Issue #3473: pin the client against a committed, sanitized recording of the
// Monica v4 response shapes instead of only hand-built maps in each test. The
// recording is synthesized from the documented v4 shape (no live server was
// available); the README records that provenance. What matters here is that
// the client keeps parsing the real envelope — denormalized contact fields,
// pagination meta — not that these bytes came from a particular instance.

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"golang.org/x/time/rate"
)

func TestClientParsesRecordedResponses(t *testing.T) {
	t.Parallel()

	recorded, err := filepath.Abs(filepath.Join("testdata", "recorded"))
	require.NoError(t, err)

	var mu sync.Mutex
	pagesRequested := map[string]int{}

	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer recorded-token" {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		page := r.URL.Query().Get("page")
		if page == "" {
			page = "1"
		}
		mu.Lock()
		pagesRequested[r.URL.Path+"?page="+page]++
		mu.Unlock()

		var file string
		switch r.URL.Path {
		case "/api/contacts":
			file = "contacts-page-" + page + ".json"
		case "/api/activities":
			file = "activities.json"
		case "/api/notes":
			file = "notes.json"
		case "/api/reminders":
			file = "reminders.json"
		case "/api/calls":
			file = "calls.json"
		case "/api/tasks":
			file = "tasks.json"
		case "/api/gifts":
			file = "gifts.json"
		case "/api/debts":
			file = "debts.json"
		default:
			http.NotFound(w, r)
			return
		}
		body, readErr := os.ReadFile(filepath.Join(recorded, file))
		if readErr != nil {
			http.Error(w, readErr.Error(), http.StatusInternalServerError)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write(body)
	}))
	defer server.Close()

	client, err := NewClient(server.URL, "recorded-token", false)
	require.NoError(t, err)
	client.limiter = rate.NewLimiter(rate.Inf, 0)

	counts, err := client.CountEntities(context.Background())
	require.NoError(t, err)
	assert.Equal(t, EntityCounts{
		Contacts: 3, Activities: 1, Notes: 1, Reminders: 1,
		Calls: 1, Tasks: 1, Gifts: 1, Debts: 1,
	}, counts)

	// Reset the page counter so the assertions below describe the full contact
	// walk, not CountEntities' own one-row contact probe.
	mu.Lock()
	pagesRequested = map[string]int{}
	mu.Unlock()

	var progress []int
	contacts, err := client.FetchAllContacts(context.Background(), func(done, total int) {
		progress = append(progress, done)
	})
	require.NoError(t, err)
	require.Len(t, contacts, 3)
	assert.Equal(t, "Ada", contacts[0].FirstName)
	assert.Equal(t, "Lovelace", contacts[0].LastName)
	require.Len(t, contacts[0].ContactFields, 2)
	assert.Equal(t, "ada@lovelace.example", contacts[0].ContactFields[0].Content)
	assert.Equal(t, "email", *contacts[0].ContactFields[0].ContactFieldType.Type)
	assert.Equal(t, "Katherine", contacts[2].FirstName)
	assert.Equal(t, []int{2, 3}, progress, "one progress callback per recorded page")

	mu.Lock()
	defer mu.Unlock()
	assert.Equal(t, 1, pagesRequested["/api/contacts?page=1"], "page 1 is fetched once")
	assert.Equal(t, 1, pagesRequested["/api/contacts?page=2"], "the recorded second page is fetched")
	assert.Equal(t, 2, pagesRequested["/api/contacts?page=1"]+pagesRequested["/api/contacts?page=2"])
}

// The recorded pages must stay a real multi-page walk: if someone trims them
// to one page, the pagination assertion above would become vacuous.
func TestRecordedContactsCoverTwoPages(t *testing.T) {
	t.Parallel()
	recorded, err := filepath.Abs(filepath.Join("testdata", "recorded"))
	require.NoError(t, err)
	for _, name := range []string{"contacts-page-1.json", "contacts-page-2.json"} {
		raw, err := os.ReadFile(filepath.Join(recorded, name))
		require.NoErrorf(t, err, "read %s", name)
		var page Paged[Contact]
		require.NoError(t, json.Unmarshal(raw, &page))
		require.NotEmpty(t, page.Data)
		assert.Equal(t, 2, page.Meta.LastPage, "%s declares the two-page walk", name)
		assert.Equal(t, 3, page.Meta.Total, "%s carries the account total", name)
	}
}
