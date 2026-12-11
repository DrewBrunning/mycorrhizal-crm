package controllers

import (
	"encoding/json"
	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// searchResult is the subset of services.SearchResult this test decodes.
type searchResult struct {
	Query            string          `json:"query"`
	ResolvedRelation string          `json:"resolved_relation"`
	Contacts         []searchContact `json:"contacts"`
	Notes            []searchNote    `json:"notes"`
	Activities       []searchAct     `json:"activities"`
	Entities         []searchEntity  `json:"entities"`
}
type searchEntity struct {
	ID          string `json:"id"`
	Kind        string `json:"kind"`
	Name        string `json:"name"`
	Sensitivity string `json:"sensitivity"`
}
type searchContact struct {
	Firstname string `json:"firstname"`
	Lastname  string `json:"lastname"`
}
type searchNote struct {
	Content     string `json:"content"`
	ContactName string `json:"contact_name"`
}
type searchAct struct {
	Title string `json:"title"`
}

// searchRealRouter builds a real-schema router (database.InitDB — the FTS5
// tables + triggers live in migration 000007, invisible to AutoMigrate) with
// the search routes wired.
func searchRealRouter(t *testing.T) (*gorm.DB, *gin.Engine) {
	t.Helper()
	db := dbtest.New(t)

	gin.SetMode(gin.ReleaseMode)
	router := gin.Default()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", uint(1))
		c.Set("cfg", config.Config{})
		c.Next()
	})
	router.GET("/search", SearchAll)
	router.POST("/admin/search/rebuild", RebuildSearchIndexHandler)
	return db, router
}

func TestSearchAll_GroupedResults(t *testing.T) {
	db, router := searchRealRouter(t)

	user := models.User{Username: "search-ctrl", Password: "password123!A", Email: "search-ctrl@example.com"}
	require.NoError(t, db.Create(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "Mozart", Lastname: "Symphony"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "review the symphony score", Date: time.Now(), ContactID: &contact.ID}).Error)
	require.NoError(t, db.Create(&models.Activity{UserID: user.ID, Title: "Symphony concert", Date: time.Now()}).Error)

	req, _ := http.NewRequest("GET", "/search?q=symphony", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var resp searchResult
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.Contacts, 1)
	require.Len(t, resp.Notes, 1)
	assert.Equal(t, "Mozart Symphony", resp.Notes[0].ContactName)
	require.Len(t, resp.Activities, 1)
}

func TestSearchAll_Validation(t *testing.T) {
	_, router := searchRealRouter(t)

	// Missing q.
	req, _ := http.NewRequest("GET", "/search", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	mzErrorField(t, w, http.StatusBadRequest, "INVALID_INPUT", "q")

	// Bad limit.
	req2, _ := http.NewRequest("GET", "/search?q=abc&limit=banana", nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	mzErrorField(t, w2, http.StatusBadRequest, "INVALID_INPUT", "limit")
}

// TestSearchAll_RejectsOversizedTerm pins issue #415's search-term bound: a
// term longer than services.MaxSearchTermLen must be rejected with a 400
// before any FTS5/LIKE work, and a term at the exact boundary must pass.
func TestSearchAll_RejectsOversizedTerm(t *testing.T) {
	_, router := searchRealRouter(t)

	long := strings.Repeat("a", services.MaxSearchTermLen+1)
	req, _ := http.NewRequest("GET", "/search?q="+long, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	mzErrorField(t, w, http.StatusBadRequest, "INVALID_INPUT", "q")

	exact := strings.Repeat("a", services.MaxSearchTermLen)
	req2, _ := http.NewRequest("GET", "/search?q="+exact, nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	assert.Equal(t, http.StatusOK, w2.Code)
}

// TestSearchAll_NulByteTermReturnsOK is the HTTP-layer regression for issue
// #1460: the nightly Schemathesis stateful pass sent a `/search?q=` term with
// a NUL byte (plus controls and an invalid UTF-8 sequence) and got a 500
// DATABASE_ERROR from FTS5's "unterminated string". The term is sanitized
// before any FTS arm runs, so the endpoint answers 200.
func TestSearchAll_NulByteTermReturnsOK(t *testing.T) {
	db, router := searchRealRouter(t)
	user := models.User{Username: "search-nul", Password: "password123!A", Email: "search-nul@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}).Error)

	// QueryEscape keeps the NUL and the invalid byte in the request line;
	// this is the exact shape from the nightly report.
	term := "\x00W(\x02æQ!\u00c3)5ü\xf3\x87\x97\xaeD"
	req, _ := http.NewRequest("GET", "/search?q="+url.QueryEscape(term)+"&limit=26", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	// The NUL is stripped and the remaining token is still searchable.
	req2, _ := http.NewRequest("GET", "/search?q="+url.QueryEscape("Ada\x00"), nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	require.Equal(t, http.StatusOK, w2.Code, w2.Body.String())
	var resp searchResult
	require.NoError(t, json.Unmarshal(w2.Body.Bytes(), &resp))
	require.Len(t, resp.Contacts, 1, "stripping the NUL leaves the searchable token intact")
}

func TestSearchAll_HouseholdScope(t *testing.T) {
	db, router := searchRealRouter(t)
	user := models.User{Username: "search-ctrl-hh", Password: "password123!A", Email: "search-ctrl-hh@example.com"}
	require.NoError(t, db.Create(&user).Error)

	member := models.Contact{UserID: user.ID, Firstname: "Ann", Lastname: "Smith"}
	outsider := models.Contact{UserID: user.ID, Firstname: "Zoe", Lastname: "Smith"}
	require.NoError(t, db.Create(&member).Error)
	require.NoError(t, db.Create(&outsider).Error)

	household := models.Household{UserID: user.ID, Name: "Smith household", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: member.VCardUID}).Error)

	// Unscoped: both Smiths.
	req, _ := http.NewRequest("GET", "/search?q=smith", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var all searchResult
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &all))
	require.Len(t, all.Contacts, 2)

	// Scoped: only the member.
	req2, _ := http.NewRequest("GET", "/search?q=smith&household_id="+household.ID, nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, req2)
	require.Equal(t, http.StatusOK, w2.Code, w2.Body.String())
	var scoped searchResult
	require.NoError(t, json.Unmarshal(w2.Body.Bytes(), &scoped))
	require.Len(t, scoped.Contacts, 1)

	// A household the caller does not own → 404.
	req3, _ := http.NewRequest("GET", "/search?q=smith&household_id=00000000-0000-0000-0000-000000000000", nil)
	w3 := httptest.NewRecorder()
	router.ServeHTTP(w3, req3)
	assert.Equal(t, http.StatusNotFound, w3.Code)
}

func TestRebuildSearchIndexHandler(t *testing.T) {
	db, router := searchRealRouter(t)
	user := models.User{Username: "search-ctrl2", Password: "password123!A", Email: "search-ctrl2@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Anna", Lastname: "Mozart"}).Error)

	// Drop the index contents directly (simulating a bulk operation that
	// bypassed the triggers), then rebuild via the admin endpoint.
	require.NoError(t, db.Exec("DELETE FROM contacts_fts").Error)

	req, _ := http.NewRequest("POST", "/admin/search/rebuild", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	searchReq, _ := http.NewRequest("GET", "/search?q=anna", nil)
	w2 := httptest.NewRecorder()
	router.ServeHTTP(w2, searchReq)
	require.Equal(t, http.StatusOK, w2.Code)
	var resp searchResult
	require.NoError(t, json.Unmarshal(w2.Body.Bytes(), &resp))
	require.Len(t, resp.Contacts, 1)
}

// TestRebuildSearchIndexHandler_ReportsCountsAndRecordsJobRun pins SEARCH-01
// (issue #461) recommended action 3: the endpoint returns the per-index row
// counts and records a job_runs row so the rebuild is visible on the admin
// job-run timeline (issue #391), not only in the HTTP response.
func TestRebuildSearchIndexHandler_ReportsCountsAndRecordsJobRun(t *testing.T) {
	db, router := searchRealRouter(t)
	user := models.User{Username: "search-ctrl3", Password: "password123!A", Email: "search-ctrl3@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Bianca", Lastname: "Bach"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "a note", Date: time.Now()}).Error)
	require.NoError(t, db.Create(&models.Activity{UserID: user.ID, Title: "an activity", Date: time.Now()}).Error)
	require.NoError(t, db.Create(&models.Entity{UserID: user.ID, Kind: models.EntityKindPet, Name: "Rexy"}).Error)

	req, _ := http.NewRequest("POST", "/admin/search/rebuild", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var body struct {
		Message string `json:"message"`
		Indexed struct {
			Contacts   int64 `json:"contacts"`
			Notes      int64 `json:"notes"`
			Activities int64 `json:"activities"`
			Entities   int64 `json:"entities"`
		} `json:"indexed"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, int64(1), body.Indexed.Contacts)
	assert.Equal(t, int64(1), body.Indexed.Notes)
	assert.Equal(t, int64(1), body.Indexed.Activities)
	assert.Equal(t, int64(1), body.Indexed.Entities)

	// RecordJobRun is a fire-and-forget goroutine; give it a beat.
	var run models.JobRun
	require.Eventually(t, func() bool {
		return db.Where("job_name = ?", models.JobNameSearchIndexRebuild).Order("id desc").First(&run).Error == nil
	}, 2*time.Second, 20*time.Millisecond, "a job_runs row must be recorded for the rebuild")

	assert.Equal(t, models.JobTriggerManual, run.Trigger)
	assert.Equal(t, models.JobRunResultSuccess, run.Result)
	require.NotNil(t, run.ItemsProcessed)
	assert.Equal(t, 4, *run.ItemsProcessed, "items_processed is the total rows indexed across the four tables")
}

// TestRebuildSearchIndexHandler_ConflictWhenInProgress pins recommended
// action 4 at the HTTP layer: a rebuild requested while one is already
// running in this process is refused with 409, not queued, and the
// in-progress rebuild still completes normally.
func TestRebuildSearchIndexHandler_ConflictWhenInProgress(t *testing.T) {
	db, router := searchRealRouter(t)
	user := models.User{Username: "search-ctrl4", Password: "password123!A", Email: "search-ctrl4@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Clara", Lastname: "Schumann"}).Error)

	// Wedge the first rebuild open: block inside its transaction, on the
	// contacts_fts INSERT, until the test releases it.
	entered := make(chan struct{})
	release := make(chan struct{})
	var once sync.Once
	const cb = "search_ctrl_block_rebuild"
	require.NoError(t, db.Callback().Raw().Before("gorm:raw").Register(cb, func(d *gorm.DB) {
		if strings.Contains(d.Statement.SQL.String(), "INSERT INTO contacts_fts") {
			once.Do(func() { close(entered) })
			<-release
		}
	}))
	t.Cleanup(func() { _ = db.Callback().Raw().Remove(cb) })

	firstDone := make(chan int, 1)
	go func() {
		w := httptest.NewRecorder()
		req, _ := http.NewRequest("POST", "/admin/search/rebuild", nil)
		router.ServeHTTP(w, req)
		firstDone <- w.Code
	}()

	<-entered // the first rebuild now holds the in-process guard

	w2 := httptest.NewRecorder()
	req2, _ := http.NewRequest("POST", "/admin/search/rebuild", nil)
	router.ServeHTTP(w2, req2)
	assert.Equal(t, http.StatusConflict, w2.Code, "a concurrent rebuild is refused, not queued")

	close(release)
	assert.Equal(t, http.StatusOK, <-firstDone, "the first rebuild completes normally")
}

// TestRebuildSearchIndexHandler_FailureRecordedAndReported pins the failure
// path: a rebuild that errors returns 500, leaves the previous index in
// place, and is recorded as a failed job run.
func TestRebuildSearchIndexHandler_FailureRecordedAndReported(t *testing.T) {
	db, router := searchRealRouter(t)
	user := models.User{Username: "search-ctrl5", Password: "password123!A", Email: "search-ctrl5@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Dora", Lastname: "Pejacevic"}).Error)

	const cb = "search_ctrl_fail_rebuild"
	require.NoError(t, db.Callback().Raw().Before("gorm:raw").Register(cb, func(d *gorm.DB) {
		if strings.Contains(d.Statement.SQL.String(), "INSERT INTO contacts_fts") {
			_ = d.AddError(assert.AnError)
		}
	}))
	t.Cleanup(func() { _ = db.Callback().Raw().Remove(cb) })

	w := httptest.NewRecorder()
	req, _ := http.NewRequest("POST", "/admin/search/rebuild", nil)
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

	require.NoError(t, db.Callback().Raw().Remove(cb))

	// The pre-existing index row survived the rolled-back rebuild.
	var n int64
	require.NoError(t, db.Raw(`SELECT count(*) FROM contacts_fts WHERE rowid = (SELECT id FROM contacts WHERE firstname = 'Dora')`).Scan(&n).Error)
	assert.Equal(t, int64(1), n, "the failed rebuild left the previous index in place")

	require.Eventually(t, func() bool {
		var c int64
		if err := db.Model(&models.JobRun{}).
			Where("job_name = ? AND result = ?", models.JobNameSearchIndexRebuild, models.JobRunResultFailure).
			Count(&c).Error; err != nil {
			return false
		}
		return c == 1
	}, 2*time.Second, 20*time.Millisecond, "the failed rebuild is recorded as a failed job run")
}

// TestSearchAll_LimitCapsEachCategoryAndStaysScoped pins what the web top-bar
// dropdown relies on (#2174): limit=3 caps every category on its own (not the
// total), and the capped lists still contain only the caller's live rows —
// never another user's, never a soft-deleted note.
func TestSearchAll_LimitCapsEachCategoryAndStaysScoped(t *testing.T) {
	db, router := searchRealRouter(t)

	owner := models.User{Username: "cap-owner", Password: "password123!A", Email: "cap-owner@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	other := models.User{Username: "cap-other", Password: "password123!A", Email: "cap-other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	require.Equal(t, uint(1), owner.ID, "the test router authenticates as user 1")

	for i := 0; i < 5; i++ {
		require.NoError(t, db.Create(&models.Contact{UserID: owner.ID, Firstname: "Capword", Lastname: "Mine"}).Error)
		require.NoError(t, db.Create(&models.Note{UserID: owner.ID, Content: "capword note", Date: time.Now()}).Error)
		require.NoError(t, db.Create(&models.Activity{UserID: owner.ID, Title: "capword activity", Date: time.Now()}).Error)
	}
	// Another user's matching rows, and a soft-deleted note of the owner.
	require.NoError(t, db.Create(&models.Contact{UserID: other.ID, Firstname: "Capword", Lastname: "Theirs"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: other.ID, Content: "capword theirs", Date: time.Now()}).Error)
	require.NoError(t, db.Create(&models.Activity{UserID: other.ID, Title: "capword theirs", Date: time.Now()}).Error)
	gone := models.Note{UserID: owner.ID, Content: "capword deleted", Date: time.Now()}
	require.NoError(t, db.Create(&gone).Error)
	require.NoError(t, db.Delete(&gone).Error)

	req, _ := http.NewRequest("GET", "/search?q=capword&limit=3", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var resp searchResult
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Len(t, resp.Contacts, 3)
	assert.Len(t, resp.Notes, 3)
	assert.Len(t, resp.Activities, 3)
	for _, c := range resp.Contacts {
		assert.Equal(t, "Mine", c.Lastname)
	}
	for _, n := range resp.Notes {
		assert.Equal(t, "capword note", n.Content)
	}
	for _, a := range resp.Activities {
		assert.Equal(t, "capword activity", a.Title)
	}
}

// Issue #2472: entities are a fourth section, user-scoped, live-only, capped per section.
func TestSearchAll_EntitiesSection(t *testing.T) {
	db, router := searchRealRouter(t)
	owner := models.User{Username: "ent-owner", Password: "password123!A", Email: "ent-owner@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	other := models.User{Username: "ent-other", Password: "password123!A", Email: "ent-other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	require.Equal(t, uint(1), owner.ID)

	var first models.Entity
	for i := 0; i < 4; i++ {
		e := models.Entity{UserID: owner.ID, Kind: models.EntityKindOrganisation, Name: "Entword Org", Sensitivity: models.RelationshipSensitivitySecret}
		require.NoError(t, db.Create(&e).Error)
		if i == 0 {
			first = e
		}
	}
	require.NoError(t, db.Create(&models.Entity{UserID: other.ID, Kind: models.EntityKindOrganisation, Name: "Entword Theirs"}).Error)
	gone := models.Entity{UserID: owner.ID, Kind: models.EntityKindPlace, Name: "Entword Deleted"}
	require.NoError(t, db.Create(&gone).Error)
	require.NoError(t, db.Delete(&gone).Error)

	get := func(url string) searchResult {
		req, _ := http.NewRequest("GET", url, nil)
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		var resp searchResult
		require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
		return resp
	}
	resp := get("/search?q=entword")
	require.Len(t, resp.Entities, 4, "own live entities only")
	for _, e := range resp.Entities {
		assert.Equal(t, "Entword Org", e.Name)
		assert.Equal(t, "organisation", e.Kind)
		assert.Equal(t, "secret", e.Sensitivity, "the owner sees every sensitivity")
		assert.NotEmpty(t, e.ID)
	}
	assert.Contains(t, []string{resp.Entities[0].ID, resp.Entities[1].ID, resp.Entities[2].ID, resp.Entities[3].ID}, first.ID)
	assert.Len(t, get("/search?q=entword&limit=2").Entities, 2)

	// A term with no hits still serialises entities as [] (never null).
	req, _ := http.NewRequest("GET", "/search?q=zzznomatch", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	assert.Contains(t, w.Body.String(), `"entities":[]`)
}

// Issue #2744: GET /search names the matched contact fields (and entity name)
// on the wire; note and activity hits carry no such key.
func TestSearchAll_MatchedOnOnTheWire(t *testing.T) {
	db, router := searchRealRouter(t)
	user := models.User{Username: "search-matched", Password: "password123!A", Email: "search-matched@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Beatrix", Lastname: "Marlow", Organization: "Zebracorp Holdings"}).Error)
	require.NoError(t, db.Create(&models.Entity{UserID: user.ID, Kind: models.EntityKindOrganisation, Name: "Zebracorp Holdings"}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "zebracorp quarterly note", Date: time.Now()}).Error)

	req, _ := http.NewRequest("GET", "/search?q=zebracorp", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var raw struct {
		Contacts []map[string]json.RawMessage `json:"contacts"`
		Notes    []map[string]json.RawMessage `json:"notes"`
		Entities []map[string]json.RawMessage `json:"entities"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))
	require.Len(t, raw.Contacts, 1)
	assert.JSONEq(t, `["organization"]`, string(raw.Contacts[0]["matched_on"]))
	require.Len(t, raw.Entities, 1)
	assert.JSONEq(t, `["name"]`, string(raw.Entities[0]["matched_on"]))
	require.Len(t, raw.Notes, 1)
	assert.NotContains(t, raw.Notes[0], "matched_on")
}
