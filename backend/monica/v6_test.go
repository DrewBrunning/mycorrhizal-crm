package monica

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func v6TestExportJSON(t *testing.T) []byte {
	t.Helper()
	body, err := json.Marshal(map[string]any{
		"version":     "2.0-preview.1",
		"app_version": "6.0.0-preview.1",
		"account": map[string]any{
			"vaults": []map[string]any{{
				"uuid": "vault-1",
				"name": "Dunder Mifflin",
				"contacts": []map[string]any{{
					"uuid": "contact-1",
					"name_representations": []map[string]any{{
						"is_display":  true,
						"kind":        "written",
						"given_name":  "Pam",
						"family_name": "Beesly",
					}},
					"values": []map[string]any{{
						"section": "ways_to_connect",
						"field":   "email",
						"value":   "pam@dundermifflin.test",
					}},
				}},
			}},
		},
	})
	require.NoError(t, err)
	return body
}

func TestCountV6SumsVaultContactCounts(t *testing.T) {
	t.Parallel()
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		assert.Equal(t, "/api/v1/vaults", r.URL.Path)
		assert.Equal(t, "Bearer test-token", r.Header.Get("Authorization"))
		_, _ = w.Write([]byte(`{"data":[
			{"type":"vault","id":"a","attributes":{"contact_count":2}},
			{"type":"vault","id":"b","attributes":{"contact_count":3}}
		],"meta":{"page":1,"per_page":100,"total":2}}`))
	}))
	defer server.Close()

	counts, err := newTestClient(t, server.URL).CountV6(context.Background())
	require.NoError(t, err)
	assert.Equal(t, 5, counts.Contacts)
}

func TestFetchV6ExportHandshake(t *testing.T) {
	oldInterval := v6PollInterval
	v6PollInterval = time.Millisecond
	defer func() { v6PollInterval = oldInterval }()

	polls := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.Method == http.MethodPost && r.URL.Path == "/api/v1/exports":
			assert.Equal(t, "Bearer test-token", r.Header.Get("Authorization"))
			assert.Equal(t, "application/json", r.Header.Get("Content-Type"))
			body, _ := io.ReadAll(r.Body)
			assert.JSONEq(t, `{}`, string(body), "the export request asks for the whole account")
			w.WriteHeader(http.StatusAccepted)
			_, _ = w.Write([]byte(`{"data":{"type":"account_export","id":"export-1","attributes":{"status":"preparing"}}}`))
		case r.Method == http.MethodGet && r.URL.Path == "/api/v1/exports/export-1":
			polls++
			status := "preparing"
			if polls > 1 {
				status = "ready"
			}
			_, _ = w.Write([]byte(`{"data":{"type":"account_export","id":"export-1","attributes":{"status":"` + status + `"}}}`))
		case r.Method == http.MethodGet && r.URL.Path == "/api/v1/exports/export-1/download":
			_, _ = w.Write(v6TestExportJSON(t))
		default:
			http.NotFound(w, r)
		}
	}))
	defer server.Close()

	exp, err := newTestClient(t, server.URL).FetchV6Export(context.Background())
	require.NoError(t, err)
	assert.Equal(t, "2.0-preview.1", exp.Version)
	assert.Equal(t, 1, exp.ContactCount())
	require.Len(t, exp.Account.Vaults, 1)
	require.Len(t, exp.Account.Vaults[0].Contacts, 1)
	require.NotNil(t, exp.Account.Vaults[0].Contacts[0].NameRepresentations[0].GivenName)
	assert.Equal(t, "Pam", *exp.Account.Vaults[0].Contacts[0].NameRepresentations[0].GivenName)
}

func TestFetchV6ExportNeedsSensitiveScope(t *testing.T) {
	t.Parallel()
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		http.Error(w, "forbidden", http.StatusForbidden)
	}))
	defer server.Close()

	_, err := newTestClient(t, server.URL).FetchV6Export(context.Background())
	assert.ErrorIs(t, err, ErrV6SensitiveScopeRequired)
}

func TestFetchV6ExportFailedStatus(t *testing.T) {
	oldInterval := v6PollInterval
	v6PollInterval = time.Millisecond
	defer func() { v6PollInterval = oldInterval }()

	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodPost {
			w.WriteHeader(http.StatusAccepted)
			_, _ = w.Write([]byte(`{"data":{"id":"export-1","attributes":{"status":"preparing"}}}`))
			return
		}
		_, _ = w.Write([]byte(`{"data":{"id":"export-1","attributes":{"status":"failed"}}}`))
	}))
	defer server.Close()

	_, err := newTestClient(t, server.URL).FetchV6Export(context.Background())
	assert.ErrorIs(t, err, ErrV6ExportFailed)
}

func TestLoadV6ExportRefusesUnknownVersion(t *testing.T) {
	t.Parallel()
	_, err := LoadV6Export(strings.NewReader(`{"version":"3.0.0","account":{}}`))
	assert.ErrorIs(t, err, ErrV6ExportFormat)

	_, err = LoadV6Export(strings.NewReader(`not json`))
	assert.ErrorIs(t, err, ErrV6ExportFormat)
}

// TestLoadV6ExportReadsPreview3Fields pins the additive fields Monica
// v6.0.0-preview.3 added to the account export while leaving the document
// version at 2.0-preview.1.
func TestLoadV6ExportReadsPreview3Fields(t *testing.T) {
	t.Parallel()
	raw := `{
	  "version": "2.0-preview.1",
	  "app_version": "6.0.0-preview.3",
	  "account": {"vaults": [{
	    "uuid": "v",
	    "contacts": [{
	      "uuid": "c",
	      "is_deceased": true,
	      "deceased_on": {"day": 20, "month": 1, "year": 2024},
	      "remembrance_reminder": "rem-1",
	      "values": [{
	        "section": "s", "field": "birthday", "value": "1980-03-25",
	        "calendar": "hebrew",
	        "calendar_date": {"year": 5740, "month": 7, "day": 8, "is_leap_month": false}
	      }]
	    }],
	    "life_events": [{
	      "uuid": "le", "happened_on": "2025-04-30",
	      "user_was_there": false, "is_in_person": true
	    }],
	    "reminders": [{
	      "uuid": "rem-1", "record": "c", "name": "Anniversary",
	      "cadence": "yearly", "is_active": false, "inactive_reason": "contact_deceased"
	    }]
	  }]}
	}`
	exp, err := LoadV6Export(strings.NewReader(raw))
	require.NoError(t, err)
	require.Equal(t, "6.0.0-preview.3", exp.AppVersion)
	require.Len(t, exp.Account.Vaults, 1)
	vault := exp.Account.Vaults[0]

	require.Len(t, vault.Contacts, 1)
	contact := vault.Contacts[0]
	assert.True(t, contact.IsDeceased)
	require.NotNil(t, contact.DeceasedOn)
	require.NotNil(t, contact.DeceasedOn.Day)
	assert.Equal(t, 20, *contact.DeceasedOn.Day)
	require.NotNil(t, contact.DeceasedOn.Month)
	assert.Equal(t, 1, *contact.DeceasedOn.Month)
	require.NotNil(t, contact.DeceasedOn.Year)
	assert.Equal(t, 2024, *contact.DeceasedOn.Year)
	require.NotNil(t, contact.RemembranceReminder)
	assert.Equal(t, "rem-1", *contact.RemembranceReminder)

	require.Len(t, contact.Values, 1)
	value := contact.Values[0]
	assert.Equal(t, "hebrew", value.Calendar)
	require.NotNil(t, value.CalendarDate)
	require.NotNil(t, value.CalendarDate.Year)
	assert.Equal(t, 5740, *value.CalendarDate.Year)
	require.NotNil(t, value.CalendarDate.Month)
	assert.Equal(t, 7, *value.CalendarDate.Month)
	require.NotNil(t, value.CalendarDate.Day)
	assert.Equal(t, 8, *value.CalendarDate.Day)
	assert.False(t, value.CalendarDate.IsLeapMonth)

	require.Len(t, vault.LifeEvents, 1)
	lifeEvent := vault.LifeEvents[0]
	require.NotNil(t, lifeEvent.UserWasThere)
	assert.False(t, *lifeEvent.UserWasThere)
	require.NotNil(t, lifeEvent.IsInPerson)
	assert.True(t, *lifeEvent.IsInPerson)

	require.Len(t, vault.Reminders, 1)
	reminder := vault.Reminders[0]
	assert.False(t, reminder.IsActive)
	require.NotNil(t, reminder.InactiveReason)
	assert.Equal(t, "contact_deceased", *reminder.InactiveReason)
}

func TestCountV6ErrorStatuses(t *testing.T) {
	t.Parallel()
	cases := []struct {
		status int
		want   error
	}{
		{http.StatusUnauthorized, ErrUnauthorized},
		{http.StatusForbidden, ErrUnauthorized},
		{http.StatusNotFound, ErrInvalidData},
		{http.StatusTeapot, ErrInvalidData},
	}
	for _, tc := range cases {
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
			w.WriteHeader(tc.status)
		}))
		_, err := newTestClient(t, server.URL).CountV6(context.Background())
		server.Close()
		assert.ErrorIs(t, err, tc.want, tc.status)
	}
}

func TestCountV6InvalidJSON(t *testing.T) {
	t.Parallel()
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(`not json`))
	}))
	defer server.Close()
	_, err := newTestClient(t, server.URL).CountV6(context.Background())
	assert.ErrorIs(t, err, ErrInvalidData)
}

func TestV6ListStopsOnShortPageWithoutMeta(t *testing.T) {
	t.Parallel()
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(`{"data":[{"id":"a","attributes":{"contact_count":1}}]}`))
	}))
	defer server.Close()
	counts, err := newTestClient(t, server.URL).CountV6(context.Background())
	require.NoError(t, err)
	assert.Equal(t, 1, counts.Contacts)
}

func TestV6CreateExportErrorStatuses(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name   string
		status int
		body   string
		want   error
	}{
		{"unauthorized", http.StatusUnauthorized, "", ErrUnauthorized},
		{"forbidden", http.StatusForbidden, "", ErrV6SensitiveScopeRequired},
		{"other", http.StatusTeapot, "", ErrInvalidData},
		{"missing id", http.StatusAccepted, `{"data":{"attributes":{}}}`, ErrInvalidData},
		{"invalid json", http.StatusAccepted, `nope`, ErrInvalidData},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
				w.WriteHeader(tc.status)
				_, _ = w.Write([]byte(tc.body))
			}))
			defer server.Close()
			_, err := newTestClient(t, server.URL).FetchV6Export(context.Background())
			assert.ErrorIs(t, err, tc.want)
		})
	}
}

func TestV6CreateExportRetriesExhausted(t *testing.T) {
	t.Parallel()
	var calls int
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		calls++
		w.Header().Set("Retry-After", "0")
		w.WriteHeader(http.StatusTooManyRequests)
	}))
	defer server.Close()
	_, err := newTestClient(t, server.URL).FetchV6Export(context.Background())
	// Exhausted 429/5xx retries mean the server is unavailable, as the classic
	// client reports it, not that it answered like something other than Monica.
	assert.ErrorIs(t, err, ErrUnreachable)
	assert.NotErrorIs(t, err, ErrInvalidData)
	assert.Equal(t, maxRetries+1, calls)
}

func TestV6RequestRetriesServerErrorThenSucceeds(t *testing.T) {
	t.Parallel()
	var calls int
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		calls++
		if calls == 1 {
			w.Header().Set("Retry-After", "0")
			w.WriteHeader(http.StatusBadGateway)
			return
		}
		_, _ = w.Write([]byte(`{"data":[{"attributes":{"contact_count":7}}],"meta":{"page":1,"per_page":100,"total":1}}`))
	}))
	defer server.Close()
	counts, err := newTestClient(t, server.URL).CountV6(context.Background())
	require.NoError(t, err)
	assert.Equal(t, 7, counts.Contacts)
	assert.Equal(t, 2, calls)
}

func TestCountV6WalksEveryPage(t *testing.T) {
	t.Parallel()
	var pages []string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		page := r.URL.Query().Get("page")
		pages = append(pages, page)
		assert.Equal(t, "100", r.URL.Query().Get("per_page"))
		items := make([]map[string]any, 0, 100)
		n := 100
		if page == "2" {
			n = 50
		}
		for i := 0; i < n; i++ {
			items = append(items, map[string]any{"type": "vault", "id": page + "-" + strconv.Itoa(i), "attributes": map[string]int{"contact_count": 1}})
		}
		body, _ := json.Marshal(map[string]any{"data": items, "meta": map[string]int{"page": 1, "per_page": 100, "total": 150}})
		_, _ = w.Write(body)
	}))
	defer server.Close()
	counts, err := newTestClient(t, server.URL).CountV6(context.Background())
	require.NoError(t, err)
	assert.Equal(t, 150, counts.Contacts)
	assert.Equal(t, []string{"1", "2"}, pages)
}

// A server that caps per_page below the requested 100 returns short pages
// that are not the last page; the meta total keeps the walk going.
func TestCountV6FollowsServerCappedPageSize(t *testing.T) {
	t.Parallel()
	var calls int
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		_, _ = w.Write([]byte(`{"data":[{"attributes":{"contact_count":2}}],"meta":{"page":` + r.URL.Query().Get("page") + `,"per_page":1,"total":3}}`))
	}))
	defer server.Close()
	counts, err := newTestClient(t, server.URL).CountV6(context.Background())
	require.NoError(t, err)
	assert.Equal(t, 3, calls)
	assert.Equal(t, 6, counts.Contacts)
}

// A list whose meta carries a total but no per_page (or a server that ignores
// ?page) must still stop: page*0 never reaches the total.
func TestCountV6StopsWhenMetaHasNoPerPage(t *testing.T) {
	t.Parallel()
	var calls int
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		calls++
		_, _ = w.Write([]byte(`{"data":[{"attributes":{"contact_count":3}}],"meta":{"total":5}}`))
	}))
	defer server.Close()
	counts, err := newTestClient(t, server.URL).CountV6(context.Background())
	require.NoError(t, err)
	assert.Equal(t, 1, calls)
	assert.Equal(t, 3, counts.Contacts)
}

func TestV6WaitExportErrorStatuses(t *testing.T) {
	oldInterval := v6PollInterval
	v6PollInterval = time.Millisecond
	defer func() { v6PollInterval = oldInterval }()

	cases := []struct {
		name   string
		status int
		body   string
		want   error
	}{
		{"unauthorized", http.StatusUnauthorized, "", ErrUnauthorized},
		{"forbidden", http.StatusForbidden, "", ErrV6SensitiveScopeRequired},
		{"gone", http.StatusNotFound, "", ErrV6ExportExpired},
		{"other", http.StatusTeapot, "", ErrInvalidData},
		{"invalid json", http.StatusOK, `nope`, ErrInvalidData},
		{"expired status", http.StatusOK, `{"data":{"attributes":{"status":"expired"}}}`, ErrV6ExportExpired},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if r.Method == http.MethodPost {
					w.WriteHeader(http.StatusAccepted)
					_, _ = w.Write([]byte(`{"data":{"id":"e","attributes":{"status":"preparing"}}}`))
					return
				}
				w.WriteHeader(tc.status)
				_, _ = w.Write([]byte(tc.body))
			}))
			defer server.Close()
			_, err := newTestClient(t, server.URL).FetchV6Export(context.Background())
			assert.ErrorIs(t, err, tc.want)
		})
	}
}

func TestV6WaitExportTimeout(t *testing.T) {
	oldTimeout, oldInterval := v6ExportTimeout, v6PollInterval
	v6ExportTimeout = 5 * time.Millisecond
	v6PollInterval = time.Millisecond
	defer func() { v6ExportTimeout, v6PollInterval = oldTimeout, oldInterval }()

	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodPost {
			w.WriteHeader(http.StatusAccepted)
			_, _ = w.Write([]byte(`{"data":{"id":"e","attributes":{"status":"preparing"}}}`))
			return
		}
		_, _ = w.Write([]byte(`{"data":{"attributes":{"status":"preparing"}}}`))
	}))
	defer server.Close()
	_, err := newTestClient(t, server.URL).FetchV6Export(context.Background())
	assert.ErrorIs(t, err, ErrV6ExportTimeout)
}

func TestV6DownloadErrorStatuses(t *testing.T) {
	oldInterval := v6PollInterval
	v6PollInterval = time.Millisecond
	defer func() { v6PollInterval = oldInterval }()

	cases := []struct {
		status int
		want   error
	}{
		{http.StatusUnauthorized, ErrUnauthorized},
		{http.StatusForbidden, ErrV6SensitiveScopeRequired},
		{http.StatusNotFound, ErrV6ExportExpired},
		{http.StatusTeapot, ErrInvalidData},
	}
	for _, tc := range cases {
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			switch {
			case r.Method == http.MethodPost:
				w.WriteHeader(http.StatusAccepted)
				_, _ = w.Write([]byte(`{"data":{"id":"e","attributes":{"status":"preparing"}}}`))
			case r.URL.Path == "/api/v1/exports/e":
				_, _ = w.Write([]byte(`{"data":{"attributes":{"status":"ready"}}}`))
			default:
				w.WriteHeader(tc.status)
			}
		}))
		_, err := newTestClient(t, server.URL).FetchV6Export(context.Background())
		server.Close()
		assert.ErrorIs(t, err, tc.want, tc.status)
	}
}

func TestV6RequestCancelledBeforeTheRequest(t *testing.T) {
	t.Parallel()
	client := newTestClient(t, "http://monica.example.test")
	client.http.Transport = roundTripFunc(func(*http.Request) (*http.Response, error) {
		t.Error("no request may be sent on a cancelled context")
		return nil, errors.New("unreachable")
	})
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	_, err := client.CountV6(ctx)
	assert.ErrorIs(t, err, context.Canceled)
}

// TestV6RequestCancelledDuringRetryWait cancels while the client is honouring
// a long Retry-After: the wait must end at once with the cancellation.
func TestV6RequestCancelledDuringRetryWait(t *testing.T) {
	t.Parallel()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	var calls int
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		calls++
		w.Header().Set("Retry-After", "90")
		w.WriteHeader(http.StatusTooManyRequests)
		go func() { time.Sleep(20 * time.Millisecond); cancel() }()
	}))
	defer server.Close()

	start := time.Now()
	_, err := newTestClient(t, server.URL).CountV6(ctx)
	assert.ErrorIs(t, err, context.Canceled)
	assert.Less(t, time.Since(start), 10*time.Second, "the retry wait must not outlive the context")
	assert.Equal(t, 1, calls)
}

func TestV6RequestTransportErrors(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name      string
		transport roundTripFunc
		want      error
	}{
		{
			name: "create fails",
			transport: func(*http.Request) (*http.Response, error) {
				return nil, errors.New("boom")
			},
			want: ErrUnreachable,
		},
		{
			name: "poll fails",
			transport: func(r *http.Request) (*http.Response, error) {
				if r.Method == http.MethodPost {
					return response(http.StatusAccepted, `{"data":{"id":"e"}}`), nil
				}
				return nil, errors.New("boom")
			},
			want: ErrUnreachable,
		},
		{
			name: "download fails",
			transport: func(r *http.Request) (*http.Response, error) {
				switch {
				case r.Method == http.MethodPost:
					return response(http.StatusAccepted, `{"data":{"id":"e"}}`), nil
				case strings.HasSuffix(r.URL.Path, "/download"):
					return nil, errors.New("boom")
				default:
					return response(http.StatusOK, `{"data":{"attributes":{"status":"ready"}}}`), nil
				}
			},
			want: ErrUnreachable,
		},
		{
			name: "download read fails",
			transport: func(r *http.Request) (*http.Response, error) {
				switch {
				case r.Method == http.MethodPost:
					return response(http.StatusAccepted, `{"data":{"id":"e"}}`), nil
				case strings.HasSuffix(r.URL.Path, "/download"):
					return &http.Response{StatusCode: http.StatusOK, Header: make(http.Header), Body: io.NopCloser(failingReader{})}, nil
				default:
					return response(http.StatusOK, `{"data":{"attributes":{"status":"ready"}}}`), nil
				}
			},
			want: ErrUnreachable,
		},
		{
			name: "private address",
			transport: func(*http.Request) (*http.Response, error) {
				return nil, ErrPrivateAddress
			},
			want: ErrPrivateAddress,
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			client := newTestClient(t, "http://monica.example.test")
			client.http.Transport = tc.transport
			_, err := client.FetchV6Export(context.Background())
			assert.ErrorIs(t, err, tc.want)
		})
	}
}
