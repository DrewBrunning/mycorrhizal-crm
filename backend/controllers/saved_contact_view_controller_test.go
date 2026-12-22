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
	r.GET("/saved-views", ListSavedContactViews)
	r.POST("/saved-views", middleware.ValidateJSONMiddleware(&models.SavedContactViewInput{}), CreateSavedContactView)
	r.PUT("/saved-views/:id", middleware.ValidateJSONMiddleware(&models.SavedContactViewInput{}), UpdateSavedContactView)
	r.DELETE("/saved-views/:id", DeleteSavedContactView)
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

type savedViewListResponse struct {
	SavedViews []models.SavedContactView `json:"saved_views"`
}

type savedViewCreateResponse struct {
	Message   string                  `json:"message"`
	SavedView models.SavedContactView `json:"saved_view"`
}

type savedViewErrorEnvelope struct {
	Error struct {
		Code       string `json:"code"`
		ReasonCode string `json:"reason_code"`
	} `json:"error"`
}

func decodeSavedViewList(t *testing.T, w *httptest.ResponseRecorder) savedViewListResponse {
	t.Helper()
	var out savedViewListResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &out))
	return out
}

func decodeSavedViewError(t *testing.T, w *httptest.ResponseRecorder) savedViewErrorEnvelope {
	t.Helper()
	var out savedViewErrorEnvelope
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &out))
	return out
}

func savedViewInput(overrides ...func(*models.SavedContactViewInput)) models.SavedContactViewInput {
	in := models.SavedContactViewInput{
		Name:            "Favorites in Family",
		Search:          "",
		Circle:          "Family",
		Favorites:       true,
		HasContactInfo:  false,
		IncludeArchived: false,
		Sort:            "updated_at",
		Order:           "desc",
	}
	for _, fn := range overrides {
		fn(&in)
	}
	return in
}

func TestSavedContactViews_CRUD(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "sv-owner", Password: "password123!A", Email: "sv-owner@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	r := newSavedContactViewRouter(db, owner.ID)

	// Empty list shape is an array, not absent/null (frontend trap #8).
	w := savedViewDo(t, r, http.MethodGet, "/saved-views", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.JSONEq(t, `{"saved_views":[]}`, w.Body.String())

	createResp := savedViewDo(t, r, http.MethodPost, "/saved-views", savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "  Favorites in Family  "
		in.Search = "ada"
		in.HasContactInfo = true
		in.IncludeArchived = true
	}))
	require.Equal(t, http.StatusCreated, createResp.Code, createResp.Body.String())
	var created savedViewCreateResponse
	require.NoError(t, json.Unmarshal(createResp.Body.Bytes(), &created))
	require.NotEmpty(t, created.SavedView.ID)
	assert.Equal(t, "Favorites in Family", created.SavedView.Name, "name is trimmed")
	assert.Equal(t, "ada", created.SavedView.Search)
	assert.Equal(t, "Family", created.SavedView.Circle)
	assert.True(t, created.SavedView.Favorites)
	assert.True(t, created.SavedView.HasContactInfo)
	assert.True(t, created.SavedView.IncludeArchived)
	assert.Equal(t, "updated_at", created.SavedView.Sort)
	assert.Equal(t, "desc", created.SavedView.SortOrder)

	// Ownership is persisted on the row, not accepted from the body.
	var row models.SavedContactView
	require.NoError(t, db.First(&row, "id = ?", created.SavedView.ID).Error)
	assert.Equal(t, owner.ID, row.UserID)

	listResp := savedViewDo(t, r, http.MethodGet, "/saved-views", nil)
	require.Equal(t, http.StatusOK, listResp.Code, listResp.Body.String())
	listed := decodeSavedViewList(t, listResp)
	require.Len(t, listed.SavedViews, 1)
	assert.Equal(t, created.SavedView.ID, listed.SavedViews[0].ID)

	// PUT is a full replace (rename + criteria update) and returns the raw row.
	updateResp := savedViewDo(t, r, http.MethodPut, "/saved-views/"+created.SavedView.ID, savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "All people A-Z"
		in.Circle = ""
		in.Favorites = false
		in.HasContactInfo = false
		in.IncludeArchived = false
		in.Sort = "name"
		in.Order = "asc"
	}))
	require.Equal(t, http.StatusOK, updateResp.Code, updateResp.Body.String())
	var updated models.SavedContactView
	require.NoError(t, json.Unmarshal(updateResp.Body.Bytes(), &updated))
	assert.Equal(t, created.SavedView.ID, updated.ID)
	assert.Equal(t, "All people A-Z", updated.Name)
	assert.Equal(t, "", updated.Circle)
	assert.False(t, updated.Favorites)
	assert.Equal(t, "name", updated.Sort)
	assert.Equal(t, "asc", updated.SortOrder)

	deleteResp := savedViewDo(t, r, http.MethodDelete, "/saved-views/"+created.SavedView.ID, nil)
	require.Equal(t, http.StatusOK, deleteResp.Code, deleteResp.Body.String())
	w = savedViewDo(t, r, http.MethodGet, "/saved-views", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Empty(t, decodeSavedViewList(t, w).SavedViews)
	var count int64
	require.NoError(t, db.Model(&models.SavedContactView{}).Where("id = ?", created.SavedView.ID).Count(&count).Error)
	assert.Zero(t, count, "delete is a hard delete of the configuration row")

	// The view is gone for rename/delete too: an absent id is a 404 with reason.
	for _, method := range []string{http.MethodPut, http.MethodDelete} {
		var body any
		if method == http.MethodPut {
			body = savedViewInput()
		}
		gone := savedViewDo(t, r, method, "/saved-views/"+created.SavedView.ID, body)
		require.Equal(t, http.StatusNotFound, gone.Code, gone.Body.String())
		env := decodeSavedViewError(t, gone)
		assert.Equal(t, "NOT_FOUND", env.Error.Code)
		assert.Equal(t, "contact_saved_view_not_found", env.Error.ReasonCode)
	}
}

func TestSavedContactViews_OwnershipIsEnforced(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "sv-own-owner", Password: "password123!A", Email: "sv-own-owner@example.com"}
	other := models.User{Username: "sv-own-other", Password: "password123!A", Email: "sv-own-other@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	require.NoError(t, db.Create(&other).Error)

	ownerRouter := newSavedContactViewRouter(db, owner.ID)
	otherRouter := newSavedContactViewRouter(db, other.ID)

	createResp := savedViewDo(t, ownerRouter, http.MethodPost, "/saved-views", savedViewInput())
	require.Equal(t, http.StatusCreated, createResp.Code, createResp.Body.String())
	var created savedViewCreateResponse
	require.NoError(t, json.Unmarshal(createResp.Body.Bytes(), &created))
	id := created.SavedView.ID

	// Another user's list never contains the row and is still an empty array.
	otherList := savedViewDo(t, otherRouter, http.MethodGet, "/saved-views", nil)
	require.Equal(t, http.StatusOK, otherList.Code, otherList.Body.String())
	assert.JSONEq(t, `{"saved_views":[]}`, otherList.Body.String())

	// Another user's exact id is an indistinguishable 404 for rename and delete.
	otherPut := savedViewDo(t, otherRouter, http.MethodPut, "/saved-views/"+id, savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "Hijacked"
	}))
	require.Equal(t, http.StatusNotFound, otherPut.Code, otherPut.Body.String())
	assert.Equal(t, "contact_saved_view_not_found", decodeSavedViewError(t, otherPut).Error.ReasonCode)

	otherDelete := savedViewDo(t, otherRouter, http.MethodDelete, "/saved-views/"+id, nil)
	require.Equal(t, http.StatusNotFound, otherDelete.Code, otherDelete.Body.String())
	assert.Equal(t, "contact_saved_view_not_found", decodeSavedViewError(t, otherDelete).Error.ReasonCode)

	// The owner's row is untouched and still listed for the owner.
	var row models.SavedContactView
	require.NoError(t, db.First(&row, "id = ?", id).Error)
	assert.Equal(t, owner.ID, row.UserID)
	assert.Equal(t, "Favorites in Family", row.Name)
	ownerList := savedViewDo(t, ownerRouter, http.MethodGet, "/saved-views", nil)
	require.Equal(t, http.StatusOK, ownerList.Code, ownerList.Body.String())
	require.Len(t, decodeSavedViewList(t, ownerList).SavedViews, 1)

	// Names are unique per user, not globally: the other user may save the same
	// view name independently.
	sameName := savedViewDo(t, otherRouter, http.MethodPost, "/saved-views", savedViewInput())
	require.Equal(t, http.StatusCreated, sameName.Code, sameName.Body.String())
}

func TestSavedContactViews_NameRules(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "sv-rules-owner", Password: "password123!A", Email: "sv-rules-owner@example.com"}
	other := models.User{Username: "sv-rules-other", Password: "password123!A", Email: "sv-rules-other@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	require.NoError(t, db.Create(&other).Error)
	r := newSavedContactViewRouter(db, owner.ID)
	otherRouter := newSavedContactViewRouter(db, other.ID)

	first := savedViewDo(t, r, http.MethodPost, "/saved-views", savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "Family favorites"
	}))
	require.Equal(t, http.StatusCreated, first.Code, first.Body.String())
	var firstBody savedViewCreateResponse
	require.NoError(t, json.Unmarshal(first.Body.Bytes(), &firstBody))

	// Duplicate names collide case-insensitively after trimming.
	for _, name := range []string{"Family favorites", "  family FAVORITES  "} {
		dup := savedViewDo(t, r, http.MethodPost, "/saved-views", savedViewInput(func(in *models.SavedContactViewInput) {
			in.Name = name
		}))
		require.Equal(t, http.StatusConflict, dup.Code, "%q: %s", name, dup.Body.String())
		env := decodeSavedViewError(t, dup)
		assert.Equal(t, "ALREADY_EXISTS", env.Error.Code)
		assert.Equal(t, "contact_saved_view_already_exists", env.Error.ReasonCode)
	}

	// Another user may use the same name.
	okOther := savedViewDo(t, otherRouter, http.MethodPost, "/saved-views", savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "Family favorites"
	}))
	require.Equal(t, http.StatusCreated, okOther.Code, okOther.Body.String())

	// Renaming another view onto an existing name is the same conflict; keeping
	// (or re-casing) its own name is not.
	second := savedViewDo(t, r, http.MethodPost, "/saved-views", savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "Recent"
	}))
	require.Equal(t, http.StatusCreated, second.Code, second.Body.String())
	var secondBody savedViewCreateResponse
	require.NoError(t, json.Unmarshal(second.Body.Bytes(), &secondBody))

	renameDup := savedViewDo(t, r, http.MethodPut, "/saved-views/"+secondBody.SavedView.ID, savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "family FAVORITES"
	}))
	require.Equal(t, http.StatusConflict, renameDup.Code, renameDup.Body.String())
	assert.Equal(t, "contact_saved_view_already_exists", decodeSavedViewError(t, renameDup).Error.ReasonCode)

	recase := savedViewDo(t, r, http.MethodPut, "/saved-views/"+secondBody.SavedView.ID, savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "RECENT"
	}))
	require.Equal(t, http.StatusOK, recase.Code, recase.Body.String())
	var recased models.SavedContactView
	require.NoError(t, json.Unmarshal(recase.Body.Bytes(), &recased))
	assert.Equal(t, "RECENT", recased.Name)
}

func TestSavedContactViews_Validation(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "sv-val-owner", Password: "password123!A", Email: "sv-val-owner@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	r := newSavedContactViewRouter(db, owner.ID)

	seeded := savedViewDo(t, r, http.MethodPost, "/saved-views", savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "Existing"
	}))
	require.Equal(t, http.StatusCreated, seeded.Code, seeded.Body.String())
	var seededBody savedViewCreateResponse
	require.NoError(t, json.Unmarshal(seeded.Body.Bytes(), &seededBody))

	cases := map[string]models.SavedContactViewInput{
		"missing name":         savedViewInput(func(in *models.SavedContactViewInput) { in.Name = "" }),
		"whitespace-only name": savedViewInput(func(in *models.SavedContactViewInput) { in.Name = "   " }),
		"name too long":        savedViewInput(func(in *models.SavedContactViewInput) { in.Name = strings.Repeat("a", 101) }),
		"search too long":      savedViewInput(func(in *models.SavedContactViewInput) { in.Search = strings.Repeat("a", 257) }),
		"circle too long":      savedViewInput(func(in *models.SavedContactViewInput) { in.Circle = strings.Repeat("a", 201) }),
		"unknown sort key":     savedViewInput(func(in *models.SavedContactViewInput) { in.Sort = "created_at" }),
		"unknown sort order":   savedViewInput(func(in *models.SavedContactViewInput) { in.Order = "sideways" }),
		"missing sort key":     savedViewInput(func(in *models.SavedContactViewInput) { in.Sort = "" }),
		"missing sort order":   savedViewInput(func(in *models.SavedContactViewInput) { in.Order = "" }),
	}
	for name, in := range cases {
		t.Run(name, func(t *testing.T) {
			w := savedViewDo(t, r, http.MethodPost, "/saved-views", in)
			assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
			upd := savedViewDo(t, r, http.MethodPut, "/saved-views/"+seededBody.SavedView.ID, in)
			assert.Equal(t, http.StatusBadRequest, upd.Code, upd.Body.String())
		})
	}

	// No rejected request created or mutated a row.
	var views []models.SavedContactView
	require.NoError(t, db.Where("user_id = ?", owner.ID).Find(&views).Error)
	require.Len(t, views, 1)
	assert.Equal(t, "Existing", views[0].Name)
}

func TestSavedContactViews_RequireAuthentication(t *testing.T) {
	db := dbtest.New(t)
	r := newSavedContactViewRouter(db, 0)

	requests := []struct {
		method string
		path   string
		body   any
	}{
		{http.MethodGet, "/saved-views", nil},
		{http.MethodPost, "/saved-views", savedViewInput()},
		{http.MethodPut, "/saved-views/some-id", savedViewInput()},
		{http.MethodDelete, "/saved-views/some-id", nil},
	}
	for _, req := range requests {
		w := savedViewDo(t, r, req.method, req.path, req.body)
		assert.Equal(t, http.StatusUnauthorized, w.Code, "%s %s: %s", req.method, req.path, w.Body.String())
	}
}

func TestSavedContactViews_StorageFailuresAre500(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "sv-fail-owner", Password: "password123!A", Email: "sv-fail-owner@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	r := newSavedContactViewRouter(db, owner.ID)
	dbtest.HideTable(t, db, "saved_contact_views")

	w := savedViewDo(t, r, http.MethodGet, "/saved-views", nil)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	assert.NotContains(t, w.Body.String(), "saved_contact_views", "error envelopes must not leak schema names")
	assert.NotContains(t, strings.ToLower(w.Body.String()), "sql", "error envelopes must not leak SQL")

	w = savedViewDo(t, r, http.MethodPost, "/saved-views", savedViewInput())
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

	// Update/delete on a missing row goes through the same list/lookup path;
	// with the table hidden, the lookup failure is a 500, not a false 404.
	w = savedViewDo(t, r, http.MethodPut, "/saved-views/3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11", savedViewInput())
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	w = savedViewDo(t, r, http.MethodDelete, "/saved-views/3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11", nil)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
}

func TestSavedContactViews_WriteFailuresAre500(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "sv-write-fail", Password: "password123!A", Email: "sv-write-fail@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	r := newSavedContactViewRouter(db, owner.ID)

	created := savedViewDo(t, r, http.MethodPost, "/saved-views", savedViewInput())
	require.Equal(t, http.StatusCreated, created.Code, created.Body.String())
	var body savedViewCreateResponse
	require.NoError(t, json.Unmarshal(created.Body.Bytes(), &body))
	id := body.SavedView.ID

	// Force the UPDATE (rename) and DELETE statements to fail after the
	// ownership lookup succeeds, so the transaction/delete error arms return a
	// database error without leaking SQL or leaving the row changed.
	require.NoError(t, db.Exec(
		"CREATE TRIGGER block_saved_view_update BEFORE UPDATE ON saved_contact_views BEGIN SELECT RAISE(ABORT, 'simulated update failure'); END;",
	).Error)
	update := savedViewDo(t, r, http.MethodPut, "/saved-views/"+id, savedViewInput(func(in *models.SavedContactViewInput) {
		in.Name = "Renamed"
	}))
	assert.Equal(t, http.StatusInternalServerError, update.Code, update.Body.String())
	assert.NotContains(t, update.Body.String(), "simulated update failure")
	assert.NotContains(t, update.Body.String(), "saved_contact_views")
	var row models.SavedContactView
	require.NoError(t, db.First(&row, "id = ?", id).Error)
	assert.Equal(t, "Favorites in Family", row.Name, "a failed update must roll back")

	require.NoError(t, db.Exec("DROP TRIGGER block_saved_view_update").Error)
	require.NoError(t, db.Exec(
		"CREATE TRIGGER block_saved_view_delete BEFORE DELETE ON saved_contact_views BEGIN SELECT RAISE(ABORT, 'simulated delete failure'); END;",
	).Error)
	del := savedViewDo(t, r, http.MethodDelete, "/saved-views/"+id, nil)
	assert.Equal(t, http.StatusInternalServerError, del.Code, del.Body.String())
	assert.NotContains(t, del.Body.String(), "simulated delete failure")
	assert.NotContains(t, del.Body.String(), "saved_contact_views")
	var count int64
	require.NoError(t, db.Model(&models.SavedContactView{}).Where("id = ?", id).Count(&count).Error)
	assert.EqualValues(t, 1, count, "a failed delete leaves the view in place")
}
