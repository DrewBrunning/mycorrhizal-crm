package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
)

func TestClassify(t *testing.T) {
	cases := []struct {
		status int
		wantOK bool
	}{
		{http.StatusNotFound, true},
		{http.StatusForbidden, true},
		{http.StatusOK, false},
		{http.StatusCreated, false},
		{http.StatusInternalServerError, false},
		{http.StatusBadGateway, false},
		{http.StatusUnauthorized, false},
		{http.StatusBadRequest, false},
		{http.StatusMethodNotAllowed, false},
	}
	for _, c := range cases {
		verdict, ok := classify(c.status)
		if ok != c.wantOK {
			t.Errorf("classify(%d) ok = %v, want %v", c.status, ok, c.wantOK)
		}
		if c.wantOK && verdict != "" {
			t.Errorf("classify(%d) verdict = %q, want empty on ok", c.status, verdict)
		}
		if !c.wantOK && verdict == "" {
			t.Errorf("classify(%d) verdict = empty, want a reason", c.status)
		}
	}
}

func TestIsWrite(t *testing.T) {
	for _, method := range []string{http.MethodPut, http.MethodPatch, http.MethodDelete} {
		if !isWrite(method) {
			t.Errorf("isWrite(%s) = false, want true", method)
		}
	}
	for _, method := range []string{http.MethodGet, http.MethodPost, http.MethodHead} {
		if isWrite(method) {
			t.Errorf("isWrite(%s) = true, want false", method)
		}
	}
}

func TestHasWriteAccess(t *testing.T) {
	if hasWriteAccess([]access{{method: http.MethodGet}}) {
		t.Error("hasWriteAccess(read-only) = true, want false")
	}
	if !hasWriteAccess([]access{{method: http.MethodGet}, {method: http.MethodPut}}) {
		t.Error("hasWriteAccess(with PUT) = false, want true")
	}
}

func TestCreationFieldChange(t *testing.T) {
	cases := []struct {
		name        string
		created     string
		current     string
		wantField   string
		wantChanged bool
	}{
		{
			name:    "unchanged",
			created: `{"note":{"id":1,"content":"x"}}`,
			current: `{"note":{"id":1,"content":"x"}}`,
		},
		{
			name:        "changed scalar",
			created:     `{"note":{"id":1,"content":"x"}}`,
			current:     `{"note":{"id":1,"content":"mutated"}}`,
			wantField:   "note.content",
			wantChanged: true,
		},
		{
			name:        "missing creation-time field",
			created:     `{"note":{"id":1,"content":"x"}}`,
			current:     `{"note":{"id":1}}`,
			wantField:   "note.content",
			wantChanged: true,
		},
		{
			name:    "extra read field is ignored",
			created: `{"note":{"id":1}}`,
			current: `{"note":{"id":1,"computed":"new"}}`,
		},
		{
			name:        "nested slice element changed",
			created:     `{"contact":{"card":{"emails":[{"value":"a@example.com"}]}}}`,
			current:     `{"contact":{"card":{"emails":[{"value":"b@example.com"}]}}}`,
			wantField:   "contact.card.emails[0].value",
			wantChanged: true,
		},
		{
			name:    "unchanged slice",
			created: `{"xs":[1,2]}`,
			current: `{"xs":[1,2]}`,
		},
		{
			name:        "slice length changed",
			created:     `{"xs":[1]}`,
			current:     `{"xs":[1,2]}`,
			wantField:   "xs",
			wantChanged: true,
		},
		{
			name:        "object replaced by scalar",
			created:     `{"note":{"id":1}}`,
			current:     `{"note":"gone"}`,
			wantField:   "note",
			wantChanged: true,
		},
		{
			name:        "root type changed",
			created:     `{"a":1}`,
			current:     `[]`,
			wantField:   "<root>",
			wantChanged: true,
		},
		{
			name:        "unreadable creation snapshot",
			created:     `not json`,
			current:     `{}`,
			wantField:   "<creation snapshot unreadable>",
			wantChanged: true,
		},
		{
			name:        "unreadable victim response",
			created:     `{}`,
			current:     `not json`,
			wantField:   "<victim response unreadable>",
			wantChanged: true,
		},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			field, changed := creationFieldChange([]byte(c.created), []byte(c.current))
			if changed != c.wantChanged {
				t.Fatalf("creationFieldChange() changed = %v, want %v", changed, c.wantChanged)
			}
			if field != c.wantField {
				t.Errorf("creationFieldChange() field = %q, want %q", field, c.wantField)
			}
		})
	}
}

func TestExtractID_NumberAndString(t *testing.T) {
	num := []byte(`{"note":{"id":42,"content":"x"}}`)
	if id, err := extractID(num, "note"); err != nil || id != "42" {
		t.Errorf("extractID(number) = %q, %v; want 42, nil", id, err)
	}

	str := []byte(`{"circle":{"id":"7c5e6a0e-1b2c-4d3e-8f4a-9b0c1d2e3f4a","name":"x"}}`)
	if id, err := extractID(str, "circle"); err != nil || id != "7c5e6a0e-1b2c-4d3e-8f4a-9b0c1d2e3f4a" {
		t.Errorf("extractID(string) = %q, %v", id, err)
	}
}

func TestExtractID_Missing(t *testing.T) {
	if _, err := extractID([]byte(`{"other":{}}`), "note"); err == nil {
		t.Error("extractID(missing key) = nil, want error")
	}
	if _, err := extractID([]byte(`{"note":{"no_id":1}}`), "note"); err == nil {
		t.Error("extractID(missing id field) = nil, want error")
	}
	if _, err := extractID([]byte(`not json`), "note"); err == nil {
		t.Error("extractID(bad json) = nil, want error")
	}
	if _, err := extractID([]byte(`{"note":{"id":""}}`), "note"); err == nil {
		t.Error("extractID(empty string id) = nil, want error")
	}
	if _, err := extractID([]byte(`{"note":{"id":null}}`), "note"); err == nil {
		t.Error("extractID(null id) = nil, want error")
	}
}

func TestLoadConfig(t *testing.T) {
	if cfg := loadConfig(func(string) string { return "" }); cfg.baseURL != "http://localhost:7300" {
		t.Errorf("default baseURL = %q", cfg.baseURL)
	}
	if cfg := loadConfig(func(k string) string {
		if k == "BOLACHECK_BASE_URL" {
			return "http://example.com/"
		}
		return ""
	}); cfg.baseURL != "http://example.com" {
		t.Errorf("baseURL = %q, want trailing slash trimmed", cfg.baseURL)
	}
}

// stubConfig tunes the fake server for one test. The zero value makes every
// cross-account access return 404 and leaves the victim's rows untouched.
type stubConfig struct {
	// accessStatus is the status user A gets for every access probe.
	accessStatus int
	// leakCollection makes GET on that collection return 200 for A, simulating
	// a handler that forgot its user_id scope.
	leakCollection string
	// mutateOnWriteCollection makes writes (PUT/DELETE) on that collection
	// return 404 *and* mutate the stored row — the 404-but-mutates bug the
	// victim-state check must catch.
	mutateOnWriteCollection string
	// deleteOnWriteCollection makes writes on that collection return 404 *and*
	// remove the stored row, as an unscoped delete with a masked response would.
	deleteOnWriteCollection string
}

// stubCRMServer fakes just enough of the app's HTTP surface for run() to
// exercise its full register -> create -> cross-account-access cycle. Creates
// return a wrapped `{<key>: {id: <n>, stub_field: "original"}}` (plus `uid` for
// contacts) and remember it under the resource's access path so an authenticated
// victim can read it back. Registration assigns each client a user number via
// cookie; user B (the victim) is the second registrant.
func stubCRMServer(t *testing.T, cfg stubConfig) *httptest.Server {
	t.Helper()
	var nextID, userSeq int64
	var mu sync.Mutex
	resources := map[string]map[string]any{}

	store := func(path string, env map[string]any) {
		mu.Lock()
		defer mu.Unlock()
		resources[path] = env
	}
	load := func(path string) (map[string]any, bool) {
		mu.Lock()
		defer mu.Unlock()
		env, ok := resources[path]
		return env, ok
	}
	mutate := func(path string) {
		mu.Lock()
		defer mu.Unlock()
		env, ok := resources[path]
		if !ok {
			return
		}
		for _, v := range env {
			if obj, ok := v.(map[string]any); ok {
				obj["stub_field"] = "mutated"
			}
		}
	}
	remove := func(path string) {
		mu.Lock()
		defer mu.Unlock()
		delete(resources, path)
	}

	accessStatus := cfg.accessStatus
	if accessStatus == 0 {
		accessStatus = http.StatusNotFound
	}

	createKeys := map[string]string{
		"/api/v1/notes":               "note",
		"/api/v1/activities":          "activity",
		"/api/v1/circles":             "circle",
		"/api/v1/households":          "household",
		"/api/v1/tags":                "tag",
		"/api/v1/life-events":         "life_event",
		"/api/v1/gifts":               "gift",
		"/api/v1/preferences":         "preference",
		"/api/v1/cadence-policies":    "cadence_policy",
		"/api/v1/conversation-agenda": "conversation_agenda",
		"/api/v1/relationship-edges":  "relationship_edge",
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/api/v1/register", func(w http.ResponseWriter, r *http.Request) {
		n := atomic.AddInt64(&userSeq, 1)
		http.SetCookie(w, &http.Cookie{Name: "bola_user", Value: strconv.FormatInt(n, 10), Path: "/"})
		w.WriteHeader(http.StatusCreated)
		_, _ = w.Write([]byte(`{"message":"ok"}`))
	})
	mux.HandleFunc("/api/v1/login", func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"message":"ok"}`))
	})
	mux.HandleFunc("/api/v1/contacts", func(w http.ResponseWriter, r *http.Request) {
		id := atomic.AddInt64(&nextID, 1)
		env := map[string]any{
			"contact": map[string]any{"id": id, "uid": fmt.Sprintf("uid-%d", id), "stub_field": "original"},
		}
		store("/api/v1/contacts/"+strconv.FormatInt(id, 10), env)
		w.WriteHeader(http.StatusCreated)
		_ = json.NewEncoder(w).Encode(env)
	})
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		// Reminder create is POST /api/v1/contacts/{id}/reminders.
		if r.Method == http.MethodPost && len(r.URL.Path) > len("/api/v1/contacts/") && hasSuffix(r.URL.Path, "/reminders") {
			id := atomic.AddInt64(&nextID, 1)
			env := map[string]any{"reminder": map[string]any{"id": id, "stub_field": "original"}}
			store("/api/v1/reminders/"+strconv.FormatInt(id, 10), env)
			w.WriteHeader(http.StatusOK)
			_ = json.NewEncoder(w).Encode(env)
			return
		}
		if r.Method == http.MethodPost {
			if key, ok := createKeys[r.URL.Path]; ok {
				id := atomic.AddInt64(&nextID, 1)
				env := map[string]any{key: map[string]any{"id": id, "stub_field": "original"}}
				store(r.URL.Path+"/"+strconv.FormatInt(id, 10), env)
				w.WriteHeader(http.StatusCreated)
				_ = json.NewEncoder(w).Encode(env)
				return
			}
		}
		// The victim (user B) reads her own resource back. This must always be
		// 200 unless a cross-account write actually changed or removed it.
		if cookie, err := r.Cookie("bola_user"); err == nil && cookie.Value == "2" && r.Method == http.MethodGet {
			if env, ok := load(r.URL.Path); ok {
				w.WriteHeader(http.StatusOK)
				_ = json.NewEncoder(w).Encode(env)
				return
			}
		}
		// Access probes (GET/PUT/DELETE on any resource path) by user A.
		if cfg.leakCollection != "" && r.Method == http.MethodGet && hasPrefix(r.URL.Path, "/api/v1/"+cfg.leakCollection+"/") {
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`{"leaked":true}`))
			return
		}
		if cfg.mutateOnWriteCollection != "" && r.Method != http.MethodGet && hasPrefix(r.URL.Path, "/api/v1/"+cfg.mutateOnWriteCollection+"/") {
			mutate(r.URL.Path)
			w.WriteHeader(http.StatusNotFound)
			_, _ = w.Write([]byte(`{"error":"not found"}`))
			return
		}
		if cfg.deleteOnWriteCollection != "" && r.Method != http.MethodGet && hasPrefix(r.URL.Path, "/api/v1/"+cfg.deleteOnWriteCollection+"/") {
			remove(r.URL.Path)
			w.WriteHeader(http.StatusNotFound)
			_, _ = w.Write([]byte(`{"error":"not found"}`))
			return
		}
		w.WriteHeader(accessStatus)
		_, _ = w.Write([]byte(`{"error":"not found"}`))
	})
	return httptest.NewServer(mux)
}

func hasPrefix(s, prefix string) bool {
	return len(s) >= len(prefix) && s[:len(prefix)] == prefix
}

func hasSuffix(s, suffix string) bool {
	return len(s) >= len(suffix) && s[len(s)-len(suffix):] == suffix
}

func bolaEnv(baseURL string) func(string) string {
	return func(k string) string {
		if k == "BOLACHECK_BASE_URL" {
			return baseURL
		}
		return ""
	}
}

func TestRun_AllScopedPasses(t *testing.T) {
	server := stubCRMServer(t, stubConfig{accessStatus: http.StatusNotFound})
	defer server.Close()

	if err := run(bolaEnv(server.URL)); err != nil {
		t.Fatalf("run() = %v, want nil (every cross-account access 404)", err)
	}
}

// TestRun_DetectsMutating404 is the regression for issue #3483: a handler that
// answers the intruder 404 but still mutates the victim's row must fail the
// sweep, even though the status-only check would have accepted the 404.
func TestRun_DetectsMutating404(t *testing.T) {
	server := stubCRMServer(t, stubConfig{
		accessStatus:            http.StatusNotFound,
		mutateOnWriteCollection: "notes",
	})
	defer server.Close()

	err := run(bolaEnv(server.URL))
	if err == nil {
		t.Fatal("run() = nil, want failure when a 404 write mutates B's row")
	}
	if !strings.Contains(err.Error(), "victim") {
		t.Errorf("error %q does not mention the victim state check", err.Error())
	}
	if !strings.Contains(err.Error(), "note") {
		t.Errorf("error %q does not identify the mutated entity", err.Error())
	}
}

// TestRun_DetectsDeletedVictimRow covers the other half of the victim-state
// assertion: a masked 404 write that soft-deletes B's row leaves B unable to
// read it back, which must fail the sweep.
func TestRun_DetectsDeletedVictimRow(t *testing.T) {
	server := stubCRMServer(t, stubConfig{
		accessStatus:            http.StatusNotFound,
		deleteOnWriteCollection: "notes",
	})
	defer server.Close()

	err := run(bolaEnv(server.URL))
	if err == nil {
		t.Fatal("run() = nil, want failure when a 404 write removes B's row")
	}
	if !strings.Contains(err.Error(), "victim GET returned") {
		t.Errorf("error %q does not report the missing victim row", err.Error())
	}
	if !strings.Contains(err.Error(), "note") {
		t.Errorf("error %q does not identify the affected entity", err.Error())
	}
}

// TestRun_VictimCannotReadNewResourceFails treats an unreadable creation-time
// snapshot as a setup failure: without it the sweep cannot assert anything, so
// passing would be a false green.
func TestRun_VictimCannotReadNewResourceFails(t *testing.T) {
	var nextID int64
	mux := http.NewServeMux()
	mux.HandleFunc("/api/v1/register", func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusCreated)
		_, _ = w.Write([]byte(`{"message":"ok"}`))
	})
	mux.HandleFunc("/api/v1/login", func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"message":"ok"}`))
	})
	mux.HandleFunc("/api/v1/contacts", func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodPost {
			id := atomic.AddInt64(&nextID, 1)
			w.WriteHeader(http.StatusCreated)
			_ = json.NewEncoder(w).Encode(map[string]any{
				"contact": map[string]any{"id": id, "uid": fmt.Sprintf("uid-%d", id)},
			})
			return
		}
		w.WriteHeader(http.StatusInternalServerError)
	})
	server := httptest.NewServer(mux)
	defer server.Close()

	err := run(bolaEnv(server.URL))
	if err == nil {
		t.Fatal("run() = nil, want failure when B cannot read the resource back")
	}
	if !strings.Contains(err.Error(), "B read back new contact") {
		t.Errorf("error %q does not report the unreadable creation snapshot", err.Error())
	}
}

func TestReadVictimState(t *testing.T) {
	ok := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))
	defer ok.Close()
	if body, err := readVictimState(ok.Client(), ok.URL, "/x"); err != nil || string(body) != `{"ok":true}` {
		t.Errorf("readVictimState(200) = %q, %v; want body, nil", body, err)
	}

	missing := httptest.NewServer(http.HandlerFunc(http.NotFound))
	defer missing.Close()
	if _, err := readVictimState(missing.Client(), missing.URL, "/x"); err == nil {
		t.Error("readVictimState(404) = nil error, want the non-200 rejection")
	}

	closed := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
	closedURL := closed.URL
	closed.Close()
	if _, err := readVictimState(closed.Client(), closedURL, "/x"); err == nil {
		t.Error("readVictimState(closed server) = nil error, want a transport error")
	}
}

func TestRun_DetectsIDORLeak(t *testing.T) {
	server := stubCRMServer(t, stubConfig{
		accessStatus:   http.StatusNotFound,
		leakCollection: "notes",
	})
	defer server.Close()

	err := run(bolaEnv(server.URL))
	if err == nil {
		t.Fatal("run() = nil, want error for the leaked notes collection")
	}
	if !strings.Contains(err.Error(), "BOLA/IDOR") {
		t.Errorf("error %q does not mention BOLA/IDOR", err.Error())
	}
	if !strings.Contains(err.Error(), "note") {
		t.Errorf("error %q does not identify the leaked entity", err.Error())
	}
}

func TestRun_DetectsServerCrash(t *testing.T) {
	server := stubCRMServer(t, stubConfig{accessStatus: http.StatusInternalServerError})
	defer server.Close()

	err := run(bolaEnv(server.URL))
	if err == nil {
		t.Fatal("run() = nil, want error for 500 cross-account accesses")
	}
	if !strings.Contains(err.Error(), "crashed") {
		t.Errorf("error %q does not mention a crash", err.Error())
	}
}

func TestRun_RegisterFailureFails(t *testing.T) {
	// A server that rejects registration must surface as a setup error, not a
	// silent pass with zero checks.
	mux := http.NewServeMux()
	mux.HandleFunc("/api/v1/register", func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusInternalServerError)
		_, _ = w.Write([]byte(`{"error":"boom"}`))
	})
	server := httptest.NewServer(mux)
	defer server.Close()

	if err := run(bolaEnv(server.URL)); err == nil {
		t.Fatal("run() = nil, want registration failure to fail the run")
	}
}

func TestTruncate(t *testing.T) {
	if got := truncate([]byte("short"), 10); got != "short" {
		t.Errorf("truncate(short) = %q, want unchanged", got)
	}
	long := make([]byte, 20)
	for i := range long {
		long[i] = 'a'
	}
	if got := truncate(long, 5); got != "aaaaa..." {
		t.Errorf("truncate(long, 5) = %q, want %q", got, "aaaaa...")
	}
}

func TestBuildProbes_CoversExpectedEntities(t *testing.T) {
	probes := buildProbes(contactRef{id: 1, uid: "uid-1"})
	if len(probes) != 13 {
		t.Fatalf("buildProbes = %d probes, want 13", len(probes))
	}
	names := map[string]bool{}
	for _, p := range probes {
		if p.create == nil || len(p.accesses) != 3 {
			t.Errorf("probe %q: create=%v accesses=%d, want create set + 3 accesses", p.name, p.create == nil, len(p.accesses))
		}
		names[p.name] = true
	}
	for _, want := range []string{"contact", "note", "activity", "circle", "household", "tag",
		"life event", "gift", "preference", "cadence policy", "conversation agenda",
		"relationship edge", "reminder"} {
		if !names[want] {
			t.Errorf("buildProbes missing entity %q", want)
		}
	}
}
