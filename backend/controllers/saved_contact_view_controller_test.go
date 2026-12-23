package controllers

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func newSavedContactViewRouter(db *gorm.DB, userID uint) *gin.Engine {
	gin.SetMode(gin.TestMode)
	r := gin.New()
	r.Use(func(c *gin.Context) {
		c.Set("db", db)
		if userID != 0 {
			c.Set("userID", userID)
		}
		c.Next()
	})
	r.GET("/contact-views", ListSavedContactViews)
	r.POST("/contact-views", middleware.ValidateJSONMiddleware(&models.SavedContactViewInput{}), CreateSavedContactView)
	r.PATCH("/contact-views/:id", middleware.ValidateJSONMiddleware(&models.SavedContactViewRenameInput{}), RenameSavedContactView)
	r.DELETE("/contact-views/:id", DeleteSavedContactView)
	return r
}

func savedViewDo(t *testing.T, r *gin.Engine, method, path string, body any) *httptest.ResponseRecorder {
	t.Helper()
	var buf bytes.Buffer
	if body != nil {
		require.NoError(t, json.NewEncoder(&buf).Encode(body))
	}
	req, err := http.NewRequest(method, path, &buf)
	require.NoError(t, err)
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)
	return w
}

// savedViewJSON is the wire shape, declared here (not reused from models) so the
// test fails if a key is renamed or dropped.
type savedViewJSON struct {
	ID              string  `json:"id"`
	Name            string  `json:"name"`
	Search          string  `json:"search"`
	CircleID        *string `json:"circle_id"`
	CircleName      *string `json:"circle_name"`
	Favorites       bool    `json:"favorites"`
	HasContactInfo  bool    `json:"has_contact_info"`
	IncludeArchived bool    `json:"include_archived"`
	Sort            string  `json:"sort"`
	Order           string  `json:"order"`
}

func listSavedViews(t *testing.T, r *gin.Engine) []savedViewJSON {
	t.Helper()
	w := savedViewDo(t, r, http.MethodGet, "/contact-views", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var out struct {
		ContactViews []savedViewJSON `json:"contact_views"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &out))
	return out.ContactViews
}

func savedViewBody(overrides map[string]any) map[string]any {
	body := map[string]any{"name": "Close family", "sort": "updated_at", "order": "desc", "favorites": true}
	for k, v := range overrides {
		body[k] = v
	}
	return body
}

func createSavedView(t *testing.T, r *gin.Engine, overrides map[string]any) savedViewJSON {
	t.Helper()
	w := savedViewDo(t, r, http.MethodPost, "/contact-views", savedViewBody(overrides))
	require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
	var out struct {
		ContactView savedViewJSON `json:"contact_view"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &out))
	require.NotEmpty(t, out.ContactView.ID)
	return out.ContactView
}

func savedViewReasonCode(t *testing.T, w *httptest.ResponseRecorder) string {
	t.Helper()
	var out struct {
		Error struct {
			ReasonCode string `json:"reason_code"`
		} `json:"error"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &out))
	return out.Error.ReasonCode
}

func savedViewUser(t *testing.T, db *gorm.DB, name string) models.User {
	t.Helper()
	u := models.User{Username: name, Password: "password123!A", Email: name + "@example.com"}
	require.NoError(t, db.Create(&u).Error)
	return u
}

func savedViewCircle(t *testing.T, db *gorm.DB, userID uint, name string) models.Circle {
	t.Helper()
	c := models.Circle{UserID: userID, Name: name}
	require.NoError(t, db.Create(&c).Error)
	return c
}

// TC1
func TestSavedContactViews_CreateAndList(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-owner")
	family := savedViewCircle(t, db, owner.ID, "Family")
	r := newSavedContactViewRouter(db, owner.ID)

	// Empty list shape is an array, not absent/null (frontend trap #8).
	w := savedViewDo(t, r, http.MethodGet, "/contact-views", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.JSONEq(t, `{"contact_views":[]}`, w.Body.String())

	created := createSavedView(t, r, map[string]any{
		"name": "  zeta view  ", "search": "ada", "circle_id": family.ID,
		"has_contact_info": true, "include_archived": true,
	})
	familyName := "Family"
	assert.Equal(t, savedViewJSON{
		ID: created.ID, Name: "zeta view", Search: "ada", CircleID: &family.ID, CircleName: &familyName,
		Favorites: true, HasContactInfo: true, IncludeArchived: true, Sort: "updated_at", Order: "desc",
	}, created)

	createSavedView(t, r, map[string]any{"name": "Alpha view", "favorites": false, "sort": "name", "order": "asc"})

	listed := listSavedViews(t, r)
	require.Len(t, listed, 2)
	assert.Equal(t, []string{"Alpha view", "zeta view"}, []string{listed[0].Name, listed[1].Name}, "ordered by name ignoring case")
	assert.Equal(t, created, listed[1])
	assert.Nil(t, listed[0].CircleID)
	assert.Nil(t, listed[0].CircleName)

	// The nullable keys are present as null, not omitted.
	raw := savedViewDo(t, r, http.MethodGet, "/contact-views", nil).Body.String()
	assert.Contains(t, raw, `"circle_id":null`)
	assert.Contains(t, raw, `"circle_name":null`)

	// Ownership is persisted on the row, not accepted from the body.
	var row models.SavedContactView
	require.NoError(t, db.First(&row, "id = ?", created.ID).Error)
	assert.Equal(t, owner.ID, row.UserID)
}

func TestSavedContactViews_ListDoesNotQueryPerView(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-nplus1")
	r := newSavedContactViewRouter(db, owner.ID)
	for _, name := range []string{"a", "b", "c", "d"} {
		circle := savedViewCircle(t, db, owner.ID, "circle-"+name)
		createSavedView(t, r, map[string]any{"name": name, "circle_id": circle.ID})
	}

	queries := 0
	require.NoError(t, db.Callback().Query().Before("gorm:query").Register("test:count_queries", func(*gorm.DB) { queries++ }))
	t.Cleanup(func() { require.NoError(t, db.Callback().Query().Remove("test:count_queries")) })

	views := listSavedViews(t, r)
	require.Len(t, views, 4)
	for _, v := range views {
		require.NotNil(t, v.CircleName)
		assert.Equal(t, "circle-"+v.Name, *v.CircleName)
	}
	assert.Equal(t, 2, queries, "one query for the views and one for all their circle names")
}

// TC2
func TestSavedContactViews_Validation(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-val-owner")
	r := newSavedContactViewRouter(db, owner.ID)
	seeded := createSavedView(t, r, map[string]any{"name": "Existing"})

	for name, overrides := range map[string]map[string]any{
		"missing name":         {"name": ""},
		"whitespace-only name": {"name": "   "},
		"name too long":        {"name": strings.Repeat("a", 101)},
		"search too long":      {"name": "s", "search": strings.Repeat("a", 257)},
		"unknown sort key":     {"name": "s", "sort": "created_at"},
		"unknown sort order":   {"name": "s", "order": "sideways"},
		"missing sort key":     {"name": "s", "sort": ""},
		"missing sort order":   {"name": "s", "order": ""},
		"unknown circle":       {"name": "s", "circle_id": "3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11"},
		"empty circle id":      {"name": "s", "circle_id": ""},
	} {
		t.Run(name, func(t *testing.T) {
			w := savedViewDo(t, r, http.MethodPost, "/contact-views", savedViewBody(overrides))
			assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		})
	}
	for _, name := range []string{"", "   ", strings.Repeat("a", 101)} {
		w := savedViewDo(t, r, http.MethodPatch, "/contact-views/"+seeded.ID, map[string]any{"name": name})
		assert.Equal(t, http.StatusBadRequest, w.Code, "%q: %s", name, w.Body.String())
	}

	views := listSavedViews(t, r)
	require.Len(t, views, 1, "no rejected request stored or changed a row")
	assert.Equal(t, "Existing", views[0].Name)

	// The limit is 100 characters, not 100 bytes.
	createSavedView(t, r, map[string]any{"name": strings.Repeat("é", 100)})
}

// TC3
func TestSavedContactViews_DuplicateName(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-dup-owner")
	other := savedViewUser(t, db, "sv-dup-other")
	r := newSavedContactViewRouter(db, owner.ID)
	createSavedView(t, r, map[string]any{"name": "Work"})
	createSavedView(t, r, map[string]any{"name": "Été"})

	// Case and surrounding space are ignored, for non-ASCII letters too (SQLite's
	// lower() would not catch those), as is the Unicode normalization form.
	for _, name := range []string{"work", "  WORK  ", "été", "ÉTÉ", "E\u0301te\u0301"} {
		w := savedViewDo(t, r, http.MethodPost, "/contact-views", savedViewBody(map[string]any{"name": name}))
		require.Equal(t, http.StatusConflict, w.Code, "%q: %s", name, w.Body.String())
		assert.Equal(t, "contact_saved_view_already_exists", savedViewReasonCode(t, w))
	}
	assert.Len(t, listSavedViews(t, r), 2)

	// Uniqueness is per user.
	createSavedView(t, newSavedContactViewRouter(db, other.ID), map[string]any{"name": "Work"})

	recent := createSavedView(t, r, map[string]any{"name": "Recent"})
	w := savedViewDo(t, r, http.MethodPatch, "/contact-views/"+recent.ID, map[string]any{"name": "ÉTÉ"})
	require.Equal(t, http.StatusConflict, w.Code, w.Body.String())
	assert.Equal(t, "contact_saved_view_already_exists", savedViewReasonCode(t, w))

	// Re-casing its own name is not a conflict.
	w = savedViewDo(t, r, http.MethodPatch, "/contact-views/"+recent.ID, map[string]any{"name": "RECENT"})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var renamed savedViewJSON
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &renamed))
	assert.Equal(t, "RECENT", renamed.Name)
}

// A duplicate that appears between the name check and the write hits the unique
// index; it must still answer 409 with the reason code. The triggers stand in
// for the concurrent writer.
func TestSavedContactViews_UniqueIndexViolationIs409(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-race")
	r := newSavedContactViewRouter(db, owner.ID)
	existing := createSavedView(t, r, map[string]any{"name": "Before"})

	for _, stmt := range []string{
		`CREATE TRIGGER race_insert BEFORE INSERT ON saved_contact_views WHEN NEW.name = 'Raced' BEGIN
			INSERT INTO saved_contact_views (id, user_id, name) VALUES ('racer-insert', NEW.user_id, 'RACED'); END`,
		`CREATE TRIGGER race_update BEFORE UPDATE ON saved_contact_views WHEN NEW.name = 'Renamed' BEGIN
			INSERT INTO saved_contact_views (id, user_id, name) VALUES ('racer-update', NEW.user_id, 'RENAMED'); END`,
	} {
		require.NoError(t, db.Exec(stmt).Error)
	}

	create := savedViewDo(t, r, http.MethodPost, "/contact-views", savedViewBody(map[string]any{"name": "Raced"}))
	require.Equal(t, http.StatusConflict, create.Code, create.Body.String())
	assert.Equal(t, "contact_saved_view_already_exists", savedViewReasonCode(t, create))

	rename := savedViewDo(t, r, http.MethodPatch, "/contact-views/"+existing.ID, map[string]any{"name": "Renamed"})
	require.Equal(t, http.StatusConflict, rename.Code, rename.Body.String())
	assert.Equal(t, "contact_saved_view_already_exists", savedViewReasonCode(t, rename))
}

// TC4
func TestSavedContactViews_NameCanBeReusedAfterDelete(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-reuse")
	r := newSavedContactViewRouter(db, owner.ID)
	first := createSavedView(t, r, map[string]any{"name": "Work"})

	w := savedViewDo(t, r, http.MethodDelete, "/contact-views/"+first.ID, nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Empty(t, listSavedViews(t, r))

	// Delete is a soft delete (the row is purged after the retention window).
	var row models.SavedContactView
	require.NoError(t, db.Unscoped().First(&row, "id = ?", first.ID).Error)
	assert.True(t, row.DeletedAt.Valid)

	second := createSavedView(t, r, map[string]any{"name": "Work"})
	assert.NotEqual(t, first.ID, second.ID)

	// The deleted view is gone for rename and delete.
	for _, req := range []struct {
		method string
		body   any
	}{{http.MethodPatch, map[string]any{"name": "x"}}, {http.MethodDelete, nil}} {
		gone := savedViewDo(t, r, req.method, "/contact-views/"+first.ID, req.body)
		require.Equal(t, http.StatusNotFound, gone.Code, gone.Body.String())
		assert.Equal(t, "contact_saved_view_not_found", savedViewReasonCode(t, gone))
	}
}

// TC5
func TestSavedContactViews_OwnershipIsEnforced(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-own-owner")
	other := savedViewUser(t, db, "sv-own-other")
	ownerRouter := newSavedContactViewRouter(db, owner.ID)
	otherRouter := newSavedContactViewRouter(db, other.ID)
	view := createSavedView(t, ownerRouter, nil)

	assert.Empty(t, listSavedViews(t, otherRouter))

	rename := savedViewDo(t, otherRouter, http.MethodPatch, "/contact-views/"+view.ID, map[string]any{"name": "Hijacked"})
	require.Equal(t, http.StatusNotFound, rename.Code, rename.Body.String())
	assert.Equal(t, "contact_saved_view_not_found", savedViewReasonCode(t, rename))

	del := savedViewDo(t, otherRouter, http.MethodDelete, "/contact-views/"+view.ID, nil)
	require.Equal(t, http.StatusNotFound, del.Code, del.Body.String())
	assert.Equal(t, "contact_saved_view_not_found", savedViewReasonCode(t, del))

	assert.Equal(t, []savedViewJSON{view}, listSavedViews(t, ownerRouter))
}

// TC6
func TestSavedContactViews_AnotherUsersCircleIsRejected(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-circle-owner")
	other := savedViewUser(t, db, "sv-circle-other")
	secret := savedViewCircle(t, db, owner.ID, "Very Secret Circle")
	r := newSavedContactViewRouter(db, other.ID)

	w := savedViewDo(t, r, http.MethodPost, "/contact-views", savedViewBody(map[string]any{"circle_id": secret.ID}))
	require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	assert.Equal(t, "circle_not_found", savedViewReasonCode(t, w))
	assert.NotContains(t, w.Body.String(), "Very Secret Circle")
	assert.Empty(t, listSavedViews(t, r))

	// Even a row that somehow points at a foreign circle never reveals its name.
	view := createSavedView(t, r, nil)
	require.NoError(t, db.Exec("UPDATE saved_contact_views SET circle_id = ? WHERE id = ?", secret.ID, view.ID).Error)
	listed := listSavedViews(t, r)
	require.Len(t, listed, 1)
	assert.Nil(t, listed[0].CircleName)
}

// TC7 and TC8
func TestSavedContactViews_CircleRenamedThenDeleted(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-circle-life")
	circle := savedViewCircle(t, db, owner.ID, "Family")
	r := newSavedContactViewRouter(db, owner.ID)
	view := createSavedView(t, r, map[string]any{"circle_id": circle.ID})

	require.NoError(t, db.Model(&circle).Update("name", "Relatives").Error)
	listed := listSavedViews(t, r)
	require.Len(t, listed, 1)
	require.NotNil(t, listed[0].CircleName)
	assert.Equal(t, "Relatives", *listed[0].CircleName)

	require.NoError(t, db.Delete(&circle).Error)
	listed = listSavedViews(t, r)
	require.Len(t, listed, 1)
	require.NotNil(t, listed[0].CircleID)
	assert.Equal(t, circle.ID, *listed[0].CircleID)
	assert.Nil(t, listed[0].CircleName)

	// PATCH only reads the name, so a view whose circle is gone can be renamed
	// and nothing else can be changed through it.
	w := savedViewDo(t, r, http.MethodPatch, "/contact-views/"+view.ID,
		map[string]any{"name": "Renamed", "circle_id": nil, "favorites": false, "sort": "name", "search": "x"})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var renamed savedViewJSON
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &renamed))
	want := view
	want.Name, want.CircleName = "Renamed", nil
	assert.Equal(t, want, renamed)
	assert.Equal(t, []savedViewJSON{want}, listSavedViews(t, r))
}

func TestSavedContactViews_RequireAuthentication(t *testing.T) {
	db := dbtest.New(t)
	r := newSavedContactViewRouter(db, 0)

	for _, req := range []struct {
		method string
		path   string
		body   any
	}{
		{http.MethodGet, "/contact-views", nil},
		{http.MethodPost, "/contact-views", savedViewBody(nil)},
		{http.MethodPatch, "/contact-views/some-id", map[string]any{"name": "x"}},
		{http.MethodDelete, "/contact-views/some-id", nil},
	} {
		w := savedViewDo(t, r, req.method, req.path, req.body)
		assert.Equal(t, http.StatusUnauthorized, w.Code, "%s %s: %s", req.method, req.path, w.Body.String())
	}
}

func TestSavedContactViews_StorageFailuresAre500(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-fail-owner")
	r := newSavedContactViewRouter(db, owner.ID)
	dbtest.HideTable(t, db, "saved_contact_views")

	w := savedViewDo(t, r, http.MethodGet, "/contact-views", nil)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	assert.NotContains(t, w.Body.String(), "saved_contact_views", "error envelopes must not leak schema names")
	assert.NotContains(t, strings.ToLower(w.Body.String()), "sql", "error envelopes must not leak SQL")

	w = savedViewDo(t, r, http.MethodPost, "/contact-views", savedViewBody(nil))
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

	// With the table hidden the lookup failure is a 500, not a false 404.
	w = savedViewDo(t, r, http.MethodPatch, "/contact-views/3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11", map[string]any{"name": "x"})
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	w = savedViewDo(t, r, http.MethodDelete, "/contact-views/3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11", nil)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
}

func TestSavedContactViews_CircleLookupFailureIs500(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-circle-fail")
	circle := savedViewCircle(t, db, owner.ID, "Family")
	r := newSavedContactViewRouter(db, owner.ID)
	view := createSavedView(t, r, map[string]any{"circle_id": circle.ID})
	dbtest.HideTable(t, db, "circles")

	w := savedViewDo(t, r, http.MethodGet, "/contact-views", nil)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	w = savedViewDo(t, r, http.MethodPost, "/contact-views", savedViewBody(map[string]any{"name": "n", "circle_id": circle.ID}))
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	w = savedViewDo(t, r, http.MethodPatch, "/contact-views/"+view.ID, map[string]any{"name": "Renamed"})
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
}

func TestSavedContactViews_WriteFailuresAre500(t *testing.T) {
	db := dbtest.New(t)
	owner := savedViewUser(t, db, "sv-write-fail")
	r := newSavedContactViewRouter(db, owner.ID)
	view := createSavedView(t, r, nil)

	// Rename and soft delete are both UPDATEs. Fail them after the ownership
	// lookup so the write error arms answer without leaking SQL.
	require.NoError(t, db.Exec(
		"CREATE TRIGGER block_saved_view_update BEFORE UPDATE ON saved_contact_views BEGIN SELECT RAISE(ABORT, 'simulated write failure'); END;",
	).Error)
	for _, req := range []struct {
		method string
		body   any
	}{{http.MethodPatch, map[string]any{"name": "Renamed"}}, {http.MethodDelete, nil}} {
		w := savedViewDo(t, r, req.method, "/contact-views/"+view.ID, req.body)
		assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
		assert.NotContains(t, w.Body.String(), "simulated write failure")
		assert.NotContains(t, w.Body.String(), "saved_contact_views")
	}
	assert.Equal(t, []savedViewJSON{view}, listSavedViews(t, r), "failed writes leave the view in place")
}
