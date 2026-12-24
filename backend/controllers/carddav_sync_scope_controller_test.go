package controllers

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func newCardDAVSyncScopeRouter(t *testing.T, db *gorm.DB, userID uint) *gin.Engine {
	t.Helper()
	gin.SetMode(gin.TestMode)
	r := gin.New()
	r.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", userID)
		c.Next()
	})
	r.GET("/users/me/carddav-sync-scope", GetCardDAVSyncScope)
	r.PUT("/users/me/carddav-sync-scope", middleware.ValidateJSONMiddleware(&models.CardDAVSyncScopeInput{}), PutCardDAVSyncScope)
	r.POST("/users/me/carddav-sync-scope/preview", middleware.ValidateJSONMiddleware(&models.CardDAVSyncScopeInput{}), PreviewCardDAVSyncScope)
	return r
}

func cardDAVSyncScopeDo(t *testing.T, r *gin.Engine, method, path string, body any) *httptest.ResponseRecorder {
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

func decodeCardDAVSyncScope(t *testing.T, w *httptest.ResponseRecorder) models.CardDAVSyncScopeResponse {
	t.Helper()
	var resp models.CardDAVSyncScopeResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	return resp
}

func decodeCardDAVSyncScopePreview(t *testing.T, w *httptest.ResponseRecorder) models.CardDAVSyncScopePreviewResponse {
	t.Helper()
	var resp models.CardDAVSyncScopePreviewResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	return resp
}

func createScopeContacts(t *testing.T, db *gorm.DB, userID uint, prefix string, n int) []models.Contact {
	t.Helper()
	contacts := make([]models.Contact, 0, n)
	for i := 0; i < n; i++ {
		c := models.Contact{UserID: userID, Firstname: fmt.Sprintf("%s-%d", prefix, i)}
		require.NoError(t, db.Create(&c).Error)
		contacts = append(contacts, c)
	}
	return contacts
}

func addScopeCircleMembers(t *testing.T, db *gorm.DB, userID uint, circleID string, contacts []models.Contact) {
	t.Helper()
	for _, c := range contacts {
		require.NoError(t, db.Create(&models.CircleMember{
			CircleID: circleID, UserID: userID, MemberVCardUID: c.VCardUID,
		}).Error)
	}
}

func seedScopeFixture(t *testing.T, db *gorm.DB) (owner, other models.User, c1, c2, c3 models.Contact, a, b models.Circle) {
	t.Helper()
	owner = models.User{Username: "scope-owner", Password: "password123!A", Email: "scope-owner@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	other = models.User{Username: "scope-other", Password: "password123!A", Email: "scope-other@example.com"}
	require.NoError(t, db.Create(&other).Error)

	a = models.Circle{UserID: owner.ID, Name: "A"}
	b = models.Circle{UserID: owner.ID, Name: "B"}
	require.NoError(t, db.Create(&a).Error)
	require.NoError(t, db.Create(&b).Error)

	c1 = models.Contact{UserID: owner.ID, Firstname: "One"}
	c2 = models.Contact{UserID: owner.ID, Firstname: "Two"}
	c3 = models.Contact{UserID: owner.ID, Firstname: "Three"}
	require.NoError(t, db.Create(&c1).Error)
	require.NoError(t, db.Create(&c2).Error)
	require.NoError(t, db.Create(&c3).Error)

	require.NoError(t, db.Create(&models.CircleMember{CircleID: a.ID, UserID: owner.ID, MemberVCardUID: c1.VCardUID}).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: a.ID, UserID: owner.ID, MemberVCardUID: c2.VCardUID}).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: b.ID, UserID: owner.ID, MemberVCardUID: c2.VCardUID}).Error)
	return owner, other, c1, c2, c3, a, b
}

// A user with no row is "all" with no circles, and every contact is in scope.
func TestCardDAVSyncScope_DefaultIsAll(t *testing.T) {
	db := dbtest.New(t)
	owner, _, _, _, _, _, _ := seedScopeFixture(t, db)
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	w := cardDAVSyncScopeDo(t, r, http.MethodGet, "/users/me/carddav-sync-scope", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	resp := decodeCardDAVSyncScope(t, w)
	require.Equal(t, models.CardDAVSyncScopeModeAll, resp.Mode)
	require.NotNil(t, resp.CircleIDs)
	require.Empty(t, resp.CircleIDs)
	require.Nil(t, resp.DefaultCircleID)
	require.Equal(t, 3, resp.InScopeCount)
	require.Equal(t, 3, resp.TotalCount)
	require.Empty(t, resp.Warnings)
	require.Nil(t, resp.UpdatedAt)
}

// Every write-time rule in ADR 0041 decision 2, plus ownership: an unknown id
// and another user's id are both the same 400 and nothing is persisted.
func TestCardDAVSyncScope_ValidationAndOwnership(t *testing.T) {
	db := dbtest.New(t)
	owner, other, _, _, _, a, b := seedScopeFixture(t, db)
	otherCircle := models.Circle{UserID: other.ID, Name: "theirs"}
	require.NoError(t, db.Create(&otherCircle).Error)
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	missing := "00000000-0000-4000-8000-000000000000"
	cases := map[string]models.CardDAVSyncScopeInput{
		"all with circle":             {Mode: "all", CircleIDs: []string{a.ID}},
		"all with default":            {Mode: "all", DefaultCircleID: &a.ID},
		"include empty":               {Mode: "include"},
		"include no default":          {Mode: "include", CircleIDs: []string{a.ID}},
		"include default not chosen":  {Mode: "include", CircleIDs: []string{a.ID}, DefaultCircleID: &b.ID},
		"exclude empty":               {Mode: "exclude"},
		"exclude default excluded":    {Mode: "exclude", CircleIDs: []string{a.ID}, DefaultCircleID: &a.ID},
		"include unknown circle":      {Mode: "include", CircleIDs: []string{missing}, DefaultCircleID: &missing},
		"include another user circle": {Mode: "include", CircleIDs: []string{otherCircle.ID}, DefaultCircleID: &otherCircle.ID},
	}
	for name, input := range cases {
		t.Run(name, func(t *testing.T) {
			w := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/carddav-sync-scope", input)
			require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		})
	}

	var scopes, rows int64
	require.NoError(t, db.Model(&models.CardDAVSyncScope{}).Where("user_id = ?", owner.ID).Count(&scopes).Error)
	require.NoError(t, db.Model(&models.CardDAVSyncScopeCircle{}).Where("user_id = ?", owner.ID).Count(&rows).Error)
	require.Zero(t, scopes)
	require.Zero(t, rows)
}

// include/exclude counts, duplicate ids, full replacement and derived warnings.
func TestCardDAVSyncScope_RoundTripCountsAndWarnings(t *testing.T) {
	db := dbtest.New(t)
	owner, _, _, _, _, a, b := seedScopeFixture(t, db)
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	put := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{a.ID, a.ID}, DefaultCircleID: &a.ID,
	})
	require.Equal(t, http.StatusOK, put.Code, put.Body.String())
	resp := decodeCardDAVSyncScope(t, put)
	require.Equal(t, models.CardDAVSyncScopeModeInclude, resp.Mode)
	require.Equal(t, []string{a.ID}, resp.CircleIDs, "duplicate ids are deduplicated")
	require.Equal(t, 2, resp.InScopeCount, "c1 and c2 are in A")
	require.Equal(t, 3, resp.TotalCount)
	require.Empty(t, resp.Warnings)
	require.NotNil(t, resp.UpdatedAt)

	var firstScope models.CardDAVSyncScope
	require.NoError(t, db.Where("user_id = ?", owner.ID).First(&firstScope).Error)
	require.False(t, firstScope.CreatedAt.IsZero())

	// Exclude B: only c2 is in B, so c1 and c3 sync.
	put = cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{
		Mode: "exclude", CircleIDs: []string{b.ID},
	})
	require.Equal(t, http.StatusOK, put.Code, put.Body.String())
	resp = decodeCardDAVSyncScope(t, put)
	require.Equal(t, models.CardDAVSyncScopeModeExclude, resp.Mode)
	require.Equal(t, 2, resp.InScopeCount)
	require.Nil(t, resp.DefaultCircleID)
	require.Empty(t, resp.Warnings)

	var secondScope models.CardDAVSyncScope
	require.NoError(t, db.Where("user_id = ?", owner.ID).First(&secondScope).Error)
	require.Equal(t, firstScope.CreatedAt, secondScope.CreatedAt, "PUT must not reset created_at")

	// PUT replaces the whole object: switching to all clears the circles.
	put = cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{Mode: "all"})
	require.Equal(t, http.StatusOK, put.Code, put.Body.String())
	resp = decodeCardDAVSyncScope(t, put)
	require.Equal(t, models.CardDAVSyncScopeModeAll, resp.Mode)
	require.Empty(t, resp.CircleIDs)
	require.Equal(t, 3, resp.InScopeCount)
}

// Preview returns counts for a proposal and persists nothing.
func TestCardDAVSyncScope_PreviewPersistsNothing(t *testing.T) {
	db := dbtest.New(t)
	owner, _, _, _, _, a, b := seedScopeFixture(t, db)
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	put := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{a.ID}, DefaultCircleID: &a.ID,
	})
	require.Equal(t, http.StatusOK, put.Code, put.Body.String())

	w := cardDAVSyncScopeDo(t, r, http.MethodPost, "/users/me/carddav-sync-scope/preview", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{b.ID}, DefaultCircleID: &b.ID,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	preview := decodeCardDAVSyncScopePreview(t, w)
	require.Equal(t, 1, preview.InScopeCount, "only the contact shared with B is in B")
	require.Equal(t, 3, preview.TotalCount)
	require.Equal(t, 1, preview.RemovedCount, "c1 is in stored A but not proposed B")

	get := decodeCardDAVSyncScope(t, cardDAVSyncScopeDo(t, r, http.MethodGet, "/users/me/carddav-sync-scope", nil))
	require.Equal(t, models.CardDAVSyncScopeModeInclude, get.Mode)
	require.Equal(t, []string{a.ID}, get.CircleIDs)
}

// TC1: replacing one same-size circle with another removes every old contact.
func TestCardDAVSyncScope_PreviewRemovedCount_SameSizeDifferentCircles(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "removed-same-size", Password: "password123!A", Email: "removed-same-size@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	family := models.Circle{UserID: owner.ID, Name: "Family"}
	work := models.Circle{UserID: owner.ID, Name: "Work"}
	require.NoError(t, db.Create(&family).Error)
	require.NoError(t, db.Create(&work).Error)
	familyContacts := createScopeContacts(t, db, owner.ID, "family", 12)
	workContacts := createScopeContacts(t, db, owner.ID, "work", 12)
	addScopeCircleMembers(t, db, owner.ID, family.ID, familyContacts)
	addScopeCircleMembers(t, db, owner.ID, work.ID, workContacts)
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	put := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{family.ID}, DefaultCircleID: &family.ID,
	})
	require.Equal(t, http.StatusOK, put.Code, put.Body.String())

	w := cardDAVSyncScopeDo(t, r, http.MethodPost, "/users/me/carddav-sync-scope/preview", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{work.ID}, DefaultCircleID: &work.ID,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	preview := decodeCardDAVSyncScopePreview(t, w)
	require.Equal(t, 12, preview.InScopeCount)
	require.Equal(t, 24, preview.TotalCount)
	require.Equal(t, 12, preview.RemovedCount)
}

// TC4: no stored scope means all, so a new include circle removes everyone else.
func TestCardDAVSyncScope_PreviewRemovedCount_NoStoredScopeMeansAll(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "removed-no-scope", Password: "password123!A", Email: "removed-no-scope@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	circle := models.Circle{UserID: owner.ID, Name: "Selected"}
	require.NoError(t, db.Create(&circle).Error)
	contacts := createScopeContacts(t, db, owner.ID, "all", 80)
	addScopeCircleMembers(t, db, owner.ID, circle.ID, contacts[:12])
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	w := cardDAVSyncScopeDo(t, r, http.MethodPost, "/users/me/carddav-sync-scope/preview", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{circle.ID}, DefaultCircleID: &circle.ID,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	preview := decodeCardDAVSyncScopePreview(t, w)
	require.Equal(t, 12, preview.InScopeCount)
	require.Equal(t, 80, preview.TotalCount)
	require.Equal(t, 68, preview.RemovedCount)
}

// TC8: the preview counts only the caller's contacts, and another user's
// circle is still refused with 400.
func TestCardDAVSyncScope_PreviewRemovedCount_OtherUsersExcluded(t *testing.T) {
	db := dbtest.New(t)
	owner, other, _, _, _, a, _ := seedScopeFixture(t, db)
	otherCircle := models.Circle{UserID: other.ID, Name: "Theirs"}
	require.NoError(t, db.Create(&otherCircle).Error)
	otherContacts := createScopeContacts(t, db, other.ID, "other", 10)
	addScopeCircleMembers(t, db, other.ID, otherCircle.ID, otherContacts)
	otherRouter := newCardDAVSyncScopeRouter(t, db, other.ID)
	require.Equal(t, http.StatusOK, cardDAVSyncScopeDo(t, otherRouter, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{otherCircle.ID}, DefaultCircleID: &otherCircle.ID,
	}).Code)
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	w := cardDAVSyncScopeDo(t, r, http.MethodPost, "/users/me/carddav-sync-scope/preview", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{a.ID}, DefaultCircleID: &a.ID,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	preview := decodeCardDAVSyncScopePreview(t, w)
	require.Equal(t, 2, preview.InScopeCount)
	require.Equal(t, 3, preview.TotalCount, "the other user's contacts are not counted")
	require.Equal(t, 1, preview.RemovedCount, "c3 leaves; the other user's contacts never count")

	foreign := cardDAVSyncScopeDo(t, r, http.MethodPost, "/users/me/carddav-sync-scope/preview", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{otherCircle.ID}, DefaultCircleID: &otherCircle.ID,
	})
	require.Equal(t, http.StatusBadRequest, foreign.Code, foreign.Body.String())
}

// TC9: counts come from the server's stored scope, not a client-side count.
// This client loaded a scope of 12, another device widened it to 80, and
// the client then previews a circle of 40.
func TestCardDAVSyncScope_PreviewRemovedCount_StoredScopeChangedElsewhere(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "removed-changed", Password: "password123!A", Email: "removed-changed@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	twelve := models.Circle{UserID: owner.ID, Name: "Twelve"}
	forty := models.Circle{UserID: owner.ID, Name: "Forty"}
	eighty := models.Circle{UserID: owner.ID, Name: "Eighty"}
	require.NoError(t, db.Create(&twelve).Error)
	require.NoError(t, db.Create(&eighty).Error)
	require.NoError(t, db.Create(&forty).Error)
	contacts := createScopeContacts(t, db, owner.ID, "changed", 90)
	addScopeCircleMembers(t, db, owner.ID, twelve.ID, contacts[:12])
	addScopeCircleMembers(t, db, owner.ID, forty.ID, contacts[:40])
	addScopeCircleMembers(t, db, owner.ID, eighty.ID, contacts[:80])
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	put := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{twelve.ID}, DefaultCircleID: &twelve.ID,
	})
	require.Equal(t, http.StatusOK, put.Code, put.Body.String())
	loaded := decodeCardDAVSyncScope(t, cardDAVSyncScopeDo(t, r, http.MethodGet, "/users/me/carddav-sync-scope", nil))
	require.Equal(t, 12, loaded.InScopeCount)

	// Another device widens the stored scope to 80 of the 90 contacts.
	widen := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{eighty.ID}, DefaultCircleID: &eighty.ID,
	})
	require.Equal(t, http.StatusOK, widen.Code, widen.Body.String())

	w := cardDAVSyncScopeDo(t, r, http.MethodPost, "/users/me/carddav-sync-scope/preview", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{forty.ID}, DefaultCircleID: &forty.ID,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	preview := decodeCardDAVSyncScopePreview(t, w)
	require.Equal(t, 40, preview.InScopeCount)
	require.Equal(t, 90, preview.TotalCount)
	require.Equal(t, 40, preview.RemovedCount)
}

// removed_count is always present on the wire, including when it is zero.
func TestCardDAVSyncScope_PreviewRemovedCount_AlwaysPresent(t *testing.T) {
	db := dbtest.New(t)
	owner, _, _, _, _, _, _ := seedScopeFixture(t, db)
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	w := cardDAVSyncScopeDo(t, r, http.MethodPost, "/users/me/carddav-sync-scope/preview", models.CardDAVSyncScopeInput{Mode: "all"})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var raw map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))
	value, ok := raw["removed_count"]
	require.True(t, ok, "removed_count must always be present")
	require.EqualValues(t, 0, value)
}

// Deleting a selected circle drops it from the scope and nulls the default;
// include never falls back to all, and the warning is derived on read.
func TestCardDAVSyncScope_CircleDeleteDerivesWarnings(t *testing.T) {
	db := dbtest.New(t)
	owner, _, _, _, _, a, _ := seedScopeFixture(t, db)
	r := newCardDAVSyncScopeRouter(t, db, owner.ID)

	put := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{a.ID}, DefaultCircleID: &a.ID,
	})
	require.Equal(t, http.StatusOK, put.Code, put.Body.String())

	require.NoError(t, db.Delete(&models.Circle{}, "id = ?", a.ID).Error)

	resp := decodeCardDAVSyncScope(t, cardDAVSyncScopeDo(t, r, http.MethodGet, "/users/me/carddav-sync-scope", nil))
	require.Equal(t, models.CardDAVSyncScopeModeInclude, resp.Mode, "never falls back to all")
	require.Empty(t, resp.CircleIDs)
	require.Nil(t, resp.DefaultCircleID)
	require.Zero(t, resp.InScopeCount)
	require.Equal(t, 3, resp.TotalCount)
	require.Len(t, resp.Warnings, 1)
	require.Equal(t, models.CardDAVSyncScopeWarningEmpty, resp.Warnings[0].Code)
}

// A different user cannot read or overwrite the caller's scope: each request
// is scoped by the authenticated user id.
func TestCardDAVSyncScope_PerUserIsolation(t *testing.T) {
	db := dbtest.New(t)
	owner, other, _, _, _, a, _ := seedScopeFixture(t, db)
	ownerRouter := newCardDAVSyncScopeRouter(t, db, owner.ID)
	otherRouter := newCardDAVSyncScopeRouter(t, db, other.ID)

	require.Equal(t, http.StatusOK, cardDAVSyncScopeDo(t, ownerRouter, http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{a.ID}, DefaultCircleID: &a.ID,
	}).Code)

	otherResp := decodeCardDAVSyncScope(t, cardDAVSyncScopeDo(t, otherRouter, http.MethodGet, "/users/me/carddav-sync-scope", nil))
	require.Equal(t, models.CardDAVSyncScopeModeAll, otherResp.Mode)
	require.Empty(t, otherResp.CircleIDs)
}

func newBareCardDAVSyncScopeRouter(db *gorm.DB, withUser bool) *gin.Engine {
	gin.SetMode(gin.TestMode)
	r := gin.New()
	r.Use(func(c *gin.Context) {
		c.Set("db", db)
		if withUser {
			c.Set("userID", uint(1))
		}
		c.Next()
	})
	r.GET("/users/me/carddav-sync-scope", GetCardDAVSyncScope)
	r.PUT("/users/me/carddav-sync-scope", PutCardDAVSyncScope)
	r.POST("/users/me/carddav-sync-scope/preview", PreviewCardDAVSyncScope)
	return r
}

func TestCardDAVSyncScope_Unauthenticated(t *testing.T) {
	db := dbtest.New(t)
	r := newBareCardDAVSyncScopeRouter(db, false)

	for _, tc := range []struct{ method, path string }{
		{http.MethodGet, "/users/me/carddav-sync-scope"},
		{http.MethodPut, "/users/me/carddav-sync-scope"},
		{http.MethodPost, "/users/me/carddav-sync-scope/preview"},
	} {
		w := cardDAVSyncScopeDo(t, r, tc.method, tc.path, models.CardDAVSyncScopeInput{Mode: "all"})
		require.Equal(t, http.StatusUnauthorized, w.Code, "%s %s: %s", tc.method, tc.path, w.Body.String())
	}
}

func TestCardDAVSyncScope_MissingValidatedBody(t *testing.T) {
	db := dbtest.New(t)
	r := newBareCardDAVSyncScopeRouter(db, true)

	for _, path := range []string{"/users/me/carddav-sync-scope", "/users/me/carddav-sync-scope/preview"} {
		method := http.MethodPut
		if strings.HasSuffix(path, "/preview") {
			method = http.MethodPost
		}
		w := cardDAVSyncScopeDo(t, r, method, path, models.CardDAVSyncScopeInput{Mode: "all"})
		require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	}
}

func TestCardDAVSyncScope_DatabaseErrors(t *testing.T) {
	cases := map[string]struct {
		method      string
		path        string
		body        any
		includeBody bool
		hide        string
		want        int
	}{
		"GET scope load":   {http.MethodGet, "/users/me/carddav-sync-scope", nil, false, "carddav_sync_scopes", http.StatusInternalServerError},
		"GET counts":       {http.MethodGet, "/users/me/carddav-sync-scope", nil, false, "contacts", http.StatusInternalServerError},
		"PUT replace":      {http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{Mode: "all"}, false, "carddav_sync_scope_circles", http.StatusInternalServerError},
		"PUT build":        {http.MethodPut, "/users/me/carddav-sync-scope", models.CardDAVSyncScopeInput{Mode: "all"}, false, "contacts", http.StatusInternalServerError},
		"preview validate": {http.MethodPost, "/users/me/carddav-sync-scope/preview", models.CardDAVSyncScopeInput{Mode: "all"}, false, "circles", http.StatusInternalServerError},
		"preview counts":   {http.MethodPost, "/users/me/carddav-sync-scope/preview", models.CardDAVSyncScopeInput{Mode: "all"}, false, "contacts", http.StatusInternalServerError},
		// TC11: the removed_count query fails after the proposal counts succeed.
		"preview removed count": {http.MethodPost, "/users/me/carddav-sync-scope/preview", nil, true, "carddav_sync_scope_circles", http.StatusInternalServerError},
	}
	for name, tc := range cases {
		t.Run(name, func(t *testing.T) {
			db := dbtest.New(t)
			owner, _, _, _, _, a, _ := seedScopeFixture(t, db)
			r := newCardDAVSyncScopeRouter(t, db, owner.ID)
			body := tc.body
			if tc.includeBody {
				body = models.CardDAVSyncScopeInput{Mode: "include", CircleIDs: []string{a.ID}, DefaultCircleID: &a.ID}
			}
			dbtest.HideTable(t, db, tc.hide)
			w := cardDAVSyncScopeDo(t, r, tc.method, tc.path, body)
			require.Equal(t, tc.want, w.Code, w.Body.String())
			require.NotContains(t, strings.ToLower(w.Body.String()), "sql", "error envelopes must not leak SQL")
		})
	}
}
